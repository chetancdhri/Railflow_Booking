package com.railflow.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.railflow.auth.domain.RefreshToken;
import com.railflow.auth.domain.Role;
import com.railflow.auth.domain.User;
import com.railflow.auth.dto.AuthDtos.*;
import com.railflow.auth.repository.RefreshTokenRepository;
import com.railflow.auth.repository.UserRepository;
import com.railflow.common.security.JwtProperties;
import com.railflow.common.security.JwtTokenProvider;
import com.railflow.common.security.RsaSigningKey;
import com.railflow.auth.audit.AuditEvent;
import com.railflow.auth.audit.AuditService;
import com.railflow.auth.audit.ClientInfo;
import com.railflow.auth.config.AuthProperties;
import com.railflow.common.web.ApiException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class AuthServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final RefreshTokenRepository tokens = mock(RefreshTokenRepository.class);
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC);
    private final LoginAttemptService attempts = mock(LoginAttemptService.class);
    private final AuditService audit = mock(AuditService.class);
    private final ClientInfo client = new ClientInfo("203.0.113.7", "junit");
    private AuthService service;

    @BeforeEach
    void setUp() {
        JwtProperties props = new JwtProperties();
        service = new AuthService(users, tokens, encoder,
                JwtTokenProvider.forIssuer(props, RsaSigningKey.fromPemOrEphemeral(null), clock), props, clock,
                attempts, audit, new AuthProperties(5, Duration.ofMinutes(15), 1));
        when(users.save(any())).thenAnswer(i -> i.getArgument(0));
        when(tokens.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void registerRejectsDuplicateEmail() {
        when(users.existsByEmail("a@b.com")).thenReturn(true);
        assertThatThrownBy(() -> service.register(new RegisterRequest("A@b.com", "secret123", "A", null), client))
                .isInstanceOf(ApiException.class).hasMessageContaining("already exists");
    }

    @Test
    void loginIssuesTokensForValidCredentials() {
        User u = User.create("a@b.com", encoder.encode("secret123"), "A", null, Role.USER);
        when(users.findByEmail("a@b.com")).thenReturn(Optional.of(u));

        TokenResponse res = service.login(new LoginRequest("a@b.com", "secret123"), client);

        assertThat(res.accessToken()).isNotBlank();
        assertThat(res.refreshToken()).isNotBlank();
        assertThat(res.user().email()).isEqualTo("a@b.com");
    }

    @Test
    void loginFailsWithWrongPassword() {
        User u = User.create("a@b.com", encoder.encode("secret123"), "A", null, Role.USER);
        when(users.findByEmail("a@b.com")).thenReturn(Optional.of(u));
        assertThatThrownBy(() -> service.login(new LoginRequest("a@b.com", "wrong999"), client))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void reusingRotatedRefreshTokenRevokesFamily() {
        RefreshToken rt = new RefreshToken();
        rt.setId(UUID.randomUUID());
        rt.setFamilyId(UUID.randomUUID());
        rt.setUserId(UUID.randomUUID());
        rt.setRevoked(true);
        rt.setExpiresAt(clock.instant().plus(Duration.ofDays(1)));
        when(tokens.findByTokenHash(AuthService.sha256("stolen"))).thenReturn(Optional.of(rt));

        assertThatThrownBy(() -> service.refresh(new RefreshRequest("stolen"), client)).isInstanceOf(ApiException.class);
        verify(tokens).revokeFamily(rt.getFamilyId());
    }

    @Test
    void refreshRotatesToken() {
        User u = User.create("a@b.com", "h", "A", null, Role.ADMIN);
        RefreshToken rt = new RefreshToken();
        rt.setId(UUID.randomUUID());
        rt.setFamilyId(UUID.randomUUID());
        rt.setUserId(u.getId());
        rt.setExpiresAt(clock.instant().plus(Duration.ofDays(1)));
        when(tokens.findByTokenHash(AuthService.sha256("good"))).thenReturn(Optional.of(rt));
        when(users.findById(u.getId())).thenReturn(Optional.of(u));

        TokenResponse res = service.refresh(new RefreshRequest("good"), client);

        assertThat(rt.isRevoked()).isTrue();
        assertThat(res.refreshToken()).isNotEqualTo("good");
    }

    @Test
    void failedLoginsAreCountedAndAuditedAndTheFifthLocksTheAccount() {
        User u = User.create("a@b.com", encoder.encode("secret123"), "A", null, Role.USER);
        when(users.findByEmail("a@b.com")).thenReturn(Optional.of(u));
        when(attempts.recordFailure(eq(u.getId()), eq(5), any())).thenReturn(true);

        assertThatThrownBy(() -> service.login(new LoginRequest("a@b.com", "wrong999"), client))
                .isInstanceOf(ApiException.class).hasMessageContaining("Invalid email or password");

        verify(attempts).recordFailure(u.getId(), 5, clock.instant().plus(Duration.ofMinutes(15)));
        verify(audit).record(AuditEvent.LOGIN_FAILED, u.getId(), "a@b.com", client, "bad password");
        verify(audit).record(eq(AuditEvent.ACCOUNT_LOCKED), eq(u.getId()), eq("a@b.com"), eq(client), anyString());
    }

    @Test
    void lockedAccountRejectsEvenTheCorrectPassword() {
        User u = User.create("a@b.com", encoder.encode("secret123"), "A", null, Role.USER);
        u.setLockedUntil(clock.instant().plusSeconds(600));
        when(users.findByEmail("a@b.com")).thenReturn(Optional.of(u));

        assertThatThrownBy(() -> service.login(new LoginRequest("a@b.com", "secret123"), client))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("ACCOUNT_LOCKED"));
        verify(audit).record(AuditEvent.LOGIN_BLOCKED_LOCKED, u.getId(), "a@b.com", client, null);
        verifyNoInteractions(tokens);
    }

    @Test
    void successfulLoginAfterExpiredLockResetsTheCounter() {
        User u = User.create("a@b.com", encoder.encode("secret123"), "A", null, Role.USER);
        u.setLockedUntil(clock.instant().minusSeconds(1));
        u.setFailedAttempts(2);
        when(users.findByEmail("a@b.com")).thenReturn(Optional.of(u));

        service.login(new LoginRequest("a@b.com", "secret123"), client);

        verify(attempts).reset(u.getId());
        verify(audit).record(AuditEvent.LOGIN_SUCCEEDED, u.getId(), "a@b.com", client, null);
    }

    @Test
    void unknownEmailIsAuditedWithoutTouchingCounters() {
        when(users.findByEmail("nobody@b.com")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.login(new LoginRequest("nobody@b.com", "whatever1"), client))
                .isInstanceOf(ApiException.class);
        verify(audit).record(AuditEvent.LOGIN_FAILED, null, "nobody@b.com", client, "unknown email");
        verifyNoInteractions(attempts);
    }
}
