package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.project.application.ProjectContextApplicationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@ExtendWith(MockitoExtension.class)
class BimLwV2FileSubmissionControllerTest {

    @Mock private SecurityPrincipalAccessor principals;
    @Mock private ProjectContextApplicationService projectContext;
    @Mock private BimLwV2FileSubmissionService submissions;

    @Test
    void isAbsentUnlessTheSubmissionGateIsExplicitlyEnabled() {
        ConditionalOnProperty gate = BimLwV2FileSubmissionController.class
            .getAnnotation(ConditionalOnProperty.class);

        assertThat(gate.name()).containsExactly("delivery.bim-lw.submission.enabled");
        assertThat(gate.havingValue()).isEqualTo("true");
        assertThat(gate.matchIfMissing()).isFalse();
    }

    @Test
    void revalidatesCompanyIdentityAndLockedProjectBeforeSubmitting() {
        var principal = new AuthenticatedPrincipal(1L, "admin", 505L, 7L);
        var result = new BimLwV2FileSubmissionService.SubmissionResult(
            904L, 505L, 903L, 18497L, 901L, 11458L,
            "IFC", "V1", "PENDING"
        );
        when(principals.requireCurrentCompanyPrincipal()).thenReturn(principal);
        when(submissions.submit(1L, 505L, 18497L)).thenReturn(result);
        var controller = new BimLwV2FileSubmissionController(
            principals, projectContext, submissions
        );

        var response = controller.submit(505L, 18497L);

        InOrder order = inOrder(principals, projectContext, submissions);
        order.verify(principals).requireCurrentCompanyPrincipal();
        order.verify(projectContext).requireCurrentProject(principal, 505L);
        order.verify(submissions).submit(1L, 505L, 18497L);
        verify(submissions).submit(1L, 505L, 18497L);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(response.getBody()).isNotNull();
    }
}
