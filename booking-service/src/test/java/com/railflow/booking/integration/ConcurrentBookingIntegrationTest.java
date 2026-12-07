package com.railflow.booking.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

import com.railflow.booking.client.JourneyInfo;
import com.railflow.booking.client.TrainClient;
import com.railflow.booking.domain.Booking;
import com.railflow.booking.domain.BookingStatus;
import com.railflow.booking.dto.BookingDtos.*;
import com.railflow.booking.repository.BookingRepository;
import com.railflow.booking.repository.SeatAllocationRepository;
import com.railflow.booking.service.BookingConfirmationService;
import com.railflow.booking.service.BookingConfirmationService.Outcome;
import com.railflow.booking.service.BookingService;
import com.railflow.booking.service.SeatLayout;
import com.railflow.common.event.PaymentEvent;
import com.railflow.common.event.PaymentEventType;
import com.railflow.common.security.AuthUser;
import com.railflow.common.web.ApiException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Proves the core correctness property against REAL PostgreSQL and Redis:
 * under heavy concurrency a seat-leg is never sold twice.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "railflow.messaging.outbox.publisher-enabled=false",
        "spring.kafka.listener.auto-startup=false",
        "railflow.booking.max-active-holds-per-user=1000"
})
class ConcurrentBookingIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    @ServiceConnection(name = "redis")
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @MockBean
    TrainClient trainClient;

    @Autowired BookingService bookingService;
    @Autowired BookingConfirmationService confirmationService;
    @Autowired BookingRepository bookings;
    @Autowired SeatAllocationRepository allocations;
    @Autowired JdbcTemplate jdbc;
    @Autowired org.springframework.data.redis.core.StringRedisTemplate redisTemplate;

    private static final long RUN = 42L;

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE waitlist_entries, seat_allocations, booking_passengers, bookings, outbox_events, processed_events CASCADE");
        redisTemplate.getConnectionFactory().getConnection().serverCommands().flushAll();   // no holds leak between tests
        // Route NDLS(0) - KOTA(1) - BRC(2) - BCT(3); one AC3 coach of 64 seats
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

    private static AuthUser user() {
        UUID id = UUID.randomUUID();
        return new AuthUser(id, id + "@test.dev", Set.of("USER"));
    }

    private static CreateBookingRequest request(String from, String to, int pax, List<String> seats) {
        return request(from, to, pax, seats, false);
    }

    private static CreateBookingRequest request(String from, String to, int pax, List<String> seats, boolean waitlist) {
        List<PassengerRequest> p = new ArrayList<>();
        for (int i = 0; i < pax; i++) {
            p.add(new PassengerRequest("P" + i, 30, "M"));
        }
        return new CreateBookingRequest(RUN, from, to, "AC3", p, seats, waitlist);
    }

    private BookingResponse bookAndPay(AuthUser u, int pax, boolean waitlist) {
        BookingResponse r = bookingService.create(u, request("NDLS", "BCT", pax, null, waitlist), UUID.randomUUID().toString());
        assertThat(confirmationService.onPaymentSucceeded(new PaymentEvent(UUID.randomUUID().toString(),
                PaymentEventType.PAYMENT_SUCCEEDED, UUID.randomUUID(), r.id(), null, null, r.totalAmount(), "MOCK",
                "pay_" + r.pnr(), null, Instant.now()))).isEqualTo(Outcome.CONFIRMED);
        return bookingService.get(u, r.id());
    }

    @Test
    void onlyOnePassengerWinsTheSameSeat() throws Exception {
        int threads = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            results.add(pool.submit(() -> {
                start.await();
                try {
                    bookingService.create(user(), request("NDLS", "BCT", 1, List.of("B1-2")), UUID.randomUUID().toString());
                    return true;
                } catch (ApiException e) {
                    return false;
                }
            }));
        }
        start.countDown();
        int winners = 0;
        for (Future<Boolean> f : results) {
            winners += f.get(30, TimeUnit.SECONDS) ? 1 : 0;
        }
        pool.shutdown();
        assertThat(winners).isEqualTo(1);
    }

    @Test
    void autoAllocationNeverOversellsUnderContention() throws Exception {
        int threads = 48;                      // 48 x 2 seats = 96 requested for 56 CNF berths (8 side-lowers are RAC quota)
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<BookingResponse>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            results.add(pool.submit(() -> {
                start.await();
                try {
                    return bookingService.create(user(), request("NDLS", "BCT", 2, null), UUID.randomUUID().toString());
                } catch (ApiException e) {
                    return null;
                }
            }));
        }
        start.countDown();
        List<String> allSeats = new ArrayList<>();
        for (Future<BookingResponse> f : results) {
            BookingResponse r = f.get(60, TimeUnit.SECONDS);
            if (r != null) {
                r.passengers().forEach(p -> allSeats.add(p.seat()));
            }
        }
        pool.shutdown();
        assertThat(allSeats).doesNotHaveDuplicates();
        assertThat(allSeats.size()).isLessThanOrEqualTo(56);
        assertThat(allSeats.size()).isGreaterThanOrEqualTo(52);   // contention retries still fill the coach
        assertThat(allSeats).noneMatch(s -> SeatLayout.racBerths("AC3",
                List.of(new JourneyInfo.CoachInfo("B1", "AC3", 64))).contains(s));
    }

    @Test
    void nonOverlappingSegmentsShareTheSameSeat() {
        bookingService.create(user(), request("NDLS", "KOTA", 1, List.of("B1-1")), UUID.randomUUID().toString());
        BookingResponse second = bookingService.create(user(), request("KOTA", "BCT", 1, List.of("B1-1")),
                UUID.randomUUID().toString());
        assertThat(second.passengers().get(0).seat()).isEqualTo("B1-1");
    }

    @Test
    void idempotencyKeyReturnsSameBooking() {
        AuthUser u = user();
        BookingResponse a = bookingService.create(u, request("NDLS", "BCT", 1, null), "same-key-123");
        BookingResponse b = bookingService.create(u, request("NDLS", "BCT", 1, null), "same-key-123");
        assertThat(b.id()).isEqualTo(a.id());
    }

    @Test
    void paymentConfirmsBookingAndCommitsSeatsIdempotently() {
        BookingResponse created = bookingService.create(user(), request("NDLS", "BCT", 2, null), UUID.randomUUID().toString());
        PaymentEvent paid = new PaymentEvent(UUID.randomUUID().toString(), PaymentEventType.PAYMENT_SUCCEEDED,
                UUID.randomUUID(), created.id(), null, null, created.totalAmount(), "MOCK", "pay_1", null, Instant.now());

        assertThat(confirmationService.onPaymentSucceeded(paid)).isEqualTo(Outcome.CONFIRMED);
        assertThat(confirmationService.onPaymentSucceeded(paid)).isEqualTo(Outcome.DUPLICATE);

        Booking b = bookings.findById(created.id()).orElseThrow();
        assertThat(b.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(allocations.findOccupiedSeats(RUN, 0, 3)).containsExactlyInAnyOrderElementsOf(b.seats());
    }

    @Test
    void databaseExclusionConstraintRejectsOverlappingAllocation() {
        BookingResponse created = bookingService.create(user(), request("NDLS", "BCT", 1, List.of("B1-9")), UUID.randomUUID().toString());
        confirmationService.onPaymentSucceeded(new PaymentEvent(UUID.randomUUID().toString(),
                PaymentEventType.PAYMENT_SUCCEEDED, UUID.randomUUID(), created.id(), null, null, BigDecimal.ONE,
                "MOCK", "p", null, Instant.now()));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(
                        "INSERT INTO seat_allocations (train_run_id, seat, from_idx, to_idx, booking_id) VALUES (?,?,?,?,?)",
                        RUN, "B1-9", 1, 2, created.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void fullTrainGoesRacThenWaitlistAndCancellationPromotesTheQueue() {
        AuthUser first = user();
        BookingResponse cancellable = bookAndPay(first, 1, false);
        for (int i = 0; i < 11; i++) {
            bookAndPay(user(), 5, false);                               // 1 + 55 = all 56 CNF berths
        }
        assertThatThrownBy(() -> bookingService.create(user(), request("NDLS", "BCT", 1, null, false),
                UUID.randomUUID().toString())).isInstanceOf(ApiException.class);   // no waitlist opt-in -> 409

        AuthUser racUser = user();
        BookingResponse rac = bookAndPay(racUser, 2, true);
        assertThat(rac.passengers()).allMatch(p -> p.status().equals("RAC") && p.seat().matches("B1-\\d+[AB]"));
        assertThat(rac.passengers().get(0).currentStatus()).startsWith("RAC 1");
        assertThat(rac.passengers().get(0).bookingStatus()).isEqualTo("RAC/1");
        for (int i = 0; i < 2; i++) {
            bookAndPay(user(), 6, true);                                // 2 + 12 = 14 of 16 RAC slots
        }
        bookAndPay(user(), 2, true);                                    // RAC full

        AuthUser wlUser = user();
        BookingResponse wl = bookAndPay(wlUser, 1, true);
        assertThat(wl.passengers().get(0).status()).isEqualTo("WL");
        assertThat(wl.passengers().get(0).seat()).isNull();
        assertThat(wl.passengers().get(0).currentStatus()).isEqualTo("WL 1");

        // A confirmed passenger cancels: RAC 1 gets the berth, WL 1 gets the freed half-berth.
        bookingService.cancel(first, cancellable.id());

        BookingResponse racAfter = bookingService.get(racUser, rac.id());
        assertThat(racAfter.passengers().get(0).status()).isEqualTo("CNF");
        assertThat(racAfter.passengers().get(0).seat()).isEqualTo(cancellable.passengers().get(0).seat());
        assertThat(racAfter.passengers().get(1).status()).isEqualTo("RAC");
        assertThat(racAfter.passengers().get(1).currentStatus()).startsWith("RAC 1");

        BookingResponse wlAfter = bookingService.get(wlUser, wl.id());
        assertThat(wlAfter.passengers().get(0).status()).isEqualTo("RAC");
        assertThat(wlAfter.passengers().get(0).seat()).isEqualTo(rac.passengers().get(0).seat());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM waitlist_entries WHERE active AND kind = 'WL'", Long.class))
                .isZero();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE event_type = 'WAITLIST_PROMOTED'", Long.class)).isEqualTo(2);
    }
}
