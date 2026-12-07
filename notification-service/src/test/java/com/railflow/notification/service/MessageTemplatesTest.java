package com.railflow.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.railflow.common.event.BookingEvent;
import com.railflow.common.event.BookingEventType;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MessageTemplatesTest {

    @ParameterizedTest
    @EnumSource(BookingEventType.class)
    void everyBookingEventRendersAMessageWithPnr(BookingEventType type) {
        BookingEvent e = new BookingEvent("e1", type, UUID.randomUUID(), "4512345678", UUID.randomUUID(), "a@b.c",
                1L, "12952", "Rajdhani", null, LocalDateTime.of(2026, 12, 20, 16, 55), "NDLS", "BCT", "AC3",
                List.of("B1-1"), new BigDecimal("1000"), new BigDecimal("900"), "late", Instant.now(), Instant.now());

        var message = MessageTemplates.forBooking(e);

        assertThat(message).isPresent();
        assertThat(message.get().subject()).contains("4512345678");
        assertThat(message.get().body()).contains("NDLS").contains("BCT");
    }
}
