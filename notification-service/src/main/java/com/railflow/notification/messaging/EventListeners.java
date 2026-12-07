package com.railflow.notification.messaging;

import com.railflow.common.event.BookingEvent;
import com.railflow.common.event.PaymentEvent;
import com.railflow.common.event.Topics;
import com.railflow.notification.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class EventListeners {

    private final NotificationService service;

    @KafkaListener(topics = Topics.BOOKING_EVENTS, groupId = "notification-service")
    public void onBooking(BookingEvent e) {
        service.onBookingEvent(e);
    }

    @KafkaListener(topics = Topics.PAYMENT_EVENTS, groupId = "notification-service")
    public void onPayment(PaymentEvent e) {
        service.onPaymentEvent(e);
    }
}
