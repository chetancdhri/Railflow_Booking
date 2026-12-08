package com.railflow.train.railradar;

import com.railflow.common.web.ApiException;
import com.railflow.train.domain.RunStatus;
import com.railflow.train.dto.TrainDtos.StationDto;
import com.railflow.train.dto.TrainDtos.TrainSearchResult;
import com.railflow.train.railradar.RailRadarDtos.BetweenData;
import com.railflow.train.railradar.RailRadarDtos.BetweenTrain;
import com.railflow.train.service.TrainSearchService;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.TextStyle;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Search = RailFlow's own bookable runs + every real direct train from the RailRadar timetable.
 *
 * <p>The upstream query is date-independent (one cached request per station pair serves every date); run days are
 * applied here. A train RailFlow already has a run for is shown once, from local data (with its runId and live seat
 * inventory). If RailRadar is unavailable, search still answers with local trains and says so in {@link Outcome}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JourneySearchService {

    public enum LiveDataState { FRESH, STALE, UNAVAILABLE, DISABLED }

    public record Outcome(List<TrainSearchResult> trains, LiveDataState liveData) {
    }

    private final TrainSearchService local;
    private final RailRadarClient railRadar;
    private final RailRadarProperties props;

    public Outcome search(String from, String to, LocalDate date) {
        List<TrainSearchResult> results = new ArrayList<>(local.search(from, to, date));
        if (!props.active()) {
            return new Outcome(results, LiveDataState.DISABLED);
        }
        RailRadarClient.Result<BetweenData> between;
        try {
            between = railRadar.trainsBetween(from, to);
        } catch (ApiException e) {
            if (e.getStatus().is4xxClientError() && !"INVALID_STATION".equals(e.getCode())) {
                // e.g. a demo-only station code RailRadar does not know: local results are the full answer
                return new Outcome(results, LiveDataState.FRESH);
            }
            log.info("Search {}->{} without live timetable: {}", from, to, e.getCode());
            return new Outcome(results, LiveDataState.UNAVAILABLE);
        }
        Set<String> known = new HashSet<>();
        results.forEach(r -> known.add(r.trainNumber()));
        if (between.data() != null && between.data().trains() != null) {
            for (BetweenTrain t : between.data().trains()) {
                if (t.train() != null && !known.contains(t.train().number())) {
                    toResult(t, date).ifPresent(results::add);
                }
            }
        }
        results.sort(Comparator.comparing(TrainSearchResult::departureTime));
        return new Outcome(results, between.stale() ? LiveDataState.STALE : LiveDataState.FRESH);
    }

    /** Empty when the train does not call at the boarding station on {@code date}. */
    static Optional<TrainSearchResult> toResult(BetweenTrain t, LocalDate date) {
        if (t.from() == null || t.to() == null || t.from().departure() == null || t.to().arrival() == null) {
            return Optional.empty();
        }
        int boardDay = Math.max(t.from().day(), 1);
        LocalDate runDate = date.minusDays(boardDay - 1L);
        if (!runsOn(t.train().runDays(), runDate)) {
            return Optional.empty();
        }
        LocalDateTime departure;
        LocalDateTime arrival;
        try {
            departure = date.atTime(LocalTime.parse(t.from().departure()));
            arrival = runDate.plusDays(Math.max(t.to().day(), 1) - 1L).atTime(LocalTime.parse(t.to().arrival()));
        } catch (java.time.DateTimeException e) {
            return Optional.empty(); // one malformed upstream row must not take down the whole search
        }
        long minutes = Duration.between(departure, arrival).toMinutes();
        return Optional.of(new TrainSearchResult(null, t.train().number(), t.train().name(), t.train().type(), runDate,
                RunStatus.SCHEDULED, 0,
                new StationDto(null, t.from().code(), t.from().name(), t.from().city()),
                new StationDto(null, t.to().code(), t.to().name(), t.to().city()),
                departure, arrival, minutes > 0 ? minutes : t.duration(), (int) Math.round(t.distance()), List.of(),
                "RAILRADAR"));
    }

    static boolean runsOn(List<String> runDays, LocalDate originDate) {
        if (runDays == null || runDays.isEmpty()) {
            return true;
        }
        String day = originDate.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH).toLowerCase(Locale.ROOT);
        return runDays.stream().anyMatch(d -> d.equalsIgnoreCase(day));
    }
}
