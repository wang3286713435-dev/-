package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.security.CollaborationOriginGuard;
import com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationHttpBoundWorkspaceIdentityProvider;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthController;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthDtos.LobbyUser;
import com.zhuoyu.delivery.collaboration.webauth.CollaborationWebAuthService;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileCommandDtos.UploadPart;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileCommandDtos.UploadSession;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

class OfficeUploadTest {
    static final String ORIGIN = "https://collab.example.test";
    static final Instant NOW = Instant.parse("2026-11-24T01:00:00Z");
    static final long PROJECT = 844;
    static final String UPLOAD = "2f9fd377-1168-4fde-b3e4-af744ea59794";
    static final String OTHER_UPLOAD = "8d808ba6-e419-4f13-a4e9-52e7de86e573";
    static final String SHA = "a".repeat(64);
    static final String ISSUE = "/api/collaboration/projects/844/files-v2/uploads/" + UPLOAD
        + "/office-grants";
    static final String PUT = "/api/office-upload/v1/projects/844/uploads/" + UPLOAD
        + "/entries/1/parts/1";
    static final ProjectPermission PERMISSION = new ProjectPermission("FILE", "UPLOAD", DataScope.PROJECT);
    static final BoundWorkspaceIdentityProvider.Identity WHO = new BoundWorkspaceIdentityProvider.Identity(
        "private-internal-web-session", 81L, 2L);
    final Clock clock = mock(Clock.class);
    final WorkspaceAccessService workspace = mock(WorkspaceAccessService.class);
    final BoundWorkspaceIdentityProvider identity = mock(BoundWorkspaceIdentityProvider.class);
    final UnifiedFileCommandGateway files = mock(UnifiedFileCommandGateway.class);
    final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    final CollaborationProperties properties = new CollaborationProperties();
    OfficeUploadService service;

    @BeforeEach
    void setup() {
        properties.setPublicBaseUrl(ORIGIN);
        when(clock.instant()).thenReturn(NOW);
        when(identity.current()).thenReturn(Optional.of(WHO));
        when(workspace.requireBoundAccess(WHO.webSessionId(), 81L, 2L, PROJECT, PERMISSION))
            .thenReturn(context(31L, MemberType.INTERNAL));
        when(files.uploadSession(81L, PROJECT, UPLOAD)).thenReturn(session("UPLOADING", NOW.plusSeconds(900)));
        service = new OfficeUploadService(identity, workspace, files, mapper, clock);
    }

    @Test
    void issuesOnlyForOwnedOpenUploadAndCapsLifetime() {
        var issued = service.issue(PROJECT, UPLOAD);
        assertThat(issued.expiresAt()).isEqualTo(NOW.plusSeconds(600));
        assertThat(issued.toString()).doesNotContain(issued.grant());
        assertThat(issued.grant()).doesNotContain(WHO.webSessionId(), UPLOAD, "=");
        when(files.uploadSession(81L, PROJECT, UPLOAD)).thenReturn(session("PREPARED", NOW.plusSeconds(30)));
        assertThat(service.issue(PROJECT, UPLOAD).expiresAt()).isEqualTo(NOW.plusSeconds(30));
        when(files.uploadSession(81L, PROJECT, UPLOAD)).thenReturn(session("CANCELLED", NOW.plusSeconds(30)));
        rejects("UPLOAD_ENTRY_NOT_WRITABLE", () -> service.issue(PROJECT, UPLOAD));
        when(files.uploadSession(81L, PROJECT, UPLOAD)).thenReturn(session("PREPARED", NOW.minusSeconds(1)));
        rejects("UPLOAD_SESSION_EXPIRED", () -> service.issue(PROJECT, UPLOAD));
        when(files.uploadSession(81L, PROJECT, UPLOAD)).thenReturn(null);
        rejects("OFFICE_UPLOAD_GRANT_INVALID", () -> service.issue(PROJECT, UPLOAD));
    }

    @Test
    void noCookieIdentityOrNoCsrfMeansNoGrant() {
        when(identity.current()).thenReturn(Optional.empty());
        rejects("COLLAB_SESSION_EXPIRED", () -> service.issue(PROJECT, UPLOAD));
        when(identity.current()).thenThrow(new BusinessException("COLLAB_CSRF_INVALID", "denied", HttpStatus.FORBIDDEN));
        rejects("COLLAB_CSRF_INVALID", () -> service.issue(PROJECT, UPLOAD));
        verifyNoInteractions(files);
    }

