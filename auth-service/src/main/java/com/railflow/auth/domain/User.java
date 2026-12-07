package com.railflow.auth.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
public class User {

    @Id
    private UUID id;

    @Column(nullable = false, unique = true, length = 254)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    @Column(name = "full_name", nullable = false, length = 120)
    private String fullName;

    @Column(length = 20)
    private String phone;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Role role = Role.USER;

    @Column(nullable = false)
    private boolean enabled = true;

    /** Maintained atomically by LoginAttemptService, never written through JPA. */
    @Column(name = "failed_attempts", insertable = false, updatable = false)
    private int failedAttempts;

    @Column(name = "locked_until", insertable = false, updatable = false)
    private Instant lockedUntil;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Version
    private long version;

    public static User create(String email, String passwordHash, String fullName, String phone, Role role) {
        User u = new User();
        u.id = UUID.randomUUID();
        u.email = email.toLowerCase().trim();
        u.passwordHash = passwordHash;
        u.fullName = fullName;
        u.phone = phone;
        u.role = role;
        return u;
    }
}
