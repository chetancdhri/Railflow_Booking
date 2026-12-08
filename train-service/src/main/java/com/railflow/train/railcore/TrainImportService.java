package com.railflow.train.railcore;

import com.railflow.common.web.ApiException;
import com.railflow.train.config.CacheConfig;
import com.railflow.train.domain.*;
import com.railflow.train.dto.TrainDtos.RunDto;
import com.railflow.train.repository.StationRepository;
import com.railflow.train.repository.TrainRepository;
import com.railflow.train.repository.TrainRunRepository;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Makes a real train bookable: imports its timetable and rake from RailCore (once per train, then served locally)
 * and creates the dated run that booking-service sells seats on.
 *
 * <p>Concurrent imports of the same train serialise on a transaction-scoped advisory lock, so the first caller
 * imports and the rest find the train already there: no duplicate-key errors, no duplicate upstream calls.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TrainImportService {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int MAX_DAYS_AHEAD = 120;

    private final RailCoreClient railCore;
    private final TrainRepository trains;
    private final TrainRunRepository runs;
    private final StationRepository stations;
    private final EntityManager em;
    private final CacheManager cacheManager;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;

    @Transactional
    public RunDto ensureRun(String trainNumber, LocalDate runDate) {
        return ensureRun(trainNumber, runDate, null);
    }

    /**
     * @param boardingStation when given, {@code date} is the day the passenger boards there, and the run (origin)
     *                        date is worked out from the timetable: a train that reaches the station on its second
     *                        day left its origin the day before.
     */
    @Transactional
    public RunDto ensureRun(String trainNumber, LocalDate date, String boardingStation) {
        String number = RailCoreClient.trainNumber(trainNumber);
        LocalDate runDate = date;
        LocalDate today = LocalDate.now(IST);
        if (runDate.isBefore(today.minusDays(3)) || runDate.isAfter(today.plusDays(MAX_DAYS_AHEAD))) {
            throw ApiException.badRequest("INVALID_DATE", "Runs can be opened from today up to "
                    + MAX_DAYS_AHEAD + " days ahead");
        }
        if (number.length() > 10) {
            throw ApiException.badRequest("UNSUPPORTED_TRAIN", "Train " + number + " cannot be booked on RailFlow");
        }
        em.createNativeQuery("select cast(pg_advisory_xact_lock(hashtext(:k)) as text)").setParameter("k", "import:" + number)
                .getSingleResult();

        Train train = trains.findByNumber(number).orElse(null);
        if (train == null) {
            train = importTrain(number);
        } else if (!"RAILCORE".equals(train.getSource())) {
            // Admin-managed trains are scheduled by admins; never second-guess them with upstream data.
            Train t = train;
            return runs.findByTrainIdAndRunDate(t.getId(), runDate).map(r -> toDto(r, t))
                    .orElseThrow(() -> ApiException.notFound("Train run"));
        }
        if (boardingStation != null && !boardingStation.isBlank()) {
            runDate = date.minusDays(boardingDayOffset(train, boardingStation));
        }
        if (!train.runsOn(runDate)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "TRAIN_NOT_RUNNING",
                    "Train " + number + " does not leave its origin on " + runDate.getDayOfWeek()
                            + " (runs: " + train.getRunDays() + ")");
        }
        LocalDate day = runDate;
        Train t = train;
        TrainRun run = runs.findByTrainIdAndRunDate(t.getId(), runDate).orElseGet(() -> {
            TrainRun r = new TrainRun();
            r.setTrain(t);
            r.setRunDate(day);
            // Searches cached before this run existed would keep showing the train as "not opened": clear them,
            // but only once the transaction commits, and only when something actually changed.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    Cache search = cacheManager.getCache(CacheConfig.SEARCH);
                    if (search != null) {
                        search.clear();
                    }
                }
            });
            return runs.save(r);
        });
        return toDto(run, t);
    }

    private Train importTrain(String number) {
        TimetableMapper.Plan plan;
        try {
            plan = TimetableMapper.plan(railCore.schedule(number).data(), rake(number));
        } catch (IllegalArgumentException | NullPointerException | java.time.DateTimeException e) {
            throw ApiException.badRequest("UNSUPPORTED_TRAIN", "Timetable of " + number + " cannot be imported");
        }
        if (plan.coaches().isEmpty()) {
            throw ApiException.badRequest("NOT_RESERVABLE", "Train " + number + " has no reserved classes");
        }
        Train train = new Train();
        train.setNumber(number);
        train.setName(plan.name());
        train.setTrainType(plan.type());
        train.setDepartureTime(plan.originDeparture());
        train.setRunDays(plan.runDays());
        train.setSource("RAILCORE");
        train.setImportedAt(Instant.now());
        plan.coaches().forEach(c -> {
            TrainCoach coach = new TrainCoach();
            coach.setTrain(train);
            coach.setCoachCode(c.code());
            coach.setCoachType(c.type());
            coach.setSeatCount(c.seats());
            train.getCoaches().add(coach);
        });
        for (int i = 0; i < plan.stops().size(); i++) {
            TimetableMapper.Stop s = plan.stops().get(i);
            RouteStop stop = new RouteStop();
            stop.setTrain(train);
            stop.setStation(station(s.stationCode(), s.stationName()));
            stop.setStopSequence(i);
            stop.setArrivalOffsetMin(s.arrivalOffsetMin());
            stop.setDepartureOffsetMin(s.departureOffsetMin());
            stop.setDistanceKm(s.distanceKm());
            train.getStops().add(stop);
        }
        Train saved = trains.save(train);
        log.info("Imported train {} '{}' from RailCore: {} halts, {} coaches, runs {}", number, plan.name(),
                plan.stops().size(), plan.coaches().size(), plan.runDays() == null ? "daily" : plan.runDays());
        return saved;
    }

    /** The real rake, if RailCore has one; without it a standard rake is built from the class list. */
    private RailCoreDtos.CoachPosition rake(String number) {
        try {
            return mapper.treeToValue(railCore.coachPosition(number).data(), RailCoreDtos.CoachPosition.class);
        } catch (Exception e) {
            log.info("No coach composition for {} ({}); using a standard rake", number, e.getMessage());
            return null;
        }
    }

    /** Whole days between leaving the origin and leaving {@code station} (0 when it is not a halt of the train). */
    static long boardingDayOffset(Train train, String station) {
        String code = station.trim().toUpperCase(java.util.Locale.ROOT);
        int originMin = train.getDepartureTime().toSecondOfDay() / 60;
        return train.getStops().stream()
                .filter(s -> s.getStation().getCode().equalsIgnoreCase(code))
                .findFirst()
                .map(s -> {
                    Integer off = s.getDepartureOffsetMin() != null ? s.getDepartureOffsetMin() : s.getArrivalOffsetMin();
                    return off == null ? 0L : (long) Math.floorDiv(originMin + off, 1440);
                })
                .orElse(0L);
    }

    private Station station(String code, String name) {
        return stations.findByCode(code).orElseGet(() -> {
            Station st = new Station();
            st.setCode(code);
            String n = name == null || name.isBlank() ? code : name;
            st.setName(n.length() > 100 ? n.substring(0, 100) : n);
            st.setCity(n.length() > 60 ? n.substring(0, 60) : n);
            st.setSource("RAILCORE");
            return stations.save(st);
        });
    }

    private static RunDto toDto(TrainRun r, Train t) {
        return new RunDto(r.getId(), t.getNumber(), t.getName(), r.getRunDate(), r.getStatus(), r.getDelayMinutes());
    }
}
