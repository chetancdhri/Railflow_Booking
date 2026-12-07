package com.railflow.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

class RefundPolicyTest {

    private final Instant now = Instant.parse("2026-12-01T00:00:00Z");

    @ParameterizedTest(name = "{0}h before departure -> {1}")
    @CsvSource({"72, 900.00", "48, 900.00", "47, 500.00", "12, 500.00", "11, 250.00", "4, 250.00", "3, 0.00"})
    void refundDependsOnTimeLeft(long hours, String expected) {
        BigDecimal refund = RefundPolicy.refundFor(new BigDecimal("1000.00"), now.plus(Duration.ofHours(hours)), now);
        assertThat(refund).isEqualByComparingTo(expected);
    }

    @Test
    void cannotCancelAfterDeparture() {
        assertThatThrownBy(() -> RefundPolicy.refundFor(BigDecimal.TEN, now.minusSeconds(1), now))
                .hasMessageContaining("after departure");
    }
}
