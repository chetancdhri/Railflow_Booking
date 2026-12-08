package com.railflow.train.domain;

import jakarta.persistence.*;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "trains")
@Getter
@Setter
@NoArgsConstructor
public class Train {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 10)
    private String number;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "train_type", nullable = false, length = 30)
    private String trainType;

    /** Departure time from the origin station; stop timings are minute offsets from it. */
    @Column(name = "departure_time", nullable = false)
    private LocalTime departureTime;

    @Column(nullable = false)
    private boolean active = true;

    /** RAILFLOW (created by an admin) or RAILRADAR (imported from the live timetable). */
    @Column(nullable = false, length = 20)
    private String source = "RAILFLOW";

    /** Comma-separated weekdays the train leaves its origin ("mon,wed"); null means daily. */
    @Column(name = "run_days", length = 40)
    private String runDays;

    @Column(name = "imported_at")
    private java.time.Instant importedAt;

    public boolean runsOn(java.time.LocalDate originDate) {
        if (runDays == null || runDays.isBlank()) {
            return true;
        }
        String day = originDate.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)
                .toLowerCase(java.util.Locale.ROOT);
        return java.util.Arrays.asList(runDays.split(",")).contains(day);
    }

    @OneToMany(mappedBy = "train", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("coachCode ASC")
    private List<TrainCoach> coaches = new ArrayList<>();

    @OneToMany(mappedBy = "train", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("stopSequence ASC")
    private List<RouteStop> stops = new ArrayList<>();
}
