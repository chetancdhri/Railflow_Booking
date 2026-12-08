package com.railflow.train.railcore;

import com.railflow.train.domain.RunStatus;
import com.railflow.train.domain.Train;
import com.railflow.train.domain.TrainRun;
import com.railflow.train.dto.TrainDtos.UpdateRunStatusRequest;
import com.railflow.train.railcore.RailCoreClient.Result;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.railflow.train.railcore.RailCoreDtos.LiveSummary;
import com.railflow.train.repository.TrainRepository;
import com.railflow.train.repository.TrainRunRepository;
import com.railflow.train.service.TrainAdminService;
import java.time.LocalDate;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Live running status, plus write-back: when the real train is running late, the matching RailFlow run is updated
 * through the normal admin path, which publishes RUN_DELAYED on Kafka and so notifies every passenger booked on it.
 * The sync piggybacks on reads people already make, so it costs no extra upstream requests.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LiveRailService {

    private final RailCoreClient railCore;
    private final RailCoreProperties props;
    private final TrainRepository trains;
    private final TrainRunRepository runs;
    private final TrainAdminService admin;
    private final ObjectMapper mapper;

    public Result<JsonNode> live(String number, LocalDate startDate) {
        Result<JsonNode> result = railCore.live(number, startDate);
        if (!result.stale()) {
            try {
                syncDelay(mapper.treeToValue(result.data(), LiveSummary.class));
            } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
                // Never fail a read because the write-back did not work.
                log.warn("Live delay sync for train {} failed: {}", number, e.toString());
            }
        }
        return result;
    }

    void syncDelay(LiveSummary live) {
        if (live == null || live.journeyDate() == null || live.delayMinutes() == null || live.trainNumber() == null) {
            return;
        }
        Optional<Train> train = trains.findByNumber(live.trainNumber());
        if (train.isEmpty() || !"RAILCORE".equals(train.get().getSource())) {
            return; // demo/admin trains are not the real train even when the number matches
        }
        LocalDate date = LocalDate.parse(live.journeyDate());
        Optional<TrainRun> run = runs.findByTrainIdAndRunDate(train.get().getId(), date);
        if (run.isEmpty() || run.get().getStatus() == RunStatus.CANCELLED) {
            return;
        }
        int delay = Math.max(0, Math.min(live.delayMinutes(), 1440));
        int stored = run.get().getDelayMinutes();
        if (Math.abs(delay - stored) < props.liveDelaySyncThresholdMinutes()) {
            return;
        }
        RunStatus status = delay > 0 ? RunStatus.DELAYED : RunStatus.SCHEDULED;
        if ("CANCELLED".equalsIgnoreCase(live.status())) {
            return; // a cancellation is an operational decision for admins, not something to infer here
        }
        String where = live.currentStationName() == null ? "" : " near " + live.currentStationName();
        admin.updateStatus(run.get().getId(), new UpdateRunStatusRequest(status, delay,
                "Live running status" + where + " (RailCore)"));
        log.info("Train {} run {}: live delay {}m (was {}m) published", live.trainNumber(), date, delay, stored);
    }
}
