package com.zhuoyu.delivery.core.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtAuthenticationFilter;
import com.zhuoyu.delivery.core.auth.infrastructure.JwtTokenProvider;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.config.annotation.ObjectPostProcessor;
import org.springframework.security.config.annotation.authentication.builders.AuthenticationManagerBuilder;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;

class SecurityConfigMessagingBoundaryContractTest {

    private static final int APPLICATION_AUTHENTICATION_REACHED = 299;

    private FilterChainProxy springSecurity;

    @BeforeEach
    void setUp() throws Exception {
        springSecurity = new FilterChainProxy(buildSecurityFilterChain());
        springSecurity.afterPropertiesSet();
    }

    @ParameterizedTest
    @MethodSource("approvedWorkspaceRoutes")
    void approvedMethodAndPathReachApplicationWorkspaceAuthentication(
        HttpMethod method,
        String path
    ) throws Exception {
        MockHttpServletResponse response = perform(method, path);

        assertThat(response.getStatus()).isEqualTo(APPLICATION_AUTHENTICATION_REACHED);
    }

    @ParameterizedTest
    @MethodSource("unapprovedMethodOrPathVariants")
    void wrongMethodAndBroaderPathStayJwtProtected(HttpMethod method, String path)
        throws Exception {
        MockHttpServletResponse response = perform(method, path);

        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
        assertThat(response.getContentAsString()).contains("CORE_AUTH_UNAUTHORIZED");
    }

    @Test
    void auditRouteIsGetOnlyAndCannotMatchDescendants() throws Exception {
        assertThat(perform(HttpMethod.GET, "/api/collaboration/projects/17/audit-events").getStatus())
            .isEqualTo(APPLICATION_AUTHENTICATION_REACHED);
        assertThat(perform(HttpMethod.POST, "/api/collaboration/projects/17/audit-events").getStatus())
            .isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
        assertThat(perform(HttpMethod.GET, "/api/collaboration/projects/17/audit-events/export").getStatus())
            .isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
    }

    @ParameterizedTest
    @MethodSource("approvedBimViewerSessionRoutes")
    void bimViewerShortSessionReadsReachTheControllerWithoutJwt(
        HttpMethod method,
        String path
    ) throws Exception {
        assertThat(perform(method, path).getStatus())
            .isEqualTo(APPLICATION_AUTHENTICATION_REACHED);
    }

    @ParameterizedTest
    @MethodSource("jwtProtectedBimViewerRoutes")
    void bimViewerCatalogAndLaunchRoutesRemainJwtProtected(
        HttpMethod method,
        String path
    ) throws Exception {
        MockHttpServletResponse response = perform(method, path);

        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
        assertThat(response.getContentAsString()).contains("CORE_AUTH_UNAUTHORIZED");
    }

