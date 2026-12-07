package com.railflow.booking.web;

import com.railflow.booking.dto.BookingDtos.*;
import com.railflow.booking.service.BookingService;
import com.railflow.common.security.AuthUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Bookings")
@RestController
@RequestMapping("/api/bookings")
@RequiredArgsConstructor
public class BookingController {

    private final BookingService bookingService;

    @Operation(summary = "Hold seats and create a booking awaiting payment",
            description = "Requires an Idempotency-Key header; retries with the same key return the same booking.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BookingResponse create(@AuthenticationPrincipal AuthUser user,
                                  @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                  @Valid @RequestBody CreateBookingRequest request) {
        return bookingService.create(user, request, idempotencyKey);
    }

    @Operation(summary = "My bookings")
    @GetMapping
    public Page<BookingResponse> mine(@AuthenticationPrincipal AuthUser user,
                                      @RequestParam(defaultValue = "0") int page,
                                      @RequestParam(defaultValue = "10") int size) {
        return bookingService.mine(user, page, size);
    }

    @GetMapping("/{id}")
    public BookingResponse get(@AuthenticationPrincipal AuthUser user, @PathVariable UUID id) {
        return bookingService.get(user, id);
    }

    @Operation(summary = "PNR status")
    @GetMapping("/pnr/{pnr}")
    public BookingResponse byPnr(@AuthenticationPrincipal AuthUser user, @PathVariable String pnr) {
        return bookingService.byPnr(user, pnr);
    }

    @Operation(summary = "Cancel a booking (refund computed by cancellation policy)")
    @PostMapping("/{id}/cancel")
    public BookingResponse cancel(@AuthenticationPrincipal AuthUser user, @PathVariable UUID id) {
        return bookingService.cancel(user, id);
    }
}
