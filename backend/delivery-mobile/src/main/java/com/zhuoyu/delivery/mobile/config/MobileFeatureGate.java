package com.zhuoyu.delivery.mobile.config;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class MobileFeatureGate {

    private final MobileFeatureProperties properties;

    public MobileFeatureGate(MobileFeatureProperties properties) {
        this.properties = properties;
    }

    public void requireMobile() {
        require(properties.isEnabled(), "MOBILE_API_DISABLED", "移动端 API 尚未启用");
    }

    public void requireRegistration() {
        requireMobile();
        require(
            properties.getRegistration().isEnabled(),
            "MOBILE_REGISTRATION_DISABLED",
            "员工移动注册尚未启用"
        );
    }

    public void requireUpload() {
        requireMobile();
        require(properties.getUpload().isEnabled(), "MOBILE_UPLOAD_DISABLED", "移动上传尚未启用");
    }

    public void requireViewer() {
        requireMobile();
        require(properties.getViewer().isEnabled(), "MOBILE_VIEWER_DISABLED", "移动 BIM 预览尚未启用");
    }

    private void require(boolean enabled, String code, String message) {
        if (!enabled) {
            throw new BusinessException(code, message, HttpStatus.SERVICE_UNAVAILABLE);
        }
    }
}
