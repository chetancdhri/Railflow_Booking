package com.railflow.gateway.filter;

import java.util.List;
import org.springframework.http.HttpMethod;
import org.springframework.util.AntPathMatcher;

/** Endpoints reachable without an access token. Everything else requires a valid JWT at the edge. */
public final class PublicRoutes {

    private record Rule(HttpMethod method, String pattern) {
    }

    private static final AntPathMatcher MATCHER = new AntPathMatcher();
    private static final List<Rule> RULES = List.of(
            new Rule(HttpMethod.POST, "/api/auth/register"),
            new Rule(HttpMethod.POST, "/api/auth/login"),
            new Rule(HttpMethod.POST, "/api/auth/refresh"),
            new Rule(HttpMethod.POST, "/api/auth/logout"),
            new Rule(HttpMethod.GET, "/api/trains/**"),
            new Rule(HttpMethod.GET, "/api/stations/**"),
            new Rule(HttpMethod.GET, "/api/stations"),
            new Rule(HttpMethod.GET, "/api/availability/**"),
            new Rule(HttpMethod.POST, "/api/payments/webhook"),
            new Rule(HttpMethod.GET, "/.well-known/jwks.json"),
            new Rule(HttpMethod.GET, "/actuator/health/**"),
            new Rule(HttpMethod.GET, "/actuator/health"),
            new Rule(HttpMethod.GET, "/fallback/**"),
            new Rule(HttpMethod.OPTIONS, "/**"));

    private PublicRoutes() {
    }

    public static boolean isPublic(HttpMethod method, String path) {
        return RULES.stream().anyMatch(r -> r.method().equals(method) && MATCHER.match(r.pattern(), path));
    }
}