    @Test
    void externalWorkspaceCannotIssue() {
        var nonEmployee = java.util.Arrays.stream(MemberType.values())
            .filter(type -> type != MemberType.INTERNAL).findFirst().orElseThrow();
        when(workspace.requireBoundAccess(WHO.webSessionId(), 81L, 2L, PROJECT, PERMISSION))
            .thenReturn(context(31L, nonEmployee));
        rejects("OFFICE_UPLOAD_GRANT_INVALID", () -> service.issue(PROJECT, UPLOAD));
        verifyNoInteractions(files);
    }

    @Test
    void grantsCannotCrossProjectOrUploadAndTamperingFailsClosed() {
        String grant = service.issue(PROJECT, UPLOAD).grant();
        rejects("OFFICE_UPLOAD_GRANT_INVALID", () -> store(grant, PROJECT + 1, UPLOAD));
        rejects("OFFICE_UPLOAD_GRANT_INVALID", () -> store(grant, PROJECT, OTHER_UPLOAD));
        rejects("OFFICE_UPLOAD_GRANT_INVALID", () -> store(null, PROJECT, UPLOAD));
        String changed = (grant.startsWith("A") ? "B" : "A") + grant.substring(1);
        rejects("OFFICE_UPLOAD_GRANT_INVALID", () -> store(changed, PROJECT, UPLOAD));
        rejects("OFFICE_UPLOAD_GRANT_INVALID", () -> store("A".repeat(1100), PROJECT, UPLOAD));
        verify(files, never()).storeUploadPart(any(), any(), any(), anyInt(), anyInt(), any(), any(), anyLong(), any());
    }

    @Test
    void expiryAndRestartNeverReachStorage() {
        String grant = service.issue(PROJECT, UPLOAD).grant();
        var restarted = new OfficeUploadService(identity, workspace, files, mapper, clock);
        rejects("OFFICE_UPLOAD_GRANT_INVALID", () -> restarted.store(grant, PROJECT, UPLOAD, 1, 1,
            SHA, null, 3, new ByteArrayInputStream(new byte[3])));
        when(clock.instant()).thenReturn(NOW.plusSeconds(600));
        rejects("OFFICE_UPLOAD_GRANT_EXPIRED", () -> store(grant, PROJECT, UPLOAD));
        verify(files, never()).storeUploadPart(any(), any(), any(), anyInt(), anyInt(), any(), any(), anyLong(), any());
    }

    @Test
    void revokedAndReplacedWorkspaceCannotReuseGrant() {
        String grant = service.issue(PROJECT, UPLOAD).grant();
        when(workspace.requireBoundAccess(WHO.webSessionId(), 81L, 2L, PROJECT, PERMISSION))
            .thenThrow(new BusinessException("COLLAB_SESSION_EXPIRED", "expired", HttpStatus.UNAUTHORIZED))
            .thenReturn(context(32L, MemberType.INTERNAL));
        rejects("COLLAB_SESSION_EXPIRED", () -> store(grant, PROJECT, UPLOAD));
        rejects("OFFICE_UPLOAD_GRANT_INVALID", () -> store(grant, PROJECT, UPLOAD));
        verify(files, never()).storeUploadPart(any(), any(), any(), anyInt(), anyInt(), any(), any(), anyLong(), any());
    }

    @Test
    void keepsPositiveOrdinalAndPartAndDelegatesBytesAndIdempotentReceipt() throws Exception {
        String grant = service.issue(PROJECT, UPLOAD).grant();
        when(files.storeUploadPart(eq(81L), eq(PROJECT), eq(UPLOAD), eq(1), eq(1),
            eq(SHA), eq(null), eq(3L), any())).thenAnswer(invocation -> {
                assertThat(invocation.<java.io.InputStream>getArgument(8).readAllBytes())
                    .isEqualTo(new byte[3]);
                return new UploadPart(1, 3, true, "UPLOADING");
            });
        assertThat(store(grant, PROJECT, UPLOAD).idempotent()).isTrue();
        verify(workspace, times(2)).requireBoundAccess(WHO.webSessionId(), 81L, 2L, PROJECT, PERMISSION);
        verify(identity).current();
    }

