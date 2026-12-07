package com.railflow.notification.service;

import com.railflow.common.event.BookingEvent;
import com.railflow.common.event.PaymentEvent;
import com.railflow.common.messaging.IdempotencyGuard;
import com.railflow.notification.domain.Notification;
import com.railflow.notification.repository.NotificationRepository;
import com.railflow.notification.service.MessageTemplates.Message;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationRepository notifications;
    private final IdempotencyGuard guard;
    private final JavaMailSender mailSender;
    private final MeterRegistry metrics;

    @Value("${railflow.notification.from:no-reply@railflow.dev}")
    private String from;

    @Transactional
    public void onBookingEvent(BookingEvent e) {
        if (!guard.firstTime("notification.bookings", e.eventId())) {
            return;
        }
        MessageTemplates.forBooking(e).ifPresent(m -> deliver(e.userId(), e.userEmail(), e.type().name(), e.bookingId(), m));
    }

    @Transactional
    public void onPaymentEvent(PaymentEvent e) {
        if (!guard.firstTime("notification.payments", e.eventId())) {
            return;
        }
        MessageTemplates.forPayment(e).ifPresent(m -> deliver(e.userId(), e.userEmail(), e.type().name(), e.bookingId(), m));
    }

    /**
     * The in-app inbox record is always stored. Email is best-effort: an SMTP outage must not block the consumer
     * or cause duplicate in-app entries, so failures are recorded (and could be retried by a separate job).
     */
    private void deliver(UUID userId, String email, String type, UUID bookingId, Message m) {
        String status = "SENT";
        try {
            SimpleMailMessage mail = new SimpleMailMessage();
            mail.setFrom(from);
            mail.setTo(email);
            mail.setSubject("[RailFlow] " + m.subject());
            mail.setText(m.body());
            mailSender.send(mail);
        } catch (Exception ex) {
            status = "FAILED";
            log.warn("Email to {} failed: {}", email, ex.getMessage());
        }
        metrics.counter("railflow.notifications", "type", type, "email", status).increment();
        Notification n = new Notification();
        n.setId(UUID.randomUUID());
        n.setUserId(userId);
        n.setRecipient(email);
        n.setType(type);
        n.setBookingId(bookingId);
        n.setSubject(m.subject());
        n.setBody(m.body());
        n.setEmailStatus(status);
        n.setCreatedAt(Instant.now());
        notifications.save(n);
    }
}
