package com.railflow.auth.config;

import com.railflow.auth.domain.Role;
import com.railflow.auth.domain.User;
import com.railflow.auth.repository.UserRepository;
import java.time.Clock;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@Slf4j
@Configuration
@org.springframework.boot.context.properties.EnableConfigurationProperties(AuthProperties.class)
public class AuthConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(10);
    }

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    /** Bootstraps the first admin from environment variables (never from a hard-coded seed). */
    @Bean
    public ApplicationRunner adminBootstrap(UserRepository users, PasswordEncoder encoder,
                                            @Value("${railflow.admin.email:}") String email,
                                            @Value("${railflow.admin.password:}") String password) {
        return args -> {
            if (email.isBlank() || password.isBlank() || users.existsByEmail(email.toLowerCase())) {
                return;
            }
            users.save(User.create(email, encoder.encode(password), "RailFlow Admin", null, Role.ADMIN));
            log.info("Bootstrapped admin account {}", email);
        };
    }
}