    private MockHttpServletResponse perform(HttpMethod method, String path) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method.name(), path);
        request.setServletPath(path);
        MockHttpServletResponse response = new MockHttpServletResponse();
        springSecurity.doFilter(request, response, (servletRequest, servletResponse) ->
            ((HttpServletResponse) servletResponse).setStatus(APPLICATION_AUTHENTICATION_REACHED)
        );
        return response;
    }

    private SecurityFilterChain buildSecurityFilterChain() throws Exception {
        StaticApplicationContext applicationContext = new StaticApplicationContext();
        ObjectPostProcessor<Object> objectPostProcessor = new ObjectPostProcessor<>() {
            @Override
            public <O> O postProcess(O object) {
                return object;
            }
        };
        AuthenticationManagerBuilder authenticationManagerBuilder =
            new AuthenticationManagerBuilder(objectPostProcessor);
        Map<Class<?>, Object> sharedObjects = new HashMap<>();
        sharedObjects.put(ApplicationContext.class, applicationContext);
        HttpSecurity http = new HttpSecurity(
            objectPostProcessor,
            authenticationManagerBuilder,
            sharedObjects
        );
        http.authenticationManager(authentication -> authentication);

        ObjectMapper objectMapper = new ObjectMapper();
        SimpleModule instantSerializer = new SimpleModule();
        instantSerializer.addSerializer(Instant.class, ToStringSerializer.instance);
        objectMapper.registerModule(instantSerializer);

        SecurityConfig securityConfig = new SecurityConfig(
            new JwtAuthenticationFilter(
                mock(JwtTokenProvider.class),
                mock(WebSessionStore.class),
                mock(UserAccountRepository.class)
            ),
            objectMapper
        );
        applicationContext.getBeanFactory().registerSingleton(
            "corsConfigurationSource",
            securityConfig.corsConfigurationSource()
        );
        applicationContext.refresh();
        return securityConfig.securityFilterChain(http);
    }

    private static Stream<Arguments> approvedWorkspaceRoutes() {
        return Stream.of(
            Arguments.of(HttpMethod.GET, "/api/collaboration/projects/17/conversations"),
            Arguments.of(HttpMethod.POST, "/api/collaboration/projects/17/direct-conversations"),
            Arguments.of(HttpMethod.GET, "/api/collaboration/projects/17/conversations/c_1/messages"),
            Arguments.of(HttpMethod.POST, "/api/collaboration/projects/17/conversations/c_1/messages"),
            Arguments.of(HttpMethod.PUT, "/api/collaboration/projects/17/conversations/c_1/read-position"),
            Arguments.of(HttpMethod.GET, "/api/collaboration/projects/17/mentions/me"),
            Arguments.of(HttpMethod.GET, "/api/collaboration/projects/17/unread-summary"),
            Arguments.of(HttpMethod.GET, "/api/collaboration/projects/17/mention-candidates"),
            Arguments.of(HttpMethod.GET, "/api/collaboration/projects/17/audit-events")
        );
    }

    private static Stream<Arguments> unapprovedMethodOrPathVariants() {
        return Stream.of(
            Arguments.of(HttpMethod.POST, "/api/collaboration/projects/17/conversations"),
            Arguments.of(HttpMethod.GET, "/api/collaboration/projects/17/direct-conversations"),
            Arguments.of(HttpMethod.DELETE, "/api/collaboration/projects/17/conversations/c_1/messages"),
            Arguments.of(HttpMethod.GET, "/api/collaboration/projects/17/conversations/c_1/read-position"),
            Arguments.of(HttpMethod.POST, "/api/collaboration/projects/17/mentions/me"),
            Arguments.of(HttpMethod.GET, "/api/collaboration/projects/17/conversations/direct"),
            Arguments.of(HttpMethod.GET, "/api/collaboration/projects/17/conversations/c_1/messages/export"),
            Arguments.of(HttpMethod.GET, "/api/collaboration/projects/17/audit-events/export"),
            Arguments.of(HttpMethod.GET, "/api/collaboration/projects/17/audit-events/"),
            Arguments.of(HttpMethod.GET, "/api/collaboration/projects/17/unknown-collaboration-route"),
            Arguments.of(HttpMethod.GET, "/api/collaboration/projects/17/18/audit-events")
        );
    }

    private static Stream<Arguments> approvedBimViewerSessionRoutes() {
        return Stream.of(
            Arguments.of(HttpMethod.GET,
                "/api/data-steward/projects/505/bim-lw/viewer-session/artifacts"),
            Arguments.of(HttpMethod.GET,
                "/api/data-steward/projects/505/bim-lw/viewer-session/components"),
            Arguments.of(HttpMethod.GET,
                "/api/data-steward/projects/505/bim-lw/viewer-session/artifacts/bimart_abc/content"),
            Arguments.of(HttpMethod.HEAD,
                "/api/data-steward/projects/505/bim-lw/viewer-session/artifacts/bimart_abc/content")
        );
    }

    private static Stream<Arguments> jwtProtectedBimViewerRoutes() {
        return Stream.of(
            Arguments.of(HttpMethod.GET,
                "/api/data-steward/projects/505/bim-lw/ready-models"),
            Arguments.of(HttpMethod.POST,
                "/api/data-steward/projects/505/bim-lw/models/74/revisions/73341/viewer-launches"),
            Arguments.of(HttpMethod.POST,
                "/api/data-steward/projects/505/bim-lw/viewer-launches:exchange"),
            Arguments.of(HttpMethod.POST,
                "/api/data-steward/projects/505/bim-lw/viewer-session/artifacts"),
            Arguments.of(HttpMethod.GET,
                "/api/data-steward/projects/505/bim-lw/viewer-session/artifacts/bimart_abc/content/export"),
            Arguments.of(HttpMethod.GET,
                "/api/data-steward/projects/505/bim-lw/viewer-session/unknown")
        );
    }
}
