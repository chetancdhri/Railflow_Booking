package com.railflow.booking.messaging;

import com.railflow.booking.domain.Booking;
import com.railflow.booking.domain.BookingStatus;
import com.railflow.booking.repository.BookingRepository;
import com.railflow.booking.service.BookingMapper;
import com.railflow.booking.service.BookingService;
import com.railflow.common.event.BookingEventType;
import com.railflow.common.event.Topics;
import com.railflow.common.event.TrainEvent;
import com.railflow.common.messaging.IdempotencyGuard;
import com.railflow.common.messaging.OutboxService;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Reacts to real-time train status: mass refund on cancellation, passenger fan-out on delays. */
@Slf4j
@Component
@RequiredArgsConstructor
public class TrainEventsListener {

    private static final String CONSUMER = "booking-service.trains";

    private final BookingRepository bookings;
    private final BookingService bookingService;
    private final OutboxService outbox;
    private final IdempotencyGuard guard;
    private final TransactionTemplate tx;

    @KafkaListener(topics = Topics.TRAIN_EVENTS, groupId = "booking-service")
    public void onTrainEvent(TrainEvent event) {
        switch (event.type()) {
            case RUN_CANCELLED -> {
                // Per-booking transactions: each one is idempotent through its status, so a crash mid-way is safe.
                List<UUID> ids = bookings.findIdsByRunAndStatus(event.trainRunId(),
                        List.of(BookingStatus.PENDING_PAYMENT, BookingStatus.CONFIRMED));
                ids.forEach(id -> bookingService.cancelForTrainCancellation(id, event.reason()));
                log.info("Train run {} cancelled: {} bookings cancelled with full refund", event.trainRunId(), ids.size());
            }
            case RUN_DELAYED -> tx.executeWithoutResult(status -> {
                if (!guard.firstTime(CONSUMER, event.eventId())) {
                    return;
                }
                for (UUID id : bookings.findIdsByRunAndStatus(event.trainRunId(), List.of(BookingStatus.CONFIRMED))) {
                    Booking b = bookings.findById(id).orElseThrow();
                    String reason = "Running late by " + event.delayMinutes() + " minutes"
                            + (event.reason() != null ? " (" + event.reason() + ")" : "");
                    outbox.enqueue(Topics.BOOKING_EVENTS, b.getId().toString(), BookingEventType.TRAIN_DELAYED.name(),
                            BookingMapper.event(b, BookingEventType.TRAIN_DELAYED, null, reason));
                }
            });
            default -> log.debug("Ignoring train event {}", event.type());
        }
    }
}
