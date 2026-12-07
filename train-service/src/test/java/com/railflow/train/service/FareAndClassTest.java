package com.railflow.train.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.railflow.train.domain.CoachType;
import com.railflow.train.domain.Train;
import com.railflow.train.domain.TrainCoach;
import com.railflow.train.dto.TrainDtos.ClassAvailability;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class FareAndClassTest {

    @Test
    void fareIsBasePlusDistance() {
        assertThat(CoachType.AC3.fareFor(1000)).isEqualByComparingTo(new BigDecimal("1530"));
        assertThat(CoachType.SL.fareFor(0)).isEqualByComparingTo(new BigDecimal("40"));
    }

    @Test
    void higherClassesCostMore() {
        int km = 500;
        assertThat(CoachType.AC1.fareFor(km)).isGreaterThan(CoachType.AC2.fareFor(km));
        assertThat(CoachType.AC2.fareFor(km)).isGreaterThan(CoachType.AC3.fareFor(km));
        assertThat(CoachType.AC3.fareFor(km)).isGreaterThan(CoachType.SL.fareFor(km));
    }

    @Test
    void classesAggregateSeatsPerType() {
        Train t = new Train();
        t.getCoaches().add(coach("B1", CoachType.AC3, 64));
        t.getCoaches().add(coach("B2", CoachType.AC3, 64));
        t.getCoaches().add(coach("A1", CoachType.AC2, 48));

        List<ClassAvailability> classes = TrainSearchService.classes(t, 100);

        assertThat(classes).extracting(ClassAvailability::coachType).containsExactly(CoachType.AC3, CoachType.AC2);
        assertThat(classes.get(0).totalSeats()).isEqualTo(128);
    }

    private TrainCoach coach(String code, CoachType type, int seats) {
        TrainCoach c = new TrainCoach();
        c.setCoachCode(code);
        c.setCoachType(type);
        c.setSeatCount(seats);
        return c;
    }
}
