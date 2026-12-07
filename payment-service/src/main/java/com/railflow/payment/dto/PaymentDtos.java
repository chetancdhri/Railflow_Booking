package com.railflow.payment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class PaymentDtos {
    private PaymentDtos() {
    }

    /** Everything the browser needs to open the provider's checkout. */
    public record InitiatePaymentResponse(UUID paymentId, UUID bookingId, String provider, String providerKey,
                                          String orderId, BigDecimal amount, String currency, Instant expiresAt) {
    }

    public record VerifyPaymentRequest(@NotNull UUID bookingId, @NotBlank String orderId,
                                       @NotBlank String providerPaymentId, @NotBlank String signature) {
    }

    public record PaymentResponse(UUID id, UUID bookingId, String pnr, BigDecimal amount, String currency,
                                  String status, String provider, String providerOrderId, String providerPaymentId,
                                  BigDecimal refundedAmount, String failureReason, Instant createdAt,
                                  Instant updatedAt) {
    }
}
