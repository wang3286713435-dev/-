package com.zhuoyu.delivery.visualization.bimlw.preview;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "delivery.bim-lw.temp-publish")
public class TemporaryModelPublicationProperties {

    private boolean enabled = true;
    private boolean schedulerEnabled = true;
    private boolean requireCosUpload = true;
    private boolean fallbackToLocalOnCosFailure = true;
    private String cosCredentialsFile;
    private String cosPrefix = "viewer-preview";
    private String expectedViewerBuildId = "viewer-0.4.0-20ac7aea8c8d9dcc";
    private String viewerBaseUrl = "https://viewer.zhuoyusmart.top";
    private String viewerCheckPath = "/employee-viewer/viewer-0.4.0-20ac7aea8c8d9dcc/bim-viewer.html";
    private String viewerCheckUrl;
    private Duration viewerCheckTimeout = Duration.ofSeconds(10);
    private Duration cosGracePeriod = Duration.ofDays(7);
    private long pollIntervalMs = 5_000L;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isSchedulerEnabled() {
        return schedulerEnabled;
    }

    public void setSchedulerEnabled(boolean schedulerEnabled) {
        this.schedulerEnabled = schedulerEnabled;
    }

    public boolean isRequireCosUpload() {
        return requireCosUpload;
    }

    public void setRequireCosUpload(boolean requireCosUpload) {
        this.requireCosUpload = requireCosUpload;
    }

    public boolean isFallbackToLocalOnCosFailure() {
        return fallbackToLocalOnCosFailure;
    }

    public void setFallbackToLocalOnCosFailure(boolean fallbackToLocalOnCosFailure) {
        this.fallbackToLocalOnCosFailure = fallbackToLocalOnCosFailure;
    }

    public String getCosCredentialsFile() {
        return cosCredentialsFile;
    }

    public void setCosCredentialsFile(String cosCredentialsFile) {
        this.cosCredentialsFile = cosCredentialsFile == null || cosCredentialsFile.isBlank()
            ? null
            : cosCredentialsFile.trim();
    }

    public String getCosPrefix() {
        return cosPrefix;
    }

    public void setCosPrefix(String cosPrefix) {
        if (cosPrefix == null || cosPrefix.isBlank()) {
            this.cosPrefix = "viewer-preview";
            return;
        }
        this.cosPrefix = cosPrefix.trim();
    }

    public String getExpectedViewerBuildId() {
        return expectedViewerBuildId;
    }

    public void setExpectedViewerBuildId(String expectedViewerBuildId) {
        if (expectedViewerBuildId == null || expectedViewerBuildId.isBlank()) {
            throw new IllegalArgumentException("expectedViewerBuildId must not be blank");
        }
        this.expectedViewerBuildId = expectedViewerBuildId.trim();
    }

    public String getViewerBaseUrl() {
        return viewerBaseUrl;
    }

    public void setViewerBaseUrl(String viewerBaseUrl) {
        if (viewerBaseUrl == null || viewerBaseUrl.isBlank()) {
            throw new IllegalArgumentException("viewerBaseUrl must not be blank");
        }
        String trimmed = viewerBaseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        this.viewerBaseUrl = trimmed;
    }

    public String getViewerCheckPath() {
        return viewerCheckPath;
    }

    public void setViewerCheckPath(String viewerCheckPath) {
        this.viewerCheckPath = viewerCheckPath == null ? "" : viewerCheckPath.trim();
    }

    public String getViewerCheckUrl() {
        return viewerCheckUrl;
    }

    public void setViewerCheckUrl(String viewerCheckUrl) {
        this.viewerCheckUrl = viewerCheckUrl == null || viewerCheckUrl.isBlank()
            ? null
            : viewerCheckUrl.trim();
    }

    public Duration getViewerCheckTimeout() {
        return viewerCheckTimeout;
    }

    public void setViewerCheckTimeout(Duration viewerCheckTimeout) {
        if (viewerCheckTimeout == null || viewerCheckTimeout.isZero() || viewerCheckTimeout.isNegative()) {
            throw new IllegalArgumentException("viewerCheckTimeout must be positive");
        }
        this.viewerCheckTimeout = viewerCheckTimeout;
    }

    public Duration getCosGracePeriod() {
        return cosGracePeriod;
    }

    public void setCosGracePeriod(Duration cosGracePeriod) {
        if (cosGracePeriod == null || cosGracePeriod.isNegative()) {
            throw new IllegalArgumentException("cosGracePeriod must not be negative");
        }
        this.cosGracePeriod = cosGracePeriod;
    }

    public long getPollIntervalMs() {
        return pollIntervalMs;
    }

    public void setPollIntervalMs(long pollIntervalMs) {
        if (pollIntervalMs < 200L) {
            throw new IllegalArgumentException("pollIntervalMs must be >= 200");
        }
        this.pollIntervalMs = pollIntervalMs;
    }

    public String resolvedViewerCheckUrl() {
        if (viewerCheckUrl != null && !viewerCheckUrl.isBlank()) {
            return viewerCheckUrl;
        }
        String path = viewerCheckPath.startsWith("/") ? viewerCheckPath : "/" + viewerCheckPath;
        return viewerBaseUrl + path;
    }
}
