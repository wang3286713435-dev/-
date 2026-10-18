package com.zhuoyu.delivery.collaboration.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "delivery.collaboration.messaging")
public class CollaborationMessagingProperties {

    private boolean enabled = false;
    private String cursorSecret = "";
    private String cursorVersion = "v1";
    private int messagesPerMinute = 30;
    private int messagesPerTenSeconds = 10;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getCursorSecret() {
        return cursorSecret;
    }

    public void setCursorSecret(String cursorSecret) {
        this.cursorSecret = cursorSecret;
    }

    public String getCursorVersion() {
        return cursorVersion;
    }

    public void setCursorVersion(String cursorVersion) {
        this.cursorVersion = cursorVersion;
    }

    public int getMessagesPerMinute() {
        return messagesPerMinute;
    }

    public void setMessagesPerMinute(int messagesPerMinute) {
        this.messagesPerMinute = messagesPerMinute;
    }

    public int getMessagesPerTenSeconds() {
        return messagesPerTenSeconds;
    }

    public void setMessagesPerTenSeconds(int messagesPerTenSeconds) {
        this.messagesPerTenSeconds = messagesPerTenSeconds;
    }
}
