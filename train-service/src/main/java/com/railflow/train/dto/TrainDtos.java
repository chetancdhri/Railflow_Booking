package com.railflow.train.dto;

import com.railflow.train.domain.CoachType;
import com.railflow.train.domain.RunStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

public final class TrainDtos {
    private TrainDtos() {
    }

    public record StationDto(Long id, String code, String name, String city) {
    }

    public record CreateStationRequest(@NotBlank @Size(max = 10) String code, @NotBlank String name,
                                       @NotBlank String city) {
    }

    public record ClassAvailability(CoachType coachType, String label, BigDecimal fare, int totalSeats) {
    }

    public record TrainSearchResult(Long runId, String trainNumber, String trainName, String trainType,
                                    LocalDate runDate, RunStatus status, int delayMinutes,
                                    StationDto from, StationDto to,
                                    LocalDateTime departureTime, LocalDateTime arrivalTime,
                                    long durationMinutes, int distanceKm, List<ClassAvailability> classes,
                                    /* RAILFLOW, or RAILCORE for a real train; runId is null until it is opened */
                                    String source,
                                    /* RailCore's per-class status and fare (real trains only; can be hours old) */
                                    List<LiveClass> liveClasses) {
    }

    public record LiveClass(String classCode, String status, String text, Integer fare, String updatedAt) {
    }

    /**
     * Opens a real (RailCore) train run for booking. runDate is the day the train leaves its origin; with
     * boardingStation, it is the day the passenger boards there instead and the origin date is worked out.
     */
    public record OpenRunRequest(@NotBlank @Size(max = 10) String trainNumber, @NotNull LocalDate runDate,
                                 @Size(max = 10) String boardingStation) {
    }

    /** Live data with its age, so clients can say "as of 10:42" and flag cached copies. */
    public record LiveData<T>(T data, java.time.Instant asOf, boolean stale, String provider, String notice) {
    }

    public record CoachInfo(String coachCode, CoachType coachType, int seatCount) {
    }

    /** Contract consumed by booking-service to price and allocate a journey. */
    public record JourneyInfo(Long runId, String trainNumber, String trainName, LocalDate runDate, RunStatus status,
                              int fromIdx, int toIdx, String fromStation, String toStation,
                              LocalDateTime departureTime, LocalDateTime arrivalTime, int distanceKm,
                              List<CoachInfo> coaches, Map<CoachType, BigDecimal> fares) {
    }

    public record StopDto(int sequence, StationDto station, Integer arrivalOffsetMin, Integer departureOffsetMin,
                          int distanceKm) {
    }

    public record TrainDto(Long id, String number, String name, String trainType, LocalTime departureTime,
                           boolean active, List<CoachInfo> coaches, List<StopDto> stops) {
    }

    public record RunDto(Long runId, String trainNumber, String trainName, LocalDate runDate, RunStatus status,
                         int delayMinutes) {
    }

    public record CoachRequest(@NotBlank @Size(max = 5) String coachCode, @NotNull CoachType coachType,
                               @Min(1) @Max(120) int seatCount) {
    }

    public record StopRequest(@NotBlank String stationCode, Integer arrivalOffsetMin, Integer departureOffsetMin,
                              @Min(0) int distanceKm) {
    }

    public record CreateTrainRequest(@NotBlank @Size(max = 10) String number, @NotBlank String name,
                                     @NotBlank String trainType, @NotNull LocalTime departureTime,
                                     @NotEmpty List<@Valid CoachRequest> coaches,
                                     @Size(min = 2) List<@Valid StopRequest> stops) {
    }

    public record ScheduleRunsRequest(@NotNull LocalDate fromDate, @NotNull LocalDate toDate) {
    }

    public record UpdateRunStatusRequest(@NotNull RunStatus status, @Min(0) @Max(1440) int delayMinutes,
                                         @Size(max = 200) String reason) {
    }
}
