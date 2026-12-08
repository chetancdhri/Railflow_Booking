package com.railflow.train.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.railflow.train.dto.TrainDtos.LiveData;
import com.railflow.train.railradar.*;
import com.railflow.train.railradar.RailRadarDtos.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * Live Indian Railways data (RailRadar). Every endpoint needs a signed-in user: the upstream quota is small and
 * shared, and the gateway applies a per-user rate limit to this route on top of the service-wide budget.
 */
@Tag(name = "Live rail data")
@RestController
@RequestMapping("/api/rail")
@RequiredArgsConstructor
public class RailDataController {

    static final String PROVIDER = "RailRadar";
    static final String RESERVATION_NOTICE = "Aggregated from public sources; not authoritative. "
            + "Confirm on IRCTC before relying on it.";

    private final RailRadarClient railRadar;
    private final LiveRailService live;
    private final RailRadarBudget budget;
    private final StationSyncService stationSync;

    @Operation(summary = "Live running status (position, delay, ETA per halt)")
    @GetMapping("/trains/{number}/live")
    public LiveData<LiveStatus> live(@PathVariable String number,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                                     LocalDate date) {
        return wrap(live.live(number, date), null);
    }

    @Operation(summary = "Real timetable of a train (halts only)")
    @GetMapping("/trains/{number}/schedule")
    public LiveData<Schedule> schedule(@PathVariable String number) {
        return wrap(railRadar.schedule(number), null);
    }

    @Operation(summary = "IRCTC seat availability forecast (14 days)")
    @GetMapping("/trains/{number}/seats")
    public LiveData<SeatCalendar> seats(@PathVariable String number, @RequestParam String from, @RequestParam String to,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                        @RequestParam(name = "class") String cls,
                                        @RequestParam(defaultValue = "GN") String quota) {
        return wrap(railRadar.seats(number, from, to, date, cls, quota), RESERVATION_NOTICE);
    }

    @Operation(summary = "IRCTC fare breakdown")
    @GetMapping("/trains/{number}/fare")
    public LiveData<Fare> fare(@PathVariable String number, @RequestParam String from, @RequestParam String to,
                               @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                               @RequestParam(name = "class") String cls,
                               @RequestParam(defaultValue = "GN") String quota) {
        return wrap(railRadar.fare(number, from, to, date, cls, quota), RESERVATION_NOTICE);
    }

    @Operation(summary = "IRCTC PNR status (10-digit PNR)")
    @GetMapping("/pnr/{pnr}")
    public LiveData<JsonNode> pnr(@PathVariable String pnr) {
        return wrap(railRadar.pnr(pnr), RESERVATION_NOTICE);
    }

    @Operation(summary = "Live arrivals/departures board of a station")
    @GetMapping("/stations/{code}/board")
    public LiveData<JsonNode> board(@PathVariable String code, @RequestParam(defaultValue = "4") int hours) {
        return wrap(railRadar.stationBoard(code, hours), null);
    }

    @Operation(summary = "[Admin] Upstream quota, RailFlow budget and circuit state")
    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/status")
    public Map<String, Object> status() {
        return Map.of("usage", budget.usage(), "circuit", railRadar.circuitState());
    }

    @Operation(summary = "[Admin] Import the full station directory (one upstream request)")
    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/admin/stations/sync")
    public Map<String, Integer> syncStations() {
        return Map.of("inserted", stationSync.sync());
    }

    private static <T> LiveData<T> wrap(RailRadarClient.Result<T> r, String notice) {
        return new LiveData<>(r.data(), r.asOf(), r.stale(), PROVIDER, notice);
    }
}
