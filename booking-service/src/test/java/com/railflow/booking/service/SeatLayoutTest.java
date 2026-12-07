package com.railflow.booking.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.railflow.booking.client.JourneyInfo.CoachInfo;
import com.railflow.booking.service.SeatLayout.Berth;
import java.util.List;
import org.junit.jupiter.api.Test;

class SeatLayoutTest {

    @Test
    void sleeperAndThreeTierUseEightBerthBays() {
        assertThat(SeatLayout.berth("AC3", 1)).isEqualTo(Berth.LOWER);
        assertThat(SeatLayout.berth("AC3", 3)).isEqualTo(Berth.UPPER);
        assertThat(SeatLayout.berth("SL", 7)).isEqualTo(Berth.SIDE_LOWER);
        assertThat(SeatLayout.berth("SL", 8)).isEqualTo(Berth.SIDE_UPPER);
        assertThat(SeatLayout.berth("AC3", 15)).isEqualTo(Berth.SIDE_LOWER);
        assertThat(SeatLayout.berth("CC", 15)).isEqualTo(Berth.SEAT);
    }

    @Test
    void racQuotaIsTheSideLowersOfTheLastCoach() {
        var berths = SeatLayout.racBerths("AC3", List.of(new CoachInfo("B1", "AC3", 64), new CoachInfo("B2", "AC3", 64)));
        assertThat(berths).hasSize(8).allMatch(b -> b.startsWith("B2-")).contains("B2-7", "B2-63");
        assertThat(SeatLayout.racSlots(berths)).hasSize(16).startsWith("B2-7A", "B2-7B");
        assertThat(SeatLayout.racBerths("AC1", List.of(new CoachInfo("H1", "AC1", 24)))).isEmpty();
        assertThat(SeatLayout.racBerths("CC", List.of(new CoachInfo("C1", "CC", 78)))).isEmpty();
    }

    @Test
    void halfBerthsMapBackToThePhysicalBerth() {
        assertThat(SeatLayout.isRacSlot("B2-7A")).isTrue();
        assertThat(SeatLayout.isRacSlot("B2-7")).isFalse();
        assertThat(SeatLayout.physicalBerth("B2-7B")).isEqualTo("B2-7");
    }
}
