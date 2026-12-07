package com.railflow.payment.messaging;

import com.railflow.common.event.BookingEvent;
import com.railflow.common.event.Topics;
import com.railflow.payment.service.PaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class BookingEventsListener {

    private final PaymentService paymentService;

    @KafkaListener(topics = Topics.BOOKING_EVENTS, groupId = "payment-service")
    public void onBookingEvent(BookingEvent event) {
        paymentService.onBookingEvent(event);
    }
}
