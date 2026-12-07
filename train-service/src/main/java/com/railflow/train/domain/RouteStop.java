package com.railflow.train.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "route_stops")
@Getter
@Setter
@NoArgsConstructor
public class RouteStop {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "train_id")
    private Train train;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "station_id")
    private Station station;

    /** 0-based position on the route; seat inventory is tracked per leg [i, i+1). */
    @Column(name = "stop_sequence", nullable = false)
    private int stopSequence;

    /** Minutes after origin departure; null at origin. */
    @Column(name = "arrival_offset_min")
    private Integer arrivalOffsetMin;

    /** Minutes after origin departure; null at terminus. */
    @Column(name = "departure_offset_min")
    private Integer departureOffsetMin;

    @Column(name = "distance_km", nullable = false)
    private int distanceKm;

    public int departureOrArrivalOffset() {
        return departureOffsetMin != null ? departureOffsetMin : arrivalOffsetMin;
    }

    public int arrivalOrDepartureOffset() {
        return arrivalOffsetMin != null ? arrivalOffsetMin : departureOffsetMin;
    }
}
