package com.railflow.gateway.config;

import com.railflow.common.security.JwtTokenProvider;
import java.net.InetSocketAddress;
import java.util.Optional;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import reactor.core.publisher.Mono;

@Configuration
public class RateLimitConfig {

    /**
     * Token-bucket key: authenticated users are limited per user id (so a NAT'd office is not throttled as one
     * client), anonymous traffic per client IP (X-Forwarded-For from the AWS ALB first).
     */
    @Bean
    @Primary
    public KeyResolver userOrIpKeyResolver(JwtTokenProvider tokens) {
        return exchange -> {
            String auth = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
            if (auth != null && auth.startsWith("Bearer ")) {
                try {
                    return Mono.just("user:" + tokens.parse(auth.substring(7)).userId());
                } catch (Exception ignored) {
                    // fall through to IP
                }
            }
            String forwarded = exchange.getRequest().getHeaders().getFirst("X-Forwarded-For");
            String ip = forwarded != null ? forwarded.split(",")[0].trim()
                    : Optional.ofNullable(exchange.getRequest().getRemoteAddress())
                    .map(InetSocketAddress::getAddress).map(Object::toString).orElse("unknown");
            return Mono.just("ip:" + ip);
        };
    }
}
