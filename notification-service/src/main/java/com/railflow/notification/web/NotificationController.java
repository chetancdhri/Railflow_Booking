package com.railflow.notification.web;

import com.railflow.common.security.AuthUser;
import com.railflow.common.web.ApiException;
import com.railflow.notification.domain.Notification;
import com.railflow.notification.repository.NotificationRepository;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Notifications")
@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationRepository notifications;

    @GetMapping
    public Page<Notification> mine(@AuthenticationPrincipal AuthUser user,
                                   @RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "20") int size) {
        return notifications.findByUserIdOrderByCreatedAtDesc(user.userId(), PageRequest.of(page, Math.min(size, 50)));
    }

    @GetMapping("/unread-count")
    public Map<String, Long> unread(@AuthenticationPrincipal AuthUser user) {
        return Map.of("unread", notifications.countByUserIdAndReadAtIsNull(user.userId()));
    }

    @PostMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void markRead(@AuthenticationPrincipal AuthUser user, @PathVariable UUID id) {
        Notification n = notifications.findById(id).filter(x -> x.getUserId().equals(user.userId()))
                .orElseThrow(() -> ApiException.notFound("Notification"));
        if (n.getReadAt() == null) {
            n.setReadAt(Instant.now());
        }
    }
}
