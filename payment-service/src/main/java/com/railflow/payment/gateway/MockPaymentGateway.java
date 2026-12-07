package com.railflow.payment.gateway;

import com.railflow.payment.config.PaymentProperties;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Local/dev sandbox that behaves like Razorpay (same HMAC signature scheme), so the exact same verification code
 * path runs in tests and demos without real money or network access.
 */
@Component
@ConditionalOnProperty(prefix = "railflow.payment", name = "provider", havingValue = "mock", matchIfMissing = true)
public class MockPaymentGateway implements PaymentGateway {

    private final String secret;

    public MockPaymentGateway(PaymentProperties props) {
        this.secret = props.mock() != null && props.mock().secret() != null ? props.mock().secret() : "mock-secret";
    }

    @Override
    public String name() {
        return "MOCK";
    }

    @Override
    public String publicKey() {
        return "rzp_test_mock";
    }

    @Override
    public GatewayOrder createOrder(String receipt, BigDecimal amount, String currency) {
        return new GatewayOrder("order_" + shortId(), "created");
    }

    @Override
    public boolean verifyPaymentSignature(String orderId, String paymentId, String signature) {
        return Hmac.matches(sign(orderId, paymentId), signature);
    }

    @Override
    public boolean verifyWebhookSignature(String rawBody, String signature) {
        return Hmac.matches(Hmac.sha256Hex(secret, rawBody), signature);
    }

    @Override
    public GatewayRefund refund(String providerPaymentId, BigDecimal amount, String receipt) {
        return new GatewayRefund("rfnd_" + shortId(), true);
    }

    /** What the provider's checkout would return to the browser after a successful card/UPI payment. */
    public String sign(String orderId, String paymentId) {
        return Hmac.sha256Hex(secret, orderId + "|" + paymentId);
    }

    public String newPaymentId() {
        return "pay_" + shortId();
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 14);
    }
}
