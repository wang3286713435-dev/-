package com.zhuoyu.delivery.visualization.bimlw.persistence;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** A separate, closed-by-default scope; it never enables ordinary submission. */
@Component
@ConfigurationProperties(prefix = "delivery.collaboration.temporary-preview")
public final class BimLwV2TemporaryPreviewProperties implements InitializingBean {

    private boolean enabled;
    private long projectId;
    private String nodeHandle;
    private String workerBuildId;
    private String converterVersion;
    private String configDigest;
    private long fileId;
    private long revisionId;
    private long revisionObjectId;
    private long objectVersionId;
    private String sourceChecksum;
    private long sourceSizeBytes;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public long getProjectId() { return projectId; }
    public void setProjectId(long projectId) { this.projectId = projectId; }
    public String getNodeHandle() { return nodeHandle; }
    public void setNodeHandle(String nodeHandle) { this.nodeHandle = nodeHandle; }
    public String getWorkerBuildId() { return workerBuildId; }
    public void setWorkerBuildId(String workerBuildId) { this.workerBuildId = workerBuildId; }
    public String getConverterVersion() { return converterVersion; }
    public void setConverterVersion(String converterVersion) { this.converterVersion = converterVersion; }
    public String getConfigDigest() { return configDigest; }
    public void setConfigDigest(String configDigest) { this.configDigest = configDigest; }
    public long getFileId() { return fileId; }
    public void setFileId(long fileId) { this.fileId = fileId; }
    public long getRevisionId() { return revisionId; }
    public void setRevisionId(long revisionId) { this.revisionId = revisionId; }
    public long getRevisionObjectId() { return revisionObjectId; }
    public void setRevisionObjectId(long revisionObjectId) { this.revisionObjectId = revisionObjectId; }
    public long getObjectVersionId() { return objectVersionId; }
    public void setObjectVersionId(long objectVersionId) { this.objectVersionId = objectVersionId; }
    public String getSourceChecksum() { return sourceChecksum; }
    public void setSourceChecksum(String sourceChecksum) { this.sourceChecksum = sourceChecksum; }
    public long getSourceSizeBytes() { return sourceSizeBytes; }
    public void setSourceSizeBytes(long sourceSizeBytes) { this.sourceSizeBytes = sourceSizeBytes; }

    @Override
    public void afterPropertiesSet() {
        if (enabled) scope();
    }

    public Scope scope() {
        if (!enabled) throw invalid();
        return pinnedScope();
    }

    /** Retained pins authorize only already admitted work when new intake is paused. */
    public Scope pinnedScope() {
        String node = normalized(nodeHandle);
        String worker = normalized(workerBuildId);
        String converter = normalized(converterVersion);
        String config = normalized(configDigest);
        String checksum = normalized(sourceChecksum);
        if (projectId <= 0 || fileId <= 0 || revisionId <= 0
            || revisionObjectId <= 0 || objectVersionId <= 0 || sourceSizeBytes <= 0
            || checksum == null || !checksum.matches("[0-9a-f]{64}")
            || node == null
            || !node.matches("bimnode_[0-9a-f]{64}")
            || worker == null || !worker.matches("sha256:[0-9a-f]{64}")
            || converter == null || converter.length() > 128
            || converter.chars().anyMatch(Character::isISOControl)
            || config == null || !config.matches("[0-9a-f]{64}")) {
            throw invalid();
        }
        return new Scope(projectId, node, worker, converter, config,
            fileId, revisionId, revisionObjectId, objectVersionId, checksum, sourceSizeBytes);
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("Temporary IFC preview requires an explicit pinned scope");
    }

    private static String normalized(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public record Scope(
        long projectId,
        String nodeHandle,
        String workerBuildId,
        String converterVersion,
        String configDigest,
        long fileId,
        long revisionId,
        long revisionObjectId,
        long objectVersionId,
        String sourceChecksum,
        long sourceSizeBytes
    ) {
        public String cohortKey() {
            String identity = String.join("\u0000", "COLLAB_TEMP_IFC_PREVIEW_V1",
                Long.toString(projectId), nodeHandle, workerBuildId, converterVersion, configDigest,
                Long.toString(fileId), Long.toString(revisionId), Long.toString(revisionObjectId),
                Long.toString(objectVersionId), sourceChecksum, Long.toString(sourceSizeBytes));
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(identity.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException("SHA-256 is unavailable", impossible);
            }
        }
    }
}
