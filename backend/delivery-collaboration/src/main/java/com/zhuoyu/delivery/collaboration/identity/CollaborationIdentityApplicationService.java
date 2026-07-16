package com.zhuoyu.delivery.collaboration.identity;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.LaunchRequest;
import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import com.zhuoyu.delivery.collaboration.identity.IdentityDtos.IdentityLaunchResponse;
import com.zhuoyu.delivery.collaboration.identity.IdentityDtos.WeChatCodeExchangeRequest;
import com.zhuoyu.delivery.collaboration.identity.provider.WeChatMiniProgramClient;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class CollaborationIdentityApplicationService {

    private final WeChatMiniProgramClient wechat;
    private final ProviderIdentityBindingApplicationService bindings;
    private final CollaborationApplicationService collaboration;
    private final CollaborationIdentityProperties properties;
    private final CollaborationTokenCodec tokenCodec;
    private final PhoneNumberNormalizer phoneNormalizer;

    public CollaborationIdentityApplicationService(
        WeChatMiniProgramClient wechat,
        ProviderIdentityBindingApplicationService bindings,
        CollaborationApplicationService collaboration,
        CollaborationIdentityProperties properties,
        CollaborationTokenCodec tokenCodec,
        PhoneNumberNormalizer phoneNormalizer
    ) {
        this.wechat = wechat;
        this.bindings = bindings;
        this.collaboration = collaboration;
        this.properties = properties;
        this.tokenCodec = tokenCodec;
        this.phoneNormalizer = phoneNormalizer;
    }

    public IdentityLaunchResponse exchangeWechatCode(WeChatCodeExchangeRequest request) {
        var providerIdentity = wechat.exchangeCode(request.code());
        var verifiedPhone = wechat.exchangePhoneCode(request.phoneCode());
        String normalizedPhone = phoneNormalizer.normalizeTencentPhone(
            verifiedPhone.purePhoneNumber(),
            verifiedPhone.countryCode()
        );
        String tenantKey = properties.getWechat().getAppId();
        if (tenantKey == null || tenantKey.isBlank()) {
            throw new BusinessException(
                "COLLABORATION_WECHAT_NOT_CONFIGURED",
                "微信小程序身份服务尚未配置",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
        var verified = bindings.consumeHashedInvitation(
            CollaborationIdentityProvider.WECHAT_MINIPROGRAM,
            tenantKey,
            providerIdentity.openId(),
            tokenCodec.sha256(request.invitationToken()),
            normalizedPhone
        );
        var issued = collaboration.issueLaunchForVerifiedUser(
            verified.userId(),
            verified.projectId(),
            new LaunchRequest(verified.target(), verified.jobId())
        );
        return new IdentityLaunchResponse(issued.launchId(), issued.expiresAt());
    }
}
