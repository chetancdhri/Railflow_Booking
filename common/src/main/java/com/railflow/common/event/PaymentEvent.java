package com.railflow.common.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PaymentEvent(
        String eventId,
        PaymentEventType type,
        UUID paymentId,
        UUID bookingId,
        UUID userId,
        String userEmail,
        BigDecimal amount,
        String provider,
        String providerReference,
        String reason,
        Instant occurredAt) {
}
