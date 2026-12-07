package com.railflow.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.security.SignatureException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JwtTokenProviderTest {

    private JwtProperties props(String secret) {
        JwtProperties p = new JwtProperties();
        p.setJwtSecret(secret);
        p.setAccessTokenTtl(Duration.ofMinutes(15));
        return p;
    }

    @Test
    void roundTripsClaims() {
        JwtTokenProvider provider = new JwtTokenProvider(props("a".repeat(48)));
        UUID id = UUID.randomUUID();
        String token = provider.generateAccessToken(id, "a@b.com", List.of("USER", "ADMIN"));

        AuthUser user = provider.parse(token);

        assertThat(user.userId()).isEqualTo(id);
        assertThat(user.email()).isEqualTo("a@b.com");
        assertThat(user.roles()).containsExactly("USER", "ADMIN");
        assertThat(user.isAdmin()).isTrue();
    }

    @Test
    void rejectsTokenSignedWithAnotherKey() {
        String token = new JwtTokenProvider(props("a".repeat(48)))
                .generateAccessToken(UUID.randomUUID(), "x@y.z", List.of("USER"));
        JwtTokenProvider other = new JwtTokenProvider(props("b".repeat(48)));

        assertThatThrownBy(() -> other.parse(token)).isInstanceOf(SignatureException.class);
    }

    @Test
    void rejectsExpiredToken() {
        Instant issued = Instant.parse("2026-01-01T00:00:00Z");
        JwtTokenProvider past = new JwtTokenProvider(props("a".repeat(48)), Clock.fixed(issued, ZoneOffset.UTC));
        String token = past.generateAccessToken(UUID.randomUUID(), "x@y.z", List.of("USER"));
        JwtTokenProvider now = new JwtTokenProvider(props("a".repeat(48)),
                Clock.fixed(issued.plus(Duration.ofHours(1)), ZoneOffset.UTC));

        assertThatThrownBy(() -> now.parse(token)).isInstanceOf(ExpiredJwtException.class);
    }

    @Test
    void refusesShortSecret() {
        assertThatThrownBy(() -> new JwtTokenProvider(props("short"))).isInstanceOf(IllegalStateException.class);
    }
}
