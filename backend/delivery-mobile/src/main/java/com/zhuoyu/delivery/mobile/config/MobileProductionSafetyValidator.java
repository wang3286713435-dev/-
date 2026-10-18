package com.zhuoyu.delivery.mobile.config;

import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import com.zhuoyu.delivery.mobile.auth.MobileSessionProperties;
import jakarta.annotation.PostConstruct;
import java.time.Duration;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
public class MobileProductionSafetyValidator {

    private static final Duration MIN_ACCESS_TTL = Duration.ofMinutes(5);
    private static final Duration MAX_ACCESS_TTL = Duration.ofMinutes(30);
    private static final Duration MIN_REFRESH_TTL = Duration.ofDays(1);
    private static final Duration MAX_REFRESH_TTL = Duration.ofDays(90);
    private static final Set<String> DEFAULT_JWT_SECRETS = Set.of(
        "delivery-platform-phase1-secret-key-change-me-2026",
        "change-me"
    );
    private final Environment environment;
    private final MobileFeatureProperties features;
    private final MobileSessionProperties sessions;
    private final CollaborationIdentityProperties identity;
    private final String jwtSecret;
    private final String databasePassword;
    private final boolean minioEnabled;
    private final String minioAccessKey;
    private final String minioSecretKey;

    public MobileProductionSafetyValidator(
        Environment environment,
        MobileFeatureProperties features,
        MobileSessionProperties sessions,
        CollaborationIdentityProperties identity,
        @Value("${delivery.security.jwt.secret:}") String jwtSecret,
        @Value("${spring.datasource.password:}") String databasePassword,
        @Value("${delivery.storage.minio.enabled:false}") boolean minioEnabled,
        @Value("${delivery.storage.minio.access-key:}") String minioAccessKey,
        @Value("${delivery.storage.minio.secret-key:}") String minioSecretKey
    ) {
        this.environment = environment;
        this.features = features;
        this.sessions = sessions;
        this.identity = identity;
        this.jwtSecret = jwtSecret;
        this.databasePassword = databasePassword;
        this.minioEnabled = minioEnabled;
        this.minioAccessKey = minioAccessKey;
        this.minioSecretKey = minioSecretKey;
    }

    @PostConstruct
    void validate() {
        boolean production = environment.acceptsProfiles(Profiles.of("prod", "production", "preprod"));
        if (production && features.getDevelopmentPasswordLogin().isEnabled()) {
            throw new IllegalStateException(
                "delivery.mobile.development-password-login.enabled must be false in production");
        }
        if (!features.isEnabled() && (
            features.getDevelopmentPasswordLogin().isEnabled()
                || features.getRegistration().isEnabled()
                || features.getUpload().isEnabled()
                || features.getViewer().isEnabled()
        )) {
            throw new IllegalStateException(
                "delivery.mobile.enabled must be true before enabling development password login, registration, upload, or viewer");
        }
        if (!features.isEnabled() || !production) {
            return;
        }

        requireDurationInRange(
            sessions.getAccessTokenTtl(), MIN_ACCESS_TTL, MAX_ACCESS_TTL,
            "delivery.mobile.session.access-token-ttl"
        );
        requireDurationInRange(
            sessions.getRefreshTokenTtl(), MIN_REFRESH_TTL, MAX_REFRESH_TTL,
            "delivery.mobile.session.refresh-token-ttl"
        );
        requireText(identity.getWechat().getAppId(), "delivery.collaboration.identity.wechat.app-id");
        requireText(identity.getWechat().getAppSecret(), "delivery.collaboration.identity.wechat.app-secret");
        if (!hasLength(identity.getSubjectPepper(), 32)) {
            throw new IllegalStateException(
                "delivery.collaboration.identity.subject-pepper must contain at least 32 characters in production");
        }
        if (!hasLength(jwtSecret, 32) || DEFAULT_JWT_SECRETS.contains(jwtSecret.trim())) {
            throw new IllegalStateException(
                "delivery.security.jwt.secret must be a non-default secret of at least 32 characters in production");
        }
        if (!hasLength(databasePassword, 12) || "delivery123".equals(databasePassword.trim())) {
            throw new IllegalStateException(
                "spring.datasource.password must be a non-default secret of at least 12 characters in production");
        }
        if (!minioEnabled) {
            throw new IllegalStateException("delivery.storage.minio.enabled must be true for mobile avatar storage");
        }
        if (!hasLength(minioAccessKey, 8) || "minioadmin".equals(minioAccessKey.trim())) {
            throw new IllegalStateException("delivery.storage.minio.access-key must not use the default credential");
        }
        if (!hasLength(minioSecretKey, 16) || "minioadmin123".equals(minioSecretKey.trim())) {
            throw new IllegalStateException("delivery.storage.minio.secret-key must not use the default credential");
        }
    }

    private void requireDurationInRange(Duration value, Duration minimum, Duration maximum, String property) {
        if (value == null || value.compareTo(minimum) < 0 || value.compareTo(maximum) > 0) {
            throw new IllegalStateException(property + " must be between " + minimum + " and " + maximum);
        }
    }

    private void requireText(String value, String property) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(property + " must be configured in production");
        }
    }

    private boolean hasLength(String value, int minimum) {
        return value != null && value.trim().length() >= minimum;
    }
}
