package com.railflow.train.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.time.LocalDate;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A dated instance of a train (the train leaving its origin on {@code runDate}). */
@Entity
@Table(name = "train_runs", uniqueConstraints = @UniqueConstraint(columnNames = {"train_id", "run_date"}))
@Getter
@Setter
@NoArgsConstructor
public class TrainRun {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "train_id")
    private Train train;

    @Column(name = "run_date", nullable = false)
    private LocalDate runDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private RunStatus status = RunStatus.SCHEDULED;

    @Column(name = "delay_minutes", nullable = false)
    private int delayMinutes;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @Version
    private long version;
}
