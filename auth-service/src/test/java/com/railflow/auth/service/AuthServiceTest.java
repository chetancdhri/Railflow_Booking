package com.railflow.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.railflow.auth.domain.RefreshToken;
import com.railflow.auth.domain.Role;
import com.railflow.auth.domain.User;
import com.railflow.auth.dto.AuthDtos.*;
import com.railflow.auth.repository.RefreshTokenRepository;
import com.railflow.auth.repository.UserRepository;
import com.railflow.common.security.JwtProperties;
import com.railflow.common.security.JwtTokenProvider;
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
    private AuthService service;

    @BeforeEach
    void setUp() {
        JwtProperties props = new JwtProperties();
        props.setJwtSecret("x".repeat(64));
        service = new AuthService(users, tokens, encoder, new JwtTokenProvider(props, clock), props, clock);
        when(users.save(any())).thenAnswer(i -> i.getArgument(0));
        when(tokens.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void registerRejectsDuplicateEmail() {
        when(users.existsByEmail("a@b.com")).thenReturn(true);
        assertThatThrownBy(() -> service.register(new RegisterRequest("A@b.com", "secret123", "A", null)))
                .isInstanceOf(ApiException.class).hasMessageContaining("already exists");
    }

    @Test
    void loginIssuesTokensForValidCredentials() {
        User u = User.create("a@b.com", encoder.encode("secret123"), "A", null, Role.USER);
        when(users.findByEmail("a@b.com")).thenReturn(Optional.of(u));

        TokenResponse res = service.login(new LoginRequest("a@b.com", "secret123"));

        assertThat(res.accessToken()).isNotBlank();
        assertThat(res.refreshToken()).isNotBlank();
        assertThat(res.user().email()).isEqualTo("a@b.com");
    }

    @Test
    void loginFailsWithWrongPassword() {
        User u = User.create("a@b.com", encoder.encode("secret123"), "A", null, Role.USER);
        when(users.findByEmail("a@b.com")).thenReturn(Optional.of(u));
        assertThatThrownBy(() -> service.login(new LoginRequest("a@b.com", "wrong999")))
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

        assertThatThrownBy(() -> service.refresh(new RefreshRequest("stolen"))).isInstanceOf(ApiException.class);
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

        TokenResponse res = service.refresh(new RefreshRequest("good"));

        assertThat(rt.isRevoked()).isTrue();
        assertThat(res.refreshToken()).isNotEqualTo("good");
    }
}
