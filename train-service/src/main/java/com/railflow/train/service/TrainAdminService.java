package com.railflow.train.service;

import com.railflow.common.event.TrainEvent;
import com.railflow.common.event.TrainEventType;
import com.railflow.common.event.Topics;
import com.railflow.common.messaging.OutboxService;
import com.railflow.common.web.ApiException;
import com.railflow.train.config.CacheConfig;
import com.railflow.train.domain.*;
import com.railflow.train.dto.TrainDtos.*;
import com.railflow.train.repository.StationRepository;
import com.railflow.train.repository.TrainRepository;
import com.railflow.train.repository.TrainRunRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class TrainAdminService {

    private final TrainRepository trains;
    private final TrainRunRepository runs;
    private final StationRepository stations;
    private final OutboxService outbox;

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.SEARCH, allEntries = true)
    public TrainDto createTrain(CreateTrainRequest req) {
        if (trains.existsByNumber(req.number())) {
            throw ApiException.conflict("TRAIN_EXISTS", "Train " + req.number() + " already exists");
        }
        Train train = new Train();
        train.setNumber(req.number());
        train.setName(req.name());
        train.setTrainType(req.trainType());
        train.setDepartureTime(req.departureTime());
        req.coaches().forEach(c -> {
            TrainCoach coach = new TrainCoach();
            coach.setTrain(train);
            coach.setCoachCode(c.coachCode().toUpperCase());
            coach.setCoachType(c.coachType());
            coach.setSeatCount(c.seatCount());
            train.getCoaches().add(coach);
        });
        int prevDistance = -1;
        for (int i = 0; i < req.stops().size(); i++) {
            StopRequest s = req.stops().get(i);
            boolean origin = i == 0;
            boolean terminus = i == req.stops().size() - 1;
            if ((!origin && s.arrivalOffsetMin() == null) || (!terminus && s.departureOffsetMin() == null)
                    || s.distanceKm() <= prevDistance) {
                throw ApiException.badRequest("INVALID_ROUTE", "Stop " + s.stationCode() + " has invalid timing/distance");
            }
            prevDistance = s.distanceKm();
            RouteStop stop = new RouteStop();
            stop.setTrain(train);
            stop.setStation(stations.findByCode(s.stationCode().toUpperCase())
                    .orElseThrow(() -> ApiException.notFound("Station " + s.stationCode())));
            stop.setStopSequence(i);
            stop.setArrivalOffsetMin(origin ? null : s.arrivalOffsetMin());
            stop.setDepartureOffsetMin(terminus ? null : s.departureOffsetMin());
            stop.setDistanceKm(s.distanceKm());
            train.getStops().add(stop);
        }
        return Mappers.train(trains.save(train));
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.SEARCH, allEntries = true)
    public List<RunDto> scheduleRuns(Long trainId, ScheduleRunsRequest req) {
        if (req.toDate().isBefore(req.fromDate()) || req.fromDate().plusDays(366).isBefore(req.toDate())) {
            throw ApiException.badRequest("INVALID_RANGE", "Date range must be ascending and at most one year");
        }
        Train train = trains.findById(trainId).orElseThrow(() -> ApiException.notFound("Train"));
        return req.fromDate().datesUntil(req.toDate().plusDays(1))
                .filter(d -> !runs.existsByTrainIdAndRunDate(trainId, d))
                .map(d -> {
                    TrainRun run = new TrainRun();
                    run.setTrain(train);
                    run.setRunDate(d);
                    return Mappers.run(runs.save(run));
                })
                .toList();
    }

    /** Real-time status update; emits a TrainEvent that booking/notification services react to. */
    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheConfig.SEARCH, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.JOURNEY, allEntries = true)})
    public RunDto updateStatus(Long runId, UpdateRunStatusRequest req) {
        TrainRun run = runs.findWithTrain(runId).orElseThrow(() -> ApiException.notFound("Train run"));
        if (run.getStatus() == RunStatus.CANCELLED) {
            throw ApiException.conflict("RUN_CANCELLED", "A cancelled run cannot be modified");
        }
        run.setStatus(req.status());
        run.setDelayMinutes(req.status() == RunStatus.DELAYED ? req.delayMinutes() : 0);
        run.setUpdatedAt(Instant.now());

        TrainEventType type = switch (req.status()) {
            case CANCELLED -> TrainEventType.RUN_CANCELLED;
            case DELAYED -> TrainEventType.RUN_DELAYED;
            default -> TrainEventType.RUN_ON_TIME;
        };
        Train t = run.getTrain();
        TrainEvent event = new TrainEvent(UUID.randomUUID().toString(), type, run.getId(), t.getNumber(), t.getName(),
                run.getRunDate(), run.getDelayMinutes(), req.reason(), Instant.now());
        outbox.enqueue(Topics.TRAIN_EVENTS, String.valueOf(run.getId()), type.name(), event);
        log.info("Run {} of train {} on {} is now {} (delay {}m)", run.getId(), t.getNumber(), run.getRunDate(),
                run.getStatus(), run.getDelayMinutes());
        return Mappers.run(run);
    }

    @Transactional(readOnly = true)
    public List<TrainDto> listTrains() {
        return trains.findAll().stream().map(Mappers::train).toList();
    }

    @Transactional(readOnly = true)
    public TrainDto getTrain(String number) {
        return trains.findByNumber(number).map(Mappers::train).orElseThrow(() -> ApiException.notFound("Train"));
    }

    @Transactional(readOnly = true)
    public RunDto getRun(Long runId) {
        return runs.findWithTrain(runId).map(Mappers::run).orElseThrow(() -> ApiException.notFound("Train run"));
    }

    @Transactional(readOnly = true)
    public RunDto getRun(String trainNumber, LocalDate date) {
        Train train = trains.findByNumber(trainNumber).orElseThrow(() -> ApiException.notFound("Train"));
        return runs.findByTrainIdAndRunDate(train.getId(), date).map(Mappers::run)
                .orElseThrow(() -> ApiException.notFound("Train run"));
    }
}
