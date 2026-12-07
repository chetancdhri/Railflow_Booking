package com.railflow.booking.service;

import com.railflow.common.web.ApiException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;

/** Time-based cancellation charges. Train cancellations by the operator are always refunded in full. */
public final class RefundPolicy {

    private RefundPolicy() {
    }

    public static BigDecimal refundFor(BigDecimal paid, Instant departure, Instant now) {
        Duration left = Duration.between(now, departure);
        if (left.isNegative() || left.isZero()) {
            throw ApiException.conflict("ALREADY_DEPARTED", "Bookings cannot be cancelled after departure");
        }
        BigDecimal pct;
        long hours = left.toHours();
        if (hours >= 48) {
            pct = new BigDecimal("0.90");
        } else if (hours >= 12) {
            pct = new BigDecimal("0.50");
        } else if (hours >= 4) {
            pct = new BigDecimal("0.25");
        } else {
            pct = BigDecimal.ZERO;
        }
        return paid.multiply(pct).setScale(2, RoundingMode.HALF_DOWN);
    }
}
