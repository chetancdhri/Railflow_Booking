package com.railflow.train.railradar;

import static org.assertj.core.api.Assertions.assertThat;

import com.railflow.train.dto.TrainDtos.TrainSearchResult;
import com.railflow.train.railradar.RailRadarDtos.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class JourneySearchServiceTest {

    @Test
    void realBetweenResultBecomesOvernightSearchResult() throws Exception {
        BetweenData data = TimetableMapperTest.fixture("between.json", BetweenData.class);
        LocalDate date = LocalDate.of(2026, 12, 10);

        TrainSearchResult r = JourneySearchService.toResult(data.trains().get(0), date).orElseThrow();

        assertThat(r.runId()).isNull();
        assertThat(r.source()).isEqualTo("RAILRADAR");
        assertThat(r.trainNumber()).isEqualTo("12952");
        assertThat(r.runDate()).isEqualTo(date);
        assertThat(r.departureTime()).isEqualTo(LocalDateTime.of(2026, 12, 10, 16, 55));
        assertThat(r.arrivalTime()).isEqualTo(LocalDateTime.of(2026, 12, 11, 8, 35));
        assertThat(r.durationMinutes()).isEqualTo(940);
        assertThat(r.from().code()).isEqualTo("NDLS");
        assertThat(r.to().code()).isEqualTo("MMCT");
    }

    @Test
    void boardingOnDayTwoMeansTheRunLeftTheOriginTheDayBefore() {
        BetweenTrain t = new BetweenTrain(new TrainBrief("11703", "Rewa Express", "Mail/Express", List.of("tue")),
                new BetweenStop("UJN", "Ujjain", "Ujjain", "12:05", null, 2, 90),
                new BetweenStop("INDB", "Indore", "Indore", null, "14:15", 2, 104), 80, 130, 1);
        // 2026-12-09 is a Wednesday: the Tuesday departure reaches Ujjain on Wednesday.
        assertThat(JourneySearchService.toResult(t, LocalDate.of(2026, 12, 9)))
                .hasValueSatisfying(r -> assertThat(r.runDate()).isEqualTo(LocalDate.of(2026, 12, 8)));
        // ...and there is no Wednesday departure, so Thursday at Ujjain has no train.
        assertThat(JourneySearchService.toResult(t, LocalDate.of(2026, 12, 10))).isEmpty();
    }

    @Test
    void malformedUpstreamTimeSkipsOnlyThatRow() {
        BetweenTrain bad = new BetweenTrain(new TrainBrief("11111", "Broken", "Express", List.of()),
                new BetweenStop("KOTA", "Kota", "Kota", "25:10", null, 1, 1),
                new BetweenStop("BRC", "Vadodara", "Vadodara", null, "08:00", 2, 9), 500, 600, 3);
        assertThat(JourneySearchService.toResult(bad, LocalDate.of(2026, 12, 10))).isEmpty();
    }
}
