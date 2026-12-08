package com.railflow.train.railradar;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.railflow.common.web.ApiException;
import com.railflow.train.railradar.RailRadarDtos.*;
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
 * Anti-corruption layer in front of the RailRadar v1 API.
 *
 * <p>Every call goes through, in order: the two-age cache (fresh hit returns at once), in-process single-flight (N
 * concurrent misses for one key make one request), the cluster-wide budget, and a circuit breaker. If the upstream
 * cannot answer, a stale cached copy is served and flagged as such; only with no copy at all does the caller see a
 * 503. Upstream 4xx answers (unknown train, bad date) are passed through and do not count against the breaker.
 */
@Slf4j
@Component
public class RailRadarClient {

    /** Data plus where it came from, so the UI can show "as of 10:42, cached". */
    public record Result<T>(T data, Instant asOf, boolean stale) {
    }

    private final RestClient http;
    private final RailRadarProperties props;
    private final RailRadarBudget budget;
    private final RailRadarCache cache;
    private final ObjectMapper mapper;
    private final MeterRegistry meters;
    private final CircuitBreaker breaker;
    private final Map<String, CompletableFuture<Object>> inFlight = new ConcurrentHashMap<>();

    public RailRadarClient(RestClient.Builder builder, RailRadarProperties props, RailRadarBudget budget,
                           RailRadarCache cache, ObjectMapper mapper, MeterRegistry meters) {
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
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + (props.apiKey() == null ? "" : props.apiKey()))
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
        this.breaker = registry.circuitBreaker("railradar");
        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(registry).bindTo(meters);
    }

    // ---- typed operations (TTL choices follow how fast each kind of data changes) ------------------------------

    /** Every station as CODE|Name lines (one request for ~13k stations). */
    public Result<String> stationDirectory() {
        return cached("stations", "stations:all", Duration.ofDays(30), Duration.ofDays(90), type(String.class),
                u -> u.path("/v1/lookup/stations/compressed").build());
    }

    /** All direct trains between two stations, date-independent: run days are filtered locally. */
    public Result<BetweenData> trainsBetween(String from, String to) {
        String f = code(from), t = code(to);
        return cached("between", "between:" + f + ":" + t, Duration.ofDays(7), Duration.ofDays(60),
                type(BetweenData.class), u -> u.path("/v1/trains/between/{from}/{to}").build(f, t));
    }

    public Result<Schedule> schedule(String number) {
        String n = trainNumber(number);
        return cached("schedule", "schedule:" + n, Duration.ofDays(7), Duration.ofDays(60), type(Schedule.class),
                u -> u.path("/v1/trains/{n}").queryParam("haltsOnly", true).build(n));
    }

    public Result<LiveStatus> live(String number, LocalDate startDate) {
        String n = trainNumber(number);
        String d = startDate == null ? "current" : startDate.toString();
        return cached("live", "live:" + n + ":" + d, Duration.ofMinutes(3), Duration.ofHours(6),
                type(LiveStatus.class), u -> {
                    u.path("/v1/trains/{n}/live").queryParam("haltsOnly", true);
                    if (startDate != null) {
                        u.queryParam("date", startDate);
                    }
                    return u.build(n);
                });
    }

    public Result<SeatCalendar> seats(String number, String from, String to, LocalDate date, String cls, String quota) {
        String n = trainNumber(number), f = code(from), t = code(to), c = classCode(cls), q = quota(quota);
        return cached("seats", "seats:" + n + ":" + f + ":" + t + ":" + date + ":" + c + ":" + q,
                Duration.ofMinutes(30), Duration.ofDays(2), type(SeatCalendar.class),
                u -> u.path("/v1/trains/{n}/seats").queryParam("source", f).queryParam("destination", t)
                        .queryParam("journeyDate", date).queryParam("classCode", c).queryParam("quotaCode", q)
                        .build(n));
    }

    public Result<Fare> fare(String number, String from, String to, LocalDate date, String cls, String quota) {
        String n = trainNumber(number), f = code(from), t = code(to), c = classCode(cls), q = quota(quota);
        return cached("fare", "fare:" + n + ":" + f + ":" + t + ":" + date + ":" + c + ":" + q,
                Duration.ofHours(12), Duration.ofDays(14), type(Fare.class),
                u -> u.path("/v1/trains/{n}/fare").queryParam("source", f).queryParam("destination", t)
                        .queryParam("journeyDate", date).queryParam("classCode", c).queryParam("quotaCode", q)
                        .build(n));
    }

    /** IRCTC PNR status, passed through as JSON (it is only displayed). */
    public Result<JsonNode> pnr(String pnr) {
        if (pnr == null || !pnr.matches("\\d{10}")) {
            throw ApiException.badRequest("INVALID_PNR", "An IRCTC PNR has exactly 10 digits");
        }
        return cached("pnr", "pnr:" + pnr, Duration.ofMinutes(15), Duration.ofDays(1), type(JsonNode.class),
                u -> u.path("/v1/pnr/{pnr}").build(pnr));
    }

    public Result<JsonNode> stationBoard(String station, int hours) {
        String s = code(station);
        int h = List.of(2, 4, 6, 8).contains(hours) ? hours : 4;
        return cached("board", "board:" + s + ":" + h, Duration.ofMinutes(3), Duration.ofHours(2),
                type(JsonNode.class), u -> u.path("/v1/stations/{s}/live").queryParam("hours", h).build(s));
    }

    public String circuitState() {
        return breaker.getState().name();
    }

    // ---- plumbing ---------------------------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private <T> Result<T> cached(String endpoint, String key, Duration freshFor, Duration staleFor, JavaType type,
                                 java.util.function.Function<UriBuilder, URI> uri) {
        if (!props.active()) {
            throw ApiException.unavailable("RAILRADAR_DISABLED", "Live railway data is not configured");
        }
        if (cache.isPlanLocked(endpoint)) {
            throw RailRadarException.fromUpstream(403, "PLAN_UPGRADE_REQUIRED", null);
        }
        Optional<RailRadarCache.Entry<T>> hit = cache.get(key, type, freshFor);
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
                T data = call(endpoint, type, uri);
                cache.put(key, data, staleFor);
                result = new Result<>(data, Instant.now(), false);
            } catch (RailRadarException e) {
                if ("RAILRADAR_PLAN_UPGRADE_REQUIRED".equals(e.getCode())) {
                    cache.lockPlan(endpoint, Duration.ofHours(6)); // don't pay a request to hear "no" again
                }
                throw e;
            } catch (RuntimeException e) {
                log.warn("RailRadar {} failed: {}", endpoint, e.getMessage());
                if (hit.isEmpty()) {
                    throw e instanceof ApiException api ? api : ApiException.unavailable("RAILRADAR_UNAVAILABLE",
                            "Live railway data is temporarily unavailable, please retry");
                }
                log.info("RailRadar {} unavailable ({}); serving stale copy of {}", endpoint, e.getMessage(), key);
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

    private <T> T call(String endpoint, JavaType type, java.util.function.Function<UriBuilder, URI> uri) {
        Supplier<T> request = () -> {
            budget.reserve();
            Timer.Sample sample = Timer.start(meters);
            String outcome = "error";
            try {
                T data = http.get().uri(uri).exchange((req, res) -> {
                    budget.recordUpstream(res.getHeaders().getFirst("X-RateLimit-Remaining-Month"),
                            res.getHeaders().getFirst("X-RateLimit-Remaining-Min"));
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
                            || (status == 403 && "PLAN_UPGRADE_REQUIRED".equals(code))) {
                        throw RailRadarException.fromUpstream(status, code, message);
                    }
                    // 401/403 (key problem), 429 (quota) and 5xx are treated as "upstream unavailable": they trip
                    // the breaker and fall back to stale data instead of surfacing upstream internals.
                    throw new UpstreamUnavailable(endpoint + " -> HTTP " + status + " " + code);
                }, true);
                outcome = "success";
                return data;
            } catch (RailRadarException e) {
                outcome = "client_error";
                throw e;
            } finally {
                sample.stop(meters.timer("railflow.railradar.requests", "endpoint", endpoint, "outcome", outcome));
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

    /** Signals that RailRadar could not answer; never shown to clients as such. */
    static final class UpstreamUnavailable extends RuntimeException {
        UpstreamUnavailable(String message) {
            super(message, null, false, false);
        }
    }

    // ---- input validation: reject bad input locally instead of spending quota on a guaranteed 400 -----------

    static String code(String station) {
        String s = station == null ? "" : station.trim().toUpperCase();
        if (!s.matches("[A-Z0-9]{1,10}")) {
            throw ApiException.badRequest("INVALID_STATION", "Station code must be 1-10 letters or digits");
        }
        return s;
    }

    static String trainNumber(String number) {
        String n = number == null ? "" : number.trim().toUpperCase();
        if (!n.matches("[0-9A-Z][0-9A-Z _/-]{0,19}")) {
            throw ApiException.badRequest("INVALID_TRAIN", "Invalid train number");
        }
        return n;
    }

    private static final List<String> CLASSES = List.of("1A", "2A", "3A", "3E", "CC", "EC", "EA", "FC", "SL", "2S");
    private static final List<String> QUOTAS = List.of("GN", "TQ", "PT", "LD", "SS");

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
}
