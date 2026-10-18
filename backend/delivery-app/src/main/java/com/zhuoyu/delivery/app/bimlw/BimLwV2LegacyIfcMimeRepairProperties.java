package com.zhuoyu.delivery.app.bimlw;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "delivery.bim-lw.maintenance.legacy-ifc-mime")
public class BimLwV2LegacyIfcMimeRepairProperties {

    private boolean enabled;
    private boolean exitAfterRun;
    private long jobId;
    private long projectId;
    private long modelId;
    private long fileId;
    private long revisionId;
    private long revisionObjectId;
    private long objectVersionId;
    private Long operatorId;

    public void validateEnabledTarget() {
        if (!enabled) return;
        if (jobId <= 0 || projectId <= 0 || modelId <= 0 || fileId <= 0
            || revisionId <= 0 || revisionObjectId <= 0 || objectVersionId <= 0) {
            throw new IllegalStateException(
                "Enabled BIM-LW legacy IFC MIME repair requires every exact identity"
            );
        }
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isExitAfterRun() { return exitAfterRun; }
    public void setExitAfterRun(boolean exitAfterRun) { this.exitAfterRun = exitAfterRun; }
    public long getJobId() { return jobId; }
    public void setJobId(long jobId) { this.jobId = jobId; }
    public long getProjectId() { return projectId; }
    public void setProjectId(long projectId) { this.projectId = projectId; }
    public long getModelId() { return modelId; }
    public void setModelId(long modelId) { this.modelId = modelId; }
    public long getFileId() { return fileId; }
    public void setFileId(long fileId) { this.fileId = fileId; }
    public long getRevisionId() { return revisionId; }
    public void setRevisionId(long revisionId) { this.revisionId = revisionId; }
    public long getRevisionObjectId() { return revisionObjectId; }
    public void setRevisionObjectId(long revisionObjectId) {
        this.revisionObjectId = revisionObjectId;
    }
    public long getObjectVersionId() { return objectVersionId; }
    public void setObjectVersionId(long objectVersionId) {
        this.objectVersionId = objectVersionId;
    }
    public Long getOperatorId() { return operatorId; }
    public void setOperatorId(Long operatorId) { this.operatorId = operatorId; }
}
