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
import com.zhuoyu.delivery.collaboration.security.CollaborationOriginGuard;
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

    private static final String COLLAB_ORIGIN = "https://collab.zhuoyusmart.top";

    private CollaborationWebAuthService service;
    private CollaborationLaunchExchangeService launchExchangeService;
    private CollaborationProperties properties;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(CollaborationWebAuthService.class);
        launchExchangeService = mock(CollaborationLaunchExchangeService.class);
        properties = new CollaborationProperties();
        mockMvc = MockMvcBuilders.standaloneSetup(new CollaborationWebAuthController(
                service,
                launchExchangeService,
                properties,
                new CollaborationOriginGuard(properties)
            ))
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
            "内部员工",
            UserAccountType.COMPANY,
            Instant.parse("2026-07-13T20:00:00Z"),
            "csrf-login-a",
            Instant.parse("2026-07-13T12:10:00Z")
        );
        when(service.passwordLogin("13800138000", "strong-password"))
            .thenReturn(new CollaborationWebAuthDtos.IssuedLobbySession(
                "raw-cookie-secret",
                session,
                Duration.ofHours(8)
            ));

        mockMvc.perform(post("/api/collaboration/auth/password-login")
                .header("Origin", COLLAB_ORIGIN)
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
            .andExpect(jsonPath("$.data.displayName").value("内部员工"))
            .andExpect(jsonPath("$.data.accountType").value("COMPANY"))
            .andExpect(jsonPath("$.data.expiresAt").value("2026-07-13T20:00:00Z"))
            .andExpect(jsonPath("$.data.csrfToken").value("csrf-login-a"))
            .andExpect(jsonPath("$.data.csrfExpiresAt").value("2026-07-13T12:10:00Z"))
            .andExpect(jsonPath("$.data.sid").doesNotExist())
            .andExpect(jsonPath("$.data.webSessionId").doesNotExist())
            .andExpect(jsonPath("$.data.accountAuthVersion").doesNotExist())
            .andExpect(jsonPath("$.data.rawToken").doesNotExist())
            .andExpect(jsonPath("$.data.sessionToken").doesNotExist())
            .andExpect(jsonPath("$.data.token").doesNotExist());
    }

    @Test
    void launchExchangeSetsOnlyHardenedLobbyCookieAndReturnsOneCsrfWithoutWorkspaceSecret() throws Exception {
        when(launchExchangeService.exchange("one-time-launch-ticket")).thenReturn(
            new CollaborationWebAuthDtos.IssuedLaunchExchange(
                "launch-lobby-cookie-secret",
                new CollaborationWebAuthDtos.LaunchExchangeSession(
                    503L,
                    "C塔项目",
                    "PROJECT_OWNER",
                    "项目负责人",
                    "/p/503/bim?jobId=12",
                    Instant.parse("2026-07-13T12:30:00Z"),
                    "csrf-launch-a",
                    Instant.parse("2026-07-13T12:10:00Z")
                ),
                Duration.ofHours(2)
            )
        );

        mockMvc.perform(post("/api/collaboration/auth/exchange")
                .header("Origin", COLLAB_ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"launchId\":\"one-time-launch-ticket\"}"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(header().string("Set-Cookie", Matchers.allOf(
                Matchers.containsString("ZHUOYU_COLLAB_LOBBY=launch-lobby-cookie-secret"),
                Matchers.containsString("Path=/api/collaboration"),
                Matchers.containsString("Max-Age=7200"),
                Matchers.containsString("Secure"),
                Matchers.containsString("HttpOnly"),
                Matchers.containsString("SameSite=Lax")
            )))
            .andExpect(header().string("Set-Cookie", Matchers.not(
                Matchers.containsString("Domain=")
            )))
            .andExpect(jsonPath("$.data.projectId").value(503))
            .andExpect(jsonPath("$.data.targetPath").value("/p/503/bim?jobId=12"))
            .andExpect(jsonPath("$.data.csrfToken").value("csrf-launch-a"))
            .andExpect(jsonPath("$.data.csrfExpiresAt").value("2026-07-13T12:10:00Z"))
            .andExpect(jsonPath("$.data.sessionToken").doesNotExist())
            .andExpect(jsonPath("$.data.sid").doesNotExist())
            .andExpect(jsonPath("$.data.webSessionId").doesNotExist())
            .andExpect(jsonPath("$.data.accountAuthVersion").doesNotExist())
            .andExpect(jsonPath("$.data.rawToken").doesNotExist())
            .andExpect(jsonPath("$.data.lobbyToken").doesNotExist())
            .andExpect(jsonPath("$.data.cookieValue").doesNotExist())
            .andExpect(jsonPath("$.data.token").doesNotExist());

        verify(launchExchangeService).exchange("one-time-launch-ticket");
    }

    @Test
    void launchExchangeRejectsMissingOrWrongOriginBeforeConsumingTheTicket() throws Exception {
        String body = "{\"launchId\":\"one-time-launch-ticket\"}";

        mockMvc.perform(post("/api/collaboration/auth/exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("COLLABORATION_ORIGIN_INVALID"));
        mockMvc.perform(post("/api/collaboration/auth/exchange")
                .header("Origin", "https://collab.zhuoyusmart.top.evil.example")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("COLLABORATION_ORIGIN_INVALID"));

        verify(launchExchangeService, org.mockito.Mockito.never()).exchange(any());
    }

    @Test
    void passwordLoginRejectsBlankCredentialsBeforeCallingTheService() throws Exception {
        mockMvc.perform(post("/api/collaboration/auth/password-login")
                .header("Origin", COLLAB_ORIGIN)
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
                .header("Origin", COLLAB_ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginName\":\"employee\",\"password\":\"password\"}"))
            .andExpect(status().isOk())
            .andExpect(header().string("Set-Cookie", Matchers.not(Matchers.containsString("Secure"))));
    }

    @Test
    void logoutRevokesTheCurrentLobbySessionAndAlwaysClearsTheCookie() throws Exception {
        mockMvc.perform(post("/api/collaboration/auth/logout")
                .header("Origin", COLLAB_ORIGIN)
                .header("X-CSRF-Token", "csrf-logout-a")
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

        verify(service).logout("raw-cookie-secret", "csrf-logout-a");
    }

    @Test
    void csrfBootstrapUsesTheCookieAndExactOriginWithoutReplacingTheCookie() throws Exception {
        when(service.bootstrapCsrf("raw-cookie-secret")).thenReturn(
            new CollaborationWebAuthDtos.CsrfTokenResponse(
                "csrf-tab-b",
                Instant.parse("2026-07-13T12:10:00Z")
            )
        );

        mockMvc.perform(post("/api/collaboration/auth/csrf:bootstrap")
                .header("Origin", COLLAB_ORIGIN)
                .cookie(new Cookie("ZHUOYU_COLLAB_LOBBY", "raw-cookie-secret")))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(header().doesNotExist("Set-Cookie"))
            .andExpect(jsonPath("$.data.csrfToken").value("csrf-tab-b"))
            .andExpect(jsonPath("$.data.expiresAt").value("2026-07-13T12:10:00Z"));

        verify(service).bootstrapCsrf("raw-cookie-secret");
    }

    @Test
    void passwordLoginRejectsMissingOrWrongOriginBeforeCallingTheService() throws Exception {
        String body = "{\"loginName\":\"employee\",\"password\":\"password\"}";

        mockMvc.perform(post("/api/collaboration/auth/password-login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("COLLABORATION_ORIGIN_INVALID"));
        mockMvc.perform(post("/api/collaboration/auth/password-login")
                .header("Origin", "https://collab.zhuoyusmart.top.evil.example")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("COLLABORATION_ORIGIN_INVALID"));

        verify(service, org.mockito.Mockito.never()).passwordLogin(any(), any());
    }
}
