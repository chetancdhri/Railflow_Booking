package com.railflow.train.web;

import com.railflow.common.web.ApiException;
import com.railflow.train.dto.TrainDtos.*;
import com.railflow.train.railcore.JourneySearchService;
import com.railflow.train.railcore.TrainImportService;
import com.railflow.train.service.TrainAdminService;
import com.railflow.train.service.TrainSearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Trains")
@Validated
@RestController
@RequestMapping("/api/trains")
@RequiredArgsConstructor
public class TrainController {

    private final TrainSearchService search;
    private final TrainAdminService admin;
    private final JourneySearchService journeySearch;
    private final TrainImportService importer;

    @Operation(summary = "Search trains between two stations on a date",
            description = "RailFlow runs plus real direct trains from the RailCore timetable. Header X-Live-Data "
                    + "says whether the real timetable was FRESH, STALE (cached copy), UNAVAILABLE or DISABLED.")
    @GetMapping("/search")
    public ResponseEntity<List<TrainSearchResult>> search(@RequestParam @NotBlank String from,
                                                          @RequestParam @NotBlank String to,
                                                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                                                          LocalDate date) {
        if (from.equalsIgnoreCase(to)) {
            throw ApiException.badRequest("SAME_STATION", "Source and destination must differ");
        }
        JourneySearchService.Outcome outcome = journeySearch.search(from, to, date);
        return ResponseEntity.ok().header("X-Live-Data", outcome.liveData().name()).body(outcome.trains());
    }

    @Operation(summary = "Open a real train's run for booking (imports its timetable on first use)")
    @PostMapping("/open-run")
    public RunDto openRun(@Valid @RequestBody OpenRunRequest request) {
        return importer.ensureRun(request.trainNumber(), request.runDate(), request.boardingStation());
    }

    @Operation(summary = "Journey details for a run segment (used by booking-service)")
    @GetMapping("/runs/{runId}/journey")
    public JourneyInfo journey(@PathVariable Long runId, @RequestParam String from, @RequestParam String to) {
        return search.journey(runId, from, to);
    }

    @Operation(summary = "Live status of a train run")
    @GetMapping("/runs/{runId}")
    public RunDto run(@PathVariable Long runId) {
        return admin.getRun(runId);
    }

    @Operation(summary = "Live status by train number and date")
    @GetMapping("/{number}/runs/{date}")
    public RunDto runByDate(@PathVariable String number,
                            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return admin.getRun(number, date);
    }

    @GetMapping
    public List<TrainDto> list() {
        return admin.listTrains();
    }

    @GetMapping("/{number}")
    public TrainDto get(@PathVariable String number) {
        return admin.getTrain(number);
    }

    @Operation(summary = "[Admin] Create a train with coaches and route")
    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TrainDto create(@Valid @RequestBody CreateTrainRequest request) {
        return admin.createTrain(request);
    }

    @Operation(summary = "[Admin] Schedule dated runs for a train")
    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/{trainId}/runs")
    @ResponseStatus(HttpStatus.CREATED)
    public List<RunDto> schedule(@PathVariable Long trainId, @Valid @RequestBody ScheduleRunsRequest request) {
        return admin.scheduleRuns(trainId, request);
    }

    @Operation(summary = "[Admin] Update real-time status (delay / cancellation) of a run")
    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/runs/{runId}/status")
    public RunDto updateStatus(@PathVariable Long runId, @Valid @RequestBody UpdateRunStatusRequest request) {
        return admin.updateStatus(runId, request);
    }
}
