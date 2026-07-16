package com.zhuoyu.delivery.collaboration.webauth;

import com.fasterxml.jackson.databind.SerializationFeature;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationWebAuthControllerTest {

    private CollaborationWebAuthService service;
    private CollaborationProperties properties;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(CollaborationWebAuthService.class);
        properties = new CollaborationProperties();
        mockMvc = MockMvcBuilders.standaloneSetup(new CollaborationWebAuthController(service, properties))
            .setMessageConverters(new MappingJackson2HttpMessageConverter(
                Jackson2ObjectMapperBuilder.json()
                    .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                    .build()
            ))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void passwordLoginReturnsOnlyPublicSessionFieldsAndSetsTheHardenedLobbyCookie() throws Exception {
        var session = new CollaborationWebAuthDtos.CollaborationLoginSession(
            9L,
            "外部参建方",
            UserAccountType.COLLAB_EXTERNAL,
            Instant.parse("2026-07-13T20:00:00Z")
        );
        when(service.passwordLogin("13800138000", "strong-password"))
            .thenReturn(new CollaborationWebAuthDtos.IssuedLobbySession(
                "raw-cookie-secret",
                session,
                Duration.ofHours(8)
            ));

        mockMvc.perform(post("/api/collaboration/auth/password-login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"loginName":"13800138000","password":"strong-password"}
                    """))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(header().string("Set-Cookie", Matchers.allOf(
                Matchers.containsString("ZHUOYU_COLLAB_LOBBY=raw-cookie-secret"),
                Matchers.containsString("Path=/api/collaboration"),
                Matchers.containsString("Max-Age=28800"),
                Matchers.containsString("Secure"),
                Matchers.containsString("HttpOnly"),
                Matchers.containsString("SameSite=Lax")
            )))
            .andExpect(jsonPath("$.data.userId").value(9))
            .andExpect(jsonPath("$.data.displayName").value("外部参建方"))
            .andExpect(jsonPath("$.data.accountType").value("COLLAB_EXTERNAL"))
            .andExpect(jsonPath("$.data.expiresAt").value("2026-07-13T20:00:00Z"))
            .andExpect(jsonPath("$.data.rawToken").doesNotExist())
            .andExpect(jsonPath("$.data.sessionToken").doesNotExist());
    }

    @Test
    void passwordLoginRejectsBlankCredentialsBeforeCallingTheService() throws Exception {
        mockMvc.perform(post("/api/collaboration/auth/password-login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginName\":\" \",\"password\":\"\"}"))
            .andExpect(status().isBadRequest());

        verify(service, org.mockito.Mockito.never()).passwordLogin(any(), any());
    }

    @Test
    void secureFlagFollowsConfigurationForLocalSameOriginDevelopment() throws Exception {
        properties.setViewerCookieSecure(false);
        var session = new CollaborationWebAuthDtos.CollaborationLoginSession(
            7L,
            "内部员工",
            UserAccountType.COMPANY,
            Instant.parse("2026-07-13T20:00:00Z")
        );
        when(service.passwordLogin(any(), any())).thenReturn(new CollaborationWebAuthDtos.IssuedLobbySession(
            "local-cookie-secret",
            session,
            Duration.ofHours(8)
        ));

        mockMvc.perform(post("/api/collaboration/auth/password-login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginName\":\"employee\",\"password\":\"password\"}"))
            .andExpect(status().isOk())
            .andExpect(header().string("Set-Cookie", Matchers.not(Matchers.containsString("Secure"))));
    }

    @Test
    void logoutRevokesTheCurrentLobbySessionAndAlwaysClearsTheCookie() throws Exception {
        mockMvc.perform(post("/api/collaboration/auth/logout")
                .cookie(new Cookie("ZHUOYU_COLLAB_LOBBY", "raw-cookie-secret")))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(header().string("Set-Cookie", Matchers.allOf(
                Matchers.containsString("ZHUOYU_COLLAB_LOBBY="),
                Matchers.containsString("Path=/api/collaboration"),
                Matchers.containsString("Max-Age=0"),
                Matchers.containsString("Secure"),
                Matchers.containsString("HttpOnly"),
                Matchers.containsString("SameSite=Lax")
            )))
            .andExpect(jsonPath("$.code").value("OK"));

        verify(service).logout("raw-cookie-secret");
    }
}
