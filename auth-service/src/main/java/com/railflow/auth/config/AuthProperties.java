package com.railflow.auth.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "railflow.auth")
public record AuthProperties(int maxFailedLogins, Duration lockoutDuration, int trustedProxyHops) {

    public AuthProperties {
        maxFailedLogins = maxFailedLogins > 0 ? maxFailedLogins : 5;
        lockoutDuration = lockoutDuration != null ? lockoutDuration : Duration.ofMinutes(15);
        trustedProxyHops = trustedProxyHops > 0 ? trustedProxyHops : 1;
    }
}
