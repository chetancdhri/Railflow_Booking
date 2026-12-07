package com.railflow.auth.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.railflow.common.security.JwksKeyLocator;
import com.railflow.common.security.JwtProperties;
import com.railflow.common.security.JwtTokenProvider;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Real HTTP + real PostgreSQL: JWKS verification, lockout under parallel guessing, append-only audit. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuthSecurityIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper();

    private RestClient http() {
        return RestClient.builder().baseUrl("http://localhost:" + port)
                .defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE).build();
    }

    private int status(Runnable call) {
        try {
            call.run();
            return 200;
        } catch (HttpStatusCodeException e) {
            return e.getStatusCode().value();
        }
    }

    @Test
    void tokensVerifyAgainstThePublishedJwks() throws Exception {
        String body = http().post().uri("/api/auth/register")
                .body("{\"email\":\"jwks@test.dev\",\"password\":\"Passw0rd1\",\"fullName\":\"J\"}").retrieve().body(String.class);
        String access = json.readTree(body).path("accessToken").asText();

        JsonNode jwks = json.readTree(http().get().uri("/.well-known/jwks.json").retrieve().body(String.class));
        assertThat(jwks.path("keys").get(0).path("alg").asText()).isEqualTo("RS256");
        assertThat(jwks.path("keys").get(0).has("d")).as("private exponent must never be published").isFalse();

        // what booking-service / the gateway do: verify with nothing but the JWKS URL
        JwtTokenProvider verifier = new JwtTokenProvider(new JwtProperties(),
                new JwksKeyLocator(URI.create("http://localhost:" + port + "/.well-known/jwks.json"), Duration.ofSeconds(30),
                        Clock.systemUTC()), null, Clock.systemUTC());
        assertThat(verifier.parse(access).email()).isEqualTo("jwks@test.dev");
    }

    @Test
    void parallelBadGuessesLockTheAccountAndEverythingIsAudited() throws Exception {
        http().post().uri("/api/auth/register")
                .body("{\"email\":\"victim@test.dev\",\"password\":\"Passw0rd1\",\"fullName\":\"V\"}").retrieve().toBodilessEntity();

        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            int n = i;
            results.add(pool.submit(() -> status(() -> http().post().uri("/api/auth/login")
                    .header("X-Forwarded-For", "198.51.100." + n)
                    .body("{\"email\":\"victim@test.dev\",\"password\":\"guess" + n + "xx\"}").retrieve().toBodilessEntity())));
        }
        for (Future<Integer> f : results) {
            assertThat(f.get(30, TimeUnit.SECONDS)).isIn(401, 423);
        }
        pool.shutdown();

        // the right password no longer works: the account is locked
        int correct = status(() -> http().post().uri("/api/auth/login")
                .body("{\"email\":\"victim@test.dev\",\"password\":\"Passw0rd1\"}").retrieve().toBodilessEntity());
        assertThat(correct).isEqualTo(HttpStatus.LOCKED.value());

        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_audit WHERE email = 'victim@test.dev' AND event = 'ACCOUNT_LOCKED'",
                Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_audit WHERE email = 'victim@test.dev' AND event = 'LOGIN_FAILED'",
                Long.class)).isGreaterThanOrEqualTo(5);
        assertThat(jdbc.queryForList("SELECT DISTINCT ip FROM auth_audit WHERE email = 'victim@test.dev' AND event = 'LOGIN_FAILED'",
                String.class)).allMatch(ip -> ip.startsWith("198.51.100."));

        // history cannot be rewritten through the application's database role
        assertThatThrownBy(() -> jdbc.update("DELETE FROM auth_audit")).hasMessageContaining("append-only");
    }
}
