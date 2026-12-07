package com.railflow.analytics.messaging;

import com.railflow.analytics.service.FactProjector;
import com.railflow.common.event.BookingEvent;
import com.railflow.common.event.PaymentEvent;
import com.railflow.common.event.Topics;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class EventListeners {

    private final FactProjector projector;

    @KafkaListener(topics = Topics.BOOKING_EVENTS, groupId = "analytics-service")
    public void onBooking(BookingEvent e) {
        projector.project(e);
    }

    @KafkaListener(topics = Topics.PAYMENT_EVENTS, groupId = "analytics-service")
    public void onPayment(PaymentEvent e) {
        projector.project(e);
    }
}
