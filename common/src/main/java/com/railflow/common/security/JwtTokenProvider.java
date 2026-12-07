package com.railflow.common.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.crypto.SecretKey;

/**
 * Issues and validates HS256 access tokens. Every service validates tokens locally (no call to auth-service
 * on the hot path), so authentication scales horizontally with zero shared state.
 */
public class JwtTokenProvider {

    private static final String CLAIM_EMAIL = "email";
    private static final String CLAIM_ROLES = "roles";

    private final JwtProperties properties;
    private final SecretKey key;
    private final Clock clock;

    public JwtTokenProvider(JwtProperties properties) {
        this(properties, Clock.systemUTC());
    }

    public JwtTokenProvider(JwtProperties properties, Clock clock) {
        byte[] secret = properties.getJwtSecret().getBytes(StandardCharsets.UTF_8);
        if (secret.length < 32) {
            throw new IllegalStateException("railflow.security.jwt-secret must be at least 32 bytes");
        }
        this.properties = properties;
        this.key = Keys.hmacShaKeyFor(secret);
        this.clock = clock;
    }

    public String generateAccessToken(UUID userId, String email, Collection<String> roles) {
        Instant now = clock.instant();
        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(userId.toString())
                .issuer(properties.getIssuer())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(properties.getAccessTokenTtl())))
                .claim(CLAIM_EMAIL, email)
                .claim(CLAIM_ROLES, List.copyOf(roles))
                .signWith(key)
                .compact();
    }

    /**
     * @throws JwtException if the token is malformed, expired, has a bad signature or wrong issuer
     */
    public AuthUser parse(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(key)
                .requireIssuer(properties.getIssuer())
                .clock(() -> Date.from(clock.instant()))
                .build()
                .parseSignedClaims(token)
                .getPayload();
        Set<String> roles = new LinkedHashSet<>();
        Object raw = claims.get(CLAIM_ROLES);
        if (raw instanceof Collection<?> c) {
            c.forEach(r -> roles.add(String.valueOf(r)));
        }
        return new AuthUser(UUID.fromString(claims.getSubject()), claims.get(CLAIM_EMAIL, String.class), roles);
    }

    public long accessTokenTtlSeconds() {
        return properties.getAccessTokenTtl().toSeconds();
    }
}
