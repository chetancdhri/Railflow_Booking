package com.railflow.payment.web;

import com.railflow.common.security.AuthUser;
import com.railflow.common.web.ApiException;
import com.railflow.payment.domain.PaymentStatus;
import com.railflow.payment.dto.PaymentDtos.*;
import com.railflow.payment.gateway.MockPaymentGateway;
import com.railflow.payment.gateway.PaymentGateway;
import com.railflow.payment.service.PaymentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Payments")
@RestController
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;
    private final PaymentGateway gateway;

    @Operation(summary = "Create a provider order for a pending booking")
    @PostMapping("/api/payments/{bookingId}/initiate")
    public InitiatePaymentResponse initiate(@AuthenticationPrincipal AuthUser user, @PathVariable UUID bookingId) {
        return paymentService.initiate(user, bookingId);
    }

    @Operation(summary = "Verify the provider checkout callback (signature check)")
    @PostMapping("/api/payments/verify")
    public PaymentResponse verify(@AuthenticationPrincipal AuthUser user, @Valid @RequestBody VerifyPaymentRequest req) {
        return paymentService.verify(user, req);
    }

    @GetMapping("/api/payments/{bookingId}")
    public PaymentResponse get(@AuthenticationPrincipal AuthUser user, @PathVariable UUID bookingId) {
        return paymentService.get(user, bookingId);
    }

    @Operation(summary = "Provider webhook (HMAC-signed, unauthenticated)")
    @PostMapping("/api/payments/webhook")
    @ResponseStatus(HttpStatus.OK)
    public void webhook(@RequestBody String rawBody,
                        @RequestHeader(value = "X-Razorpay-Signature", required = false) String signature) {
        paymentService.handleWebhook(rawBody, signature);
    }

    @Operation(summary = "[Sandbox only] Simulate the checkout widget: pays (or fails) and verifies")
    @PostMapping("/api/payments/{bookingId}/simulate")
    public PaymentResponse simulate(@AuthenticationPrincipal AuthUser user, @PathVariable UUID bookingId,
                                    @RequestParam(defaultValue = "success") String outcome) {
        if (!(gateway instanceof MockPaymentGateway mock)) {
            throw ApiException.forbidden("Simulation is only available with the mock provider");
        }
        InitiatePaymentResponse order = paymentService.initiate(user, bookingId);
        String paymentId = mock.newPaymentId();
        String signature = "success".equalsIgnoreCase(outcome) ? mock.sign(order.orderId(), paymentId) : "bad-signature";
        try {
            return paymentService.verify(user, new VerifyPaymentRequest(bookingId, order.orderId(), paymentId, signature));
        } catch (ApiException e) {
            return paymentService.get(user, bookingId);
        }
    }

    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/api/admin/payments")
    public Page<PaymentResponse> search(@RequestParam(required = false) PaymentStatus status,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "20") int size) {
        return paymentService.search(status, page, size);
    }
}
