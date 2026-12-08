package com.railflow.train.railcore;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.railflow.train.domain.RunStatus;
import com.railflow.train.domain.Train;
import com.railflow.train.domain.TrainRun;
import com.railflow.train.dto.TrainDtos.UpdateRunStatusRequest;
import com.railflow.train.railcore.RailCoreDtos.LiveSummary;
import com.railflow.train.repository.TrainRepository;
import com.railflow.train.repository.TrainRunRepository;
import com.railflow.train.service.TrainAdminService;
import java.time.LocalDate;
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
        var props = new RailCoreProperties(true, null, "k", null, null, 0, 0, 0, false, 5);
        service = new LiveRailService(mock(RailCoreClient.class), props, trains, runs, admin,
                TimetableMapperTest.MAPPER);
        train.setId(7L);
        train.setNumber("12952");
        train.setSource("RAILCORE");
        run.setId(42L);
        run.setTrain(train);
        run.setRunDate(LocalDate.of(2026, 12, 8));
        when(trains.findByNumber("12952")).thenReturn(Optional.of(train));
        when(runs.findByTrainIdAndRunDate(7L, LocalDate.of(2026, 12, 8))).thenReturn(Optional.of(run));
    }

    static LiveSummary live(int delay) {
        return new LiveSummary("12952", "2026-12-08", "RUNNING", "Running late", delay, "KOTA", "Kota Jn");
    }

    @Test
    void readsTheFieldsItNeedsFromARealShapedLiveAnswer() throws Exception {
        LiveSummary s = TimetableMapperTest.fixture("live.json", LiveSummary.class);
        org.assertj.core.api.Assertions.assertThat(s.journeyDate()).isEqualTo("2026-12-08");
        org.assertj.core.api.Assertions.assertThat(s.delayMinutes()).isEqualTo(22);
        org.assertj.core.api.Assertions.assertThat(s.currentStationName()).isEqualTo("Kota Junction");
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
        train.setSource("RAILCORE");
        run.setStatus(RunStatus.CANCELLED);
        service.syncDelay(live(90));
        verify(admin, never()).updateStatus(any(), any());
    }
}
