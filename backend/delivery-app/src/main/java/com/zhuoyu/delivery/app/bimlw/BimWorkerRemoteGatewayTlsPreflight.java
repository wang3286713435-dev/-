package com.zhuoyu.delivery.app.bimlw;

import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/** Ensures formal remote-worker deployments terminate mTLS in this JVM. */
final class BimWorkerRemoteGatewayTlsPreflight implements InitializingBean {

    private static final Profiles FORMAL = Profiles.of(
        "production",
        "prod",
        "preprod"
    );
    private static final Profiles DEDICATED_GATEWAY = Profiles.of(
        "bim-worker-gateway"
    );
    private final Environment environment;

    BimWorkerRemoteGatewayTlsPreflight(Environment environment) {
        this.environment = java.util.Objects.requireNonNull(
            environment,
            "environment"
        );
    }

    @Override
    public void afterPropertiesSet() {
        if (!environment.acceptsProfiles(FORMAL)) return;
        requireBoolean("server.ssl.enabled");
        String clientAuth = required("server.ssl.client-auth")
            .toLowerCase(Locale.ROOT);
        if (!"need".equals(clientAuth)) {
            throw invalid("server.ssl.client-auth must be NEED");
        }
        if (!environment.acceptsProfiles(DEDICATED_GATEWAY)) {
            throw invalid(
                "bim-worker-gateway profile is required; "
                    + "the browser JVM must stay separate"
            );
        }
        requireDedicatedAddress();
        requireDedicatedPort();
        requireFalse("spring.flyway.enabled");
        requireFalse("springdoc.api-docs.enabled");
        requireFalse("delivery.asset.job-worker.enabled");
        requireFalse(
            "delivery.storage.objectification.queue-worker.enabled"
        );
        requireFalse("delivery.bim-lw.activation.worker");
        requireFalse("delivery.bim-lw.activation.retry");
        requireFalse("delivery.mobile.enabled");
        String bundle = environment.getProperty("server.ssl.bundle");
        if (bundle != null && !bundle.isBlank()) return;
        required("server.ssl.key-store");
        required("server.ssl.trust-store");
    }

    private void requireBoolean(String property) {
        if (!Boolean.parseBoolean(environment.getProperty(property, "false"))) {
            throw invalid(property + " must be true");
        }
    }

    private void requireDedicatedAddress() {
        String address = required("server.address")
            .trim()
            .toLowerCase(Locale.ROOT);
        if (Set.of(
            "0.0.0.0",
            "::",
            "[::]",
            "127.0.0.1",
            "localhost",
            "::1",
            "[::1]"
        ).contains(address)) {
            throw invalid(
                "server.address must be a dedicated non-loopback address"
            );
        }
    }

    private void requireDedicatedPort() {
        String raw = required("server.port");
        final int port;
        try {
            port = Integer.parseInt(raw);
        } catch (NumberFormatException error) {
            throw invalid("server.port must be a valid dedicated port");
        }
        if (port < 1 || port > 65535) {
            throw invalid("server.port must be a valid dedicated port");
        }
        if (port == 8080) {
            throw invalid("server.port must not be 8080");
        }
    }

    private void requireFalse(String property) {
        String value = required(property).toLowerCase(Locale.ROOT);
        if (!"false".equals(value)) {
            throw invalid(property + " must be false");
        }
    }

    private String required(String property) {
        String value = environment.getProperty(property);
        if (value == null || value.isBlank()) {
            throw invalid(property + " is required");
        }
        return value.trim();
    }

    private static IllegalStateException invalid(String message) {
        return new IllegalStateException(
            "BIM_WORKER_REMOTE_GATEWAY_MTLS_REQUIRED: " + message
        );
    }
}
