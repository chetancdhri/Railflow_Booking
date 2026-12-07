package com.railflow.booking.web;

import com.railflow.booking.domain.BookingStatus;
import com.railflow.booking.dto.BookingDtos.BookingResponse;
import com.railflow.booking.realtime.AvailabilityBroadcaster;
import com.railflow.booking.service.BookingService;
import com.railflow.common.security.AuthUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Admin - Bookings")
@RestController
@RequestMapping("/api/admin/bookings")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminBookingController {

    private final BookingService bookingService;
    private final AvailabilityBroadcaster broadcaster;

    @GetMapping
    public Page<BookingResponse> search(@RequestParam(required = false) BookingStatus status,
                                        @RequestParam(required = false) Long runId,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "20") int size) {
        return bookingService.search(status, runId, page, size);
    }

    @PostMapping("/{id}/cancel")
    public BookingResponse cancel(@AuthenticationPrincipal AuthUser admin, @PathVariable UUID id) {
        return bookingService.cancel(admin, id);
    }

    @GetMapping("/realtime")
    public Map<String, Object> realtime() {
        return Map.of("activeSseSubscriptions", broadcaster.activeSubscriptions());
    }
}
