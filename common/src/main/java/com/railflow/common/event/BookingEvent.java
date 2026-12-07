package com.railflow.common.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Integration event for the booking aggregate. A single, versionable envelope keeps consumers simple:
 * they switch on {@link #type()} and ignore types they do not care about (tolerant reader).
 */
public record BookingEvent(
        String eventId,
        BookingEventType type,
        UUID bookingId,
        String pnr,
        UUID userId,
        String userEmail,
        Long trainRunId,
        String trainNumber,
        String trainName,
        LocalDate journeyDate,
        LocalDateTime departureTime,
        String fromStation,
        String toStation,
        String coachType,
        List<String> seats,
        BigDecimal amount,
        BigDecimal refundAmount,
        String reason,
        Instant holdExpiresAt,
        Instant occurredAt) {

    public static String newEventId() {
        return UUID.randomUUID().toString();
    }
}
