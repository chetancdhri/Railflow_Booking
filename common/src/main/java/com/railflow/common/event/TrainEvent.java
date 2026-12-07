package com.railflow.common.event;

import java.time.Instant;
import java.time.LocalDate;

public record TrainEvent(
        String eventId,
        TrainEventType type,
        Long trainRunId,
        String trainNumber,
        String trainName,
        LocalDate runDate,
        int delayMinutes,
        String reason,
        Instant occurredAt) {
}
