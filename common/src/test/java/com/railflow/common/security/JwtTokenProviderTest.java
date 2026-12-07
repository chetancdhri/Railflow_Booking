package com.railflow.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JwtTokenProviderTest {

    private static final RsaSigningKey KEY = RsaSigningKey.fromPemOrEphemeral(null);
    private static final RsaSigningKey OTHER_KEY = RsaSigningKey.fromPemOrEphemeral(null);
    private final Clock clock = Clock.systemUTC();

    private HttpServer server;
    private final AtomicReference<RsaSigningKey> published = new AtomicReference<>(KEY);
    private final AtomicInteger fetches = new AtomicInteger();

    private static JwtProperties props() {
        JwtProperties p = new JwtProperties();
        p.setAccessTokenTtl(Duration.ofMinutes(15));
        return p;
    }

    @BeforeEach
    void jwksServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/.well-known/jwks.json", ex -> {
            fetches.incrementAndGet();
            byte[] body = new ObjectMapper().writeValueAsBytes(published.get().jwks());
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private JwtTokenProvider verifier(Duration minRefresh) {
        URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/.well-known/jwks.json");
        return new JwtTokenProvider(props(), new JwksKeyLocator(uri, minRefresh, clock), null, clock);
    }

    @Test
    void verifierRoundTripsClaimsUsingTheJwks() {
        UUID id = UUID.randomUUID();
        String token = JwtTokenProvider.forIssuer(props(), KEY, clock).generateAccessToken(id, "a@b.com", List.of("USER", "ADMIN"));

        AuthUser user = verifier(Duration.ofSeconds(30)).parse(token);

        assertThat(user.userId()).isEqualTo(id);
        assertThat(user.email()).isEqualTo("a@b.com");
        assertThat(user.roles()).containsExactly("USER", "ADMIN");
        assertThat(user.isAdmin()).isTrue();
    }

    @Test
    void verifierCannotIssueTokens() {
        assertThatThrownBy(() -> verifier(Duration.ofSeconds(30)).generateAccessToken(UUID.randomUUID(), "x@y.z", List.of()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsTokenSignedWithAnUnpublishedKey() {
        String forged = JwtTokenProvider.forIssuer(props(), OTHER_KEY, clock).generateAccessToken(UUID.randomUUID(), "x@y.z", List.of("ADMIN"));
        assertThatThrownBy(() -> verifier(Duration.ofSeconds(30)).parse(forged)).isInstanceOf(JwtException.class);
    }

    @Test
    void picksUpRotatedKeyButRateLimitsRefetches() {
        JwtTokenProvider verifier = verifier(Duration.ZERO);
        verifier.parse(JwtTokenProvider.forIssuer(props(), KEY, clock).generateAccessToken(UUID.randomUUID(), "x@y.z", List.of()));
        published.set(OTHER_KEY);                       // auth-service rotated its key
        AuthUser u = verifier.parse(JwtTokenProvider.forIssuer(props(), OTHER_KEY, clock)
                .generateAccessToken(UUID.randomUUID(), "r@y.z", List.of()));
        assertThat(u.email()).isEqualTo("r@y.z");

        JwtTokenProvider limited = verifier(Duration.ofMinutes(5));
        limited.parse(JwtTokenProvider.forIssuer(props(), OTHER_KEY, clock).generateAccessToken(UUID.randomUUID(), "x@y.z", List.of()));
        int before = fetches.get();
        for (int i = 0; i < 3; i++) {                   // forged kids must not hammer auth-service
            String bogus = JwtTokenProvider.forIssuer(props(), RsaSigningKey.fromPemOrEphemeral(null), clock)
                    .generateAccessToken(UUID.randomUUID(), "x@y.z", List.of());
            assertThatThrownBy(() -> limited.parse(bogus)).isInstanceOf(JwtException.class);
        }
        assertThat(fetches.get()).isEqualTo(before);
    }

    @Test
    void rejectsAlgorithmConfusionAndUnsignedTokens() {
        // HS256 "signed" with the public key bytes, the classic RS256 -> HS256 confusion attack
        String confused = Jwts.builder().header().keyId(KEY.kid()).and().subject(UUID.randomUUID().toString())
                .issuer("railflow").claim("roles", List.of("ADMIN"))
                .expiration(Date.from(Instant.now().plusSeconds(60)))
                .signWith(Keys.hmacShaKeyFor(KEY.publicKey().getEncoded()), Jwts.SIG.HS256).compact();
        assertThatThrownBy(() -> verifier(Duration.ofSeconds(30)).parse(confused)).isInstanceOf(JwtException.class);

        String unsigned = Jwts.builder().subject(UUID.randomUUID().toString()).issuer("railflow").compact();
        assertThatThrownBy(() -> verifier(Duration.ofSeconds(30)).parse(unsigned)).isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsExpiredToken() {
        Instant issued = Instant.parse("2026-01-01T00:00:00Z");
        String token = JwtTokenProvider.forIssuer(props(), KEY, Clock.fixed(issued, ZoneOffset.UTC))
                .generateAccessToken(UUID.randomUUID(), "x@y.z", List.of("USER"));
        JwtTokenProvider later = JwtTokenProvider.forIssuer(props(), KEY,
                Clock.fixed(issued.plus(Duration.ofHours(1)), ZoneOffset.UTC));

        assertThatThrownBy(() -> later.parse(token)).isInstanceOf(ExpiredJwtException.class);
    }

    @Test
    void loadsPkcs8PemAndKeepsAStableKid() throws Exception {
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + java.util.Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8)).encodeToString(KEY.privateKey().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
        RsaSigningKey loaded = RsaSigningKey.fromPemOrEphemeral(pem);
        assertThat(loaded.kid()).isEqualTo(KEY.kid());
        assertThat(RsaSigningKey.fromPemOrEphemeral(pem.replace("\n", "\\n")).kid()).isEqualTo(KEY.kid());   // env-var form
    }
}
