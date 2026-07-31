package com.zhuoyu.delivery.collaboration.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "delivery.collaboration.messaging.notifications")
public class CollaborationMessagingNotificationProperties {

    private boolean enabled;
    private boolean workerEnabled;
    private String templateId = "";
    private String pagePath = "";
    private String subjectEncryptionKey = "";
    private int claimLimit = 20;
    private int leaseSeconds = 60;
    private int pollDelayMillis = 5_000;
    private int maxAttempts = 5;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isWorkerEnabled() {
        return workerEnabled;
    }

    public void setWorkerEnabled(boolean workerEnabled) {
        this.workerEnabled = workerEnabled;
    }

    public String getTemplateId() {
        return templateId;
    }

    public void setTemplateId(String templateId) {
        this.templateId = templateId;
    }

    public String getPagePath() {
        return pagePath;
    }

    public void setPagePath(String pagePath) {
        this.pagePath = pagePath;
    }

    public String getSubjectEncryptionKey() {
        return subjectEncryptionKey;
    }

    public void setSubjectEncryptionKey(String subjectEncryptionKey) {
        this.subjectEncryptionKey = subjectEncryptionKey;
    }

    public int getClaimLimit() {
        return claimLimit;
    }

    public void setClaimLimit(int claimLimit) {
        this.claimLimit = claimLimit;
    }

    public int getLeaseSeconds() {
        return leaseSeconds;
    }

    public void setLeaseSeconds(int leaseSeconds) {
        this.leaseSeconds = leaseSeconds;
    }

    public int getPollDelayMillis() {
        return pollDelayMillis;
    }

    public void setPollDelayMillis(int pollDelayMillis) {
        this.pollDelayMillis = pollDelayMillis;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }
}
