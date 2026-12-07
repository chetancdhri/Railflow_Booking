package com.railflow.auth.service;

import com.railflow.auth.audit.AuditEvent;
import com.railflow.auth.audit.AuditService;
import com.railflow.auth.audit.ClientInfo;
import com.railflow.auth.config.AuthProperties;
import com.railflow.auth.domain.RefreshToken;
import com.railflow.auth.domain.Role;
import com.railflow.auth.domain.User;
import com.railflow.auth.dto.AuthDtos.*;
import com.railflow.auth.repository.RefreshTokenRepository;
import com.railflow.auth.repository.UserRepository;
import com.railflow.common.security.JwtProperties;
import com.railflow.common.security.JwtTokenProvider;
import com.railflow.common.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private static final SecureRandom RANDOM = new SecureRandom();
    /** Constant hash used to equalise timing when the email does not exist (prevents user enumeration). */
    private static final String DUMMY_HASH = "$2a$10$7EqJtq98hPqEX7fNZaFWoOhi5BWX4Z3pOy3JzqHn0b9N6Ckf1uLyK";

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwt;
    private final JwtProperties jwtProperties;
    private final Clock clock;
    private final LoginAttemptService attempts;
    private final AuditService audit;
    private final AuthProperties authProperties;

    @Transactional
    public TokenResponse register(RegisterRequest req, ClientInfo client) {
        String email = req.email().toLowerCase().trim();
        if (users.existsByEmail(email)) {
            throw ApiException.conflict("EMAIL_TAKEN", "An account with this email already exists");
        }
        User user = users.save(User.create(email, passwordEncoder.encode(req.password()), req.fullName(),
                req.phone(), Role.USER));
        log.info("Registered user {}", user.getId());
        audit.record(AuditEvent.REGISTERED, user.getId(), email, client, null);
        return issueTokens(user, UUID.randomUUID());
    }

    /**
     * Password login with brute-force lockout: {@code maxFailedLogins} consecutive failures lock the account for
     * {@code lockoutDuration}. BCrypt always runs (even for unknown or locked accounts) so response timing does
     * not reveal which case applied. The failure counter and audit row commit even though we throw.
     */
    @Transactional(noRollbackFor = ApiException.class)
    public TokenResponse login(LoginRequest req, ClientInfo client) {
        String email = req.email().toLowerCase().trim();
        Instant now = clock.instant();
        User user = users.findByEmail(email).orElse(null);
        String hash = user != null ? user.getPasswordHash() : DUMMY_HASH;
        boolean matches = passwordEncoder.matches(req.password(), hash);

        if (user != null && user.getLockedUntil() != null && user.getLockedUntil().isAfter(now)) {
            audit.record(AuditEvent.LOGIN_BLOCKED_LOCKED, user.getId(), email, client, null);
            throw new ApiException(HttpStatus.LOCKED, "ACCOUNT_LOCKED",
                    "Too many failed attempts. Try again after " + user.getLockedUntil());
        }
        if (user == null || !matches) {
            if (user != null) {
                boolean locked = attempts.recordFailure(user.getId(), authProperties.maxFailedLogins(),
                        now.plus(authProperties.lockoutDuration()));
                audit.record(AuditEvent.LOGIN_FAILED, user.getId(), email, client, "bad password");
                if (locked) {
                    audit.record(AuditEvent.ACCOUNT_LOCKED, user.getId(), email, client,
                            "locked for " + authProperties.lockoutDuration());
                }
            } else {
                audit.record(AuditEvent.LOGIN_FAILED, null, email, client, "unknown email");
            }
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid email or password");
        }
        if (!user.isEnabled()) {
            audit.record(AuditEvent.LOGIN_BLOCKED_DISABLED, user.getId(), email, client, null);
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid email or password");
        }
        if (user.getFailedAttempts() > 0 || user.getLockedUntil() != null) {
            attempts.reset(user.getId());
        }
        audit.record(AuditEvent.LOGIN_SUCCEEDED, user.getId(), email, client, null);
        return issueTokens(user, UUID.randomUUID());
    }

    /** Refresh-token rotation with reuse detection. */
    @Transactional(noRollbackFor = ApiException.class)
    public TokenResponse refresh(RefreshRequest req, ClientInfo client) {
        Instant now = clock.instant();
        RefreshToken token = refreshTokens.findByTokenHash(sha256(req.refreshToken()))
                .orElseThrow(() -> invalidRefresh());
        if (token.isRevoked()) {
            // A rotated token was presented again: assume theft and kill the whole session family.
            int revoked = refreshTokens.revokeFamily(token.getFamilyId());
            log.warn("Refresh token reuse detected for user {} - revoked {} tokens", token.getUserId(), revoked);
            audit.record(AuditEvent.REFRESH_TOKEN_REUSED, token.getUserId(), null, client,
                    "family " + token.getFamilyId() + " revoked (" + revoked + " tokens)");
            throw invalidRefresh();
        }
        if (!token.isActive(now)) {
            throw invalidRefresh();
        }
        token.setRevoked(true);
        User user = users.findById(token.getUserId()).filter(User::isEnabled).orElseThrow(this::invalidRefresh);
        audit.record(AuditEvent.TOKEN_REFRESHED, user.getId(), user.getEmail(), client, null);
        return issueTokens(user, token.getFamilyId());
    }

    @Transactional
    public void logout(RefreshRequest req, ClientInfo client) {
        refreshTokens.findByTokenHash(sha256(req.refreshToken())).ifPresent(t -> {
            refreshTokens.revokeFamily(t.getFamilyId());
            audit.record(AuditEvent.LOGGED_OUT, t.getUserId(), null, client, null);
        });
    }

    @Transactional(readOnly = true)
    public UserResponse me(UUID userId) {
        return users.findById(userId).map(AuthService::toResponse).orElseThrow(() -> ApiException.notFound("User"));
    }

    private TokenResponse issueTokens(User user, UUID familyId) {
        String access = jwt.generateAccessToken(user.getId(), user.getEmail(), roles(user));
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String refresh = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

        RefreshToken rt = new RefreshToken();
        rt.setId(UUID.randomUUID());
        rt.setUserId(user.getId());
        rt.setFamilyId(familyId);
        rt.setTokenHash(sha256(refresh));
        rt.setExpiresAt(clock.instant().plus(jwtProperties.getRefreshTokenTtl()));
        refreshTokens.save(rt);

        return new TokenResponse(access, refresh, "Bearer", jwt.accessTokenTtlSeconds(), toResponse(user));
    }

    static List<String> roles(User user) {
        return user.getRole() == Role.ADMIN ? List.of("USER", "ADMIN") : List.of("USER");
    }

    public static UserResponse toResponse(User u) {
        return new UserResponse(u.getId(), u.getEmail(), u.getFullName(), u.getPhone(), u.getRole().name(),
                u.getCreatedAt(), u.isEnabled(), u.getLockedUntil());
    }

    private ApiException invalidRefresh() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN", "Refresh token is invalid or expired");
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
