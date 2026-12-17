package com.zhuoyu.delivery.collaboration.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "delivery.collaboration")
public class CollaborationProperties {

    private String publicBaseUrl = "https://collab.zhuoyusmart.top";
    private boolean viewerCookieSecure = true;
    private boolean legacyWorkspaceHeaderEnabled = false;
    private boolean assetShareEnabled = false;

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

    public boolean isLegacyWorkspaceHeaderEnabled() {
        return legacyWorkspaceHeaderEnabled;
    }

    public void setLegacyWorkspaceHeaderEnabled(boolean legacyWorkspaceHeaderEnabled) {
        this.legacyWorkspaceHeaderEnabled = legacyWorkspaceHeaderEnabled;
    }

    public boolean isAssetShareEnabled() {
        return assetShareEnabled;
    }

    public void setAssetShareEnabled(boolean assetShareEnabled) {
        this.assetShareEnabled = assetShareEnabled;
    }
}
