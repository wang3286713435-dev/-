package com.zhuoyu.delivery.mobile.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileDeviceDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileSessionDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.PasswordLoginRequest;
import com.zhuoyu.delivery.mobile.auth.MobilePasswordAuthService;
import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class MobilePasswordAuthControllerTest {

    @Test
    void delegatesTheValidatedRequestWithTheServerObservedRemoteAddress() {
        MobileFeatureGate features = mock(MobileFeatureGate.class);
        MobilePasswordAuthService authentication = mock(MobilePasswordAuthService.class);
        HttpServletRequest servletRequest = mock(HttpServletRequest.class);
        MobileDeviceDto device = new MobileDeviceDto(
            "wx-device-1", "iPhone", DevicePlatform.WECHAT_MINIPROGRAM, "iOS 18"
        );
        PasswordLoginRequest request = new PasswordLoginRequest(
            " employee ", "request-password", device
        );
        MobileSessionDto issued = new MobileSessionDto(
            "Bearer", "opaque-access", Instant.parse("2026-07-27T00:30:00Z"),
            "opaque-refresh", Instant.parse("2026-08-27T00:00:00Z"), device.deviceId(), 42L, 503L
        );
        when(servletRequest.getRemoteAddr()).thenReturn("127.0.0.1");
        when(authentication.login(request, "127.0.0.1")).thenReturn(issued);

        var response = new MobilePasswordAuthController(features, authentication)
            .login(request, servletRequest);

        assertThat(response.data()).isSameAs(issued);
        verify(features).requireMobile();
        verify(authentication).login(request, "127.0.0.1");
    }
}
