package com.railflow.common.security;

import java.util.Set;
import java.util.UUID;

/** Authenticated principal extracted from a validated JWT. */
public record AuthUser(UUID userId, String email, Set<String> roles) {

    public static final String ROLE_ADMIN = "ADMIN";
    public static final String ROLE_USER = "USER";

    public boolean isAdmin() {
        return roles != null && roles.contains(ROLE_ADMIN);
    }
}
