package com.zhuoyu.delivery.collaboration.config;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
    private String projectField = "";
    private String senderField = "";
    private String typeField = "";
    private String timeField = "";
    private String miniProgramState = "formal";
    private String language = "zh_CN";
    private int claimLimit = 20;
    private int leaseSeconds = 60;
    private int pollDelayMillis = 5_000;
    private int maxAttempts = 5;
    private int retryBaseSeconds = 30;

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

    public String getProjectField() {
        return projectField;
    }

    public void setProjectField(String projectField) {
        this.projectField = projectField;
    }

    public String getSenderField() {
        return senderField;
    }

    public void setSenderField(String senderField) {
        this.senderField = senderField;
    }

    public String getTypeField() {
        return typeField;
    }

    public void setTypeField(String typeField) {
        this.typeField = typeField;
    }

    public String getTimeField() {
        return timeField;
    }

    public void setTimeField(String timeField) {
        this.timeField = timeField;
    }

    public String getMiniProgramState() {
        return miniProgramState;
    }

    public void setMiniProgramState(String miniProgramState) {
        this.miniProgramState = miniProgramState;
    }

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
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

    public int getRetryBaseSeconds() {
        return retryBaseSeconds;
    }

    public void setRetryBaseSeconds(int retryBaseSeconds) {
        this.retryBaseSeconds = retryBaseSeconds;
    }

    public boolean isDeliveryConfigured() {
        return enabled
            && workerEnabled
            && hasText(templateId)
            && hasText(pagePath)
            && hasText(subjectEncryptionKey)
            && hasText(projectField)
            && hasText(senderField)
            && hasText(typeField)
            && hasText(timeField)
            && hasText(miniProgramState)
            && hasText(language)
            && safePagePath(pagePath)
            && validTemplateFields();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private boolean validTemplateFields() {
        Set<String> fields = new HashSet<>(List.of(
            projectField,
            senderField,
            typeField,
            timeField
        ));
        return fields.size() == 4
            && fields.stream().allMatch(value ->
                value.matches("[A-Za-z][A-Za-z0-9_]{0,63}")
            );
    }

    private static boolean safePagePath(String value) {
        return value.startsWith("pages/")
            && !value.contains("://")
            && value.chars().noneMatch(Character::isISOControl);
    }
}
