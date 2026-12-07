package com.railflow.auth.web;

import com.railflow.auth.audit.AuditEvent;
import com.railflow.auth.audit.AuditService;
import com.railflow.auth.audit.ClientInfo;
import com.railflow.auth.config.AuthProperties;
import com.railflow.auth.dto.AuthDtos.UserResponse;
import com.railflow.auth.service.LoginAttemptService;
import com.railflow.common.security.AuthUser;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import com.railflow.auth.repository.RefreshTokenRepository;
import com.railflow.auth.repository.UserRepository;
import com.railflow.auth.service.AuthService;
import com.railflow.common.web.ApiException;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Admin - Users")
@RestController
@RequestMapping("/api/auth/admin")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminUserController {

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final LoginAttemptService attempts;
    private final AuditService audit;
    private final AuthProperties props;

    @GetMapping("/users")
    public Page<UserResponse> list(@RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "20") int size) {
        return users.findAll(PageRequest.of(page, Math.min(size, 100), Sort.by(Sort.Direction.DESC, "createdAt")))
                .map(AuthService::toResponse);
    }

    @PostMapping("/users/{id}/disable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void disable(@PathVariable UUID id, @AuthenticationPrincipal AuthUser admin, HttpServletRequest http) {
        var user = users.findById(id).orElseThrow(() -> ApiException.notFound("User"));
        user.setEnabled(false);
        refreshTokens.revokeAllForUser(id);
        audit.record(AuditEvent.USER_DISABLED, id, user.getEmail(), ClientInfo.from(http, props.trustedProxyHops()),
                "by admin " + admin.userId());
    }

    @PostMapping("/users/{id}/unlock")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void unlock(@PathVariable UUID id, @AuthenticationPrincipal AuthUser admin, HttpServletRequest http) {
        var user = users.findById(id).orElseThrow(() -> ApiException.notFound("User"));
        attempts.reset(id);
        audit.record(AuditEvent.USER_UNLOCKED, id, user.getEmail(), ClientInfo.from(http, props.trustedProxyHops()),
                "by admin " + admin.userId());
    }

    @GetMapping("/audit")
    public List<AuditService.AuditEntry> audit(@RequestParam(required = false) UUID userId,
                                               @RequestParam(required = false) String email,
                                               @RequestParam(required = false) AuditEvent event,
                                               @RequestParam(defaultValue = "0") int page,
                                               @RequestParam(defaultValue = "50") int size) {
        int limit = Math.min(Math.max(size, 1), 200);
        return audit.search(userId, email, event, limit, Math.max(page, 0) * limit);
    }
}
