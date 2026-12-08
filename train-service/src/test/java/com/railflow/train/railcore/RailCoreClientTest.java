package com.railflow.train.railcore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.railflow.common.web.ApiException;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Exercises the client against a local fake of the RailCore API (payloads shaped like its OpenAPI schema) and a
 * real Redis.
 * No test ever reaches the real API: the quota is too small to spend on CI.
 */
@Testcontainers(disabledWithoutDocker = true)
class RailCoreClientTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static HttpServer server;
    static final AtomicInteger hits = new AtomicInteger();
    static final AtomicReference<String> authHeader = new AtomicReference<>();
    static final AtomicReference<String> lastQuery = new AtomicReference<>();
    static final Map<String, Object[]> routes = new ConcurrentHashMap<>(); // path -> {status, body, delayMs}

    static LettuceConnectionFactory redisFactory;
    StringRedisTemplate redis;

    @BeforeAll
    static void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.createContext("/", ex -> {
            hits.incrementAndGet();
            authHeader.set(ex.getRequestHeaders().getFirst("X-RailCore-Key"));
            lastQuery.set(ex.getRequestURI().getQuery());
            Object[] r = routes.getOrDefault(ex.getRequestURI().getPath(),
                    new Object[]{404, "{\"success\":false,\"error\":{\"code\":\"NOT_FOUND\",\"message\":\"nope\"}}", 0});
            try {
                Thread.sleep((Integer) r[2]);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] body = ((String) r[1]).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.getResponseHeaders().add("X-RailCore-Credits-Remaining", "321");
            ex.sendResponseHeaders((Integer) r[0], body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        redisFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        redisFactory.afterPropertiesSet();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
        redisFactory.destroy();
    }

    @BeforeEach
    void reset() {
        redis = new StringRedisTemplate(redisFactory);
        redis.afterPropertiesSet();
        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
        hits.set(0);
        routes.clear();
    }

    static String fixture(String name) throws Exception {
        try (InputStream in = RailCoreClientTest.class.getResourceAsStream("/railcore/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    RailCoreClient client(int monthly, int perMinute, SimpleMeterRegistry meters) {
        var props = new RailCoreProperties(true, "http://127.0.0.1:" + server.getAddress().getPort(), "test-key",
                Duration.ofSeconds(1), Duration.ofSeconds(2), monthly, 1000, perMinute, false, 5);
        var mapper = TimetableMapperTest.MAPPER;
        return new RailCoreClient(RestClient.builder(), props, new RailCoreBudget(redis, props, meters),
                new RailCoreCache(redis, mapper, meters), mapper, meters);
    }

    RailCoreClient client() {
        return client(100, 100, new SimpleMeterRegistry());
    }

    @Test
    void sendsKeyHeaderAndCachesFreshResponses() throws Exception {
        routes.put("/trains/12952/schedule", new Object[]{200, fixture("schedule.json"), 0});
        RailCoreClient c = client();

        var first = c.schedule("12952");
        var second = c.schedule(" 12952 ");

        assertThat(first.data().trainName()).contains("Rajdhani");
        assertThat(first.data().stops()).hasSize(6);
        assertThat(first.stale()).isFalse();
        assertThat(second.data()).isEqualTo(first.data());
        assertThat(hits).hasValue(1);
        assertThat(authHeader.get()).isEqualTo("test-key");
    }

    @Test
    void concurrentMissesForOneKeyMakeOneUpstreamRequest() throws Exception {
        routes.put("/routes/trains", new Object[]{200, fixture("route-trains.json"), 300});
        RailCoreClient c = client();
        ExecutorService pool = Executors.newFixedThreadPool(10);
        List<Future<RailCoreClient.Result<RailCoreDtos.RouteTrains>>> futures = new java.util.ArrayList<>();
        CountDownLatch go = new CountDownLatch(1);
        for (int i = 0; i < 10; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                return c.routeTrains("ndls", "mmct", LocalDate.of(2026, 12, 20));
            }));
        }
        go.countDown();
        for (var f : futures) {
            assertThat(f.get(5, TimeUnit.SECONDS).data().trains()).hasSize(3);
        }
        pool.shutdown();
        assertThat(hits).hasValue(1);
    }

    @Test
    void servesStaleCopyWhenUpstreamFails() throws Exception {
        routes.put("/trains/12952/live", new Object[]{200, fixture("live.json"), 0});
        RailCoreClient c = client();
        c.live("12952", LocalDate.of(2026, 12, 8));
        // Age the entry past its 2-minute freshness, then break the upstream.
        String key = "rc:c:live:12952:2026-12-08";
        String raw = redis.opsForValue().get(key);
        redis.opsForValue().set(key, (System.currentTimeMillis() - 600_000) + raw.substring(raw.indexOf('|')));
        routes.put("/trains/12952/live", new Object[]{503, "{\"success\":false,\"error\":{\"code\":\"UPSTREAM_UNAVAILABLE\"}}", 0});

        var result = c.live("12952", LocalDate.of(2026, 12, 8));

        assertThat(result.stale()).isTrue();
        assertThat(result.data().path("train_number").asText()).isEqualTo("12952");
        assertThat(hits).hasValue(2);
    }

    @Test
    void upstreamClientErrorPassesThroughAndDoesNotOpenTheBreaker() {
        RailCoreClient c = client();
        for (int i = 0; i < 8; i++) {
            assertThatThrownBy(() -> c.schedule("99999"))
                    .isInstanceOf(RailCoreException.class)
                    .satisfies(e -> assertThat(((ApiException) e).getStatus().value()).isEqualTo(404));
        }
        assertThat(c.circuitState()).isEqualTo("CLOSED");
    }

    @Test
    void repeatedUpstreamFailuresOpenTheBreakerAndStopCalling() {
        routes.put("/trains/12952/schedule", new Object[]{500, "{\"success\":false,\"error\":{\"code\":\"INTERNAL_ERROR\"}}", 0});
        RailCoreClient c = client();
        for (int i = 0; i < 8; i++) {
            assertThatThrownBy(() -> c.schedule("12952"))
                    .isInstanceOf(ApiException.class)
                    .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("RAILCORE_UNAVAILABLE"));
        }
        assertThat(c.circuitState()).isEqualTo("OPEN");
        assertThat(hits.get()).isLessThan(8);
    }

    @Test
    void budgetIsEnforcedBeforeAnyRequestIsSent() throws Exception {
        routes.put("/trains/12952/schedule", new Object[]{200, fixture("schedule.json"), 0});
        routes.put("/trains/12951/schedule", new Object[]{200, fixture("schedule.json"), 0});
        routes.put("/trains/12953/schedule", new Object[]{200, fixture("schedule.json"), 0});
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        RailCoreClient c = client(2, 100, meters);

        c.schedule("12952");
        c.schedule("12951");
        assertThatThrownBy(() -> c.schedule("12953"))
                .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("RAILCORE_BUDGET_EXHAUSTED"));

        assertThat(hits).hasValue(2);
        assertThat(meters.get("railflow.railcore.quota.remaining").tag("window", "month").gauge().value())
                .isEqualTo(321);
        assertThat(meters.get("railflow.railcore.budget.used").gauge().value()).isEqualTo(2);
    }

    @Test
    void invalidInputIsRejectedWithoutSpendingQuota() {
        RailCoreClient c = client();
        assertThatThrownBy(() -> c.pnr("12345")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> c.routeTrains("ND LS", "MMCT", LocalDate.now())).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> c.fare("12952", "NDLS", "MMCT", "3A", "LD")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> c.seats("12952", "NDLS", "MMCT", LocalDate.now(), "XX", "GN"))
                .isInstanceOf(ApiException.class);
        assertThat(hits).hasValue(0);
    }

    @Test
    void featureOutsideThePlanIsReportedClearlyAndNotAskedAgain() {
        routes.put("/pnr/1234567890", new Object[]{403, "{\"success\":false,\"error\":{\"code\":"
                + "\"PLAN_ENDPOINT_DISABLED\",\"message\":\"upgrade\"}}", 0});
        RailCoreClient c = client();
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> c.pnr("1234567890"))
                    .isInstanceOf(RailCoreException.class)
                    .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("RAILCORE_PLAN_UPGRADE_REQUIRED"))
                    .satisfies(e -> assertThat(((ApiException) e).getStatus().value()).isEqualTo(501));
        }
        assertThat(hits).hasValue(1);
        assertThat(c.circuitState()).isEqualTo("CLOSED");
    }

    @Test
    void successWithoutDataIsNeitherCachedNorReturned() {
        routes.put("/stations/NDLS/live", new Object[]{200, "{\"success\":true,\"data\":null}", 0});
        RailCoreClient c = client();
        assertThatThrownBy(() -> c.stationBoard("NDLS", 4))
                .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("RAILCORE_UNAVAILABLE"));
        assertThat(redis.hasKey("rc:c:board:NDLS:4")).isFalse();
    }

    @Test
    void disabledWithoutKey() {
        var props = new RailCoreProperties(true, "http://127.0.0.1:1", "", null, null, 0, 0, 0, false, 0);
        var meters = new SimpleMeterRegistry();
        var c = new RailCoreClient(RestClient.builder(), props, new RailCoreBudget(redis, props, meters),
                new RailCoreCache(redis, TimetableMapperTest.MAPPER, meters), TimetableMapperTest.MAPPER, meters);
        assertThatThrownBy(() -> c.schedule("12952"))
                .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("RAILCORE_DISABLED"));
    }

    @Test
    void dailyCapAndRequestCostAreEnforced() throws Exception {
        routes.put("/charts/vacant-berths", new Object[]{200, "{\"success\":true,\"data\":{\"coaches\":[]}}", 0});
        routes.put("/trains/12952/schedule", new Object[]{200, fixture("schedule.json"), 0});
        var props = new RailCoreProperties(true, "http://127.0.0.1:" + server.getAddress().getPort(), "k",
                Duration.ofSeconds(1), Duration.ofSeconds(2), 100, 4, 100, false, 5);
        var meters = new SimpleMeterRegistry();
        var c = new RailCoreClient(RestClient.builder(), props, new RailCoreBudget(redis, props, meters),
                new RailCoreCache(redis, TimetableMapperTest.MAPPER, meters), TimetableMapperTest.MAPPER, meters);

        c.vacantBerths("12952", "NDLS", "MMCT", LocalDate.of(2026, 12, 20)); // costs 3 of today's 4
        assertThat(lastQuery.get()).contains("train_number=12952").contains("from=NDLS").contains("date=2026-12-20");
        c.schedule("12952");                                                  // the 4th
        assertThatThrownBy(() -> c.vacantBerths("12952", "NDLS", "KOTA", LocalDate.of(2026, 12, 20)))
                .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("RAILCORE_BUDGET_EXHAUSTED"));
        assertThat(hits).hasValue(2);
    }
}
