package com.railflow.booking.service;

import static com.railflow.booking.service.BookingMapper.event;
import static com.railflow.booking.service.BookingMapper.toResponse;

import com.railflow.booking.client.JourneyInfo;
import com.railflow.booking.client.TrainClient;
import com.railflow.booking.config.BookingProperties;
import com.railflow.booking.domain.*;
import com.railflow.booking.dto.BookingDtos.*;
import com.railflow.booking.lock.SeatLockService;
import com.railflow.booking.lock.SeatLockService.LockResult;
import com.railflow.booking.realtime.AvailabilityBroadcaster;
import com.railflow.booking.repository.BookingRepository;
import com.railflow.booking.repository.SeatAllocationRepository;
import com.railflow.common.event.BookingEventType;
import com.railflow.common.event.Topics;
import com.railflow.common.messaging.OutboxService;
import com.railflow.common.security.AuthUser;
import com.railflow.common.web.ApiException;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Booking write path.
 *
 * <pre>
 *  1. idempotency check (user, Idempotency-Key)
 *  2. journey + fare from train-service (circuit breaker)
 *  3. pick seats  ->  Redis all-or-nothing hold with TTL  (retry with conflicting seats excluded)
 *  4. ONE local transaction: booking row (PENDING_PAYMENT) + outbox BOOKING_CREATED
 *  5. broadcast availability change
 * </pre>
 * No DB row locks are held while talking to Redis or train-service, so the hot path stays short under contention.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BookingService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final BookingRepository bookings;
    private final SeatAllocationRepository allocations;
    private final SeatLockService locks;
    private final TrainClient trainClient;
    private final OutboxService outbox;
    private final AvailabilityBroadcaster broadcaster;
    private final TransactionTemplate tx;
    private final BookingProperties props;
    private final Clock clock;
    private final MeterRegistry metrics;

    public BookingResponse create(AuthUser user, CreateBookingRequest req, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.length() < 8 || idempotencyKey.length() > 64) {
            throw ApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key header (8-64 chars) is required");
        }
        Optional<Booking> existing = bookings.findByUserIdAndIdempotencyKey(user.userId(), idempotencyKey);
        if (existing.isPresent()) {
            return toResponse(existing.get());
        }
        int count = req.passengers().size();
        if (count > props.maxPassengers()) {
            throw ApiException.badRequest("TOO_MANY_PASSENGERS", "At most " + props.maxPassengers() + " passengers");
        }
        if (bookings.countByUserIdAndStatus(user.userId(), BookingStatus.PENDING_PAYMENT) >= props.maxActiveHoldsPerUser()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_HOLDS",
                    "Complete or cancel your pending bookings before holding more seats");
        }

        JourneyInfo journey = trainClient.journey(req.trainRunId(), req.fromStation(), req.toStation());
        String coachType = req.coachType().toUpperCase();
        validateJourney(journey, coachType);
        BigDecimal fare = journey.fares().get(coachType);

        // ---- seat selection + distributed hold ----
        String token = UUID.randomUUID().toString();
        Set<String> unavailable = new HashSet<>(
                allocations.findOccupiedSeats(journey.runId(), journey.fromIdx(), journey.toIdx()));
        unavailable.addAll(locks.heldSeats(journey.runId(), journey.fromIdx(), journey.toIdx()));
        List<String> seats = null;
        for (int attempt = 1; attempt <= props.allocationAttempts() && seats == null; attempt++) {
            List<String> candidate = SeatAllocator.allocate(journey.coachesOfType(coachType), unavailable, count,
                    req.seats(), java.util.concurrent.ThreadLocalRandom.current());
            LockResult lock = locks.acquire(journey.runId(), token, candidate, journey.fromIdx(), journey.toIdx(),
                    props.holdTtl());
            if (lock.acquired()) {
                seats = candidate;
            } else {
                metrics.counter("railflow.booking.lock.conflicts").increment();
                if (req.seats() != null && !req.seats().isEmpty()) {
                    throw ApiException.conflict("SEAT_UNAVAILABLE",
                            "Seat(s) " + lock.conflictingSeats() + " were just taken by another passenger");
                }
                unavailable.addAll(lock.conflictingSeats());
            }
        }
        if (seats == null) {
            throw ApiException.conflict("SEATS_CONTENDED", "Seats are in very high demand, please retry");
        }

        // ---- persist (state + event atomically) ----
        final List<String> heldSeats = seats;
        Booking booking;
        try {
            booking = tx.execute(status -> {
                Booking b = newBooking(user, idempotencyKey, journey, coachType, fare, token, req.passengers(), heldSeats);
                bookings.saveAndFlush(b);
                outbox.enqueue(Topics.BOOKING_EVENTS, b.getId().toString(), BookingEventType.BOOKING_CREATED.name(),
                        event(b, BookingEventType.BOOKING_CREATED, BigDecimal.ZERO, null));
                return b;
            });
        } catch (DataIntegrityViolationException e) {
            // Same Idempotency-Key raced in a parallel request: return the winner's booking.
            locks.release(journey.runId(), token, heldSeats, journey.fromIdx(), journey.toIdx());
            return bookings.findByUserIdAndIdempotencyKey(user.userId(), idempotencyKey)
                    .map(BookingMapper::toResponse).orElseThrow(() -> e);
        } catch (RuntimeException e) {
            locks.release(journey.runId(), token, heldSeats, journey.fromIdx(), journey.toIdx());
            throw e;
        }
        metrics.counter("railflow.booking.created").increment();
        log.info("Booking {} PNR {} holding {} on run {} until {}", booking.getId(), booking.getPnr(), heldSeats,
                journey.runId(), booking.getHoldExpiresAt());
        broadcaster.publish(journey.runId());
        return toResponse(booking);
    }

    private void validateJourney(JourneyInfo journey, String coachType) {
        if (journey.isCancelled()) {
            throw ApiException.conflict("TRAIN_CANCELLED", "This train run has been cancelled");
        }
        Instant departure = journey.departureTime().atZone(BookingMapper.RAIL_ZONE).toInstant();
        if (departure.isBefore(clock.instant().plus(props.minTimeBeforeDeparture()))) {
            throw ApiException.conflict("BOOKING_CLOSED", "Booking is closed for this departure");
        }
        if (journey.coachesOfType(coachType).isEmpty() || !journey.fares().containsKey(coachType)) {
            throw ApiException.badRequest("CLASS_NOT_AVAILABLE", "Class " + coachType + " is not available on this train");
        }
    }

    private Booking newBooking(AuthUser user, String idemKey, JourneyInfo j, String coachType, BigDecimal fare,
                               String token, List<PassengerRequest> passengers, List<String> seats) {
        Instant now = clock.instant();
        Booking b = new Booking();
        b.setId(UUID.randomUUID());
        b.setPnr(newPnr());
        b.setUserId(user.userId());
        b.setUserEmail(user.email());
        b.setIdempotencyKey(idemKey);
        b.setTrainRunId(j.runId());
        b.setTrainNumber(j.trainNumber());
        b.setTrainName(j.trainName());
        b.setJourneyDate(j.departureTime().toLocalDate());
        b.setDepartureTime(j.departureTime());
        b.setArrivalTime(j.arrivalTime());
        b.setFromStation(j.fromStation());
        b.setToStation(j.toStation());
        b.setFromIdx(j.fromIdx());
        b.setToIdx(j.toIdx());
        b.setCoachType(coachType);
        b.setStatus(BookingStatus.PENDING_PAYMENT);
        b.setTotalAmount(fare.multiply(BigDecimal.valueOf(passengers.size())));
        b.setLockToken(token);
        b.setHoldExpiresAt(now.plus(props.holdTtl()));
        b.setCreatedAt(now);
        b.setUpdatedAt(now);
        for (int i = 0; i < passengers.size(); i++) {
            PassengerRequest pr = passengers.get(i);
            Passenger p = new Passenger();
            p.setBooking(b);
            p.setName(pr.name().trim());
            p.setAge(pr.age());
            p.setGender(pr.gender());
            p.setSeat(seats.get(i));
            b.getPassengers().add(p);
        }
        return b;
    }

    private static String newPnr() {
        return String.valueOf(1_000_000_000L + (long) (RANDOM.nextDouble() * 8_999_999_999L));
    }

    // --------------------------------------------------------------------------------------------- cancellation

    private record CancelOutcome(Booking booking, boolean releaseHold) {
    }

    public BookingResponse cancel(AuthUser user, UUID bookingId) {
        CancelOutcome outcome = tx.execute(status -> {
            Booking b = bookings.findForUpdate(bookingId).orElseThrow(() -> ApiException.notFound("Booking"));
            if (!b.getUserId().equals(user.userId()) && !user.isAdmin()) {
                throw ApiException.notFound("Booking");
            }
            return switch (b.getStatus()) {
                case PENDING_PAYMENT -> {
                    cancelPending(b, "Cancelled by passenger");
                    yield new CancelOutcome(b, true);
                }
                case CONFIRMED -> {
                    BigDecimal refund = RefundPolicy.refundFor(b.getTotalAmount(), BookingMapper.departureInstant(b),
                            clock.instant());
                    cancelConfirmed(b, refund, "Cancelled by passenger");
                    yield new CancelOutcome(b, false);
                }
                default -> throw ApiException.conflict("NOT_CANCELLABLE",
                        "Booking in status " + b.getStatus() + " cannot be cancelled");
            };
        });
        afterCancel(outcome);
        return toResponse(outcome.booking());
    }

    /** Operator cancelled the train: full refund for everyone, idempotent per booking. */
    public void cancelForTrainCancellation(UUID bookingId, String reason) {
        CancelOutcome outcome = tx.execute(status -> {
            Booking b = bookings.findForUpdate(bookingId).orElse(null);
            if (b == null) {
                return null;
            }
            String why = "Train cancelled" + (reason != null ? ": " + reason : "");
            return switch (b.getStatus()) {
                case PENDING_PAYMENT -> {
                    cancelPending(b, why);
                    yield new CancelOutcome(b, true);
                }
                case CONFIRMED -> {
                    cancelConfirmed(b, b.getTotalAmount(), why);
                    yield new CancelOutcome(b, false);
                }
                default -> null;
            };
        });
        if (outcome != null) {
            afterCancel(outcome);
        }
    }

    private void cancelPending(Booking b, String reason) {
        b.transitionTo(BookingStatus.CANCELLED, reason, clock.instant());
        outbox.enqueue(Topics.BOOKING_EVENTS, b.getId().toString(), BookingEventType.BOOKING_CANCELLED.name(),
                event(b, BookingEventType.BOOKING_CANCELLED, BigDecimal.ZERO, reason));
    }

    private void cancelConfirmed(Booking b, BigDecimal refund, String reason) {
        allocations.release(b.getId());
        b.setRefundAmount(refund);
        b.setRefundStatus(refund.signum() > 0 ? RefundStatus.PENDING : RefundStatus.NONE);
        b.transitionTo(BookingStatus.CANCELLED, reason, clock.instant());
        outbox.enqueue(Topics.BOOKING_EVENTS, b.getId().toString(), BookingEventType.BOOKING_CANCELLED.name(),
                event(b, BookingEventType.BOOKING_CANCELLED, refund, reason));
    }

    private void afterCancel(CancelOutcome o) {
        Booking b = o.booking();
        if (o.releaseHold()) {
            locks.release(b.getTrainRunId(), b.getLockToken(), b.seats(), b.getFromIdx(), b.getToIdx());
        }
        metrics.counter("railflow.booking.cancelled").increment();
        broadcaster.publish(b.getTrainRunId());
    }

    // --------------------------------------------------------------------------------------------- queries

    @Transactional(readOnly = true)
    public BookingResponse get(AuthUser user, UUID id) {
        Booking b = bookings.findById(id).orElseThrow(() -> ApiException.notFound("Booking"));
        return toResponse(checkAccess(user, b));
    }

    @Transactional(readOnly = true)
    public BookingResponse byPnr(AuthUser user, String pnr) {
        Booking b = bookings.findByPnr(pnr).orElseThrow(() -> ApiException.notFound("Booking"));
        return toResponse(checkAccess(user, b));
    }

    @Transactional(readOnly = true)
    public Page<BookingResponse> mine(AuthUser user, int page, int size) {
        return bookings.findByUserIdOrderByCreatedAtDesc(user.userId(), PageRequest.of(page, Math.min(size, 50)))
                .map(BookingMapper::toResponse);
    }

    @Transactional(readOnly = true)
    public Page<BookingResponse> search(BookingStatus status, Long runId, int page, int size) {
        return bookings.search(status, runId, PageRequest.of(page, Math.min(size, 100))).map(BookingMapper::toResponse);
    }

    private static Booking checkAccess(AuthUser user, Booking b) {
        if (!b.getUserId().equals(user.userId()) && !user.isAdmin()) {
            throw ApiException.notFound("Booking");   // 404 rather than 403: do not leak existence
        }
        return b;
    }
}
