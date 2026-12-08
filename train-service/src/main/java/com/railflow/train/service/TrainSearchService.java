package com.railflow.train.service;

import com.railflow.common.web.ApiException;
import com.railflow.train.config.CacheConfig;
import com.railflow.train.domain.*;
import com.railflow.train.dto.TrainDtos.*;
import com.railflow.train.repository.RouteStopRepository;
import com.railflow.train.repository.TrainRunRepository;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read side of the schedule. Results are cached in Redis because schedules are read orders of magnitude more often
 * than they change; volatile seat availability is intentionally NOT part of this response (owned by booking-service).
 */
@Service
@RequiredArgsConstructor
public class TrainSearchService {

    private final RouteStopRepository stops;
    private final TrainRunRepository runs;

    @Cacheable(cacheNames = CacheConfig.SEARCH, key = "#from.toUpperCase() + ':' + #to.toUpperCase() + ':' + #date")
    @Transactional(readOnly = true)
    public List<TrainSearchResult> search(String from, String to, LocalDate date) {
        if (from.equalsIgnoreCase(to)) {
            throw ApiException.badRequest("SAME_STATION", "Source and destination must differ");
        }
        List<TrainSearchResult> results = new ArrayList<>();
        for (Object[] row : stops.findConnections(from.toUpperCase(), to.toUpperCase())) {
            RouteStop board = (RouteStop) row[0];
            RouteStop alight = (RouteStop) row[1];
            Train train = board.getTrain();

            // A train leaving its origin late at night may reach the boarding station the next day.
            int boardOffset = board.departureOrArrivalOffset();
            int dayOffset = (train.getDepartureTime().toSecondOfDay() / 60 + boardOffset) / 1440;
            LocalDate runDate = date.minusDays(dayOffset);

            runs.findByTrainIdAndRunDate(train.getId(), runDate).ifPresent(run -> {
                LocalDateTime originDeparture = runDate.atTime(train.getDepartureTime());
                LocalDateTime departure = originDeparture.plusMinutes(boardOffset);
                LocalDateTime arrival = originDeparture.plusMinutes(alight.arrivalOrDepartureOffset());
                int distance = alight.getDistanceKm() - board.getDistanceKm();
                results.add(new TrainSearchResult(run.getId(), train.getNumber(), train.getName(),
                        train.getTrainType(), runDate, run.getStatus(), run.getDelayMinutes(),
                        Mappers.station(board.getStation()), Mappers.station(alight.getStation()),
                        departure, arrival, Duration.between(departure, arrival).toMinutes(), distance,
                        classes(train, distance), train.getSource(), List.of()));
            });
        }
        results.sort(Comparator.comparing(TrainSearchResult::departureTime));
        return results;
    }

    @Cacheable(cacheNames = CacheConfig.JOURNEY, key = "#runId + ':' + #from.toUpperCase() + ':' + #to.toUpperCase()")
    @Transactional(readOnly = true)
    public JourneyInfo journey(Long runId, String from, String to) {
        TrainRun run = runs.findWithTrain(runId).orElseThrow(() -> ApiException.notFound("Train run"));
        Train train = run.getTrain();
        RouteStop board = findStop(train, from);
        RouteStop alight = findStop(train, to);
        if (board.getStopSequence() >= alight.getStopSequence()) {
            throw ApiException.badRequest("INVALID_SEGMENT", "Destination must come after source on this route");
        }
        LocalDateTime origin = run.getRunDate().atTime(train.getDepartureTime());
        int distance = alight.getDistanceKm() - board.getDistanceKm();
        Map<CoachType, BigDecimal> fares = new EnumMap<>(CoachType.class);
        train.getCoaches().forEach(c -> fares.put(c.getCoachType(), c.getCoachType().fareFor(distance)));
        return new JourneyInfo(run.getId(), train.getNumber(), train.getName(), run.getRunDate(), run.getStatus(),
                board.getStopSequence(), alight.getStopSequence(), board.getStation().getCode(),
                alight.getStation().getCode(), origin.plusMinutes(board.departureOrArrivalOffset()),
                origin.plusMinutes(alight.arrivalOrDepartureOffset()), distance,
                train.getCoaches().stream()
                        .map(c -> new CoachInfo(c.getCoachCode(), c.getCoachType(), c.getSeatCount())).toList(),
                fares);
    }

    private static RouteStop findStop(Train train, String code) {
        return train.getStops().stream()
                .filter(s -> s.getStation().getCode().equalsIgnoreCase(code))
                .findFirst()
                .orElseThrow(() -> ApiException.badRequest("STATION_NOT_ON_ROUTE",
                        "Station " + code + " is not on the route of train " + train.getNumber()));
    }

    static List<ClassAvailability> classes(Train train, int distanceKm) {
        Map<CoachType, Integer> seats = new EnumMap<>(CoachType.class);
        train.getCoaches().forEach(c -> seats.merge(c.getCoachType(), c.getSeatCount(), Integer::sum));
        return seats.entrySet().stream()
                .map(e -> new ClassAvailability(e.getKey(), e.getKey().label(), e.getKey().fareFor(distanceKm), e.getValue()))
                .toList();
    }
}
