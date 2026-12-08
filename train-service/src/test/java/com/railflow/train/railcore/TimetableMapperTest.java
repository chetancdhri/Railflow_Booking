package com.railflow.train.railcore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.railflow.train.domain.CoachType;
import com.railflow.train.railcore.RailCoreDtos.*;
import java.io.InputStream;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Fixtures follow RailCore's OpenAPI schema (12952 Rajdhani, NDLS -> MMCT overnight). */
class TimetableMapperTest {

    static final ObjectMapper MAPPER = JsonMapper.builder().findAndAddModules().build();

    static <T> T fixture(String name, Class<T> type) throws Exception {
        try (InputStream in = TimetableMapperTest.class.getResourceAsStream("/railcore/" + name)) {
            return MAPPER.treeToValue(MAPPER.readTree(in).get("data"), type);
        }
    }

    static ScheduleStop stop(int seq, String code, String type, String arr, String dep, Integer day, double km) {
        return new ScheduleStop(seq, code, code + " Jn", type, arr, dep, 0, day, km, null, !"PASSING".equals(type));
    }

    @Test
    void mapsOvernightTimetableToMonotonicOffsetsSkippingPassingPoints() throws Exception {
        TimetableMapper.Plan plan = TimetableMapper.plan(fixture("schedule.json", TrainSchedule.class),
                fixture("coach-position.json", CoachPosition.class));

        assertThat(plan.number()).isEqualTo("12952");
        assertThat(plan.type()).isEqualTo("RAJDHANI");
        assertThat(plan.originDeparture()).isEqualTo(LocalTime.of(16, 55));
        assertThat(plan.runDays()).isNull(); // daily
        assertThat(plan.stops()).extracting(TimetableMapper.Stop::stationCode)
                .containsExactly("NDLS", "KOTA", "RTM", "BRC", "MMCT");

        TimetableMapper.Stop origin = plan.stops().get(0);
        assertThat(origin.arrivalOffsetMin()).isNull();
        assertThat(origin.departureOffsetMin()).isZero();
        TimetableMapper.Stop rtm = plan.stops().get(2); // 00:45 on day 2 = 7h50m after 16:55
        assertThat(rtm.arrivalOffsetMin()).isEqualTo(470);
        assertThat(rtm.departureOffsetMin()).isEqualTo(473);
        TimetableMapper.Stop terminus = plan.stops().get(4);
        assertThat(terminus.arrivalOffsetMin()).isEqualTo(935); // matches total_duration_minutes
        assertThat(terminus.departureOffsetMin()).isNull();
        assertThat(terminus.distanceKm()).isEqualTo(1386);
    }

    @Test
    void buildsRakeFromCoachPositionKeepingReservedCoachesOnly() throws Exception {
        TimetableMapper.Plan plan = TimetableMapper.plan(fixture("schedule.json", TrainSchedule.class),
                fixture("coach-position.json", CoachPosition.class));
        assertThat(plan.coaches()).extracting(TimetableMapper.Coach::code)
                .containsExactly("H1", "A1", "A2", "B1", "B2", "B3");
        assertThat(plan.coaches()).filteredOn(c -> c.type() == CoachType.AC3).hasSize(3);
    }

    @Test
    void synthesisesRakeFromClassesWhenCompositionUnknown() throws Exception {
        TimetableMapper.Plan plan = TimetableMapper.plan(fixture("schedule.json", TrainSchedule.class), null);
        assertThat(plan.type()).isEqualTo("EXPRESS");
        assertThat(plan.coaches()).extracting(TimetableMapper.Coach::code)
                .containsExactly("H1", "A1", "A2", "B1", "B2", "B3", "B4");
        assertThat(TimetableMapper.coaches(List.of(), List.of("SL", "2S")))
                .extracting(TimetableMapper.Coach::code).containsExactly("S1", "S2", "S3", "S4", "S5", "S6");
    }

    @Test
    void weeklyTrainKeepsRunDaysAndDuplicateHaltsKeepFirstVisit() {
        TrainSchedule s = new TrainSchedule("19313", "Indore - Patna Express", "INDB", "PNBE",
                List.of("MON", "WED"), List.of("SL"), 965, 1000.0, null, null, List.of(
                stop(1, "INDB", "ORIGIN", null, "13:55", 1, 0),
                stop(5, "UJN", "HALT", "15:20", "15:30", 1, 80),
                stop(6, "XYZ", "PASSING", "15:50", "15:50", 1, 90),
                stop(9, "UJN", "HALT", "16:20", "16:30", 1, 95),
                stop(20, "PNBE", "DESTINATION", "06:00", null, 2, 1000)));
        TimetableMapper.Plan plan = TimetableMapper.plan(s, null);
        assertThat(plan.runDays()).isEqualTo("mon,wed");
        assertThat(plan.stops()).extracting(TimetableMapper.Stop::stationCode).containsExactly("INDB", "UJN", "PNBE");
        assertThat(plan.stops().get(2).arrivalOffsetMin()).isEqualTo(1440 + 360 - 835);
    }

    @Test
    void missingDayCounterStillCrossesMidnight() {
        TrainSchedule s = new TrainSchedule("12345", "Night Mail", "A", "C", List.of(), List.of("SL"), null, null,
                null, null, List.of(stop(1, "A", "ORIGIN", null, "22:00", null, 0),
                stop(2, "B", "HALT", "23:30", "23:35", null, 100),
                stop(3, "C", "DESTINATION", "02:10", null, null, 250)));
        TimetableMapper.Plan plan = TimetableMapper.plan(s, null);
        assertThat(plan.stops().get(2).arrivalOffsetMin()).isEqualTo(250);
    }

    @Test
    void rejectsTimetableWithoutTwoHalts() {
        TrainSchedule s = new TrainSchedule("1234", "x", null, null, null, null, null, null, null, null,
                List.of(stop(1, "A", "ORIGIN", null, "10:00", 1, 0)));
        assertThatThrownBy(() -> TimetableMapper.plan(s, null)).isInstanceOf(IllegalArgumentException.class);
    }
}
