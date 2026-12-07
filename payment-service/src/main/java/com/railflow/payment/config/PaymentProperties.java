package com.railflow.payment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "railflow.payment")
public record PaymentProperties(String provider, Razorpay razorpay, Mock mock) {

    public record Razorpay(String keyId, String keySecret, String webhookSecret, String baseUrl) {
    }

    public record Mock(String secret) {
    }
}
