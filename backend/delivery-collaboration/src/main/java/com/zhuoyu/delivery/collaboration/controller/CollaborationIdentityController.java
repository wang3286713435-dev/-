package com.zhuoyu.delivery.collaboration.controller;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.identity.CollaborationIdentityApplicationService;
import com.zhuoyu.delivery.collaboration.identity.IdentityDtos;
import com.zhuoyu.delivery.collaboration.identity.IdentityDtos.IdentityLaunchResponse;
import com.zhuoyu.delivery.collaboration.identity.IdentityDtos.InvitationRequest;
import com.zhuoyu.delivery.collaboration.identity.IdentityDtos.InvitationResponse;
import com.zhuoyu.delivery.collaboration.identity.IdentityDtos.WeChatCodeExchangeRequest;
import com.zhuoyu.delivery.collaboration.identity.ProjectInvitationApplicationService;
import com.zhuoyu.delivery.collaboration.identity.WeComIdentityApplicationService;
import com.zhuoyu.delivery.collaboration.security.CollaborationExternalMembersFeatureGate;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CollaborationIdentityController {

    public static final String WECOM_STATE_COOKIE = "ZHUOYU_COLLAB_WECOM_STATE";
    private static final String WECOM_CALLBACK_PATH = "/api/collaboration/auth/wecom/callback";
    private final ProjectInvitationApplicationService invitations;
    private final CollaborationIdentityApplicationService identities;
    private final WeComIdentityApplicationService wecom;
    private final CollaborationExternalMembersFeatureGate featureGate;

    public CollaborationIdentityController(
        ProjectInvitationApplicationService invitations,
        CollaborationIdentityApplicationService identities,
        WeComIdentityApplicationService wecom,
        CollaborationProperties properties
    ) {
        this.invitations = invitations;
        this.identities = identities;
        this.wecom = wecom;
        this.featureGate = new CollaborationExternalMembersFeatureGate(
            properties.isExternalMembersEnabled()
        );
    }

    @PostMapping("/api/collaboration/projects/{projectId}/invitations")
    public ResponseEntity<ApiResponse<InvitationResponse>> createInvitation(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String sessionToken,
        @Valid @RequestBody InvitationRequest request
    ) {
        featureGate.requireEnabled();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(invitations.createInvitation(projectId, sessionToken, request)));
    }

    @PostMapping("/api/collaboration/auth/wechat/code-exchange")
    public ResponseEntity<IdentityLaunchResponse> exchangeWechatCode(
        @Valid @RequestBody WeChatCodeExchangeRequest request
    ) {
        featureGate.requireEnabled();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(identities.exchangeWechatCode(request));
    }

    @PostMapping(
        value = "/api/collaboration/auth/wecom/start",
        consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE
    )
    public ResponseEntity<Void> startWeCom(
        HttpServletRequest servletRequest,
        @RequestParam(required = false) String invitationToken,
        @RequestParam(required = false) Long projectId,
        @RequestParam(required = false) String target,
        @RequestParam(required = false) Long jobId
    ) {
        featureGate.requireEnabled();
        if (servletRequest.getQueryString() != null && !servletRequest.getQueryString().isBlank()) {
            throw new BusinessException(
                "COLLABORATION_WECOM_STATE_INVALID",
                "企业微信登录参数必须通过表单提交",
                HttpStatus.BAD_REQUEST
            );
        }
        var start = wecom.start(new IdentityDtos.WeComStartRequest(invitationToken, projectId, target, jobId));
        ResponseCookie stateCookie = stateCookie(start.state(), Duration.ofMinutes(5));
        return ResponseEntity.status(HttpStatus.SEE_OTHER)
            .cacheControl(CacheControl.noStore())
            .location(start.authorizeUri())
            .header(HttpHeaders.SET_COOKIE, stateCookie.toString())
            .build();
    }

    @GetMapping(WECOM_CALLBACK_PATH)
    public ResponseEntity<Void> callbackWeCom(
        @RequestParam(required = false) String code,
        @RequestParam(required = false) String state,
        @CookieValue(name = WECOM_STATE_COOKIE, required = false) String cookieState
    ) {
        featureGate.requireEnabled();
        try {
            var callback = wecom.callback(code, state, cookieState);
            return redirectAndClearState(callback.redirectUrl());
        } catch (BusinessException exception) {
            // Fixed same-origin failure page: never reflect provider details or accept a return URL.
            return redirectAndClearState("/wecom-error");
        }
    }

    private ResponseCookie stateCookie(String value, Duration maxAge) {
        return ResponseCookie.from(WECOM_STATE_COOKIE, value)
            .httpOnly(true)
            .secure(true)
            .sameSite("Lax")
            .path(WECOM_CALLBACK_PATH)
            .maxAge(maxAge)
            .build();
    }

    private ResponseEntity<Void> redirectAndClearState(String location) {
        return ResponseEntity.status(HttpStatus.FOUND)
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.LOCATION, location)
            .header(HttpHeaders.SET_COOKIE, stateCookie("", Duration.ZERO).toString())
            .build();
    }
}
