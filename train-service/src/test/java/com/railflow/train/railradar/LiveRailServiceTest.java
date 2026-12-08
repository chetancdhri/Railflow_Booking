package com.railflow.train.railradar;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.railflow.train.domain.RunStatus;
import com.railflow.train.domain.Train;
import com.railflow.train.domain.TrainRun;
import com.railflow.train.dto.TrainDtos.UpdateRunStatusRequest;
import com.railflow.train.railradar.RailRadarDtos.LiveLocation;
import com.railflow.train.railradar.RailRadarDtos.LiveStatus;
import com.railflow.train.repository.TrainRepository;
import com.railflow.train.repository.TrainRunRepository;
import com.railflow.train.service.TrainAdminService;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class LiveRailServiceTest {

    TrainRepository trains = mock(TrainRepository.class);
    TrainRunRepository runs = mock(TrainRunRepository.class);
    TrainAdminService admin = mock(TrainAdminService.class);
    LiveRailService service;
    Train train = new Train();
    TrainRun run = new TrainRun();

    @BeforeEach
    void setUp() {
        var props = new RailRadarProperties(true, null, "k", null, null, 0, 0, false, 5);
        service = new LiveRailService(mock(RailRadarClient.class), props, trains, runs, admin);
        train.setId(7L);
        train.setNumber("12952");
        train.setSource("RAILRADAR");
        run.setId(42L);
        run.setTrain(train);
        run.setRunDate(LocalDate.of(2026, 12, 8));
        when(trains.findByNumber("12952")).thenReturn(Optional.of(train));
        when(runs.findByTrainIdAndRunDate(7L, LocalDate.of(2026, 12, 8))).thenReturn(Optional.of(run));
    }

    static LiveStatus live(int delay) {
        return new LiveStatus("12952", "Rajdhani", "2026-12-08", null, "running", true, "real-time", delay,
                new LiveLocation("KOTA", "Kota Jn", "departed", 470.0, 98.0), null, List.of(), List.of());
    }

    @Test
    void significantLiveDelayIsPublishedThroughTheAdminPath() {
        service.syncDelay(live(37));
        ArgumentCaptor<UpdateRunStatusRequest> req = ArgumentCaptor.forClass(UpdateRunStatusRequest.class);
        verify(admin).updateStatus(eq(42L), req.capture());
        org.assertj.core.api.Assertions.assertThat(req.getValue().status()).isEqualTo(RunStatus.DELAYED);
        org.assertj.core.api.Assertions.assertThat(req.getValue().delayMinutes()).isEqualTo(37);
        org.assertj.core.api.Assertions.assertThat(req.getValue().reason()).contains("Kota Jn");
    }

    @Test
    void smallChangesAreIgnoredToAvoidNotificationSpam() {
        run.setDelayMinutes(35);
        service.syncDelay(live(37));
        verify(admin, never()).updateStatus(any(), any());
    }

    @Test
    void catchingUpPublishesOnTime() {
        run.setStatus(RunStatus.DELAYED);
        run.setDelayMinutes(30);
        service.syncDelay(live(0));
        verify(admin).updateStatus(eq(42L), argThat(r -> r.status() == RunStatus.SCHEDULED && r.delayMinutes() == 0));
    }

    @Test
    void demoTrainsAndCancelledRunsAreNeverTouched() {
        train.setSource("RAILFLOW");
        service.syncDelay(live(90));
        train.setSource("RAILRADAR");
        run.setStatus(RunStatus.CANCELLED);
        service.syncDelay(live(90));
        verify(admin, never()).updateStatus(any(), any());
    }
}
