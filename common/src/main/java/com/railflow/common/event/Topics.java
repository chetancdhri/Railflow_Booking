package com.railflow.common.event;

/** Kafka topic names. Keys are always the aggregate id so per-aggregate ordering is preserved. */
public final class Topics {
    public static final String BOOKING_EVENTS = "railflow.booking.events";
    public static final String PAYMENT_EVENTS = "railflow.payment.events";
    public static final String TRAIN_EVENTS = "railflow.train.events";

    private Topics() {
    }
}
