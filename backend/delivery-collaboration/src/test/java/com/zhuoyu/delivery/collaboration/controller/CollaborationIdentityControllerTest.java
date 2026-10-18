package com.zhuoyu.delivery.collaboration.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.identity.CollaborationIdentityApplicationService;
import com.zhuoyu.delivery.collaboration.identity.IdentityDtos;
import com.zhuoyu.delivery.collaboration.identity.ProjectInvitationApplicationService;
import com.zhuoyu.delivery.collaboration.identity.WeComIdentityApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.net.URI;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationIdentityControllerTest {

    private ProjectInvitationApplicationService invitations;
    private CollaborationIdentityApplicationService identities;
    private WeComIdentityApplicationService wecom;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        invitations = mock(ProjectInvitationApplicationService.class);
        identities = mock(CollaborationIdentityApplicationService.class);
        wecom = mock(WeComIdentityApplicationService.class);
        CollaborationProperties properties = new CollaborationProperties();
        properties.setExternalMembersEnabled(true);
        mockMvc = MockMvcBuilders.standaloneSetup(
            new CollaborationIdentityController(invitations, identities, wecom, properties)
        ).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void gateARejectsEveryLegacyExternalIdentityFlow() throws Exception {
        MockMvc gated = MockMvcBuilders.standaloneSetup(
            new CollaborationIdentityController(
                invitations,
                identities,
                wecom,
                new CollaborationProperties()
            )
        ).setControllerAdvice(new GlobalExceptionHandler()).build();

        gated.perform(post("/api/collaboration/projects/503/invitations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"phoneNumber\":\"13800138000\",\"provider\":\"WECHAT_MINIPROGRAM\",\"target\":\"BIM\",\"jobId\":12}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));
        gated.perform(post("/api/collaboration/auth/wechat/code-exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"wx-code\",\"phoneCode\":\"phone-code\",\"invitationToken\":\"invite-token\"}"))
            .andExpect(status().isForbidden());
        gated.perform(post("/api/collaboration/auth/wecom/start")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("invitationToken", "invite-token"))
            .andExpect(status().isForbidden());
        gated.perform(get("/api/collaboration/auth/wecom/callback")
                .param("code", "one-use-code")
                .param("state", "abc"))
            .andExpect(status().isForbidden());

        verifyNoInteractions(invitations, identities, wecom);
    }

    @Test
    void invitationAndWechatExchangeKeepFrozenMobileContract() throws Exception {
        when(invitations.createInvitation(any(), any(), any())).thenReturn(new IdentityDtos.InvitationResponse(
            "invite-token", Instant.parse("2026-07-13T06:30:00Z"),
            "pages/viewer/index?invitationToken=invite-token"
        ));
        mockMvc.perform(post("/api/collaboration/projects/503/invitations")
                .header(CollaborationController.SESSION_HEADER, "workspace-session")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"phoneNumber":"13800138000","provider":"WECHAT_MINIPROGRAM","target":"BIM","jobId":12}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.entryPath")
                .value("pages/viewer/index?invitationToken=invite-token"));

        when(identities.exchangeWechatCode(any())).thenReturn(new IdentityDtos.IdentityLaunchResponse(
            "web-launch", Instant.parse("2026-07-13T06:02:00Z")
        ));
        mockMvc.perform(post("/api/collaboration/auth/wechat/code-exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"wx-code\",\"phoneCode\":\"phone-code\",\"invitationToken\":\"invite-token\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.webViewLaunchId").value("web-launch"));
    }

    @Test
    void wecomStartAndCallbackUseRedirectsAndOneTimeSecureStateCookie() throws Exception {
        when(wecom.start(any())).thenReturn(new IdentityDtos.WeComStartResult(
            URI.create("https://open.weixin.qq.com/connect/oauth2/authorize?state=abc"),
            "abc",
            Instant.parse("2026-07-13T06:05:00Z")
        ));
        mockMvc.perform(post("/api/collaboration/auth/wecom/start")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("invitationToken", "invite-token"))
            .andExpect(status().isSeeOther())
            .andExpect(header().string("Location", "https://open.weixin.qq.com/connect/oauth2/authorize?state=abc"))
            .andExpect(cookie().httpOnly("ZHUOYU_COLLAB_WECOM_STATE", true))
            .andExpect(cookie().secure("ZHUOYU_COLLAB_WECOM_STATE", true));

        when(wecom.callback("one-use-code", "abc", "abc"))
            .thenReturn(new IdentityDtos.WeComCallbackResult(
                "https://collab.zhuoyusmart.top/launch#launchId=normal-launch"
            ));
        mockMvc.perform(get("/api/collaboration/auth/wecom/callback")
                .param("code", "one-use-code")
                .param("state", "abc")
                .cookie(new jakarta.servlet.http.Cookie("ZHUOYU_COLLAB_WECOM_STATE", "abc")))
            .andExpect(status().isFound())
            .andExpect(header().string(
                "Location", "https://collab.zhuoyusmart.top/launch#launchId=normal-launch"
            ))
            .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("Max-Age=0")));

        when(wecom.callback(null, null, "stale-state")).thenThrow(new BusinessException(
            "COLLABORATION_WECOM_STATE_INVALID", "provider detail must not escape", HttpStatus.UNAUTHORIZED
        ));
        mockMvc.perform(get("/api/collaboration/auth/wecom/callback")
                .cookie(new jakarta.servlet.http.Cookie("ZHUOYU_COLLAB_WECOM_STATE", "stale-state")))
            .andExpect(status().isFound())
            .andExpect(header().string("Location", "/wecom-error"))
            .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("Max-Age=0")));
    }

    @Test
    void wecomStartRejectsGetWithMethodNotAllowedInsteadOfInternalError() throws Exception {
        mockMvc.perform(get("/api/collaboration/auth/wecom/start"))
            .andExpect(status().isMethodNotAllowed())
            .andExpect(jsonPath("$.code").value("CORE_METHOD_NOT_ALLOWED"))
            .andExpect(jsonPath("$.message").value("请求方式不允许"));
    }
}
