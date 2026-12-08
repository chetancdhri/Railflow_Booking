package com.railflow.train.railcore;

import static org.assertj.core.api.Assertions.assertThat;

import com.railflow.train.dto.TrainDtos.TrainSearchResult;
import com.railflow.train.railcore.RailCoreDtos.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class JourneySearchServiceTest {

    @Test
    void routeTrainBecomesOvernightSearchResultWithLiveClasses() throws Exception {
        RouteTrains data = TimetableMapperTest.fixture("route-trains.json", RouteTrains.class);
        LocalDate date = LocalDate.of(2026, 12, 20);

        TrainSearchResult r = JourneySearchService.toResult(data.trains().get(0), date).orElseThrow();

        assertThat(r.runId()).isNull();
        assertThat(r.source()).isEqualTo("RAILCORE");
        assertThat(r.trainNumber()).isEqualTo("12952");
        assertThat(r.trainName()).isEqualTo("Mumbai Rajdhani Express");
        assertThat(r.runDate()).isEqualTo(date);
        assertThat(r.departureTime()).isEqualTo(LocalDateTime.of(2026, 12, 20, 16, 55));
        assertThat(r.arrivalTime()).isEqualTo(LocalDateTime.of(2026, 12, 21, 8, 30));
        assertThat(r.durationMinutes()).isEqualTo(935);
        assertThat(r.from().name()).isEqualTo("New Delhi");
        assertThat(r.liveClasses()).extracting(c -> c.classCode() + ":" + c.status() + ":" + c.fare())
                .containsExactly("3A:WAITLIST:3150", "2A:AVAILABLE:4410");
    }

    @Test
    void cityMatchKeepsTheActualStationsAndFallsBackToClassList() throws Exception {
        RouteTrains data = TimetableMapperTest.fixture("route-trains.json", RouteTrains.class);
        TrainSearchResult r = JourneySearchService.toResult(data.trains().get(1), LocalDate.of(2026, 12, 20))
                .orElseThrow();
        assertThat(r.from().code()).isEqualTo("NZM");
        assertThat(r.liveClasses()).extracting(c -> c.classCode()).containsExactly("1A", "2A", "3A");
    }

    @Test
    void malformedUpstreamTimeSkipsOnlyThatRow() throws Exception {
        RouteTrains data = TimetableMapperTest.fixture("route-trains.json", RouteTrains.class);
        assertThat(JourneySearchService.toResult(data.trains().get(2), LocalDate.of(2026, 12, 20))).isEmpty();
    }
}
