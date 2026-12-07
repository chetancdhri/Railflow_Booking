package com.railflow.payment.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.railflow.payment.config.PaymentProperties;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Razorpay adapter (Orders API + checkout signature + webhooks). Amounts are sent in paise. */
@Component
@ConditionalOnProperty(prefix = "railflow.payment", name = "provider", havingValue = "razorpay")
public class RazorpayPaymentGateway implements PaymentGateway {

    private final PaymentProperties.Razorpay cfg;
    private final RestClient http;

    public RazorpayPaymentGateway(PaymentProperties props, RestClient.Builder builder) {
        this.cfg = props.razorpay();
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(Duration.ofSeconds(2));
        rf.setReadTimeout(Duration.ofSeconds(5));
        this.http = builder.baseUrl(cfg.baseUrl() != null ? cfg.baseUrl() : "https://api.razorpay.com/v1")
                .requestFactory(rf)
                .defaultHeaders(h -> h.setBasicAuth(cfg.keyId(), cfg.keySecret()))
                .build();
    }

    @Override
    public String name() {
        return "RAZORPAY";
    }

    @Override
    public String publicKey() {
        return cfg.keyId();
    }

    @Override
    public GatewayOrder createOrder(String receipt, BigDecimal amount, String currency) {
        JsonNode res = http.post().uri("/orders")
                .body(Map.of("amount", toPaise(amount), "currency", currency, "receipt", receipt))
                .retrieve().body(JsonNode.class);
        return new GatewayOrder(res.path("id").asText(), res.path("status").asText());
    }

    @Override
    public boolean verifyPaymentSignature(String orderId, String paymentId, String signature) {
        return Hmac.matches(Hmac.sha256Hex(cfg.keySecret(), orderId + "|" + paymentId), signature);
    }

    @Override
    public boolean verifyWebhookSignature(String rawBody, String signature) {
        return Hmac.matches(Hmac.sha256Hex(cfg.webhookSecret(), rawBody), signature);
    }

    @Override
    public GatewayRefund refund(String providerPaymentId, BigDecimal amount, String receipt) {
        JsonNode res = http.post().uri("/payments/{id}/refund", providerPaymentId)
                .body(Map.of("amount", toPaise(amount), "receipt", receipt, "speed", "normal"))
                .retrieve().body(JsonNode.class);
        return new GatewayRefund(res.path("id").asText(), "processed".equals(res.path("status").asText()));
    }

    static long toPaise(BigDecimal amount) {
        return amount.movePointRight(2).longValueExact();
    }
}
