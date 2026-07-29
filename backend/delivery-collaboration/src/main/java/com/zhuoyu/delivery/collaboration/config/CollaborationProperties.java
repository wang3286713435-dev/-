package com.zhuoyu.delivery.collaboration.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "delivery.collaboration")
public class CollaborationProperties {

    private String publicBaseUrl = "https://collab.zhuoyusmart.top";
    private boolean viewerCookieSecure = true;
    private boolean viewerEnabled = false;
    private boolean legacyWorkspaceHeaderEnabled = false;
    private boolean externalMembersEnabled = false;
    private boolean teamManagementEnabled = false;
    private boolean businessWritesEnabled = false;
    private boolean modelMutationsEnabled = false;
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

    public boolean isViewerEnabled() {
        return viewerEnabled;
    }

    public void setViewerEnabled(boolean viewerEnabled) {
        this.viewerEnabled = viewerEnabled;
    }

    public boolean isLegacyWorkspaceHeaderEnabled() {
        return legacyWorkspaceHeaderEnabled;
    }

    public void setLegacyWorkspaceHeaderEnabled(boolean legacyWorkspaceHeaderEnabled) {
        this.legacyWorkspaceHeaderEnabled = legacyWorkspaceHeaderEnabled;
    }

    public boolean isExternalMembersEnabled() {
        return externalMembersEnabled;
    }

    public void setExternalMembersEnabled(boolean externalMembersEnabled) {
        this.externalMembersEnabled = externalMembersEnabled;
    }

    public boolean isTeamManagementEnabled() {
        return teamManagementEnabled;
    }

    public void setTeamManagementEnabled(boolean teamManagementEnabled) {
        this.teamManagementEnabled = teamManagementEnabled;
    }

    public boolean isBusinessWritesEnabled() {
        return businessWritesEnabled;
    }

    public void setBusinessWritesEnabled(boolean businessWritesEnabled) {
        this.businessWritesEnabled = businessWritesEnabled;
    }

    public boolean isModelMutationsEnabled() {
        return modelMutationsEnabled;
    }

    public void setModelMutationsEnabled(boolean modelMutationsEnabled) {
        this.modelMutationsEnabled = modelMutationsEnabled;
    }

    public boolean isAssetShareEnabled() {
        return assetShareEnabled;
    }

    public void setAssetShareEnabled(boolean assetShareEnabled) {
        this.assetShareEnabled = assetShareEnabled;
    }
}
