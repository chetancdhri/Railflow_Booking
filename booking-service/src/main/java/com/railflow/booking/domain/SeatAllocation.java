package com.railflow.booking.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Committed seat inventory for a journey segment [fromIdx, toIdx). The table carries a PostgreSQL
 * EXCLUSION constraint so two active rows for the same seat can never have overlapping segments —
 * the database is the final arbiter even if the Redis lock layer misbehaves.
 */
@Entity
@Table(name = "seat_allocations")
@Getter
@Setter
@NoArgsConstructor
public class SeatAllocation {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "train_run_id", nullable = false)
    private Long trainRunId;

    @Column(nullable = false, length = 10)
    private String seat;

    @Column(name = "from_idx", nullable = false)
    private int fromIdx;

    @Column(name = "to_idx", nullable = false)
    private int toIdx;

    @Column(name = "booking_id", nullable = false)
    private UUID bookingId;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public static SeatAllocation of(Booking b, String seat) {
        SeatAllocation a = new SeatAllocation();
        a.trainRunId = b.getTrainRunId();
        a.seat = seat;
        a.fromIdx = b.getFromIdx();
        a.toIdx = b.getToIdx();
        a.bookingId = b.getId();
        return a;
    }
}
