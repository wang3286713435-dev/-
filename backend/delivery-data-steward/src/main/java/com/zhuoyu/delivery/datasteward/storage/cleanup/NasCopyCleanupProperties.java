package com.zhuoyu.delivery.datasteward.storage.cleanup;

import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "delivery.storage.nas-copy-cleanup")
public class NasCopyCleanupProperties {
    private boolean enabled;
    private Set<String> allowedBuckets = Set.of();
    private long maxObjectBytes = 128L * 1024 * 1024;
    private long ioTimeoutMs = 30000;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Set<String> getAllowedBuckets() { return allowedBuckets; }
    public void setAllowedBuckets(Set<String> allowedBuckets) {
        this.allowedBuckets = allowedBuckets == null ? Set.of() : Set.copyOf(allowedBuckets);
    }
    public long getMaxObjectBytes() { return maxObjectBytes; }
    public void setMaxObjectBytes(long maxObjectBytes) { this.maxObjectBytes = maxObjectBytes; }
    public long getIoTimeoutMs() { return ioTimeoutMs; }
    public void setIoTimeoutMs(long ioTimeoutMs) { this.ioTimeoutMs = ioTimeoutMs; }
}
