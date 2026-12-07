package com.railflow.booking.service;

import static com.railflow.booking.service.BookingMapper.event;

import com.railflow.booking.config.BookingProperties;
import com.railflow.booking.domain.*;
import com.railflow.booking.lock.SeatLockService;
import com.railflow.booking.realtime.AvailabilityBroadcaster;
import com.railflow.booking.repository.BookingRepository;
import com.railflow.booking.repository.SeatAllocationRepository;
import com.railflow.common.event.BookingEventType;
import com.railflow.common.event.PaymentEvent;
import com.railflow.common.event.Topics;
import com.railflow.common.messaging.IdempotencyGuard;
import com.railflow.common.messaging.OutboxService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Saga step "payment captured -> commit seats".
 *
 * <p>The Redis hold is re-asserted first (re-entrant for the same token). If it was lost to another passenger after
 * expiry, the booking fails and a compensating full refund is triggered. Otherwise seats are inserted into
 * {@code seat_allocations}, whose exclusion constraint guarantees no double booking even if Redis lost data.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BookingConfirmationService {

    static final String CONSUMER = "booking-service.payments";

    private final BookingRepository bookings;
    private final SeatAllocationRepository allocations;
    private final SeatLockService locks;
    private final OutboxService outbox;
    private final IdempotencyGuard guard;
    private final AvailabilityBroadcaster broadcaster;
    private final TransactionTemplate tx;
    private final BookingProperties props;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final WaitlistService waitlist;

    public enum Outcome { CONFIRMED, FAILED, DUPLICATE, IGNORED }

    public Outcome onPaymentSucceeded(PaymentEvent e) {
        Booking snapshot = bookings.findById(e.bookingId()).orElse(null);
        if (snapshot == null) {
            log.error("Payment {} references unknown booking {}", e.paymentId(), e.bookingId());
            return Outcome.IGNORED;
        }
        boolean holdable = snapshot.getStatus() == BookingStatus.PENDING_PAYMENT
                || snapshot.getStatus() == BookingStatus.EXPIRED;
        boolean lockHeld = holdable && (snapshot.seats().isEmpty() || locks.acquire(snapshot.getTrainRunId(), snapshot.getLockToken(),
                snapshot.seats(), snapshot.getFromIdx(), snapshot.getToIdx(), props.holdTtl()).acquired());
        Outcome outcome;
        try {
            outcome = tx.execute(status -> {
                if (!guard.firstTime(CONSUMER, e.eventId())) {
                    return Outcome.DUPLICATE;
                }
                Booking b = bookings.findForUpdate(e.bookingId()).orElseThrow();
                switch (b.getStatus()) {
                    case CONFIRMED:
                        return Outcome.DUPLICATE;
                    case PENDING_PAYMENT:
                    case EXPIRED:
                        if (!lockHeld) {
                            fail(b, "Seats were released before payment completed");
                            return Outcome.FAILED;
                        }
                        allocations.saveAllAndFlush(b.seats().stream().map(s -> SeatAllocation.of(b, s)).toList());
                        waitlist.enqueue(b);                  // RAC / WL passengers join the FIFO queue
                        b.transitionTo(BookingStatus.CONFIRMED, null, clock.instant());
                        outbox.enqueue(Topics.BOOKING_EVENTS, b.getId().toString(),
                                BookingEventType.BOOKING_CONFIRMED.name(),
                                event(b, BookingEventType.BOOKING_CONFIRMED, null, null));
                        return Outcome.CONFIRMED;
                    default:
                        // Paid for a cancelled/failed booking (e.g. train cancelled mid-checkout): refund it.
                        outbox.enqueue(Topics.BOOKING_EVENTS, b.getId().toString(),
                                BookingEventType.BOOKING_FAILED.name(),
                                event(b, BookingEventType.BOOKING_FAILED, b.getTotalAmount(),
                                        "Payment received for inactive booking"));
                        return Outcome.FAILED;
                }
            });
        } catch (DataIntegrityViolationException ex) {
            log.warn("Seat conflict while confirming booking {}: committed inventory already taken", e.bookingId());
            outcome = tx.execute(status -> {
                if (!guard.firstTime(CONSUMER, e.eventId())) {
                    return Outcome.DUPLICATE;
                }
                Booking b = bookings.findForUpdate(e.bookingId()).orElseThrow();
                fail(b, "Seats no longer available");
                return Outcome.FAILED;
            });
        } finally {
            if (holdable) {
                // Confirmed: DB is now authoritative. Failed: free whatever we still hold.
                locks.release(snapshot.getTrainRunId(), snapshot.getLockToken(), snapshot.seats(),
                        snapshot.getFromIdx(), snapshot.getToIdx());
            }
        }
        metrics.counter("railflow.booking.confirmation", "outcome", String.valueOf(outcome)).increment();
        log.info("Payment {} for booking {} -> {}", e.paymentId(), e.bookingId(), outcome);
        broadcaster.publish(snapshot.getTrainRunId());
        return outcome;
    }

    /** Compensation: the passenger paid but cannot travel, refund in full. */
    private void fail(Booking b, String reason) {
        b.setRefundAmount(b.getTotalAmount());
        b.setRefundStatus(RefundStatus.PENDING);
        b.transitionTo(BookingStatus.FAILED, reason, clock.instant());
        outbox.enqueue(Topics.BOOKING_EVENTS, b.getId().toString(), BookingEventType.BOOKING_FAILED.name(),
                event(b, BookingEventType.BOOKING_FAILED, b.getTotalAmount(), reason));
    }

    public void onRefundCompleted(PaymentEvent e) {
        tx.executeWithoutResult(status -> {
            if (!guard.firstTime(CONSUMER, e.eventId())) {
                return;
            }
            bookings.findForUpdate(e.bookingId()).ifPresent(b -> {
                b.setRefundStatus(RefundStatus.COMPLETED);
                b.setUpdatedAt(clock.instant());
            });
        });
    }
}
