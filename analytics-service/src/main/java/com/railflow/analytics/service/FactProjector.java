package com.railflow.analytics.service;

import com.railflow.common.event.BookingEvent;
import com.railflow.common.event.PaymentEvent;
import com.railflow.common.messaging.IdempotencyGuard;
import java.sql.Timestamp;
import java.time.ZoneOffset;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * CQRS read model: projects integration events into denormalised, query-friendly fact tables. It owns its own
 * database, so heavy analytical queries never touch the transactional booking database.
 */
@Service
@RequiredArgsConstructor
public class FactProjector {

    private final JdbcTemplate jdbc;
    private final IdempotencyGuard guard;

    @Transactional
    public void project(BookingEvent e) {
        if (!guard.firstTime("analytics.bookings", e.eventId())) {
            return;
        }
        String status = switch (e.type()) {
            case BOOKING_CREATED -> "PENDING_PAYMENT";
            case BOOKING_CONFIRMED -> "CONFIRMED";
            case BOOKING_CANCELLED -> "CANCELLED";
            case BOOKING_EXPIRED -> "EXPIRED";
            case BOOKING_FAILED -> "FAILED";
            case TRAIN_DELAYED, WAITLIST_PROMOTED -> null;
            case WAITLIST_DROPPED -> {
                // partial refund on a still-confirmed booking: accumulate, keep the status
                jdbc.update("UPDATE booking_facts SET refund_amount = refund_amount + ?, updated_at = ? WHERE booking_id = ?",
                        e.refundAmount() == null ? java.math.BigDecimal.ZERO : e.refundAmount(),
                        Timestamp.from(e.occurredAt()), e.bookingId());
                yield null;
            }
        };
        if (status == null) {
            return;
        }
        // Rank guards against out-of-order delivery: a late BOOKING_CREATED never overwrites CONFIRMED.
        int rank = switch (status) {
            case "PENDING_PAYMENT" -> 1;
            case "CANCELLED" -> 3;
            default -> 2;
        };
        Timestamp at = Timestamp.from(e.occurredAt());
        jdbc.update("""
                INSERT INTO booking_facts (booking_id, pnr, user_id, train_run_id, train_number, train_name, journey_date,
                    from_station, to_station, coach_type, seats, amount, refund_amount, status, status_rank,
                    created_at, confirmed_at, cancelled_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (booking_id) DO UPDATE SET
                    status = CASE WHEN EXCLUDED.status_rank >= booking_facts.status_rank THEN EXCLUDED.status ELSE booking_facts.status END,
                    status_rank = GREATEST(EXCLUDED.status_rank, booking_facts.status_rank),
                    refund_amount = booking_facts.refund_amount + EXCLUDED.refund_amount,   -- events carry incremental refunds
                    created_at = LEAST(EXCLUDED.created_at, booking_facts.created_at),
                    confirmed_at = COALESCE(booking_facts.confirmed_at, EXCLUDED.confirmed_at),
                    cancelled_at = COALESCE(booking_facts.cancelled_at, EXCLUDED.cancelled_at),
                    updated_at = EXCLUDED.updated_at
                """,
                e.bookingId(), e.pnr(), e.userId(), e.trainRunId(), e.trainNumber(), e.trainName(), e.journeyDate(),
                e.fromStation(), e.toStation(), e.coachType(), e.seats() == null ? 0 : e.seats().size(), e.amount(),
                e.refundAmount() == null ? java.math.BigDecimal.ZERO : e.refundAmount(), status, rank, at,
                "CONFIRMED".equals(status) ? at : null, "CANCELLED".equals(status) ? at : null, at);
    }

    @Transactional
    public void project(PaymentEvent e) {
        if (!guard.firstTime("analytics.payments", e.eventId())) {
            return;
        }
        jdbc.update("""
                INSERT INTO payment_daily (day, event_type, events, amount) VALUES (?, ?, 1, ?)
                ON CONFLICT (day, event_type) DO UPDATE SET events = payment_daily.events + 1,
                    amount = payment_daily.amount + EXCLUDED.amount
                """, e.occurredAt().atZone(ZoneOffset.UTC).toLocalDate(), e.type().name(), e.amount());
    }
}
