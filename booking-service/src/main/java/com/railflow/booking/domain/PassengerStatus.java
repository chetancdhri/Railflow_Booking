package com.railflow.booking.domain;

/** Per-passenger reservation status, as printed on Indian Railways tickets. */
public enum PassengerStatus {
    /** Confirmed berth. */
    CNF,
    /** Reservation Against Cancellation: shares a side-lower berth with another RAC passenger. */
    RAC,
    /** Waitlisted: no berth yet, promoted automatically when seats free up. */
    WL,
    /** Still waitlisted when the chart was prepared: not allowed to travel, refunded. */
    DROPPED
}
