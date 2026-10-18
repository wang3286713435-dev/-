package com.zhuoyu.delivery.collaboration.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "delivery.collaboration.identity")
public class CollaborationIdentityProperties {

    private String subjectPepper = "";
    private final WeCom wecom = new WeCom();
    private final WeChat wechat = new WeChat();

    public String getSubjectPepper() {
        return subjectPepper;
    }

    public void setSubjectPepper(String subjectPepper) {
        this.subjectPepper = subjectPepper;
    }

    public WeCom getWecom() {
        return wecom;
    }

    public WeChat getWechat() {
        return wechat;
    }

    public static class WeCom {
        private String corpId = "";
        private String agentId = "";
        private String appSecret = "";
        private String callbackUrl = "";

        public String getCorpId() { return corpId; }
        public void setCorpId(String corpId) { this.corpId = corpId; }
        public String getAgentId() { return agentId; }
        public void setAgentId(String agentId) { this.agentId = agentId; }
        public String getAppSecret() { return appSecret; }
        public void setAppSecret(String appSecret) { this.appSecret = appSecret; }
        public String getCallbackUrl() { return callbackUrl; }
        public void setCallbackUrl(String callbackUrl) { this.callbackUrl = callbackUrl; }
    }

    public static class WeChat {
        private String appId = "";
        private String appSecret = "";

        public String getAppId() { return appId; }
        public void setAppId(String appId) { this.appId = appId; }
        public String getAppSecret() { return appSecret; }
        public void setAppSecret(String appSecret) { this.appSecret = appSecret; }
    }
}
