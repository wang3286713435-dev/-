package com.zhuoyu.delivery.mobile.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import com.zhuoyu.delivery.collaboration.identity.PhoneNumberNormalizer;
import com.zhuoyu.delivery.collaboration.identity.ProviderSubjectHasher;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileDeviceDto;
import com.zhuoyu.delivery.mobile.api.AuthState;
import com.zhuoyu.delivery.mobile.api.DevicePlatform;
import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileSessionDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.WechatExchangeRequest;
import com.zhuoyu.delivery.mobile.registration.MobileRegistrationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MobileIdentityServiceTest {

    @Test
    void asksForWechatVerifiedPhoneWhenIdentityHasNoExistingBinding() {
        MobileWechatGateway wechat = mock(MobileWechatGateway.class);
        MobileIdentityStore identities = mock(MobileIdentityStore.class);
        MobileRegistrationService registrations = mock(MobileRegistrationService.class);
        MobileSessionService sessions = mock(MobileSessionService.class);
        ProjectAccessApplicationService projects = mock(ProjectAccessApplicationService.class);
        CollaborationIdentityProperties properties = new CollaborationIdentityProperties();
        properties.getWechat().setAppId("wx-app-1");
        ProviderSubjectHasher hasher = new ProviderSubjectHasher("test-pepper");
        when(wechat.exchangeCode("one-use-code")).thenReturn(new MobileWechatGateway.WechatIdentity("openid-1"));
        String subjectHash = hasher.hash("WECHAT_MINIPROGRAM", "wx-app-1", "openid-1");
        when(identities.findBySubject("wx-app-1", subjectHash)).thenReturn(Optional.empty());
        when(registrations.findByIdentity("WECHAT_MINIPROGRAM", "wx-app-1", subjectHash))
            .thenReturn(Optional.empty());
        MobileIdentityService service = new MobileIdentityService(
            wechat,
            identities,
            registrations,
            sessions,
            projects,
            properties,
            hasher,
            new PhoneNumberNormalizer()
        );

        var response = service.exchange(new WechatExchangeRequest(
            "one-use-code",
            null,
            new MobileDeviceDto("wx-device-1", "iPhone", DevicePlatform.WECHAT_MINIPROGRAM, "iOS 18")
        ));

        assertThat(response.authState()).isEqualTo(AuthState.PHONE_BINDING_REQUIRED);
        assertThat(response.session()).isNull();
        assertThat(response.registrationToken()).isNull();
    }

    @Test
    void refusesWechatPhoneThatMatchesNoCompanyEmployeeWithoutCreatingRegistration() {
        MobileWechatGateway wechat = mock(MobileWechatGateway.class);
        MobileIdentityStore identities = mock(MobileIdentityStore.class);
        MobileRegistrationService registrations = mock(MobileRegistrationService.class);
        MobileSessionService sessions = mock(MobileSessionService.class);
        ProjectAccessApplicationService projects = mock(ProjectAccessApplicationService.class);
        CollaborationIdentityProperties properties = new CollaborationIdentityProperties();
        properties.getWechat().setAppId("wx-app-1");
        ProviderSubjectHasher hasher = new ProviderSubjectHasher("test-pepper");
        String subjectHash = hasher.hash("WECHAT_MINIPROGRAM", "wx-app-1", "openid-1");
        when(wechat.exchangeCode("one-use-code")).thenReturn(new MobileWechatGateway.WechatIdentity("openid-1"));
        when(wechat.exchangePhoneCode("phone-code")).thenReturn(
            new MobileWechatGateway.WechatPhone("13800138000", "86")
        );
        when(identities.findBySubject("wx-app-1", subjectHash)).thenReturn(Optional.empty());
        when(identities.findByEquivalentPhone("+8613800138000")).thenReturn(Optional.empty());
        when(registrations.findByIdentity("WECHAT_MINIPROGRAM", "wx-app-1", subjectHash))
            .thenReturn(Optional.empty());
        MobileIdentityService service = new MobileIdentityService(
            wechat,
            identities,
            registrations,
            sessions,
            projects,
            properties,
            hasher,
            new PhoneNumberNormalizer()
        );

        var request = new WechatExchangeRequest(
            "one-use-code",
            "phone-code",
            new MobileDeviceDto("wx-device-1", "iPhone", DevicePlatform.WECHAT_MINIPROGRAM, "iOS 18")
        );

        assertThatThrownBy(() -> service.exchange(request))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("MOBILE_IDENTITY_PHONE_NOT_FOUND");
                assertThat(exception.getMessage())
                    .isEqualTo("微信手机号未匹配到公司员工账号，请联系管理员核对 DataHub 手机号");
            });
        verify(registrations, never()).issueIntent(
            "WECHAT_MINIPROGRAM",
            "wx-app-1",
            subjectHash,
            "13800138000"
        );
    }

    @Test
    void bindsVerifiedWechatSubjectToTheSingleActiveEmployeeAndIssuesSession() {
        MobileWechatGateway wechat = mock(MobileWechatGateway.class);
        MobileIdentityStore identities = mock(MobileIdentityStore.class);
        MobileRegistrationService registrations = mock(MobileRegistrationService.class);
        MobileSessionService sessions = mock(MobileSessionService.class);
        ProjectAccessApplicationService projects = mock(ProjectAccessApplicationService.class);
        MobileProviderSubjectRecorder subjectRecorder = mock(MobileProviderSubjectRecorder.class);
        CollaborationIdentityProperties properties = new CollaborationIdentityProperties();
        properties.getWechat().setAppId("wx-app-1");
        ProviderSubjectHasher hasher = new ProviderSubjectHasher("test-pepper");
        String subjectHash = hasher.hash("WECHAT_MINIPROGRAM", "wx-app-1", "openid-1");
        var device = new MobileDeviceDto("wx-device-1", "iPhone", DevicePlatform.WECHAT_MINIPROGRAM, "iOS 18");
        when(wechat.exchangeCode("one-use-code")).thenReturn(new MobileWechatGateway.WechatIdentity("openid-1"));
        when(wechat.exchangePhoneCode("phone-code")).thenReturn(
            new MobileWechatGateway.WechatPhone("13800138000", "86")
        );
        when(identities.findBySubject("wx-app-1", subjectHash)).thenReturn(Optional.empty());
        when(registrations.findByIdentity("WECHAT_MINIPROGRAM", "wx-app-1", subjectHash))
            .thenReturn(Optional.empty());
        var employee = new MobileIdentityStore.BoundEmployee(
            null,
            42L,
            "zhangsan",
            "ACTIVE",
            "COMPANY",
            "13800138000"
        );
        when(identities.findByEquivalentPhone("+8613800138000")).thenReturn(Optional.of(employee));
        when(identities.findByUser("wx-app-1", 42L)).thenReturn(Optional.empty());
        when(projects.listAccessibleProjects(42L)).thenReturn(List.of());
        MobileSessionDto issued = new MobileSessionDto(
            "Bearer",
            "access",
            Instant.parse("2026-07-20T04:15:00Z"),
            "refresh",
            Instant.parse("2026-08-19T04:00:00Z"),
            "wx-device-1",
            42L,
            null
        );
        when(sessions.issue(42L, device, null)).thenReturn(issued);
        MobileIdentityService service = new MobileIdentityService(
            wechat,
            identities,
            registrations,
            sessions,
            projects,
            properties,
            hasher,
            new PhoneNumberNormalizer(),
            subjectRecorder
        );

        var response = service.exchange(new WechatExchangeRequest("one-use-code", "phone-code", device));

        assertThat(response.authState()).isEqualTo(AuthState.AUTHENTICATED);
        assertThat(response.session()).isEqualTo(issued);
        org.mockito.Mockito.verify(identities).bind("wx-app-1", subjectHash, 42L);
        org.mockito.Mockito.verify(identities).markPhoneVerified(42L);
        verify(subjectRecorder).record(
            "wx-app-1",
            subjectHash,
            42L,
            "openid-1"
        );
    }
}
