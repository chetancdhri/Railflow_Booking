package com.railflow.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.railflow.common.event.*;
import com.railflow.common.messaging.IdempotencyGuard;
import com.railflow.common.messaging.OutboxService;
import com.railflow.common.security.AuthUser;
import com.railflow.common.web.ApiException;
import com.railflow.payment.config.PaymentProperties;
import com.railflow.payment.domain.Payment;
import com.railflow.payment.domain.PaymentStatus;
import com.railflow.payment.dto.PaymentDtos.VerifyPaymentRequest;
import com.railflow.payment.gateway.MockPaymentGateway;
import com.railflow.payment.repository.PaymentRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PaymentServiceTest {

    private final PaymentRepository repo = mock(PaymentRepository.class);
    private final OutboxService outbox = mock(OutboxService.class);
    private final IdempotencyGuard guard = mock(IdempotencyGuard.class);
    private final MockPaymentGateway gateway =
            new MockPaymentGateway(new PaymentProperties("mock", null, new PaymentProperties.Mock("k")));
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC);
    private final AuthUser user = new AuthUser(UUID.randomUUID(), "u@x.com", Set.of("USER"));
    private PaymentService service;
    private Payment payment;

    @BeforeEach
    void setUp() {
        service = new PaymentService(repo, gateway, outbox, guard, new ObjectMapper(), clock, new SimpleMeterRegistry());
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        payment = new Payment();
        payment.setId(UUID.randomUUID());
        payment.setBookingId(UUID.randomUUID());
        payment.setUserId(user.userId());
        payment.setUserEmail(user.email());
        payment.setPnr("1234567890");
        payment.setAmount(new BigDecimal("2000.00"));
        payment.setStatus(PaymentStatus.CREATED);
        payment.setProvider("MOCK");
        payment.setHoldExpiresAt(clock.instant().plus(Duration.ofMinutes(5)));
        when(repo.findByBookingIdForUpdate(payment.getBookingId())).thenReturn(Optional.of(payment));
    }

    private BookingEvent bookingEvent(BookingEventType type, BigDecimal refund) {
        return new BookingEvent(UUID.randomUUID().toString(), type, payment.getBookingId(), "1234567890",
                user.userId(), user.email(), 1L, "12952", "Rajdhani", null, null, "NDLS", "BCT", "AC3",
                List.of("B1-1"), payment.getAmount(), refund, null, payment.getHoldExpiresAt(), Instant.now());
    }

    @Test
    void validSignatureMarksSucceededAndPublishesEvent() {
        var order = service.initiate(user, payment.getBookingId());
        String sig = gateway.sign(order.orderId(), "pay_1");

        service.verify(user, new VerifyPaymentRequest(payment.getBookingId(), order.orderId(), "pay_1", sig));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        ArgumentCaptor<PaymentEvent> evt = ArgumentCaptor.forClass(PaymentEvent.class);
        verify(outbox).enqueue(eq(Topics.PAYMENT_EVENTS), eq(payment.getBookingId().toString()),
                eq("PAYMENT_SUCCEEDED"), evt.capture());
        assertThat(evt.getValue().amount()).isEqualByComparingTo("2000.00");
    }

    @Test
    void forgedSignatureIsRejected() {
        var order = service.initiate(user, payment.getBookingId());
        assertThatThrownBy(() -> service.verify(user,
                new VerifyPaymentRequest(payment.getBookingId(), order.orderId(), "pay_1", "forged")))
                .isInstanceOf(ApiException.class).hasMessageContaining("signature");
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
    }

    @Test
    void duplicateVerifyIsNoOp() {
        var order = service.initiate(user, payment.getBookingId());
        String sig = gateway.sign(order.orderId(), "pay_1");
        var req = new VerifyPaymentRequest(payment.getBookingId(), order.orderId(), "pay_1", sig);
        service.verify(user, req);
        service.verify(user, req);
        verify(outbox, times(1)).enqueue(anyString(), anyString(), eq("PAYMENT_SUCCEEDED"), any());
    }

    @Test
    void otherUsersCannotPay() {
        AuthUser intruder = new AuthUser(UUID.randomUUID(), "x@y.z", Set.of("USER"));
        assertThatThrownBy(() -> service.initiate(intruder, payment.getBookingId())).isInstanceOf(ApiException.class);
    }

    @Test
    void expiredHoldCannotBePaid() {
        payment.setHoldExpiresAt(clock.instant().minusSeconds(1));
        assertThatThrownBy(() -> service.initiate(user, payment.getBookingId())).hasMessageContaining("expired");
    }

    @Test
    void cancellationWithRefundRefundsCapturedPayment() {
        payment.setStatus(PaymentStatus.SUCCEEDED);
        payment.setProviderPaymentId("pay_9");

        service.onBookingEvent(bookingEvent(BookingEventType.BOOKING_CANCELLED, new BigDecimal("1800.00")));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
        assertThat(payment.getRefundedAmount()).isEqualByComparingTo("1800.00");
        verify(outbox).enqueue(anyString(), anyString(), eq("REFUND_COMPLETED"), any());
    }

    @Test
    void failedBookingIsRefundedInFull() {
        payment.setStatus(PaymentStatus.SUCCEEDED);
        payment.setProviderPaymentId("pay_9");

        service.onBookingEvent(bookingEvent(BookingEventType.BOOKING_FAILED, null));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
    }

    @Test
    void expiryCancelsUnpaidIntent() {
        service.onBookingEvent(bookingEvent(BookingEventType.BOOKING_EXPIRED, BigDecimal.ZERO));
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
    }

    @Test
    void redeliveredEventIsIgnored() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(false);
        service.onBookingEvent(bookingEvent(BookingEventType.BOOKING_EXPIRED, BigDecimal.ZERO));
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CREATED);
    }

    @Test
    void waitlistDropThenCancellationAccumulatePartialRefundsWithoutOverRefunding() {
        payment.setStatus(PaymentStatus.SUCCEEDED);
        payment.setProviderPaymentId("pay_9");

        service.onBookingEvent(bookingEvent(BookingEventType.WAITLIST_DROPPED, new BigDecimal("1000.00")));
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
        assertThat(payment.getRefundedAmount()).isEqualByComparingTo("1000.00");

        // second refund is capped at what is left (2000 - 1000), never more
        service.onBookingEvent(bookingEvent(BookingEventType.BOOKING_CANCELLED, new BigDecimal("1500.00")));
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(payment.getRefundedAmount()).isEqualByComparingTo("2000.00");
        assertThat(payment.getRefundCount()).isEqualTo(2);

        ArgumentCaptor<PaymentEvent> evt = ArgumentCaptor.forClass(PaymentEvent.class);
        verify(outbox, times(2)).enqueue(anyString(), anyString(), eq("REFUND_COMPLETED"), evt.capture());
        assertThat(evt.getAllValues()).extracting(PaymentEvent::amount)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("1000.00"), new BigDecimal("1000.00"));
    }
}
