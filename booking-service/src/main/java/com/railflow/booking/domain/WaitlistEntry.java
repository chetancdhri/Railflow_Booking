package com.railflow.booking.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * FIFO queue of passengers without a confirmed berth for a (run, class). {@code seq} is the global queue order;
 * {@code kind} is the passenger's current tier (RAC or WL). An entry stays active until the passenger is CNF,
 * the booking is cancelled, or the chart drops them.
 */
@Entity
@Table(name = "waitlist_entries")
@Getter
@Setter
@NoArgsConstructor
public class WaitlistEntry {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long seq;

    @Column(name = "train_run_id", nullable = false)
    private Long trainRunId;

    @Column(name = "coach_type", nullable = false, length = 10)
    private String coachType;

    @Column(name = "from_idx", nullable = false)
    private int fromIdx;

    @Column(name = "to_idx", nullable = false)
    private int toIdx;

    @Column(name = "booking_id", nullable = false)
    private UUID bookingId;

    @Column(name = "passenger_id", nullable = false)
    private Long passengerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 5)
    private PassengerStatus kind;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public static WaitlistEntry of(Booking b, Passenger p) {
        WaitlistEntry e = new WaitlistEntry();
        e.trainRunId = b.getTrainRunId();
        e.coachType = b.getCoachType();
        e.fromIdx = b.getFromIdx();
        e.toIdx = b.getToIdx();
        e.bookingId = b.getId();
        e.passengerId = p.getId();
        e.kind = p.getStatus();
        return e;
    }
}
