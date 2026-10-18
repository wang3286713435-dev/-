package com.zhuoyu.delivery.app.bimlw;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Immutable execution target used when DataHub submits a BIM-LW V2 job. */
@Component
@ConfigurationProperties(prefix = "delivery.bim-lw.submission")
public final class BimLwV2SubmissionProperties implements InitializingBean {

    private boolean enabled;
    private String workerBuildId;
    private String converterVersion;
    private String configDigest;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getWorkerBuildId() {
        return workerBuildId;
    }

    public void setWorkerBuildId(String workerBuildId) {
        this.workerBuildId = workerBuildId;
    }

    public String getConverterVersion() {
        return converterVersion;
    }

    public void setConverterVersion(String converterVersion) {
        this.converterVersion = converterVersion;
    }

    public String getConfigDigest() {
        return configDigest;
    }

    public void setConfigDigest(String configDigest) {
        this.configDigest = configDigest;
    }

    @Override
    public void afterPropertiesSet() {
        if (enabled) {
            target();
        }
    }

    public SubmissionTarget target() {
        if (!enabled) {
            throw invalid();
        }
        String worker = normalized(workerBuildId);
        String converter = normalized(converterVersion);
        String config = normalized(configDigest);
        if (worker == null || !worker.matches("sha256:[0-9a-f]{64}")
            || converter == null || converter.length() > 128
            || config == null || !config.matches("[0-9a-f]{64}")) {
            throw invalid();
        }
        return new SubmissionTarget(worker, converter, config);
    }

    private static String normalized(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException(
            "BIM-LW submission target must pin an immutable worker build, converter version and config digest"
        );
    }

    public record SubmissionTarget(
        String workerBuildId,
        String converterVersion,
        String configDigest
    ) {
    }
}
