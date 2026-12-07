package com.railflow.auth.web;

import com.railflow.auth.dto.AuthDtos.*;
import com.railflow.auth.audit.ClientInfo;
import com.railflow.auth.config.AuthProperties;
import com.railflow.auth.service.AuthService;
import com.railflow.common.security.RsaSigningKey;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import com.railflow.common.security.AuthUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Authentication")
@RestController
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final AuthProperties props;
    private final RsaSigningKey signingKey;

    private ClientInfo client(HttpServletRequest req) {
        return ClientInfo.from(req, props.trustedProxyHops());
    }

    @Operation(summary = "Public keys for verifying access tokens (RFC 7517 JWK Set)")
    @GetMapping("/.well-known/jwks.json")
    public ResponseEntity<Map<String, Object>> jwks() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ofMinutes(5)).cachePublic())
                .body(signingKey.jwks());
    }

    @Operation(summary = "Register a new passenger account")
    @PostMapping("/api/auth/register")
    @ResponseStatus(HttpStatus.CREATED)
    public TokenResponse register(@Valid @RequestBody RegisterRequest request, HttpServletRequest http) {
        return authService.register(request, client(http));
    }

    @Operation(summary = "Log in with email and password")
    @PostMapping("/api/auth/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        return authService.login(request, client(http));
    }

    @Operation(summary = "Rotate a refresh token for a new token pair")
    @PostMapping("/api/auth/refresh")
    public TokenResponse refresh(@Valid @RequestBody RefreshRequest request, HttpServletRequest http) {
        return authService.refresh(request, client(http));
    }

    @Operation(summary = "Revoke the session behind a refresh token")
    @PostMapping("/api/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@Valid @RequestBody RefreshRequest request, HttpServletRequest http) {
        authService.logout(request, client(http));
    }

    @Operation(summary = "Current user profile")
    @GetMapping("/api/auth/me")
    public UserResponse me(@AuthenticationPrincipal AuthUser user) {
        return authService.me(user.userId());
    }
}
