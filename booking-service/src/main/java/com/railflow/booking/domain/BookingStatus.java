package com.railflow.booking.domain;

/**
 * PENDING_PAYMENT -> CONFIRMED -> CANCELLED
 *        |               \-> (train cancelled) CANCELLED
 *        |-> EXPIRED (hold elapsed)  -> CONFIRMED (late payment, seats still lockable) | FAILED
 *        |-> CANCELLED (user abandoned)
 *        |-> FAILED (paid but seats lost -> refunded)
 */
public enum BookingStatus {
    PENDING_PAYMENT, CONFIRMED, CANCELLED, EXPIRED, FAILED;

    public boolean isActiveHold() {
        return this == PENDING_PAYMENT;
    }
}
