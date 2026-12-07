package com.railflow.payment.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.railflow.common.event.*;
import com.railflow.common.messaging.IdempotencyGuard;
import com.railflow.common.messaging.OutboxService;
import com.railflow.common.security.AuthUser;
import com.railflow.common.web.ApiException;
import com.railflow.payment.domain.Payment;
import com.railflow.payment.domain.PaymentStatus;
import com.railflow.payment.dto.PaymentDtos.*;
import com.railflow.payment.gateway.PaymentGateway;
import com.railflow.payment.gateway.PaymentGateway.GatewayRefund;
import com.railflow.payment.repository.PaymentRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Payment side of the booking saga.
 * <ul>
 *   <li>BOOKING_CREATED  -> payment intent (CREATED)</li>
 *   <li>client initiate   -> provider order (PENDING)</li>
 *   <li>verify / webhook  -> SUCCEEDED -> PAYMENT_SUCCEEDED (booking-service commits seats)</li>
 *   <li>BOOKING_CANCELLED(refund>0) / BOOKING_FAILED -> provider refund -> REFUND_COMPLETED</li>
 *   <li>BOOKING_EXPIRED / unpaid cancellation -> CANCELLED</li>
 * </ul>
 * Every transition is guarded by status checks + row locks, so duplicate callbacks, webhook retries and Kafka
 * redeliveries are all no-ops.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    static final String CONSUMER = "payment-service.bookings";

    private final PaymentRepository payments;
    private final PaymentGateway gateway;
    private final OutboxService outbox;
    private final IdempotencyGuard guard;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final MeterRegistry metrics;

    // ------------------------------------------------------------------------------------------- saga inputs

    @Transactional
    public void onBookingEvent(BookingEvent e) {
        if (!guard.firstTime(CONSUMER, e.eventId())) {
            return;
        }
        switch (e.type()) {
            case BOOKING_CREATED -> createIntent(e);
            case BOOKING_EXPIRED -> payments.findByBookingIdForUpdate(e.bookingId()).ifPresent(p -> {
                if (p.getStatus().isPayable()) {
                    transition(p, PaymentStatus.CANCELLED, "Booking hold expired");
                }
            });
            case BOOKING_CANCELLED, WAITLIST_DROPPED -> payments.findByBookingIdForUpdate(e.bookingId()).ifPresent(p -> {
                BigDecimal refund = e.refundAmount() == null ? BigDecimal.ZERO : e.refundAmount();
                if (refund.signum() > 0) {
                    refund(p, refund, e.type() == BookingEventType.WAITLIST_DROPPED
                            ? "Waitlisted passengers dropped at charting" : "Booking cancelled");
                } else if (p.getStatus().isPayable()) {
                    transition(p, PaymentStatus.CANCELLED, "Booking cancelled before payment");
                }
            });
            case BOOKING_FAILED -> payments.findByBookingIdForUpdate(e.bookingId())
                    .ifPresent(p -> refund(p, p.getAmount(), e.reason()));
            default -> {
            }
        }
    }

    private void createIntent(BookingEvent e) {
        if (payments.findByBookingId(e.bookingId()).isPresent()) {
            return;
        }
        Instant now = clock.instant();
        Payment p = new Payment();
        p.setId(UUID.randomUUID());
        p.setBookingId(e.bookingId());
        p.setUserId(e.userId());
        p.setUserEmail(e.userEmail());
        p.setPnr(e.pnr());
        p.setAmount(e.amount());
        p.setStatus(PaymentStatus.CREATED);
        p.setProvider(gateway.name());
        p.setHoldExpiresAt(e.holdExpiresAt());
        p.setCreatedAt(now);
        p.setUpdatedAt(now);
        payments.save(p);
    }

    // ------------------------------------------------------------------------------------------- client API

    @Transactional
    public InitiatePaymentResponse initiate(AuthUser user, UUID bookingId) {
        Payment p = payments.findByBookingIdForUpdate(bookingId).orElseThrow(() -> new ApiException(
                HttpStatus.CONFLICT, "PAYMENT_NOT_READY", "Payment is being prepared, retry in a moment"));
        requireOwner(user, p);
        if (!p.getStatus().isPayable()) {
            throw ApiException.conflict("NOT_PAYABLE", "Payment is " + p.getStatus());
        }
        if (p.getHoldExpiresAt() != null && p.getHoldExpiresAt().isBefore(clock.instant())) {
            throw ApiException.conflict("HOLD_EXPIRED", "Seat hold has expired, please book again");
        }
        if (p.getProviderOrderId() == null) {
            var order = gateway.createOrder(p.getPnr(), p.getAmount(), p.getCurrency());
            p.setProviderOrderId(order.orderId());
        }
        transition(p, PaymentStatus.PENDING, null);
        return new InitiatePaymentResponse(p.getId(), p.getBookingId(), gateway.name(), gateway.publicKey(),
                p.getProviderOrderId(), p.getAmount(), p.getCurrency(), p.getHoldExpiresAt());
    }

    /** Checkout callback: trust nothing from the browser except a correctly signed (order, payment) pair. */
    @Transactional(noRollbackFor = ApiException.class)
    public PaymentResponse verify(AuthUser user, VerifyPaymentRequest req) {
        Payment p = payments.findByBookingIdForUpdate(req.bookingId()).orElseThrow(() -> ApiException.notFound("Payment"));
        requireOwner(user, p);
        if (!req.orderId().equals(p.getProviderOrderId())) {
            throw ApiException.badRequest("ORDER_MISMATCH", "Order does not belong to this booking");
        }
        if (!gateway.verifyPaymentSignature(req.orderId(), req.providerPaymentId(), req.signature())) {
            metrics.counter("railflow.payment.signature.invalid").increment();
            markFailed(p, "Invalid payment signature");
            throw ApiException.badRequest("INVALID_SIGNATURE", "Payment signature verification failed");
        }
        markSucceeded(p, req.providerPaymentId());
        return toResponse(p);
    }

    /** Server-to-server provider webhook: the source of truth if the browser never comes back. */
    @Transactional
    public void handleWebhook(String rawBody, String signature) {
        if (!gateway.verifyWebhookSignature(rawBody, signature)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_WEBHOOK_SIGNATURE", "Bad webhook signature");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (Exception e) {
            throw ApiException.badRequest("BAD_WEBHOOK", "Malformed webhook payload");
        }
        String event = root.path("event").asText();
        JsonNode payment = root.path("payload").path("payment").path("entity");
        switch (event) {
            case "payment.captured" -> payments.findByProviderOrderIdForUpdate(payment.path("order_id").asText())
                    .ifPresent(p -> markSucceeded(p, payment.path("id").asText()));
            case "payment.failed" -> payments.findByProviderOrderIdForUpdate(payment.path("order_id").asText())
                    .ifPresent(p -> markFailed(p, payment.path("error_description").asText("Payment failed")));
            case "refund.processed" -> {
                JsonNode refund = root.path("payload").path("refund").path("entity");
                payments.findByProviderPaymentIdForUpdate(refund.path("payment_id").asText())
                        .filter(p -> p.getStatus() == PaymentStatus.REFUND_PENDING)
                        .ifPresent(this::completeRefund);
            }
            default -> log.debug("Ignoring webhook event {}", event);
        }
    }

    @Transactional(readOnly = true)
    public PaymentResponse get(AuthUser user, UUID bookingId) {
        Payment p = payments.findByBookingId(bookingId).orElseThrow(() -> ApiException.notFound("Payment"));
        requireOwner(user, p);
        return toResponse(p);
    }

    @Transactional(readOnly = true)
    public Page<PaymentResponse> search(PaymentStatus status, int page, int size) {
        return payments.search(status, PageRequest.of(page, Math.min(size, 100))).map(PaymentService::toResponse);
    }

    // ------------------------------------------------------------------------------------------- transitions

    private void markSucceeded(Payment p, String providerPaymentId) {
        boolean capturable = p.getStatus().isPayable() || p.getStatus() == PaymentStatus.CANCELLED;
        if (!capturable) {
            return;   // duplicate callback / webhook, or already refunded
        }
        // A CANCELLED intent can still be captured (user paid at the last second): we record it and let
        // booking-service decide - it either confirms (late payment) or emits BOOKING_FAILED -> refund.
        p.setProviderPaymentId(providerPaymentId);
        p.setFailureReason(null);
        transition(p, PaymentStatus.SUCCEEDED, null);
        metrics.counter("railflow.payment.succeeded").increment();
        publish(p, PaymentEventType.PAYMENT_SUCCEEDED, p.getAmount(), null);
    }

    private void markFailed(Payment p, String reason) {
        if (!p.getStatus().isPayable()) {
            return;
        }
        transition(p, PaymentStatus.FAILED, reason);   // FAILED stays payable: the user may retry
        metrics.counter("railflow.payment.failed").increment();
        publish(p, PaymentEventType.PAYMENT_FAILED, p.getAmount(), reason);
    }

    private void refund(Payment p, BigDecimal amount, String reason) {
        if (p.getStatus() != PaymentStatus.SUCCEEDED && p.getStatus() != PaymentStatus.PARTIALLY_REFUNDED) {
            if (p.getStatus().isPayable()) {
                transition(p, PaymentStatus.CANCELLED, reason);
            }
            return;   // nothing captured (or already refunding) -> nothing to refund
        }
        // Partial refunds accumulate (waitlist drop, then cancellation): never refund more than was captured.
        BigDecimal capped = amount.min(p.getAmount().subtract(p.getRefundedAmount()));
        if (capped.signum() <= 0) {
            return;
        }
        int n = p.getRefundCount() + 1;
        // Gateway errors propagate: the Kafka listener retries with back-off, then dead-letters for ops.
        GatewayRefund r = gateway.refund(p.getProviderPaymentId(), capped, "refund-" + p.getBookingId() + "-" + n);
        p.setRefundCount(n);
        p.setRefundReference(r.refundId());
        p.setLastRefundAmount(capped);
        p.setRefundedAmount(p.getRefundedAmount().add(capped));
        if (r.processed()) {
            completeRefund(p);
        } else {
            transition(p, PaymentStatus.REFUND_PENDING, reason);
        }
    }

    private void completeRefund(Payment p) {
        PaymentStatus done = p.getRefundedAmount().compareTo(p.getAmount()) >= 0
                ? PaymentStatus.REFUNDED : PaymentStatus.PARTIALLY_REFUNDED;
        transition(p, done, null);
        metrics.counter("railflow.payment.refunded").increment();
        publish(p, PaymentEventType.REFUND_COMPLETED,
                p.getLastRefundAmount() != null ? p.getLastRefundAmount() : p.getRefundedAmount(), null);
    }

    private void transition(Payment p, PaymentStatus status, String reason) {
        p.setStatus(status);
        if (reason != null) {
            p.setFailureReason(reason);
        }
        p.setUpdatedAt(clock.instant());
    }

    private void publish(Payment p, PaymentEventType type, BigDecimal amount, String reason) {
        PaymentEvent event = new PaymentEvent(UUID.randomUUID().toString(), type, p.getId(), p.getBookingId(),
                p.getUserId(), p.getUserEmail(), amount, p.getProvider(),
                type == PaymentEventType.REFUND_COMPLETED ? p.getRefundReference() : p.getProviderPaymentId(),
                reason, clock.instant());
        outbox.enqueue(Topics.PAYMENT_EVENTS, p.getBookingId().toString(), type.name(), event);
    }

    private static void requireOwner(AuthUser user, Payment p) {
        if (!p.getUserId().equals(user.userId()) && !user.isAdmin()) {
            throw ApiException.notFound("Payment");
        }
    }

    static PaymentResponse toResponse(Payment p) {
        return new PaymentResponse(p.getId(), p.getBookingId(), p.getPnr(), p.getAmount(), p.getCurrency(),
                p.getStatus().name(), p.getProvider(), p.getProviderOrderId(), p.getProviderPaymentId(),
                p.getRefundedAmount(), p.getFailureReason(), p.getCreatedAt(), p.getUpdatedAt());
    }
}
