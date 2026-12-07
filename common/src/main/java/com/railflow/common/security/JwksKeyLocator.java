package com.railflow.common.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.JwsHeader;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.LocatorAdapter;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.Key;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Resolves the verification key for a token from auth-service's JWKS endpoint, by {@code kid}.
 *
 * <ul>
 *   <li>Keys are cached in memory, so the hot path never leaves the process.</li>
 *   <li>An unknown {@code kid} (key rotation) triggers a re-fetch, at most once per {@code minRefreshInterval},
 *       so a flood of forged tokens with random kids cannot turn into a flood of requests to auth-service.</li>
 *   <li>Only RSA keys meant for signatures are accepted; the parser additionally pins RS256, which rules out
 *       algorithm-confusion attacks ({@code alg: none}, HS256 signed with the public key).</li>
 * </ul>
 */
public class JwksKeyLocator extends LocatorAdapter<Key> {

    private static final Logger log = LoggerFactory.getLogger(JwksKeyLocator.class);

    private final URI jwksUri;
    private final Duration minRefreshInterval;
    private final Clock clock;
    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ReentrantLock refreshLock = new ReentrantLock();
    private volatile Map<String, PublicKey> keys = Map.of();
    private volatile Instant lastRefresh = Instant.EPOCH;

    public JwksKeyLocator(URI jwksUri, Duration minRefreshInterval, Clock clock) {
        this.jwksUri = jwksUri;
        this.minRefreshInterval = minRefreshInterval;
        this.clock = clock;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    }

    @Override
    protected Key locate(JwsHeader header) {
        String kid = header.getKeyId();
        if (kid == null) {
            throw new JwtException("Token has no key id");
        }
        PublicKey key = keys.get(kid);
        if (key == null) {
            refresh(false);
            key = keys.get(kid);
        }
        if (key == null) {
            throw new JwtException("Unknown signing key id");
        }
        return key;
    }

    /**
     * Warms the cache off the request path (retrying every 5 s until auth-service answers) and re-fetches
     * periodically, so the reactive gateway practically never blocks an event-loop thread on a fetch.
     */
    public void startBackgroundRefresh(Duration period) {
        var exec = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "jwks-refresh");
            t.setDaemon(true);
            return t;
        });
        exec.scheduleWithFixedDelay(() -> {
            if (keys.isEmpty() || lastRefresh.plus(period).isBefore(clock.instant())) {
                refresh(true);
            }
        }, 0, 5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Fetches the JWKS, unless the last fetch was too recent (and {@code force} is false). */
    public void refresh(boolean force) {
        refreshLock.lock();
        try {
            Instant now = clock.instant();
            if (!force && lastRefresh.plus(minRefreshInterval).isAfter(now)) {
                return;
            }
            lastRefresh = now;
            HttpResponse<String> res = http.send(HttpRequest.newBuilder(jwksUri).timeout(Duration.ofSeconds(3)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                log.warn("JWKS fetch from {} returned HTTP {}", jwksUri, res.statusCode());
                return;
            }
            keys = parse(res.body());
            log.info("Loaded {} signing key(s) from {}", keys.size(), jwksUri);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("JWKS fetch from {} failed: {}", jwksUri, e.toString());
        } finally {
            refreshLock.unlock();
        }
    }

    Map<String, PublicKey> parse(String json) throws Exception {
        Map<String, PublicKey> out = new HashMap<>();
        KeyFactory kf = KeyFactory.getInstance("RSA");
        Base64.Decoder dec = Base64.getUrlDecoder();
        for (JsonNode k : mapper.readTree(json).path("keys")) {
            if (!"RSA".equals(k.path("kty").asText()) || (k.has("use") && !"sig".equals(k.path("use").asText()))) {
                continue;
            }
            BigInteger n = new BigInteger(1, dec.decode(k.path("n").asText()));
            BigInteger e = new BigInteger(1, dec.decode(k.path("e").asText()));
            out.put(k.path("kid").asText(), kf.generatePublic(new RSAPublicKeySpec(n, e)));
        }
        return Map.copyOf(out);
    }
}
