package com.railflow.common.event;

public enum BookingEventType {
    /** Seats held in Redis, booking awaiting payment. */
    BOOKING_CREATED,
    /** Payment captured and seats committed to the database. */
    BOOKING_CONFIRMED,
    /** Payment captured but seats could not be committed (compensation: full refund). */
    BOOKING_FAILED,
    /** Hold window elapsed without payment. */
    BOOKING_EXPIRED,
    /** Cancelled by the passenger or due to train cancellation; refundAmount may be > 0. */
    BOOKING_CANCELLED,
    /** Train for this booking is running late. */
    TRAIN_DELAYED
}
