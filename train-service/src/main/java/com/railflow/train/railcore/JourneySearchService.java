package com.railflow.train.railcore;

import com.railflow.common.web.ApiException;
import com.railflow.train.domain.RunStatus;
import com.railflow.train.dto.TrainDtos.StationDto;
import com.railflow.train.dto.TrainDtos.TrainSearchResult;
import com.railflow.train.dto.TrainDtos.LiveClass;
import com.railflow.train.railcore.RailCoreDtos.RouteTrain;
import com.railflow.train.railcore.RailCoreDtos.RouteTrains;
import com.railflow.train.service.TrainSearchService;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Search = RailFlow's own bookable runs + every real train RailCore lists for the route on that date.
 *
 * <p>One cached RailCore request per route and date ({@code /routes/trains}, which already applies running days and
 * matches stations of the same city). A train RailFlow already has a run for is shown once, from local data (with its
 * runId and live seat inventory). If RailCore is unavailable, search still answers with local trains and says so in
 * {@link Outcome}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JourneySearchService {

    public enum LiveDataState { FRESH, STALE, UNAVAILABLE, DISABLED }

    public record Outcome(List<TrainSearchResult> trains, LiveDataState liveData) {
    }

    private final TrainSearchService local;
    private final RailCoreClient railCore;
    private final RailCoreProperties props;

    public Outcome search(String from, String to, LocalDate date) {
        List<TrainSearchResult> results = new ArrayList<>(local.search(from, to, date));
        if (!props.active()) {
            return new Outcome(results, LiveDataState.DISABLED);
        }
        RailCoreClient.Result<RouteTrains> route;
        try {
            route = railCore.routeTrains(from, to, date);
        } catch (ApiException e) {
            if (e.getStatus().is4xxClientError() && !"INVALID_STATION".equals(e.getCode())) {
                // e.g. a demo-only station code RailCore does not know: local results are the full answer
                return new Outcome(results, LiveDataState.FRESH);
            }
            log.info("Search {}->{} without live timetable: {}", from, to, e.getCode());
            return new Outcome(results, LiveDataState.UNAVAILABLE);
        }
        Set<String> known = new HashSet<>();
        results.forEach(r -> known.add(r.trainNumber()));
        if (route.data() != null && route.data().trains() != null) {
            for (RouteTrain t : route.data().trains()) {
                if (t != null && t.trainNumber() != null && known.add(t.trainNumber())) {
                    toResult(t, date).ifPresent(results::add);
                }
            }
        }
        results.sort(Comparator.comparing(TrainSearchResult::departureTime));
        return new Outcome(results, route.stale() ? LiveDataState.STALE : LiveDataState.FRESH);
    }

    /**
     * {@code date} is the boarding date. RailCore gives segment times, not the day of the run they fall on, so
     * runDate is the boarding date too; opening the run works the origin date out from the timetable.
     */
    static Optional<TrainSearchResult> toResult(RouteTrain t, LocalDate date) {
        if (t.fromStationCode() == null || t.toStationCode() == null || t.departureTime() == null) {
            return Optional.empty();
        }
        LocalDateTime departure;
        LocalDateTime arrival;
        try {
            departure = date.atTime(LocalTime.parse(t.departureTime()));
            if (t.durationMinutes() != null && t.durationMinutes() > 0) {
                arrival = departure.plusMinutes(t.durationMinutes());
            } else if (t.arrivalTime() != null) {
                arrival = date.atTime(LocalTime.parse(t.arrivalTime()));
                if (!arrival.isAfter(departure)) {
                    arrival = arrival.plusDays(1);
                }
            } else {
                return Optional.empty();
            }
        } catch (java.time.DateTimeException e) {
            return Optional.empty(); // one malformed upstream row must not take down the whole search
        }
        long minutes = Duration.between(departure, arrival).toMinutes();
        String name = t.extendedTrainName() != null && !t.extendedTrainName().isBlank() ? t.extendedTrainName()
                : t.trainName();
        List<LiveClass> live = t.availabilitySummary() == null ? List.of() : t.availabilitySummary().stream()
                .filter(a -> a != null && a.classCode() != null)
                .map(a -> new LiveClass(a.classCode(), a.status(), a.text(), a.fare(), a.lastUpdatedAt()))
                .toList();
        if (live.isEmpty() && t.classes() != null) {
            live = t.classes().stream().map(c -> new LiveClass(c, null, null, null, null)).toList();
        }
        return Optional.of(new TrainSearchResult(null, t.trainNumber(), name, t.trainType(), date,
                RunStatus.SCHEDULED, 0,
                new StationDto(null, t.fromStationCode(), title(t.fromStationName(), t.fromStationCode()), null),
                new StationDto(null, t.toStationCode(), title(t.toStationName(), t.toStationCode()), null),
                departure, arrival, minutes, t.distanceKm() == null ? 0 : (int) Math.round(t.distanceKm()), List.of(),
                "RAILCORE", live));
    }

    private static String title(String name, String code) {
        return name == null || name.isBlank() ? code : name;
    }
}
