package com.railflow.train.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "train_coaches")
@Getter
@Setter
@NoArgsConstructor
public class TrainCoach {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "train_id")
    private Train train;

    @Column(name = "coach_code", nullable = false, length = 5)
    private String coachCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "coach_type", nullable = false, length = 10)
    private CoachType coachType;

    @Column(name = "seat_count", nullable = false)
    private int seatCount;
}
