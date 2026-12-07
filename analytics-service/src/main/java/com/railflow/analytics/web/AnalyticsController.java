package com.railflow.analytics.web;

import com.railflow.analytics.service.AnalyticsQueries;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Admin - Analytics")
@Validated
@RestController
@RequestMapping("/api/admin/analytics")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AnalyticsController {

    private final AnalyticsQueries queries;

    @GetMapping("/summary")
    public Map<String, Object> summary(@RequestParam(defaultValue = "30") @Min(1) @Max(365) int days) {
        return queries.summary(days);
    }

    @GetMapping("/daily")
    public List<Map<String, Object>> daily(@RequestParam(defaultValue = "30") @Min(1) @Max(365) int days) {
        return queries.daily(days);
    }

    @GetMapping("/top-routes")
    public List<Map<String, Object>> topRoutes(@RequestParam(defaultValue = "30") @Min(1) @Max(365) int days,
                                               @RequestParam(defaultValue = "10") @Min(1) @Max(50) int limit) {
        return queries.topRoutes(days, limit);
    }

    @GetMapping("/trains")
    public List<Map<String, Object>> trains(@RequestParam(defaultValue = "30") @Min(1) @Max(365) int days) {
        return queries.trains(days);
    }

    @GetMapping("/classes")
    public List<Map<String, Object>> classes(@RequestParam(defaultValue = "30") @Min(1) @Max(365) int days) {
        return queries.classMix(days);
    }
}
