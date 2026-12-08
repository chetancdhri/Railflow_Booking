package com.railflow.booking.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

import com.railflow.booking.client.JourneyInfo;
import com.railflow.booking.client.TrainClient;
import com.railflow.booking.domain.BookingStatus;
import com.railflow.booking.dto.BookingDtos.*;
import com.railflow.booking.repository.BookingRepository;
import com.railflow.booking.service.BookingService;
import com.railflow.common.security.AuthUser;
import com.railflow.common.web.ApiException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The per-user active-hold cap (railflow.booking.max-active-holds-per-user, default 3) must hold under concurrency:
 * parallel holds from one user may not all pass the count before any of them inserts.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "railflow.messaging.outbox.publisher-enabled=false",
        "spring.kafka.listener.auto-startup=false",
        "railflow.booking.max-active-holds-per-user=3"
})
class ActiveHoldCapIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    @ServiceConnection(name = "redis")
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @MockBean
    TrainClient trainClient;

    @Autowired BookingService bookingService;
    @Autowired BookingRepository bookings;
    @Autowired JdbcTemplate jdbc;
    @Autowired org.springframework.data.redis.core.StringRedisTemplate redisTemplate;

    private static final long RUN = 77L;

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE waitlist_entries, seat_allocations, booking_passengers, bookings, outbox_events, processed_events CASCADE");
        redisTemplate.getConnectionFactory().getConnection().serverCommands().flushAll();
        when(trainClient.journey(eq(RUN), anyString(), anyString())).thenAnswer(inv -> {
            List<String> stations = List.of("NDLS", "KOTA", "BRC", "BCT");
            int from = stations.indexOf(inv.<String>getArgument(1));
            int to = stations.indexOf(inv.<String>getArgument(2));
            return new JourneyInfo(RUN, "12952", "Rajdhani", LocalDateTime.now().plusDays(5).toLocalDate(),
                    "SCHEDULED", from, to, stations.get(from), stations.get(to),
                    LocalDateTime.now().plusDays(5), LocalDateTime.now().plusDays(5).plusHours(10), 500,
                    List.of(new JourneyInfo.CoachInfo("B1", "AC3", 64)), Map.of("AC3", new BigDecimal("1000")));
        });
    }

    private static CreateBookingRequest oneSeat() {
        return new CreateBookingRequest(RUN, "NDLS", "BCT", "AC3", List.of(new PassengerRequest("P", 30, "M")), null, false);
    }

    @Test
    void parallelHoldsFromOneUserRespectTheCap() throws Exception {
        UUID id = UUID.randomUUID();
        AuthUser user = new AuthUser(id, id + "@test.dev", Set.of("USER"));
        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CyclicBarrier start = new CyclicBarrier(threads);
        List<Future<Object>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            results.add(pool.submit(() -> {
                start.await();
                try {
                    return bookingService.create(user, oneSeat(), UUID.randomUUID().toString());
                } catch (ApiException e) {
                    return e;
                }
            }));
        }
        int ok = 0;
        List<ApiException> rejected = new ArrayList<>();
        for (Future<Object> f : results) {
            Object r = f.get(60, TimeUnit.SECONDS);
            if (r instanceof BookingResponse) {
                ok++;
            } else {
                rejected.add((ApiException) r);
            }
        }
        pool.shutdown();

        assertThat(ok).isEqualTo(3);
        assertThat(rejected).hasSize(threads - 3).allSatisfy(e -> {
            assertThat(e.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            assertThat(e.getCode()).isEqualTo("TOO_MANY_HOLDS");
        });
        assertThat(bookings.countByUserIdAndStatus(id, BookingStatus.PENDING_PAYMENT)).isEqualTo(3);
        // rejected requests must not leave seat holds behind in Redis
        assertThat(bookingService.create(new AuthUser(UUID.randomUUID(), "x@test.dev", Set.of("USER")), oneSeat(),
                UUID.randomUUID().toString())).isNotNull();
    }
}
