package com.zhuoyu.delivery.app.bimlw;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "delivery.bim-lw.maintenance.succeeded-binding")
public class BimWorkerSucceededBindingMaintenanceProperties {

    private boolean enabled;
    private boolean exitAfterRun;
    private long bindingId;
    private long projectId;
    private long jobId;
    private long attemptId;
    private long rowVersion;
    private String idempotencyKey;
    private Long operatorId;

    public void validateEnabledTarget() {
        if (!enabled) return;
        if (bindingId <= 0 || projectId <= 0 || jobId <= 0 || attemptId <= 0
            || rowVersion < 0 || idempotencyKey == null
            || !idempotencyKey.matches("[0-9a-f]{64}")) {
            throw new IllegalStateException(
                "Enabled succeeded binding maintenance requires an exact binding fence"
            );
        }
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isExitAfterRun() { return exitAfterRun; }
    public void setExitAfterRun(boolean exitAfterRun) { this.exitAfterRun = exitAfterRun; }
    public long getBindingId() { return bindingId; }
    public void setBindingId(long bindingId) { this.bindingId = bindingId; }
    public long getProjectId() { return projectId; }
    public void setProjectId(long projectId) { this.projectId = projectId; }
    public long getJobId() { return jobId; }
    public void setJobId(long jobId) { this.jobId = jobId; }
    public long getAttemptId() { return attemptId; }
    public void setAttemptId(long attemptId) { this.attemptId = attemptId; }
    public long getRowVersion() { return rowVersion; }
    public void setRowVersion(long rowVersion) { this.rowVersion = rowVersion; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }
    public Long getOperatorId() { return operatorId; }
    public void setOperatorId(Long operatorId) { this.operatorId = operatorId; }
}
