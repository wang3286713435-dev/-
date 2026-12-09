package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.web.util.matcher.RequestMatcher;

class BimLwV2FileModelPreviewSecurityConfigurationTest {

    private final BimLwV2FileModelPreviewSecurityConfiguration configuration =
        new BimLwV2FileModelPreviewSecurityConfiguration();

    @Test
    void matchesOnlyTheFrozenCollaborationRoutes() {
        RequestMatcher matcher = configuration.collaborationFileModelPreviewSecurityMatcher();

        assertThat(matches(matcher, "POST", "/api/collaboration/projects/505/files-v2/files/cfh_file:open-model-preview")).isTrue();
        assertThat(matches(matcher, "GET", "/api/collaboration/projects/505/files-v2/files/cfh_file/model-preview-status")).isTrue();
        assertThat(matches(matcher, "POST", "/api/collaboration/projects/505/files-v2/files/cfh_file:retry-model-preview")).isTrue();
        assertThat(matches(matcher, "POST", "/api/collaboration/projects/505/files-v2/files/cfh_file:prioritize-model-preview")).isTrue();

        assertThat(matches(matcher, "GET", "/api/collaboration/projects/505/files-v2/files/cfh_file:open-model-preview")).isFalse();
        assertThat(matches(matcher, "POST", "/api/collaboration/projects/505/files-v2/files/cfh_file/model-preview-status")).isFalse();
        assertThat(matches(matcher, "POST", "/api/collaboration/projects/505/files-v2/files/cfh_file:delete")).isFalse();
        assertThat(matches(matcher, "POST", "/api/data-steward/projects/505/files-v2/files/cfh_file:open-model-preview")).isFalse();
        assertThat(matches(matcher, "GET", "/api/collaboration/projects/505/bim-lw/dashboard")).isTrue();
        assertThat(matches(matcher, "POST", "/api/collaboration/projects/505/bim-lw/dashboard")).isFalse();
        assertThat(matches(matcher, "PATCH", "/api/collaboration/projects/505/bim-lw/automation-policy")).isTrue();
    }

    @Test
    void isViewerGatedAndRunsBeforeTheEmployeeJwtChain() throws Exception {
        ConditionalOnProperty gate = BimLwV2FileModelPreviewSecurityConfiguration.class
            .getAnnotation(ConditionalOnProperty.class);
        Order order = BimLwV2FileModelPreviewSecurityConfiguration.class
            .getDeclaredMethod(
                "collaborationFileModelPreviewSecurityFilterChain",
                org.springframework.security.config.annotation.web.builders.HttpSecurity.class,
                RequestMatcher.class
            )
            .getAnnotation(Order.class);

        assertThat(gate.name()).containsExactly("delivery.bim-lw.viewer.enabled");
        assertThat(gate.havingValue()).isEqualTo("true");
        assertThat(gate.matchIfMissing()).isFalse();
        assertThat(order.value()).isLessThan(0);
    }

    private static boolean matches(RequestMatcher matcher, String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setServletPath(path);
        return matcher.matches((HttpServletRequest) request);
    }
}
