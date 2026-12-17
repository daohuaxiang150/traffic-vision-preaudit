package com.zhengshen.config;

import com.zhengshen.common.util.ClientIpResolver;
import jakarta.annotation.PostConstruct;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Component
public class StartupSecretValidator {

    private static final Set<String> DEFAULT_JWT_OR_TICKET_SECRETS = Set.of(
            "zhengshen-dev-only-jwt-secret-key-must-be-at-least-48-chars-2026",
            "zhengshen-dev-only-media-ticket-secret-key-at-least-48-chars-2026"
    );
    private static final String DEFAULT_MYSQL_PASSWORD = "zhengshen_dev_mysql_2026";
    private static final String DEFAULT_REDIS_PASSWORD = "zhengshen_dev_valkey_2026";
    private static final String DEFAULT_RUSTFS_ACCESS_KEY = "dev-only-access-key";
    private static final String DEFAULT_RUSTFS_SECRET_KEY = "dev-only-secret-key";

    private final ZhengshenProperties properties;
    private final Environment environment;

    public StartupSecretValidator(ZhengshenProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @PostConstruct
    public void initializeAndValidate() {
        ClientIpResolver.configureTrustedProxies(properties.getSecurity().getTrustedProxies());
        validate();
    }

    public void validate() {
        boolean prodActive = Arrays.stream(environment.getActiveProfiles())
                .anyMatch(profile -> "prod".equalsIgnoreCase(profile));
        if (!prodActive && properties.getSecurity().isAllowDefaultSecrets()) {
            return;
        }

        List<String> violations = new ArrayList<>();
        String jwtSecret = properties.getJwt().getSecret();
        String mediaTicketSecret = properties.getMediaTicket().getSecret();
        String datasourcePassword = environment.getProperty("spring.datasource.password", "");
        String redisPassword = environment.getProperty("spring.data.redis.password", "");

        if (isInvalidSecret(jwtSecret)) {
            violations.add("zhengshen.jwt.secret");
        }
        if (isInvalidSecret(mediaTicketSecret)) {
            violations.add("zhengshen.media-ticket.secret");
        }
        if (jwtSecret != null && !jwtSecret.isBlank() && jwtSecret.equals(mediaTicketSecret)) {
            violations.add("zhengshen.media-ticket.secret must differ from zhengshen.jwt.secret");
        }
        if (datasourcePassword.isBlank() || DEFAULT_MYSQL_PASSWORD.equals(datasourcePassword)) {
            violations.add("spring.datasource.password");
        }
        if (redisPassword.isBlank() || DEFAULT_REDIS_PASSWORD.equals(redisPassword)) {
            violations.add("spring.data.redis.password");
        }
        if ("rustfs".equalsIgnoreCase(properties.getStorage().getType())) {
            String accessKey = properties.getStorage().getRustfsAccessKey();
            String secretKey = properties.getStorage().getRustfsSecretKey();
            if (accessKey == null || accessKey.isBlank() || DEFAULT_RUSTFS_ACCESS_KEY.equals(accessKey)) {
                violations.add("zhengshen.storage.rustfs-access-key");
            }
            if (secretKey == null || secretKey.isBlank() || DEFAULT_RUSTFS_SECRET_KEY.equals(secretKey)) {
                violations.add("zhengshen.storage.rustfs-secret-key");
            }
        }

        if (!violations.isEmpty()) {
            throw new IllegalStateException(
                    "Refusing to start with insecure or default secrets in strict mode: "
                            + String.join(", ", violations)
            );
        }
    }

    private boolean isInvalidSecret(String value) {
        if (value == null || value.isBlank()) {
            return true;
        }
        if (value.getBytes(StandardCharsets.UTF_8).length < 32) {
            return true;
        }
        if (DEFAULT_JWT_OR_TICKET_SECRETS.contains(value)) {
            return true;
        }
        return value.toLowerCase(Locale.ROOT).contains("dev-only");
    }
}
