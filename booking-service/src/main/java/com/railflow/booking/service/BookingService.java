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
import org.springframework.jdbc.core.JdbcTemplate;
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
 *  4. ONE local transaction: per-user advisory lock + active-hold cap re-check
 *     + booking row (PENDING_PAYMENT) + outbox BOOKING_CREATED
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
    private final WaitlistService waitlist;
    private final com.railflow.booking.repository.WaitlistRepository waitlistEntries;
    private final JdbcTemplate jdbc;

    public BookingResponse create(AuthUser user, CreateBookingRequest req, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.length() < 8 || idempotencyKey.length() > 64) {
            throw ApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key header (8-64 chars) is required");
        }
        Optional<Booking> existing = bookings.findByUserIdAndIdempotencyKey(user.userId(), idempotencyKey);
        if (existing.isPresent()) {
            return toResponse(existing.get(), waitlist.currentStatuses(existing.get()));
        }
        int count = req.passengers().size();
        if (count > props.maxPassengers()) {
            throw ApiException.badRequest("TOO_MANY_PASSENGERS", "At most " + props.maxPassengers() + " passengers");
        }
        // Cheap early rejection only: not authoritative under concurrency. The cap is enforced atomically below.
        checkActiveHolds(user.userId());

        JourneyInfo journey = trainClient.journey(req.trainRunId(), req.fromStation(), req.toStation());
        String coachType = req.coachType().toUpperCase();
        validateJourney(journey, coachType);
        BigDecimal fare = journey.fares().get(coachType);

        // ---- seat plan (CNF -> RAC -> WL) + distributed hold ----
        String token = UUID.randomUUID().toString();
        long runId = journey.runId();
        List<JourneyInfo.CoachInfo> coaches = journey.coachesOfType(coachType);
        Set<String> racBerths = SeatLayout.racBerths(coachType, coaches);
        Set<String> unavailable = new HashSet<>(allocations.findOccupiedSeats(runId, journey.fromIdx(), journey.toIdx()));
        unavailable.addAll(locks.heldSeats(runId, journey.fromIdx(), journey.toIdx()));
        SeatPlan plan = null;
        for (int attempt = 1; attempt <= props.allocationAttempts() && plan == null; attempt++) {
            SeatPlan candidate = plan(coaches, racBerths, unavailable, req, runId, coachType);
            List<String> toHold = candidate.heldSeats();
            LockResult lock = toHold.isEmpty() ? new LockResult(true, Set.of())
                    : locks.acquire(runId, token, toHold, journey.fromIdx(), journey.toIdx(), props.holdTtl());
            if (lock.acquired()) {
                plan = candidate;
            } else {
                metrics.counter("railflow.booking.lock.conflicts").increment();
                if (req.seats() != null && !req.seats().isEmpty()) {
                    throw ApiException.conflict("SEAT_UNAVAILABLE",
                            "Seat(s) " + lock.conflictingSeats() + " were just taken by another passenger");
                }
                unavailable.addAll(lock.conflictingSeats());
            }
        }
        if (plan == null) {
            throw ApiException.conflict("SEATS_CONTENDED", "Seats are in very high demand, please retry");
        }

        // ---- persist (state + event atomically) ----
        final SeatPlan heldPlan = plan;
        final List<String> heldSeats = plan.heldSeats();
        Booking booking;
        try {
            Persisted persisted = tx.execute(status -> {
                // Serialise all hold-creating transactions of this user (released at commit/rollback), so the
                // count below and the insert are atomic with respect to the user's other concurrent requests.
                jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?))", Object.class,
                        "holds:" + user.userId());
                Optional<Booking> raced = bookings.findByUserIdAndIdempotencyKey(user.userId(), idempotencyKey);
                if (raced.isPresent()) {
                    return new Persisted(raced.get(), false);   // same Idempotency-Key won while we waited
                }
                checkActiveHolds(user.userId());
                Booking b = newBooking(user, idempotencyKey, journey, coachType, fare, token, req.passengers(), heldPlan);
                bookings.saveAndFlush(b);
                outbox.enqueue(Topics.BOOKING_EVENTS, b.getId().toString(), BookingEventType.BOOKING_CREATED.name(),
                        event(b, BookingEventType.BOOKING_CREATED, BigDecimal.ZERO, null));
                return new Persisted(b, true);
            });
            if (!persisted.created()) {
                locks.release(runId, token, heldSeats, journey.fromIdx(), journey.toIdx());
                return toResponse(persisted.booking(), waitlist.currentStatuses(persisted.booking()));
            }
            booking = persisted.booking();
        } catch (DataIntegrityViolationException e) {
            // Same Idempotency-Key raced in a parallel request: return the winner's booking.
            locks.release(runId, token, heldSeats, journey.fromIdx(), journey.toIdx());
            return bookings.findByUserIdAndIdempotencyKey(user.userId(), idempotencyKey)
                    .map(BookingMapper::toResponse).orElseThrow(() -> e);
        } catch (RuntimeException e) {
            locks.release(runId, token, heldSeats, journey.fromIdx(), journey.toIdx());
            throw e;
        }
        metrics.counter("railflow.booking.holds").increment();   // not ".created": OpenMetrics reserves that suffix
        log.info("Booking {} PNR {} holding {} (RAC {}, WL {}) on run {} until {}", booking.getId(), booking.getPnr(),
                plan.cnf(), plan.rac(), plan.waitlisted(), runId, booking.getHoldExpiresAt());
        broadcaster.publish(runId);
        return toResponse(booking);
    }

    private record Persisted(Booking booking, boolean created) {
    }

    private void checkActiveHolds(UUID userId) {
        if (bookings.countByUserIdAndStatus(userId, BookingStatus.PENDING_PAYMENT) >= props.maxActiveHoldsPerUser()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_HOLDS",
                    "Complete or cancel your pending bookings before holding more seats");
        }
    }

    /** cnf: confirmed berths, rac: RAC half-berths, waitlisted: passengers that get a WL number on payment. */
    record SeatPlan(List<String> cnf, List<String> rac, int waitlisted) {
        List<String> heldSeats() {
            List<String> all = new ArrayList<>(cnf);
            all.addAll(rac);
            return all;
        }
    }

    private SeatPlan plan(List<JourneyInfo.CoachInfo> coaches, Set<String> racBerths, Set<String> unavailable,
                          CreateBookingRequest req, long runId, String coachType) {
        int count = req.passengers().size();
        Set<String> notForCnf = new HashSet<>(unavailable);
        notForCnf.addAll(racBerths);                     // RAC quota is never sold as a regular berth
        var random = java.util.concurrent.ThreadLocalRandom.current();
        if (req.seats() != null && !req.seats().isEmpty()) {
            return new SeatPlan(SeatAllocator.allocate(coaches, notForCnf, count, req.seats(), random), List.of(), 0);
        }
        int freeCnf = 0;
        for (JourneyInfo.CoachInfo c : coaches) {
            for (int n = 1; n <= c.seatCount(); n++) {
                freeCnf += notForCnf.contains(SeatAllocator.seatId(c.coachCode(), n)) ? 0 : 1;
            }
        }
        if (freeCnf >= count) {
            return new SeatPlan(SeatAllocator.allocate(coaches, notForCnf, count, null, random), List.of(), 0);
        }
        if (!req.waitlistAllowed()) {
            throw ApiException.conflict("NOT_ENOUGH_SEATS", "Only " + freeCnf + " confirmed seat(s) available");
        }
        List<String> cnf = freeCnf > 0 ? SeatAllocator.allocate(coaches, notForCnf, freeCnf, null, random) : List.of();
        List<String> rac = SeatLayout.racSlots(racBerths).stream().filter(s -> !unavailable.contains(s))
                .limit(count - cnf.size()).toList();
        int wl = count - cnf.size() - rac.size();
        if (wl > 0 && waitlist.waitlisted(runId, coachType) + wl > props.maxWaitlist()) {
            throw ApiException.conflict("REGRET", "Waitlist for this class is full (REGRET)");
        }
        return new SeatPlan(cnf, rac, wl);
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
                               String token, List<PassengerRequest> passengers, SeatPlan plan) {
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
            if (i < plan.cnf().size()) {
                p.setSeat(plan.cnf().get(i));
                p.setStatus(PassengerStatus.CNF);
            } else if (i < plan.cnf().size() + plan.rac().size()) {
                p.setSeat(plan.rac().get(i - plan.cnf().size()));
                p.setStatus(PassengerStatus.RAC);
            } else {
                p.setStatus(PassengerStatus.WL);
            }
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
            BigDecimal alreadyRefunded = b.getRefundAmount();
            if (!b.getUserId().equals(user.userId()) && !user.isAdmin()) {
                throw ApiException.notFound("Booking");
            }
            return switch (b.getStatus()) {
                case PENDING_PAYMENT -> {
                    cancelPending(b, "Cancelled by passenger");
                    yield new CancelOutcome(b, true);
                }
                case CONFIRMED -> {
                    // policy applies to what was not already refunded (e.g. passengers dropped at charting)
                    BigDecimal refund = RefundPolicy.refundFor(b.getTotalAmount().subtract(alreadyRefunded),
                            BookingMapper.departureInstant(b), clock.instant());
                    cancelConfirmed(b, refund, "Cancelled by passenger");
                    yield new CancelOutcome(b, false);
                }
                default -> throw ApiException.conflict("NOT_CANCELLABLE",
                        "Booking in status " + b.getStatus() + " cannot be cancelled");
            };
        });
        afterCancel(outcome);
        if (!outcome.releaseHold()) {
            // committed berths were freed: hand them to the RAC / waitlist queue right away
            try {
                waitlist.promote(outcome.booking().getTrainRunId(), outcome.booking().getCoachType());
            } catch (Exception e) {
                log.warn("Immediate promotion failed (the sweep will retry): {}", e.getMessage());
            }
        }
        return toResponse(outcome.booking(), waitlist.currentStatuses(outcome.booking()));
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
                    cancelConfirmed(b, b.getTotalAmount().subtract(b.getRefundAmount()), why);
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
        waitlistEntries.deactivateForBooking(b.getId());
        b.setRefundAmount(b.getRefundAmount().add(refund));
        b.setRefundStatus(refund.signum() > 0 ? RefundStatus.PENDING : b.getRefundStatus());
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
        return toResponse(checkAccess(user, b), waitlist.currentStatuses(b));
    }

    @Transactional(readOnly = true)
    public BookingResponse byPnr(AuthUser user, String pnr) {
        Booking b = bookings.findByPnr(pnr).orElseThrow(() -> ApiException.notFound("Booking"));
        return toResponse(checkAccess(user, b), waitlist.currentStatuses(b));
    }

    @Transactional(readOnly = true)
    public Page<BookingResponse> mine(AuthUser user, int page, int size) {
        return bookings.findByUserIdOrderByCreatedAtDesc(user.userId(), PageRequest.of(page, Math.min(size, 50)))
                .map(b -> toResponse(b, waitlist.currentStatuses(b)));
    }

    @Transactional(readOnly = true)
    public Page<BookingResponse> search(BookingStatus status, Long runId, int page, int size) {
        return bookings.search(status, runId, PageRequest.of(page, Math.min(size, 100)))
                .map(b -> toResponse(b, waitlist.currentStatuses(b)));
    }

    private static Booking checkAccess(AuthUser user, Booking b) {
        if (!b.getUserId().equals(user.userId()) && !user.isAdmin()) {
            throw ApiException.notFound("Booking");   // 404 rather than 403: do not leak existence
        }
        return b;
    }
}
