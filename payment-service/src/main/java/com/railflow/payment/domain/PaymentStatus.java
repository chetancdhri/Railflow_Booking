package com.railflow.payment.domain;

public enum PaymentStatus {
    CREATED, PENDING, SUCCEEDED, FAILED, CANCELLED, REFUND_PENDING, REFUNDED, PARTIALLY_REFUNDED;

    public boolean isPayable() {
        return this == CREATED || this == PENDING || this == FAILED;
    }
}
