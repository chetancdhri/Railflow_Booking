package com.railflow.booking.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "booking_passengers")
@Getter
@Setter
@NoArgsConstructor
public class Passenger {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "booking_id")
    private Booking booking;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false)
    private int age;

    @Column(nullable = false, length = 10)
    private String gender;

    /** Seat id: "B1-23" for CNF, a half-berth "B3-7A" for RAC, null while waitlisted. */
    @Column(length = 10)
    private String seat;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private PassengerStatus status = PassengerStatus.CNF;

    /** Status at the time of booking, e.g. "WL/4" or "CNF/B1-12" (kept for the ticket history). */
    @Column(name = "booking_status", length = 20)
    private String bookingStatus;
}
