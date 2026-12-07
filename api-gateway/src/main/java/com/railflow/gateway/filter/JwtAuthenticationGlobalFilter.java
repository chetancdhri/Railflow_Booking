package com.railflow.gateway.filter;

import com.railflow.common.security.AuthUser;
import com.railflow.common.security.JwtTokenProvider;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Edge authentication: rejects unauthenticated traffic before it consumes any downstream capacity, strips
 * client-supplied identity headers (anti-spoofing) and forwards the verified identity for logging/auditing.
 * Downstream services still validate the JWT themselves (defence in depth).
 */
@Component
public class JwtAuthenticationGlobalFilter implements GlobalFilter, Ordered {

    public static final String USER_ID = "X-User-Id";
    public static final String USER_ROLES = "X-User-Roles";
    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationGlobalFilter.class);

    private final JwtTokenProvider tokens;

    public JwtAuthenticationGlobalFilter(JwtTokenProvider tokens) {
        this.tokens = tokens;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getPath().value();
        String header = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);

        AuthUser user = null;
        if (header != null && header.startsWith("Bearer ")) {
            try {
                user = tokens.parse(header.substring(7));
            } catch (Exception e) {
                log.debug("Invalid token on {}: {}", path, e.getMessage());
                return reject(exchange, HttpStatus.UNAUTHORIZED, "Invalid or expired access token");
            }
        }
        if (user == null && !PublicRoutes.isPublic(request.getMethod(), path)) {
            return reject(exchange, HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        if (path.startsWith("/api/admin/") && (user == null || !user.isAdmin())) {
            return reject(exchange, HttpStatus.FORBIDDEN, "Admin role required");
        }

        final AuthUser verified = user;
        ServerHttpRequest mutated = request.mutate().headers(h -> {
            h.remove(USER_ID);
            h.remove(USER_ROLES);
            if (verified != null) {
                h.set(USER_ID, verified.userId().toString());
                h.set(USER_ROLES, String.join(",", verified.roles()));
            }
        }).build();
        return chain.filter(exchange.mutate().request(mutated).build());
    }

    private Mono<Void> reject(ServerWebExchange exchange, HttpStatus status, String message) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"status\":" + status.value() + ",\"code\":\"" + status.name() + "\",\"message\":\"" + message
                + "\",\"path\":\"" + exchange.getRequest().getPath().value().replace("\"", "") + "\"}";
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8))));
    }

    @Override
    public int getOrder() {
        return -100;
    }
}
