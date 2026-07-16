package com.zhuoyu.delivery.collaboration.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "delivery.collaboration")
public class CollaborationProperties {

    private String publicBaseUrl = "https://collab.zhuoyusmart.top";
    private boolean viewerCookieSecure = true;

    public String getPublicBaseUrl() {
        return publicBaseUrl;
    }

    public void setPublicBaseUrl(String publicBaseUrl) {
        this.publicBaseUrl = publicBaseUrl;
    }

    public boolean isViewerCookieSecure() {
        return viewerCookieSecure;
    }

    public void setViewerCookieSecure(boolean viewerCookieSecure) {
        this.viewerCookieSecure = viewerCookieSecure;
    }
}
