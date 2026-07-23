package com.zhuoyu.delivery.mobile.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "delivery.mobile")
public class MobileFeatureProperties {

    private boolean enabled;
    private final Toggle developmentPasswordLogin = new Toggle();
    private final Toggle registration = new Toggle();
    private final Toggle upload = new Toggle();
    private final Toggle viewer = new Toggle();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Toggle getRegistration() {
        return registration;
    }

    public Toggle getDevelopmentPasswordLogin() {
        return developmentPasswordLogin;
    }

    public Toggle getUpload() {
        return upload;
    }

    public Toggle getViewer() {
        return viewer;
    }

    public static class Toggle {
        private boolean enabled;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }
}
