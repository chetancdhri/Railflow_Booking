package com.railflow.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

class PublicRoutesTest {

    @Test
    void searchAndLoginArePublic() {
        assertThat(PublicRoutes.isPublic(HttpMethod.GET, "/api/trains/search")).isTrue();
        assertThat(PublicRoutes.isPublic(HttpMethod.POST, "/api/auth/login")).isTrue();
        assertThat(PublicRoutes.isPublic(HttpMethod.GET, "/api/availability/runs/1")).isTrue();
    }

    @Test
    void mutationsAndBookingsRequireAuth() {
        assertThat(PublicRoutes.isPublic(HttpMethod.POST, "/api/trains")).isFalse();
        assertThat(PublicRoutes.isPublic(HttpMethod.PATCH, "/api/trains/runs/1/status")).isFalse();
        assertThat(PublicRoutes.isPublic(HttpMethod.POST, "/api/bookings")).isFalse();
        assertThat(PublicRoutes.isPublic(HttpMethod.GET, "/api/admin/analytics/summary")).isFalse();
    }
}
