package com.railflow.train.railradar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.railflow.train.domain.CoachType;
import com.railflow.train.railradar.RailRadarDtos.*;
import java.io.InputStream;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Uses a real recorded RailRadar response (12952 Rajdhani, NDLS -> MMCT overnight). */
class TimetableMapperTest {

    static final ObjectMapper MAPPER = JsonMapper.builder().findAndAddModules().build();

    static <T> T fixture(String name, Class<T> type) throws Exception {
        try (InputStream in = TimetableMapperTest.class.getResourceAsStream("/railradar/" + name)) {
            return MAPPER.treeToValue(MAPPER.readTree(in).get("data"), type);
        }
    }

    @Test
    void mapsRealOvernightTimetableToMonotonicOffsets() throws Exception {
        TimetableMapper.Plan plan = TimetableMapper.plan(fixture("schedule.json", Schedule.class));

        assertThat(plan.number()).isEqualTo("12952");
        assertThat(plan.originDeparture()).isEqualTo(LocalTime.of(16, 55));
        assertThat(plan.runDays()).isNull(); // daily
        assertThat(plan.stops()).extracting(TimetableMapper.Stop::stationCode)
                .containsExactly("NDLS", "KOTA", "NAD", "RTM", "BRC", "ST", "BVI", "MMCT");

        TimetableMapper.Stop origin = plan.stops().get(0);
        assertThat(origin.arrivalOffsetMin()).isNull();
        assertThat(origin.departureOffsetMin()).isZero();
        // RTM 00:30 on day 2 = 7h35m after 16:55 -> crosses midnight correctly
        TimetableMapper.Stop rtm = plan.stops().get(3);
        assertThat(rtm.arrivalOffsetMin()).isEqualTo(455);
        assertThat(rtm.departureOffsetMin()).isEqualTo(458);
        TimetableMapper.Stop terminus = plan.stops().get(7);
        assertThat(terminus.arrivalOffsetMin()).isEqualTo(940); // matches upstream duration
        assertThat(terminus.departureOffsetMin()).isNull();
        assertThat(terminus.distanceKm()).isEqualTo(1387);

        for (int i = 1; i < plan.stops().size(); i++) {
            assertThat(plan.stops().get(i).distanceKm()).isGreaterThan(plan.stops().get(i - 1).distanceKm());
            assertThat(plan.stops().get(i).arrivalOffsetMin())
                    .isGreaterThanOrEqualTo(plan.stops().get(i - 1).departureOffsetMin());
        }
    }

    @Test
    void buildsRakeFromRealCoachPositionSkippingNonReservableVehicles() throws Exception {
        TimetableMapper.Plan plan = TimetableMapper.plan(fixture("schedule.json", Schedule.class));
        // ENG-LPR-A5..A1-H1-PC-B11..B1-BE1-LPR-VP
        assertThat(plan.coaches()).extracting(TimetableMapper.Coach::code)
                .contains("H1", "A1", "A5", "B1", "B11", "BE1")
                .doesNotContain("ENG", "LPR", "PC", "VP");
        assertThat(plan.coaches()).hasSize(18);
        assertThat(plan.coaches()).filteredOn(c -> c.type() == CoachType.AC2).hasSize(5);
        assertThat(plan.coaches()).filteredOn(c -> c.type() == CoachType.AC3).hasSize(12);
    }

    @Test
    void synthesisesRakeFromClassesWhenCompositionUnknown() {
        assertThat(TimetableMapper.coaches(null, List.of("SL", "3A", "2S")))
                .extracting(TimetableMapper.Coach::code)
                .containsExactly("S1", "S2", "S3", "S4", "S5", "S6", "B1", "B2", "B3", "B4");
        assertThat(TimetableMapper.coaches("ENG-GEN-GEN-SLRD", List.of())).isEmpty();
    }

    @Test
    void weeklyTrainKeepsRunDaysAndDuplicateHaltsKeepFirstVisit() {
        TrainInfo info = new TrainInfo("19313", "Indore - Patna Express", "Mail/Express", "Express", null, null,
                List.of("mon", "wed"), 1000, 1500, "S1-B1", List.of());
        Schedule s = new Schedule(info, List.of(
                new RouteEntry(1, new StationRef("INDB", "Indore Jn", null), true, "3", null, null, "13:55", 1, 0),
                new RouteEntry(5, new StationRef("UJN", "Ujjain Jn", null), true, "1", "15:20", 1, "15:30", 1, 80),
                new RouteEntry(6, new StationRef("XYZ", "Pass-through", null), false, null, "15:50", 1, "15:50", 1, 90),
                new RouteEntry(9, new StationRef("UJN", "Ujjain Jn", null), true, "1", "16:20", 1, "16:30", 1, 95),
                new RouteEntry(20, new StationRef("PNBE", "Patna Jn", null), true, "2", "06:00", 2, null, null, 1000)));
        TimetableMapper.Plan plan = TimetableMapper.plan(s);
        assertThat(plan.runDays()).isEqualTo("mon,wed");
        assertThat(plan.stops()).extracting(TimetableMapper.Stop::stationCode).containsExactly("INDB", "UJN", "PNBE");
        assertThat(plan.stops().get(2).arrivalOffsetMin()).isEqualTo(1440 + 360 - 835);
    }

    @Test
    void rejectsTimetableWithoutTwoHalts() {
        Schedule s = new Schedule(new TrainInfo("1", "x", null, null, null, null, null, 0, 0, null, null),
                List.of(new RouteEntry(1, new StationRef("A", "A", null), true, null, null, null, "10:00", 1, 0)));
        assertThatThrownBy(() -> TimetableMapper.plan(s)).isInstanceOf(IllegalArgumentException.class);
    }
}
