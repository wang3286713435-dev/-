package com.zhuoyu.delivery.collaboration.config;

import jakarta.annotation.PostConstruct;
import java.net.URI;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
public final class CollaborationProductionSafetyValidator {

    private final Environment environment;
    private final CollaborationProperties properties;

    public CollaborationProductionSafetyValidator(
        Environment environment,
        CollaborationProperties properties
    ) {
        this.environment = environment;
        this.properties = properties;
    }

    @PostConstruct
    void validate() {
        boolean guarded = environment.acceptsProfiles(
            Profiles.of("prod", "production", "preprod")
        );
        boolean formalProduction = environment.acceptsProfiles(
            Profiles.of("prod", "production")
        );
        validateBrowserTransport(guarded, formalProduction);
        if (guarded && properties.isLegacyWorkspaceHeaderEnabled()) {
            throw new IllegalStateException(
                "delivery.collaboration.legacy-workspace-header-enabled must be false in production"
            );
        }
        if (guarded && properties.isExternalMembersEnabled()) {
            throw new IllegalStateException(
                "delivery.collaboration.external-members-enabled must be false in production"
            );
        }
        if (guarded && properties.isTeamManagementEnabled()) {
            throw new IllegalStateException(
                "delivery.collaboration.team-management-enabled must be false in production"
            );
        }
        if (guarded && properties.isBusinessWritesEnabled()) {
            throw new IllegalStateException(
                "delivery.collaboration.business-writes-enabled must be false in production"
            );
        }
        if (guarded && properties.isViewerEnabled()) {
            throw new IllegalStateException(
                "delivery.collaboration.viewer-enabled must be false in production"
            );
        }
        if (guarded && properties.isModelMutationsEnabled()) {
            throw new IllegalStateException(
                "delivery.collaboration.model-mutations-enabled must be false in production"
            );
        }
        rejectEnabledProperty(guarded, "delivery.collaboration.model-upload.enabled");
        rejectEnabledProperty(guarded, "delivery.collaboration.model-upload-cleanup.enabled");
        rejectEnabledProperty(guarded, "delivery.collaboration.legacy-file-access.enabled");
        rejectEnabledProperty(guarded, "bim-lw.worker.enabled");
        rejectEnabledProperty(guarded, "bim-lw.retry.enabled");
        rejectEnabledProperty(guarded, "delivery.bim-lw.worker.enabled");
        rejectEnabledProperty(guarded, "delivery.bim-lw.retry.enabled");
        rejectEnabledProperty(guarded, "delivery.bim-lw.activation.worker");
        rejectEnabledProperty(guarded, "delivery.bim-lw.activation.retry");
    }

    private void validateBrowserTransport(boolean guarded, boolean formalProduction) {
        if (!guarded) {
            return;
        }
        URI publicUri = URI.create(properties.getPublicBaseUrl());
        boolean https = "https".equalsIgnoreCase(publicUri.getScheme());
        if (formalProduction) {
            if (!https) {
                throw new IllegalStateException(
                    "delivery.collaboration.public-base-url must use https in production"
                );
            }
            if (!properties.isViewerCookieSecure()) {
                throw new IllegalStateException(
                    "delivery.collaboration.viewer-cookie-secure must be true in production"
                );
            }
            return;
        }
        if (https && properties.isViewerCookieSecure()) {
            return;
        }
        if (!https && !properties.isViewerCookieSecure() && isLoopback(publicUri.getHost())) {
            return;
        }
        throw new IllegalStateException(
            "preprod plain HTTP cookies are allowed only for a loopback public-base-url"
        );
    }

    private static boolean isLoopback(String host) {
        return "127.0.0.1".equals(host)
            || "localhost".equalsIgnoreCase(host)
            || "::1".equals(host);
    }

    private void rejectEnabledProperty(boolean production, String propertyName) {
        if (production && environment.getProperty(propertyName, Boolean.class, false)) {
            throw new IllegalStateException(propertyName + " must be false in production");
        }
    }
}
