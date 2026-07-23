package com.zhuoyu.delivery.mobile.auth;

import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import com.zhuoyu.delivery.collaboration.identity.PhoneNumberNormalizer;
import com.zhuoyu.delivery.collaboration.identity.ProviderSubjectHasher;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.mobile.api.MobileDtos.WechatExchangeRequest;
import com.zhuoyu.delivery.mobile.api.MobileDtos.WechatExchangeResponse;
import com.zhuoyu.delivery.mobile.api.AuthState;
import com.zhuoyu.delivery.mobile.registration.MobileRegistrationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MobileIdentityService {

    private static final String PROVIDER = "WECHAT_MINIPROGRAM";

    private final MobileWechatGateway wechat;
    private final MobileIdentityStore identities;
    private final MobileRegistrationService registrations;
    private final MobileSessionService sessions;
    private final ProjectAccessApplicationService projects;
    private final CollaborationIdentityProperties properties;
    private final ProviderSubjectHasher subjectHasher;
    private final PhoneNumberNormalizer phoneNormalizer;

    public MobileIdentityService(
        MobileWechatGateway wechat,
        MobileIdentityStore identities,
        MobileRegistrationService registrations,
        MobileSessionService sessions,
        ProjectAccessApplicationService projects,
        CollaborationIdentityProperties properties,
        ProviderSubjectHasher subjectHasher,
        PhoneNumberNormalizer phoneNormalizer
    ) {
        this.wechat = wechat;
        this.identities = identities;
        this.registrations = registrations;
        this.sessions = sessions;
        this.projects = projects;
        this.properties = properties;
        this.subjectHasher = subjectHasher;
        this.phoneNormalizer = phoneNormalizer;
    }

    @Transactional
    public WechatExchangeResponse exchange(WechatExchangeRequest request) {
        String tenantKey = properties.getWechat().getAppId();
        if (tenantKey == null || tenantKey.isBlank()) {
            throw new BusinessException(
                "MOBILE_WECHAT_NOT_CONFIGURED",
                "微信小程序身份服务尚未配置",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
        MobileWechatGateway.WechatIdentity providerIdentity = wechat.exchangeCode(request.code());
        String subjectHash = subjectHasher.hash(PROVIDER, tenantKey, providerIdentity.openId());
        var bound = identities.findBySubject(tenantKey, subjectHash);
        if (bound.isPresent()) {
            if (bound.get().bindingId() != null) {
                identities.touch(bound.get().bindingId(), Instant.now());
            }
            return authenticated(bound.get(), request);
        }
        var existingRegistration = registrations.findByIdentity(PROVIDER, tenantKey, subjectHash);
        if (existingRegistration.isPresent()) {
            var registration = existingRegistration.get();
            if ("PENDING".equals(registration.state())) {
                return new WechatExchangeResponse(AuthState.APPROVAL_PENDING, null, null, registration, null);
            }
            if ("REJECTED".equals(registration.state())) {
                return new WechatExchangeResponse(
                    AuthState.REJECTED,
                    null,
                    null,
                    registration,
                    registration.rejectionReason()
                );
            }
            throw new BusinessException(
                "MOBILE_IDENTITY_BINDING_INCOMPLETE",
                "员工审批已通过，但微信身份绑定未完成",
                HttpStatus.CONFLICT
            );
        }
        if (request.phoneCode() == null || request.phoneCode().isBlank()) {
            return new WechatExchangeResponse(
                AuthState.PHONE_BINDING_REQUIRED,
                null,
                null,
                null,
                null
            );
        }
        MobileWechatGateway.WechatPhone verifiedPhone = wechat.exchangePhoneCode(request.phoneCode());
        String normalizedPhone = phoneNormalizer.normalizeTencentPhone(
            verifiedPhone.purePhoneNumber(),
            verifiedPhone.countryCode()
        );
        var matchedEmployee = identities.findByEquivalentPhone(normalizedPhone);
        if (matchedEmployee.isEmpty()) {
            String registrationPhone = requireChineseEmployeePhone(normalizedPhone);
            String registrationToken = registrations.issueIntent(
                PROVIDER,
                tenantKey,
                subjectHash,
                registrationPhone
            );
            return new WechatExchangeResponse(
                AuthState.REGISTRATION_REQUIRED,
                null,
                registrationToken,
                null,
                null
            );
        }
        MobileIdentityStore.BoundEmployee employee = matchedEmployee.get();
        if (!"ACTIVE".equalsIgnoreCase(employee.status())) {
            return new WechatExchangeResponse(AuthState.ACCOUNT_DISABLED, null, null, null, null);
        }
        if (!"COMPANY".equals(employee.accountType())) {
            throw bindingConflict();
        }
        var existingUserBinding = identities.findByUser(tenantKey, employee.userId());
        if (existingUserBinding.isPresent()) {
            var binding = existingUserBinding.get();
            if (!"ACTIVE".equals(binding.status()) || !subjectHash.equals(binding.subjectHash())) {
                throw bindingConflict();
            }
        } else {
            try {
                identities.bind(tenantKey, subjectHash, employee.userId());
            } catch (DuplicateKeyException exception) {
                throw bindingConflict();
            }
        }
        identities.markPhoneVerified(employee.userId());
        return authenticated(employee, request);
    }

    private WechatExchangeResponse authenticated(
        MobileIdentityStore.BoundEmployee employee,
        WechatExchangeRequest request
    ) {
        if (!"ACTIVE".equalsIgnoreCase(employee.status())) {
            return new WechatExchangeResponse(AuthState.ACCOUNT_DISABLED, null, null, null, null);
        }
        if (!"COMPANY".equals(employee.accountType())) {
            throw new BusinessException(
                "MOBILE_AUTH_ACCOUNT_TYPE_FORBIDDEN",
                "非公司员工账号不能使用员工小程序",
                HttpStatus.FORBIDDEN
            );
        }
        var accessibleProjects = projects.listAccessibleProjects(employee.userId());
        Long currentProjectId = accessibleProjects.isEmpty() ? null : accessibleProjects.getFirst().id();
        var session = sessions.issue(employee.userId(), request.device(), currentProjectId);
        return new WechatExchangeResponse(AuthState.AUTHENTICATED, session, null, null, null);
    }

    private String requireChineseEmployeePhone(String normalizedPhone) {
        if (normalizedPhone != null && normalizedPhone.matches("\\+861[3-9]\\d{9}")) {
            return normalizedPhone.substring(3);
        }
        throw new BusinessException(
            "MOBILE_REGISTRATION_PHONE_UNSUPPORTED",
            "V1 员工注册仅支持中国大陆手机号",
            HttpStatus.BAD_REQUEST
        );
    }

    private BusinessException bindingConflict() {
        return new BusinessException(
            "MOBILE_IDENTITY_BINDING_CONFLICT",
            "该微信身份或员工账号已存在其他绑定",
            HttpStatus.CONFLICT
        );
    }
}
