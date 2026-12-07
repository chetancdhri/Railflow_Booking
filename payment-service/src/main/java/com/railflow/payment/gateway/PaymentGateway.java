package com.railflow.payment.gateway;

import java.math.BigDecimal;

/**
 * Port for an external payment provider (hexagonal architecture). Swapping Razorpay for Stripe/PayU is a new
 * adapter, not a change to the payment saga.
 */
public interface PaymentGateway {

    String name();

    /** Public key the browser checkout widget needs (never the secret). */
    String publicKey();

    GatewayOrder createOrder(String receipt, BigDecimal amount, String currency);

    /** Verifies the checkout callback signature so a client cannot fake a successful payment. */
    boolean verifyPaymentSignature(String orderId, String paymentId, String signature);

    boolean verifyWebhookSignature(String rawBody, String signature);

    GatewayRefund refund(String providerPaymentId, BigDecimal amount, String receipt);

    record GatewayOrder(String orderId, String status) {
    }

    record GatewayRefund(String refundId, boolean processed) {
    }
}
