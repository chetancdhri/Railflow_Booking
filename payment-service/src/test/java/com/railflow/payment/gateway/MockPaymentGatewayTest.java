package com.railflow.payment.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.railflow.payment.config.PaymentProperties;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class MockPaymentGatewayTest {

    private final MockPaymentGateway gateway =
            new MockPaymentGateway(new PaymentProperties("mock", null, new PaymentProperties.Mock("s3cret")));

    @Test
    void acceptsCorrectSignatureOnly() {
        String sig = gateway.sign("order_1", "pay_1");
        assertThat(gateway.verifyPaymentSignature("order_1", "pay_1", sig)).isTrue();
        assertThat(gateway.verifyPaymentSignature("order_1", "pay_2", sig)).isFalse();
        assertThat(gateway.verifyPaymentSignature("order_1", "pay_1", "deadbeef")).isFalse();
        assertThat(gateway.verifyPaymentSignature("order_1", "pay_1", null)).isFalse();
    }

    @Test
    void webhookSignatureCoversWholeBody() {
        String body = "{\"event\":\"payment.captured\"}";
        String sig = Hmac.sha256Hex("s3cret", body);
        assertThat(gateway.verifyWebhookSignature(body, sig)).isTrue();
        assertThat(gateway.verifyWebhookSignature(body + " ", sig)).isFalse();
    }

    @Test
    void razorpayAmountsAreInPaise() {
        assertThat(RazorpayPaymentGateway.toPaise(new BigDecimal("1530.50"))).isEqualTo(153050L);
    }
}
