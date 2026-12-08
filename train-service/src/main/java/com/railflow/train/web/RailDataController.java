package com.railflow.train.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.railflow.train.dto.TrainDtos.LiveData;
import com.railflow.train.railcore.*;
import com.railflow.train.railcore.RailCoreDtos.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * Live Indian Railways data from RailCore (ir.railcore.tech). Responses keep RailCore's own field names (snake_case)
 * inside {@link LiveData}, with the time they were fetched and whether they are a cached copy.
 *
 * <p>Every endpoint needs a signed-in user: the upstream quota is small and shared, and the gateway applies a
 * per-user rate limit to this route on top of the service-wide budget.
 */
@Tag(name = "Live rail data")
@RestController
@RequestMapping("/api/rail")
@RequiredArgsConstructor
public class RailDataController {

    static final String PROVIDER = "RailCore";
    static final String RESERVATION_NOTICE = "From RailCore, an independent service not affiliated with IRCTC or "
            + "Indian Railways. Confirm on IRCTC before relying on it.";

    private final RailCoreClient railCore;
    private final LiveRailService live;
    private final RailCoreBudget budget;

    // ---- stations ----------------------------------------------------------------------------------------------

    @Operation(summary = "Find stations by code, city, name or alias")
    @GetMapping("/stations/search")
    public LiveData<StationSearch> searchStations(@RequestParam String q,
                                                  @RequestParam(defaultValue = "10") int limit) {
        return wrap(railCore.searchStations(q, limit), null);
    }

    @Operation(summary = "One station's reference record")
    @GetMapping("/stations/{code}")
    public LiveData<JsonNode> station(@PathVariable String code) {
        return wrap(railCore.station(code), null);
    }

    @Operation(summary = "Live arrivals/departures board (2 h back to 4 or 8 h ahead)")
    @GetMapping("/stations/{code}/board")
    public LiveData<JsonNode> board(@PathVariable String code, @RequestParam(defaultValue = "4") int hours) {
        return wrap(railCore.stationBoard(code, hours), null);
    }

    // ---- trains ------------------------------------------------------------------------------------------------

    @Operation(summary = "Search trains by name or number")
    @GetMapping("/trains/search")
    public LiveData<JsonNode> searchTrains(@RequestParam String q) {
        return wrap(railCore.searchTrains(q), null);
    }

    @Operation(summary = "One train's catalog record")
    @GetMapping("/trains/{number}")
    public LiveData<JsonNode> train(@PathVariable String number) {
        return wrap(railCore.train(number), null);
    }

    @Operation(summary = "Full timetable (halts, platforms, running days, classes)")
    @GetMapping("/trains/{number}/schedule")
    public LiveData<TrainSchedule> schedule(@PathVariable String number) {
        return wrap(railCore.schedule(number), null);
    }

    @Operation(summary = "Coach position: the rake from the engine")
    @GetMapping("/trains/{number}/coaches")
    public LiveData<JsonNode> coaches(@PathVariable String number) {
        return wrap(railCore.coachPosition(number), null);
    }

    @Operation(summary = "Live running status (position, delay, ETA at every station)")
    @GetMapping("/trains/{number}/live")
    public LiveData<JsonNode> live(@PathVariable String number,
                                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                                   LocalDate date) {
        return wrap(live.live(number, date), null);
    }

    // ---- availability and fares ---------------------------------------------------------------------------------

    @Operation(summary = "Classes a train offers between two stations on a date")
    @GetMapping("/trains/{number}/classes")
    public LiveData<JsonNode> classes(@PathVariable String number, @RequestParam String from, @RequestParam String to,
                                      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return wrap(railCore.classes(number, from, to, date), null);
    }

    @Operation(summary = "Seat availability for one train and class (RailCore Starter plan and above)")
    @GetMapping("/trains/{number}/seats")
    public LiveData<JsonNode> seats(@PathVariable String number, @RequestParam String from, @RequestParam String to,
                                    @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                    @RequestParam(name = "class") String cls,
                                    @RequestParam(defaultValue = "GN") String quota) {
        return wrap(railCore.seats(number, from, to, date, cls, quota), RESERVATION_NOTICE);
    }

    @Operation(summary = "Seat availability across upcoming dates (RailCore Starter plan and above)")
    @GetMapping("/trains/{number}/seats/calendar")
    public LiveData<JsonNode> seatCalendar(@PathVariable String number, @RequestParam String from,
                                           @RequestParam String to, @RequestParam(name = "class") String cls,
                                           @RequestParam(defaultValue = "GN") String quota,
                                           @RequestParam(required = false)
                                           @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return wrap(railCore.seatCalendar(number, from, to, cls, quota, date), RESERVATION_NOTICE);
    }

    @Operation(summary = "Reserved fare by class for a train segment")
    @GetMapping("/trains/{number}/fare")
    public LiveData<JsonNode> fare(@PathVariable String number, @RequestParam String from, @RequestParam String to,
                                   @RequestParam(name = "class", required = false) String cls,
                                   @RequestParam(defaultValue = "GN") String quota) {
        return wrap(railCore.fare(number, from, to, cls, quota), RESERVATION_NOTICE);
    }

    @Operation(summary = "Compare fares across every train on a route")
    @GetMapping("/fares")
    public LiveData<JsonNode> fares(@RequestParam String from, @RequestParam String to,
                                    @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                    @RequestParam(defaultValue = "GN") String quota) {
        return wrap(railCore.fareSearch(from, to, date, quota), RESERVATION_NOTICE);
    }

    @Operation(summary = "Unreserved (UTS) journey fare")
    @GetMapping("/fares/unreserved")
    public LiveData<JsonNode> unreservedFare(@RequestParam String from, @RequestParam String to) {
        return wrap(railCore.unreservedFare(from, to), RESERVATION_NOTICE);
    }

    // ---- PNR and charts -----------------------------------------------------------------------------------------

    @Operation(summary = "Indian Railways PNR status with confirmation chance (RailCore Starter plan and above)")
    @GetMapping("/pnr/{pnr}")
    public LiveData<JsonNode> pnr(@PathVariable String pnr) {
        return wrap(railCore.pnr(pnr), RESERVATION_NOTICE);
    }

    @Operation(summary = "Whether chart one or two is prepared (RailCore Scale plan and above)")
    @GetMapping("/trains/{number}/chart")
    public LiveData<JsonNode> chart(@PathVariable String number,
                                    @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                    @RequestParam String station) {
        return wrap(railCore.chartStatus(number, date, station), RESERVATION_NOTICE);
    }

    @Operation(summary = "Post-chart vacant berths by coach (RailCore Scale plan and above; costs 3 requests)")
    @GetMapping("/trains/{number}/vacant-berths")
    public LiveData<JsonNode> vacantBerths(@PathVariable String number, @RequestParam String from,
                                           @RequestParam String to,
                                           @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                                           LocalDate date) {
        return wrap(railCore.vacantBerths(number, from, to, date), RESERVATION_NOTICE);
    }

    // ---- operations ---------------------------------------------------------------------------------------------

    @Operation(summary = "[Admin] Upstream quota, RailFlow budget and circuit state")
    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/status")
    public Map<String, Object> status() {
        return Map.of("usage", budget.usage(), "circuit", railCore.circuitState());
    }

    private static <T> LiveData<T> wrap(RailCoreClient.Result<T> r, String notice) {
        return new LiveData<>(r.data(), r.asOf(), r.stale(), PROVIDER, notice);
    }
}
