package com.railflow.train.railcore;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.railflow.common.web.ApiException;
import com.railflow.train.railcore.RailCoreDtos.*;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriBuilder;

/**
 * Anti-corruption layer in front of the RailCore Indian Railways developer API (v1).
 *
 * <p>Every call goes through, in order: the two-age cache (fresh hit returns at once), in-process single-flight (N
 * concurrent misses for one key make one request), the cluster-wide budget, and a circuit breaker. If the upstream
 * cannot answer, a stale cached copy is served and flagged as such; only with no copy at all does the caller see a
 * 503. Upstream 4xx answers (unknown train, bad date) are passed through and do not count against the breaker.
 */
@Slf4j
@Component
public class RailCoreClient {

    /** Data plus where it came from, so the UI can show "as of 10:42, cached". */
    public record Result<T>(T data, Instant asOf, boolean stale) {
    }

    private final RestClient http;
    private final RailCoreProperties props;
    private final RailCoreBudget budget;
    private final RailCoreCache cache;
    private final ObjectMapper mapper;
    private final MeterRegistry meters;
    private final CircuitBreaker breaker;
    private final Map<String, CompletableFuture<Object>> inFlight = new ConcurrentHashMap<>();

    public RailCoreClient(RestClient.Builder builder, RailCoreProperties props, RailCoreBudget budget,
                           RailCoreCache cache, ObjectMapper mapper, MeterRegistry meters) {
        this.props = props;
        this.budget = budget;
        this.cache = cache;
        this.mapper = mapper;
        this.meters = meters;
        // Honours -Dhttps.proxyHost/-Dhttp.nonProxyHosts, so the service works behind an egress proxy.
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .proxy(ProxySelector.getDefault())
                .connectTimeout(props.connectTimeout()).build());
        factory.setReadTimeout(props.readTimeout());
        this.http = builder.clone()
                .baseUrl(props.baseUrl())
                .requestFactory(factory)
                .defaultHeader("X-RailCore-Key", props.apiKey() == null ? "" : props.apiKey())
                .defaultHeader(HttpHeaders.ACCEPT, "application/json")
                .build();
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowSize(10)
                .minimumNumberOfCalls(5)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(60))
                .permittedNumberOfCallsInHalfOpenState(2)
                .ignoreExceptions(ApiException.class) // client errors and local budget refusals say nothing about upstream health
                .build());
        this.breaker = registry.circuitBreaker("railcore");
        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(registry).bindTo(meters);
    }

    // ---- operations (TTL choices follow how fast each kind of data changes) -------------------------------------

    // stations
    public Result<StationSearch> searchStations(String query, int limit) {
        String q = searchText(query);
        int l = Math.max(1, Math.min(limit, 25));
        return cached("stations", "stations:q:" + q.toLowerCase() + ":" + l, Duration.ofDays(30), Duration.ofDays(90),
                type(StationSearch.class), u -> u.path("/stations/search").queryParam("q", q).queryParam("limit", l)
                        .build());
    }

    public Result<JsonNode> station(String code) {
        String s = code(code);
        return json("station", "station:" + s, Duration.ofDays(30), Duration.ofDays(90),
                u -> u.path("/stations/{s}").build(s));
    }

    public Result<JsonNode> stationBoard(String station, int hours) {
        String s = code(station);
        int h = hours <= 4 ? 4 : 8;
        return json("board", "board:" + s + ":" + h, Duration.ofMinutes(2), Duration.ofHours(2),
                u -> u.path("/stations/{s}/live").queryParam("window_hours", h).build(s));
    }

    // trains
    public Result<JsonNode> searchTrains(String query) {
        String q = searchText(query);
        return json("train-search", "trains:q:" + q.toLowerCase(), Duration.ofDays(7), Duration.ofDays(60),
                u -> u.path("/trains/search").queryParam("q", q).queryParam("limit", 10).build());
    }

    public Result<JsonNode> train(String number) {
        String n = trainNumber(number);
        return json("train", "train:" + n, Duration.ofDays(7), Duration.ofDays(60), u -> u.path("/trains/{n}").build(n));
    }

    /** Full timetable, halts only (pass-through points are not bookable). */
    public Result<TrainSchedule> schedule(String number) {
        String n = trainNumber(number);
        return cached("schedule", "schedule:" + n, Duration.ofDays(7), Duration.ofDays(60), type(TrainSchedule.class),
                u -> u.path("/trains/{n}/schedule").build(n));
    }

    /** The rake from the front: locomotive, then every coach. */
    public Result<JsonNode> coachPosition(String number) {
        String n = trainNumber(number);
        return json("coach-position", "coaches:" + n, Duration.ofDays(3), Duration.ofDays(30),
                u -> u.path("/trains/{n}/coach-position").build(n));
    }

    public Result<JsonNode> live(String number, LocalDate startDate) {
        String n = trainNumber(number);
        String d = startDate == null ? "current" : startDate.toString();
        return json("live", "live:" + n + ":" + d, Duration.ofMinutes(2), Duration.ofHours(6), u -> {
            u.path("/trains/{n}/live");
            if (startDate != null) {
                u.queryParam("date", startDate);
            }
            return u.build(n);
        });
    }

    // journeys
    /** Trains serving a route on a date, with a compact availability and fare per class. */
    public Result<RouteTrains> routeTrains(String from, String to, LocalDate date) {
        String f = code(from), t = code(to);
        return cached("route-trains", "route:" + f + ":" + t + ":" + date, Duration.ofHours(6), Duration.ofDays(7),
                type(RouteTrains.class), u -> u.path("/routes/trains").queryParam("from", f).queryParam("to", t)
                        .queryParam("date", date).build());
    }

    // availability (Starter plan and above)
    public Result<JsonNode> seats(String number, String from, String to, LocalDate date, String cls, String quota) {
        String n = trainNumber(number), f = code(from), t = code(to), c = classCode(cls), q = quota(quota);
        return json("seats", "seats:" + n + ":" + f + ":" + t + ":" + date + ":" + c + ":" + q,
                Duration.ofMinutes(15), Duration.ofDays(2), u -> u.path("/availability/seats")
                        .queryParam("train_number", n).queryParam("from", f).queryParam("to", t)
                        .queryParam("date", date).queryParam("class", c).queryParam("quota", q).build());
    }

    public Result<JsonNode> seatCalendar(String number, String from, String to, String cls, String quota,
                                         LocalDate date) {
        String n = trainNumber(number), f = code(from), t = code(to), c = classCode(cls), q = quota(quota);
        String d = date == null ? "next" : date.toString();
        return json("seat-calendar", "calendar:" + n + ":" + f + ":" + t + ":" + c + ":" + q + ":" + d,
                Duration.ofMinutes(30), Duration.ofDays(2), u -> {
                    u.path("/availability/calendar").queryParam("train_number", n).queryParam("from", f)
                            .queryParam("to", t).queryParam("class", c).queryParam("quota", q);
                    if (date != null) {
                        u.queryParam("date", date);
                    }
                    return u.build();
                });
    }

    public Result<JsonNode> classes(String number, String from, String to, LocalDate date) {
        String n = trainNumber(number), f = code(from), t = code(to);
        return json("classes", "classes:" + n + ":" + f + ":" + t + ":" + date, Duration.ofDays(3), Duration.ofDays(30),
                u -> u.path("/availability/classes").queryParam("train_number", n).queryParam("from", f)
                        .queryParam("to", t).queryParam("date", date).build());
    }

    // fares
    public Result<JsonNode> fare(String number, String from, String to, String cls, String quota) {
        String n = trainNumber(number), f = code(from), t = code(to), q = fareQuota(quota);
        String c = cls == null || cls.isBlank() ? null : classCode(cls);
        return json("fare", "fare:" + n + ":" + f + ":" + t + ":" + (c == null ? "all" : c) + ":" + q,
                Duration.ofHours(12), Duration.ofDays(14), u -> {
                    u.path("/fares/estimate").queryParam("train_number", n).queryParam("from", f).queryParam("to", t)
                            .queryParam("quota", q);
                    if (c != null) {
                        u.queryParam("class", c);
                    }
                    return u.build();
                });
    }

    public Result<JsonNode> fareSearch(String from, String to, LocalDate date, String quota) {
        String f = code(from), t = code(to), q = fareQuota(quota);
        return json("fare-search", "fares:" + f + ":" + t + ":" + date + ":" + q, Duration.ofHours(12),
                Duration.ofDays(14), u -> u.path("/fares/search").queryParam("from", f).queryParam("to", t)
                        .queryParam("date", date).queryParam("quota", q).build());
    }

    /** UTS (unreserved) journey fare for one adult, ordinary class. */
    public Result<JsonNode> unreservedFare(String from, String to) {
        String f = code(from), t = code(to);
        return json("fare-unreserved", "uts:" + f + ":" + t, Duration.ofDays(7), Duration.ofDays(60),
                u -> u.path("/fares/unreserved").queryParam("from", f).queryParam("to", t).build());
    }

    // PNR (Starter plan and above)
    public Result<JsonNode> pnr(String pnr) {
        if (pnr == null || !pnr.matches("\\d{10}")) {
            throw ApiException.badRequest("INVALID_PNR", "An Indian Railways PNR has exactly 10 digits");
        }
        return json("pnr", "pnr:" + pnr, Duration.ofMinutes(10), Duration.ofDays(1),
                u -> u.path("/pnr/{pnr}").build(pnr));
    }

    // charts (Scale plan and above)
    public Result<JsonNode> chartStatus(String number, LocalDate date, String station) {
        String n = trainNumber(number), s = code(station);
        return json("chart-status", "chart:" + n + ":" + date + ":" + s, Duration.ofMinutes(5), Duration.ofHours(6),
                u -> u.path("/charts/status").queryParam("train_number", n).queryParam("date", date)
                        .queryParam("station", s).build());
    }

    public Result<JsonNode> vacantBerths(String number, String from, String to, LocalDate date) {
        String n = trainNumber(number), f = code(from), t = code(to);
        return cached("vacant-berths", "vacant:" + n + ":" + f + ":" + t + ":" + date, Duration.ofMinutes(5),
                Duration.ofHours(6), type(JsonNode.class), 3, u -> u.path("/charts/vacant-berths")
                        .queryParam("train_number", n).queryParam("from", f).queryParam("to", t)
                        .queryParam("date", date).build());
    }

    public String circuitState() {
        return breaker.getState().name();
    }

    // ---- plumbing ---------------------------------------------------------------------------------------------

    private Result<JsonNode> json(String endpoint, String key, Duration freshFor, Duration staleFor,
                                  java.util.function.Function<UriBuilder, URI> uri) {
        return cached(endpoint, key, freshFor, staleFor, type(JsonNode.class), 1, uri);
    }

    private <T> Result<T> cached(String endpoint, String key, Duration freshFor, Duration staleFor, JavaType type,
                                 java.util.function.Function<UriBuilder, URI> uri) {
        return cached(endpoint, key, freshFor, staleFor, type, 1, uri);
    }

    @SuppressWarnings("unchecked")
    private <T> Result<T> cached(String endpoint, String key, Duration freshFor, Duration staleFor, JavaType type,
                                 int cost, java.util.function.Function<UriBuilder, URI> uri) {
        if (!props.active()) {
            throw ApiException.unavailable("RAILCORE_DISABLED", "Live railway data is not configured");
        }
        if (cache.isPlanLocked(endpoint)) {
            throw RailCoreException.planRequired();
        }
        Optional<RailCoreCache.Entry<T>> hit = cache.get(key, type, freshFor);
        if (hit.isPresent() && hit.get().fresh()) {
            cache.count(endpoint, "hit");
            return new Result<>(hit.get().value(), Instant.ofEpochMilli(hit.get().fetchedAtMillis()), false);
        }
        cache.count(endpoint, "miss");

        CompletableFuture<Object> mine = new CompletableFuture<>();
        CompletableFuture<Object> leader = inFlight.putIfAbsent(key, mine);
        if (leader != null) {
            return (Result<T>) join(leader);
        }
        try {
            Result<T> result;
            try {
                T data = call(endpoint, type, cost, uri);
                cache.put(key, data, staleFor);
                result = new Result<>(data, Instant.now(), false);
            } catch (RailCoreException e) {
                if (RailCoreException.PLAN_REQUIRED.equals(e.getCode())) {
                    cache.lockPlan(endpoint, Duration.ofHours(6)); // don't pay a request to hear "no" again
                }
                throw e;
            } catch (RuntimeException e) {
                log.warn("RailCore {} failed: {}", endpoint, e.getMessage());
                if (hit.isEmpty()) {
                    throw e instanceof ApiException api ? api : ApiException.unavailable("RAILCORE_UNAVAILABLE",
                            "Live railway data is temporarily unavailable, please retry");
                }
                log.info("RailCore {} unavailable ({}); serving stale copy of {}", endpoint, e.getMessage(), key);
                cache.count(endpoint, "stale");
                result = new Result<>(hit.get().value(), Instant.ofEpochMilli(hit.get().fetchedAtMillis()), true);
            }
            mine.complete(result);
            return result;
        } catch (RuntimeException e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            inFlight.remove(key, mine);
        }
    }

    private static Object join(CompletableFuture<Object> f) {
        try {
            return f.join();
        } catch (CompletionException e) {
            throw e.getCause() instanceof RuntimeException re ? re : e;
        }
    }

    private <T> T call(String endpoint, JavaType type, int cost, java.util.function.Function<UriBuilder, URI> uri) {
        Supplier<T> request = () -> {
            budget.reserve(cost);
            Timer.Sample sample = Timer.start(meters);
            String outcome = "error";
            try {
                T data = http.get().uri(uri).exchange((req, res) -> {
                    budget.recordUpstream(res.getHeaders().getFirst("X-RailCore-Credits-Remaining"),
                            res.getHeaders().getFirst("X-RailCore-RateLimit-Remaining"));
                    int status = res.getStatusCode().value();
                    JsonNode body = readBody(res.getBody().readAllBytes());
                    if (status >= 200 && status < 300 && body != null && body.path("success").asBoolean(false)) {
                        JsonNode dataNode = body.get("data");
                        if (dataNode == null || dataNode.isNull()) {
                            // Never cache or return an empty success: callers and the UI expect data.
                            throw new UpstreamUnavailable(endpoint + " -> success without data");
                        }
                        return mapper.convertValue(dataNode, type);
                    }
                    String code = body == null ? null : body.path("error").path("code").asText(null);
                    String message = body == null ? null : body.path("error").path("message").asText(null);
                    if (status == 400 || status == 404 || status == 422
                            || (status == 403 && ("PLAN_ENDPOINT_DISABLED".equals(code) || "SCOPE_MISSING".equals(code)))) {
                        throw RailCoreException.fromUpstream(status, code, message);
                    }
                    // 401 (key problem), 402/429 (quota) and 5xx are treated as "upstream unavailable": they trip
                    // the breaker and fall back to stale data instead of surfacing upstream internals.
                    throw new UpstreamUnavailable(endpoint + " -> HTTP " + status + " " + code);
                }, true);
                outcome = "success";
                return data;
            } catch (RailCoreException e) {
                outcome = "client_error";
                throw e;
            } finally {
                sample.stop(meters.timer("railflow.railcore.requests", "endpoint", endpoint, "outcome", outcome));
            }
        };
        try {
            return breaker.executeSupplier(request);
        } catch (CallNotPermittedException e) {
            throw new UpstreamUnavailable("circuit open");
        }
    }

    private JsonNode readBody(byte[] bytes) {
        try {
            return bytes.length == 0 ? null : mapper.readTree(bytes);
        } catch (IOException e) {
            return null;
        }
    }

    private JavaType type(Class<?> c) {
        return mapper.constructType(c);
    }

    /** Signals that RailCore could not answer; never shown to clients as such. */
    static final class UpstreamUnavailable extends RuntimeException {
        UpstreamUnavailable(String message) {
            super(message, null, false, false);
        }
    }

    // ---- input validation: reject bad input locally instead of spending quota on a guaranteed 400 -----------

    static String code(String station) {
        String s = station == null ? "" : station.trim().toUpperCase();
        if (!s.matches("[A-Z0-9]{1,6}")) {
            throw ApiException.badRequest("INVALID_STATION", "Station code must be 1-6 letters or digits");
        }
        return s;
    }

    static String trainNumber(String number) {
        String n = number == null ? "" : number.trim().toUpperCase();
        if (!n.matches("[0-9A-Z]{4,6}")) {
            throw ApiException.badRequest("INVALID_TRAIN", "Train number must be 4-6 letters or digits");
        }
        return n;
    }

    static String searchText(String query) {
        String q = query == null ? "" : query.trim().replaceAll("\\s+", " ");
        if (q.isEmpty() || q.length() > 80) {
            throw ApiException.badRequest("INVALID_QUERY", "Search text must be 1-80 characters");
        }
        return q;
    }

    private static final List<String> CLASSES = List.of("1A", "2A", "3A", "3E", "CC", "EC", "SL", "2S", "GS", "FC");
    private static final List<String> QUOTAS = List.of("GN", "TQ", "PT", "LD", "SS", "HP", "DP", "HO", "YU", "FT");

    static String classCode(String cls) {
        String c = cls == null ? "" : cls.trim().toUpperCase();
        if (!CLASSES.contains(c)) {
            throw ApiException.badRequest("INVALID_CLASS", "Class must be one of " + CLASSES);
        }
        return c;
    }

    static String quota(String quota) {
        String q = quota == null || quota.isBlank() ? "GN" : quota.trim().toUpperCase();
        if (!QUOTAS.contains(q)) {
            throw ApiException.badRequest("INVALID_QUOTA", "Quota must be one of " + QUOTAS);
        }
        return q;
    }

    /** Fares exist for General and Tatkal only. */
    static String fareQuota(String quota) {
        String q = quota(quota);
        if (!q.equals("GN") && !q.equals("TQ")) {
            throw ApiException.badRequest("INVALID_QUOTA", "Fares are given for quota GN or TQ");
        }
        return q;
    }
}
