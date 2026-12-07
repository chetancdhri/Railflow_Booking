package com.railflow.booking.service;

import static com.railflow.booking.service.BookingMapper.event;

import com.railflow.booking.config.BookingProperties;
import com.railflow.booking.domain.Booking;
import com.railflow.booking.domain.BookingStatus;
import com.railflow.booking.lock.SeatLockService;
import com.railflow.booking.realtime.AvailabilityBroadcaster;
import com.railflow.booking.repository.BookingRepository;
import com.railflow.common.event.BookingEventType;
import com.railflow.common.event.Topics;
import com.railflow.common.messaging.OutboxService;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Seats free themselves via Redis TTL; this job only moves abandoned bookings to EXPIRED (and tells payment-service
 * to void the order). SKIP LOCKED lets every replica run it concurrently without double-processing.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BookingExpiryJob {

    private final BookingRepository bookings;
    private final SeatLockService locks;
    private final OutboxService outbox;
    private final AvailabilityBroadcaster broadcaster;
    private final TransactionTemplate tx;
    private final BookingProperties props;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${railflow.booking.expiry-scan-ms:15000}", initialDelay = 10_000)
    public void expireAbandonedHolds() {
        List<Booking> expired = tx.execute(status -> {
            List<Booking> out = new ArrayList<>();
            for (var id : bookings.lockExpiredHolds(props.expiryGrace().toSeconds(), 200)) {
                Booking b = bookings.findById(id).orElseThrow();
                b.transitionTo(BookingStatus.EXPIRED, "Payment not completed within hold window", clock.instant());
                outbox.enqueue(Topics.BOOKING_EVENTS, b.getId().toString(), BookingEventType.BOOKING_EXPIRED.name(),
                        event(b, BookingEventType.BOOKING_EXPIRED, BigDecimal.ZERO, b.getStatusReason()));
                out.add(b);
            }
            return out;
        });
        if (expired == null || expired.isEmpty()) {
            return;
        }
        expired.forEach(b -> locks.release(b.getTrainRunId(), b.getLockToken(), b.seats(), b.getFromIdx(), b.getToIdx()));
        expired.stream().map(Booking::getTrainRunId).distinct().forEach(broadcaster::publish);
        log.info("Expired {} abandoned booking holds", expired.size());
    }
}
