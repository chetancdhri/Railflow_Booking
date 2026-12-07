package com.railflow.auth.web;

import com.railflow.auth.dto.AuthDtos.UserResponse;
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
@RequestMapping("/api/auth/admin/users")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminUserController {

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;

    @GetMapping
    public Page<UserResponse> list(@RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "20") int size) {
        return users.findAll(PageRequest.of(page, Math.min(size, 100), Sort.by(Sort.Direction.DESC, "createdAt")))
                .map(AuthService::toResponse);
    }

    @PostMapping("/{id}/disable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void disable(@PathVariable UUID id) {
        var user = users.findById(id).orElseThrow(() -> ApiException.notFound("User"));
        user.setEnabled(false);
        refreshTokens.revokeAllForUser(id);
    }
}
