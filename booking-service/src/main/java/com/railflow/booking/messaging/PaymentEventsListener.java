package com.railflow.booking.messaging;

import com.railflow.booking.service.BookingConfirmationService;
import com.railflow.common.event.PaymentEvent;
import com.railflow.common.event.Topics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentEventsListener {

    private final BookingConfirmationService confirmation;

    @KafkaListener(topics = Topics.PAYMENT_EVENTS, groupId = "booking-service")
    public void onPaymentEvent(PaymentEvent event) {
        switch (event.type()) {
            case PAYMENT_SUCCEEDED -> confirmation.onPaymentSucceeded(event);
            case REFUND_COMPLETED -> confirmation.onRefundCompleted(event);
            default -> log.debug("Ignoring payment event {} for booking {}", event.type(), event.bookingId());
        }
    }
}
