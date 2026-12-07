package com.railflow.booking.web;

import com.railflow.booking.dto.BookingDtos.AvailabilityResponse;
import com.railflow.booking.realtime.AvailabilityBroadcaster;
import com.railflow.booking.service.AvailabilityService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Tag(name = "Availability")
@RestController
@RequestMapping("/api/availability")
@RequiredArgsConstructor
public class AvailabilityController {

    private final AvailabilityService availability;
    private final AvailabilityBroadcaster broadcaster;

    @Operation(summary = "Seat availability for a journey segment")
    @GetMapping("/runs/{runId}")
    public AvailabilityResponse get(@PathVariable Long runId, @RequestParam String from, @RequestParam String to,
                                    @RequestParam(defaultValue = "false") boolean seatMap) {
        return availability.availability(runId, from, to, seatMap);
    }

    @Operation(summary = "Live seat map stream (Server-Sent Events)")
    @GetMapping(value = "/runs/{runId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@PathVariable Long runId, @RequestParam String from, @RequestParam String to) {
        return broadcaster.subscribe(runId, from, to);
    }
}