    @Test
    void httpUsesOnlyGrantForPartAndDoesNotTrustCookieOrWrongOrigin() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new OfficeUploadController(service,
            new CollaborationOriginGuard(properties))).setControllerAdvice(new GlobalExceptionHandler()).build();
        var response = mvc.perform(post(ISSUE).header("Origin", ORIGIN))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data.expiresAt").exists()).andReturn();
        String grant = mapper.readTree(response.getResponse().getContentAsString()).at("/data/grant").asText();
        when(files.storeUploadPart(eq(81L), eq(PROJECT), eq(UPLOAD), eq(1), eq(1),
            eq(SHA), eq(null), eq(3L), any())).thenReturn(new UploadPart(1, 3, false, "UPLOADING"));
        mvc.perform(put(PUT).header("Origin", ORIGIN).header("X-Zhuoyu-Upload-Grant", grant)
                .header("X-Upload-Part-Checksum", SHA).contentType("application/octet-stream")
                .content(new byte[3]))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.receivedBytes").value(3));
        mvc.perform(put(PUT).header("Origin", "https://other.example.test")
                .header("X-Zhuoyu-Upload-Grant", grant).contentType("application/octet-stream"))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("COLLABORATION_ORIGIN_INVALID"));
        mvc.perform(put(PUT).header("Origin", ORIGIN).header("Cookie", "ignored=fake")
                .contentType("application/octet-stream"))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OFFICE_UPLOAD_GRANT_INVALID"));
        mvc.perform(post(PUT).header("Origin", ORIGIN).header("X-Zhuoyu-Upload-Grant", grant))
            .andExpect(status().isMethodNotAllowed());
        mvc.perform(put(PUT.replace("/entries/1/", "/entries/0/")).header("Origin", ORIGIN)
                .header("X-Zhuoyu-Upload-Grant", grant).contentType("application/octet-stream"))
            .andExpect(status().isBadRequest());
        verify(files, times(1)).storeUploadPart(any(), any(), any(), anyInt(), anyInt(), any(), any(), anyLong(), any());
    }

    @Test
    void corsAllowsOnlyApprovedOriginAndPartRouteAndNeverCookies() {
        var source = OfficeUploadConfiguration.partCors(properties);
        var request = new MockHttpServletRequest("OPTIONS", PUT);
        CorsConfiguration config = source.getCorsConfiguration(request);
        assertThat(config.checkOrigin(ORIGIN)).isEqualTo(ORIGIN);
        assertThat(config.checkOrigin("https://collab.example.test.evil.test")).isNull();
        assertThat(config.getAllowCredentials()).isFalse();
        assertThat(config.getAllowedMethods()).containsExactly("PUT");
        assertThat(config.getAllowedHeaders()).containsExactly(
            "Content-Type", "X-Zhuoyu-Upload-Grant", "X-Upload-Part-Checksum", "X-Upload-Content-Type");
        assertThat(source.getCorsConfiguration(new MockHttpServletRequest("OPTIONS", ISSUE))).isNull();
        assertThat(source.getCorsConfiguration(new MockHttpServletRequest("OPTIONS", PUT + "/extra"))).isNull();
    }

    @Test
    void springFilterChainsRequireRealCookieAndCsrfAdapterAndProtectAdjacentRoutes() throws Exception {
        var auth = mock(CollaborationWebAuthService.class);
        when(auth.requireLobbyUserAndCsrf("test-cookie", null))
            .thenThrow(new BusinessException("COLLAB_CSRF_INVALID", "denied", HttpStatus.FORBIDDEN));
        when(auth.requireLobbyUserAndCsrf("test-cookie", "test-csrf"))
            .thenReturn(new LobbyUser(81L, null, WHO.webSessionId(), 2L, NOW.plusSeconds(900)));
        try (var ctx = contextWithFilters(true, auth)) {
            var probe = new MockHttpServletRequest("POST", ISSUE);
            probe.setServletPath(ISSUE);
            var filter = ctx.getBean("springSecurityFilterChain", org.springframework.security.web.FilterChainProxy.class);
            assertThat(filter.getFilterChains().getFirst()).isEqualTo(ctx.getBean("officeUploadSecurityFilterChain"));
            assertThat(ctx.getBean("officeUploadSecurityFilterChain", SecurityFilterChain.class).matches(probe)).isTrue();
            var mvc = MockMvcBuilders.webAppContextSetup(ctx)
                .addFilters(ctx.getBean("springSecurityFilterChain", Filter.class)).build();
            var login = new Cookie(CollaborationWebAuthController.LOBBY_COOKIE, "test-cookie");
            mvc.perform(post(ISSUE).with(atHost("collab.example.test")).header("Origin", ORIGIN))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("COLLAB_SESSION_EXPIRED"));
            mvc.perform(post(ISSUE).with(atHost("collab.example.test")).header("Origin", ORIGIN).cookie(login))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("COLLAB_CSRF_INVALID"));
            var response = mvc.perform(post(ISSUE).with(atHost("collab.example.test")).header("Origin", ORIGIN)
                    .cookie(login).header("X-CSRF-Token", "test-csrf"))
                .andExpect(status().isOk()).andReturn();
            String grant = mapper.readTree(response.getResponse().getContentAsString()).at("/data/grant").asText();
            assertThat(grant).isNotBlank();
            mvc.perform(options(PUT).with(atHost("office.example.test")).header("Origin", ORIGIN)
                    .header("Access-Control-Request-Method", "PUT")
                    .header("Access-Control-Request-Headers", "Content-Type,X-Zhuoyu-Upload-Grant,X-Upload-Part-Checksum"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", ORIGIN))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
            mvc.perform(options(PUT).with(atHost("office.example.test")).header("Origin", "https://wrong.example.test")
                    .header("Access-Control-Request-Method", "PUT"))
                .andExpect(status().isForbidden()).andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
            mvc.perform(options(PUT).with(atHost("office.example.test")).header("Origin", ORIGIN)
                    .header("Access-Control-Request-Method", "PUT")
                    .header("Access-Control-Request-Headers", "Authorization"))
                .andExpect(status().isForbidden());
            when(files.storeUploadPart(eq(81L), eq(PROJECT), eq(UPLOAD), eq(1), eq(1),
                eq(SHA), eq(null), eq(3L), any())).thenReturn(new UploadPart(1, 3, false, "UPLOADING"));
            mvc.perform(put(PUT).with(atHost("office.example.test")).header("Origin", ORIGIN)
                    .header("X-Zhuoyu-Upload-Grant", grant).header("X-Upload-Part-Checksum", SHA)
                    .contentType("application/octet-stream").content(new byte[3]))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", ORIGIN))
                .andExpect(jsonPath("$.data.partNumber").value(1));
            mvc.perform(post(PUT).with(atHost("office.example.test")).header("Origin", ORIGIN)
                    .header("X-Zhuoyu-Upload-Grant", grant)).andExpect(status().isForbidden());
            mvc.perform(put(PUT + "/extra").with(atHost("office.example.test")).header("Origin", ORIGIN)
                    .header("X-Zhuoyu-Upload-Grant", grant)).andExpect(status().isForbidden());
            mvc.perform(post(ISSUE.replace("/office-grants", "/entries/1:finalize"))
                    .with(atHost("collab.example.test")).header("Origin", ORIGIN)
                    .header("X-Zhuoyu-Upload-Grant", grant)).andExpect(status().isForbidden());
        }
    }

    @Test
    void missingFeatureFlagDoesNotRegisterControllerOrSecurityChain() {
        try (var ctx = contextWithFilters(false, mock(CollaborationWebAuthService.class))) {
            assertThat(ctx.getBeansOfType(OfficeUploadController.class)).isEmpty();
            assertThat(ctx.getBeansOfType(OfficeUploadService.class)).isEmpty();
            assertThat(ctx.containsBean("officeUploadSecurityFilterChain")).isFalse();
        }
    }

    private AnnotationConfigWebApplicationContext contextWithFilters(boolean enabled, CollaborationWebAuthService auth) {
        var ctx = new AnnotationConfigWebApplicationContext();
        ctx.setServletContext(new MockServletContext());
        if (enabled) {
            ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test-enable",
                java.util.Map.of(OfficeUploadConfiguration.ENABLED, "true")));
        }
        ctx.register(MockSecurity.class, OfficeUploadConfiguration.class, OfficeUploadController.class,
            GlobalExceptionHandler.class);
        ctx.addBeanFactoryPostProcessor(factory -> {
            factory.registerSingleton("clock", clock);
            factory.registerSingleton("properties", properties);
            factory.registerSingleton("mapper", mapper);
            factory.registerSingleton("workspace", workspace);
            factory.registerSingleton("files", files);
            var guard = new CollaborationOriginGuard(properties);
            factory.registerSingleton("collaborationOriginGuard", guard);
            factory.registerSingleton("boundIdentity", new CollaborationHttpBoundWorkspaceIdentityProvider(
                auth, guard, properties));
        });
        ctx.refresh();
        return ctx;
    }

    private static RequestPostProcessor atHost(String host) {
        return req -> {
            req.setSecure(true);
            req.setScheme("https");
            req.setServerPort(443);
            req.setServerName(host);
            req.setServletPath(req.getRequestURI());
            req.setPathInfo(null);
            return req;
        };
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    @EnableWebMvc
    static class MockSecurity {
        @Bean
        SecurityFilterChain fallback(HttpSecurity http) throws Exception {
            return http.authorizeHttpRequests(auth -> auth.anyRequest().denyAll()).build();
        }
    }

    private UploadPart store(String grant, long project, String upload) {
        return service.store(grant, project, upload, 1, 1, SHA, null, 3, new ByteArrayInputStream(new byte[3]));
    }

    private WorkspaceAccessContext context(long session, MemberType type) {
        return new WorkspaceAccessContext(session, 81L, PROJECT, 9L, type, 7, NOW.plusSeconds(1200));
    }

    private UploadSession session(String state, Instant expires) {
        return new UploadSession(UPLOAD, Long.toString(PROJECT), state, expires.toString(), List.of());
    }

    private static void rejects(String code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,
            failure -> assertThat(failure.getCode()).isEqualTo(code));
    }
}
