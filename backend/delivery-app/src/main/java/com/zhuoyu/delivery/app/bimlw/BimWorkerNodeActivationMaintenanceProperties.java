package com.zhuoyu.delivery.app.bimlw;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "delivery.bim-lw.maintenance.node-activation")
public class BimWorkerNodeActivationMaintenanceProperties {

    private boolean enabled;
    private boolean exitAfterRun;
    private long nodeId;
    private String nodeHandle;
    private long rowVersion;
    private int expectedMaxConcurrency;
    private String idempotencyKey;
    private Long operatorId;

    public void validateEnabledTarget() {
        if (!enabled) return;
        if (nodeId <= 0 || nodeHandle == null
            || !nodeHandle.matches("bimnode_[0-9a-f]{64}")
            || rowVersion < 0 || expectedMaxConcurrency != 1
            || idempotencyKey == null
            || !idempotencyKey.matches("[0-9a-f]{64}")
            || operatorId == null || operatorId <= 0) {
            throw new IllegalStateException(
                "Enabled node activation maintenance requires an exact node fence and operator"
            );
        }
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isExitAfterRun() { return exitAfterRun; }
    public void setExitAfterRun(boolean exitAfterRun) { this.exitAfterRun = exitAfterRun; }
    public long getNodeId() { return nodeId; }
    public void setNodeId(long nodeId) { this.nodeId = nodeId; }
    public String getNodeHandle() { return nodeHandle; }
    public void setNodeHandle(String nodeHandle) { this.nodeHandle = nodeHandle; }
    public long getRowVersion() { return rowVersion; }
    public void setRowVersion(long rowVersion) { this.rowVersion = rowVersion; }
    public int getExpectedMaxConcurrency() { return expectedMaxConcurrency; }
    public void setExpectedMaxConcurrency(int expectedMaxConcurrency) {
        this.expectedMaxConcurrency = expectedMaxConcurrency;
    }
    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }
    public Long getOperatorId() { return operatorId; }
    public void setOperatorId(Long operatorId) { this.operatorId = operatorId; }
}
