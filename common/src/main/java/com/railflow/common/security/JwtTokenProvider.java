package com.railflow.common.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.Locator;
import java.security.Key;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * RS256 access tokens. auth-service is the only issuer (it holds the private key); every other service and the
 * gateway verify locally with public keys resolved by {@code kid}, so authentication needs no call to
 * auth-service on the hot path and a compromised downstream service cannot mint tokens.
 */
public class JwtTokenProvider {

    private static final String CLAIM_EMAIL = "email";
    private static final String CLAIM_ROLES = "roles";

    private final JwtProperties properties;
    private final Locator<Key> keys;
    private final RsaSigningKey signingKey;     // null outside auth-service
    private final Clock clock;

    public JwtTokenProvider(JwtProperties properties, Locator<Key> keys, RsaSigningKey signingKey, Clock clock) {
        this.properties = properties;
        this.keys = keys;
        this.signingKey = signingKey;
        this.clock = clock;
    }

    /** Issuer-side convenience: sign and verify with one local key pair (auth-service, tests). */
    public static JwtTokenProvider forIssuer(JwtProperties properties, RsaSigningKey key, Clock clock) {
        return new JwtTokenProvider(properties, new StaticKeyLocator(key), key, clock);
    }

    public String generateAccessToken(UUID userId, String email, Collection<String> roles) {
        if (signingKey == null) {
            throw new IllegalStateException("This service has no signing key: only auth-service issues tokens");
        }
        Instant now = clock.instant();
        return Jwts.builder()
                .header().keyId(signingKey.kid()).and()
                .id(UUID.randomUUID().toString())
                .subject(userId.toString())
                .issuer(properties.getIssuer())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(properties.getAccessTokenTtl())))
                .claim(CLAIM_EMAIL, email)
                .claim(CLAIM_ROLES, List.copyOf(roles))
                .signWith(signingKey.privateKey(), Jwts.SIG.RS256)
                .compact();
    }

    /**
     * @throws JwtException if the token is malformed, expired, unsigned, signed with another algorithm or an
     *                      unknown key, or has the wrong issuer
     */
    public AuthUser parse(String token) {
        // Unsigned ("alg":"none") tokens are rejected by parseSignedClaims, and the locator only ever returns RSA
        // public keys, so an HS256 token "signed" with the public key cannot verify. Pin RS256 on top of that.
        Jws<Claims> jws = Jwts.parser()
                .keyLocator(keys)
                .requireIssuer(properties.getIssuer())
                .clock(() -> Date.from(clock.instant()))
                .build()
                .parseSignedClaims(token);
        if (!"RS256".equals(jws.getHeader().getAlgorithm())) {
            throw new JwtException("Unexpected signing algorithm");
        }
        Claims claims = jws.getPayload();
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

    /** Resolves only the local key, by kid. */
    static final class StaticKeyLocator extends io.jsonwebtoken.LocatorAdapter<Key> {
        private final RsaSigningKey key;

        StaticKeyLocator(RsaSigningKey key) {
            this.key = key;
        }

        @Override
        protected Key locate(io.jsonwebtoken.JwsHeader header) {
            if (!key.kid().equals(header.getKeyId())) {
                throw new JwtException("Unknown signing key id");
            }
            return key.publicKey();
        }
    }
}
