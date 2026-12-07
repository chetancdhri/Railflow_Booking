package com.railflow.common.security;

import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Token verification for every service. The issuer (auth-service, {@code railflow.security.signing-enabled=true})
 * signs with its private key and verifies locally; everyone else verifies with keys from the JWKS endpoint.
 */
@AutoConfiguration
@EnableConfigurationProperties(JwtProperties.class)
public class RailflowJwtAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "railflow.security", name = "signing-enabled", havingValue = "true")
    public RsaSigningKey rsaSigningKey(JwtProperties properties) {
        return RsaSigningKey.fromPemOrEphemeral(properties.getPrivateKey());
    }

    @Bean
    @ConditionalOnMissingBean
    public JwtTokenProvider jwtTokenProvider(JwtProperties properties, ObjectProvider<RsaSigningKey> signingKey,
                                             ObjectProvider<Clock> clock) {
        Clock c = clock.getIfAvailable(Clock::systemUTC);
        RsaSigningKey key = signingKey.getIfAvailable();
        if (key != null) {
            return JwtTokenProvider.forIssuer(properties, key, c);
        }
        JwksKeyLocator locator = new JwksKeyLocator(properties.getJwksUri(), properties.getJwksMinRefreshInterval(), c);
        if (properties.isJwksPrefetch()) {
            locator.startBackgroundRefresh(java.time.Duration.ofMinutes(10));
        }
        return new JwtTokenProvider(properties, locator, null, c);
    }
}
