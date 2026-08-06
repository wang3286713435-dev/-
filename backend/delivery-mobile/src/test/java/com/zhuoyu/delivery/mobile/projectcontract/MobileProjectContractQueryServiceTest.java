package com.zhuoyu.delivery.mobile.projectcontract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.mobile.security.MobileSessionIdentity;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractAction;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractProfile;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryGateway;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class MobileProjectContractQueryServiceTest {

    @Test
    void queriesAnAuthorizedProjectWithoutRequiringItToBeTheGlobalCurrentProject() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        AuthorizationGateway authorization = mock(AuthorizationGateway.class);
        ProjectContractQueryGateway queries = mock(ProjectContractQueryGateway.class);
        when(authorization.isAllowed(
            7L, 503L, "PROJECT_CONTRACT:MANAGE", "PROJECT"
        )).thenReturn(false);
        when(queries.findByProjectId(503L, false)).thenReturn(profile(503L));
        var service = new MobileProjectContractQueryService(
            projectAccess,
            authorization,
            queries
        );
        var current = new CurrentMobileSession(
            new AuthenticatedPrincipal(7L, "employee", 105L),
            new MobileSessionIdentity(91L, "mobile-device")
        );

        ProjectContractProfile result = service.get(current, 503L);

        verify(projectAccess).requireAccessibleProject(7L, 503L);
        verify(authorization).requireAllowed(
            7L, 503L, "PROJECT_CONTRACT:VIEW", "PROJECT"
        );
        assertThat(result.projectId()).isEqualTo(503L);
        assertThat(result.availableActions()).containsExactly(ProjectContractAction.VIEW);
    }

    @Test
    void deniedContractPermissionReturnsAStableCodeWithoutReadingTheLedger() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        AuthorizationGateway authorization = mock(AuthorizationGateway.class);
        ProjectContractQueryGateway queries = mock(ProjectContractQueryGateway.class);
        doThrow(new BusinessException(
            "AUTH_PERMISSION_DENIED",
            "forbidden",
            HttpStatus.FORBIDDEN
        ))
            .when(authorization)
            .requireAllowed(7L, 503L, "PROJECT_CONTRACT:VIEW", "PROJECT");
        var service = new MobileProjectContractQueryService(
            projectAccess,
            authorization,
            queries
        );
        var current = new CurrentMobileSession(
            new AuthenticatedPrincipal(7L, "employee", 105L),
            new MobileSessionIdentity(91L, "mobile-device")
        );

        assertThatThrownBy(() -> service.get(current, 503L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("PROJECT_CONTRACT_FORBIDDEN");
        verify(queries, never()).findByProjectId(503L, false);
    }

    @Test
    void revokedProjectAccessReturnsTheMobileStableCodeBeforePermissionOrLedgerChecks() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        AuthorizationGateway authorization = mock(AuthorizationGateway.class);
        ProjectContractQueryGateway queries = mock(ProjectContractQueryGateway.class);
        doThrow(new BusinessException(
            "PROJECT_ACCESS_REVOKED",
            "revoked",
            HttpStatus.FORBIDDEN
        )).when(projectAccess).requireAccessibleProject(7L, 503L);
        var service = new MobileProjectContractQueryService(
            projectAccess,
            authorization,
            queries
        );

        assertThatThrownBy(() -> service.get(current(), 503L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MOBILE_PROJECT_ACCESS_REVOKED");

        verifyNoInteractions(authorization, queries);
    }

    @Test
    void rejectsAContractSnapshotThatBelongsToAnotherProject() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        AuthorizationGateway authorization = mock(AuthorizationGateway.class);
        ProjectContractQueryGateway queries = mock(ProjectContractQueryGateway.class);
        when(queries.findByProjectId(503L, false)).thenReturn(profile(504L));
        var service = new MobileProjectContractQueryService(
            projectAccess,
            authorization,
            queries
        );

        assertThatThrownBy(() -> service.get(current(), 503L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("PROJECT_CONTRACT_NOT_FOUND");
    }

    private static CurrentMobileSession current() {
        return new CurrentMobileSession(
            new AuthenticatedPrincipal(7L, "employee", 105L),
            new MobileSessionIdentity(91L, "mobile-device")
        );
    }

    private static ProjectContractProfile profile(Long projectId) {
        return new ProjectContractProfile(
            ProjectContractQueryDtos.CONTRACT_VERSION,
            projectId,
            "P-" + projectId,
            projectId == 503L ? "启航华居项目" : "其他项目",
            null,
            null,
            BigDecimal.ZERO,
            null,
            BigDecimal.ZERO,
            "UNSET",
            null,
            3,
            null,
            List.of(),
            null,
            null,
            null,
            false,
            List.of(ProjectContractAction.VIEW),
            0L
        );
    }
}
