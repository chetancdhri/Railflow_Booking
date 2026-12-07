package com.railflow.booking.domain;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "bookings")
@Getter
@Setter
@NoArgsConstructor
public class Booking {
    @Id
    private UUID id;

    @Column(nullable = false, unique = true, length = 10)
    private String pnr;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "user_email", nullable = false)
    private String userEmail;

    @Column(name = "idempotency_key", nullable = false, length = 64)
    private String idempotencyKey;

    @Column(name = "train_run_id", nullable = false)
    private Long trainRunId;

    @Column(name = "train_number", nullable = false, length = 10)
    private String trainNumber;

    @Column(name = "train_name", nullable = false, length = 100)
    private String trainName;

    @Column(name = "journey_date", nullable = false)
    private LocalDate journeyDate;

    @Column(name = "departure_time", nullable = false)
    private LocalDateTime departureTime;

    @Column(name = "arrival_time", nullable = false)
    private LocalDateTime arrivalTime;

    @Column(name = "from_station", nullable = false, length = 10)
    private String fromStation;

    @Column(name = "to_station", nullable = false, length = 10)
    private String toStation;

    @Column(name = "from_idx", nullable = false)
    private int fromIdx;

    @Column(name = "to_idx", nullable = false)
    private int toIdx;

    @Column(name = "coach_type", nullable = false, length = 10)
    private String coachType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BookingStatus status;

    @Column(name = "total_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalAmount;

    @Column(name = "refund_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal refundAmount = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(name = "refund_status", nullable = false, length = 20)
    private RefundStatus refundStatus = RefundStatus.NONE;

    /** Owner token of the Redis seat locks for this booking. */
    @Column(name = "lock_token", nullable = false, length = 64)
    private String lockToken;

    @Column(name = "hold_expires_at", nullable = false)
    private Instant holdExpiresAt;

    @Column(name = "status_reason", length = 200)
    private String statusReason;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    @OneToMany(mappedBy = "booking", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    @OrderBy("id ASC")
    private List<Passenger> passengers = new ArrayList<>();

    public List<String> seats() {
        return passengers.stream().map(Passenger::getSeat).toList();
    }

    public void transitionTo(BookingStatus next, String reason, Instant at) {
        this.status = next;
        this.statusReason = reason;
        this.updatedAt = at;
    }
}
