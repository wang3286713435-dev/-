package com.zhuoyu.delivery.core.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;

import com.zhuoyu.delivery.core.rbac.application.AuthorizationChangeTokenClaims;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationChangeToken;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationChangeTokenService;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangePreviewRequest;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeCommitRequest;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary;
import com.zhuoyu.delivery.core.user.dto.EmployeeDetailResponse;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectRoleItem;
import com.zhuoyu.delivery.core.organization.application.OrganizationAuthorizationApplicationService;
import com.zhuoyu.delivery.core.organization.application.PreparedOrganizationManagementChange;
import com.zhuoyu.delivery.core.organization.dto.OrganizationUnitAuthorizationResponse;
import com.zhuoyu.delivery.core.projectrole.application.ProjectRoleTemplateApplicationService;
import com.zhuoyu.delivery.core.projectrole.application.PreparedProjectRoleTemplateChange;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplateChangeItem;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplatePermissionItem;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplateResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AuthorizationChangeApplicationServiceTest {

    @Mock
    private EmployeeManagementApplicationService employees;
    @Mock
    private EmployeeAuthorizationAdministrationApplicationService authorizationAdministration;
    @Mock
    private OrganizationAuthorizationApplicationService organizationAuthorization;
    @Mock
    private EmployeeSystemRoleAdministrationApplicationService systemRoleAdministration;
    @Mock
    private ProjectRoleTemplateApplicationService roleTemplates;
    @Mock
    private AuthorizationChangeTokenService tokens;

    private AuthorizationChangeApplicationService service;

    @BeforeEach
    void setUp() {
        service = new AuthorizationChangeApplicationService(
            employees,
            authorizationAdministration,
            organizationAuthorization,
            systemRoleAdministration,
            roleTemplates,
            tokens
        );
    }

    @Test
    void organizationManagementUsesTheSameSignedPreviewAndCommitFlow() {
        var summary = new AuthorizationChangeSummary(
            "ORGANIZATION_MANAGEMENT",
            null,
            "数字交付部",
            0,
            1,
            List.of("COMPANY_MANAGEMENT"),
            "ORGANIZATION_UNIT",
            12L,
            3,
            true
        );
        var prepared = new PreparedOrganizationManagementChange(
            12L,
            4L,
            true,
            List.of(7L, 8L, 9L),
            "organization-digest",
            summary
        );
        when(organizationAuthorization.prepare(1L, 12L, true)).thenReturn(prepared);
        when(tokens.issue(
            1L,
            12L,
            "ORGANIZATION_MANAGEMENT",
            "organization-digest",
            4L
        )).thenReturn(new AuthorizationChangeToken(
            "organization-token",
            Instant.parse("2026-08-01T00:05:00Z")
        ));

        var preview = service.preview(
            1L,
            new AuthorizationChangePreviewRequest(
                "ORGANIZATION_MANAGEMENT",
                null,
                List.of(),
                List.of(),
                List.of(),
                12L,
                true
            )
        );

        assertThat(preview.targetAuthVersion()).isEqualTo(4L);
        assertThat(preview.summary()).isEqualTo(summary);

        when(tokens.parse("organization-token")).thenReturn(
            new AuthorizationChangeTokenClaims(
                1L,
                12L,
                "ORGANIZATION_MANAGEMENT",
                "organization-digest",
                4L,
                Instant.parse("2026-08-01T00:05:00Z")
            )
        );
        OrganizationUnitAuthorizationResponse updated =
            org.mockito.Mockito.mock(OrganizationUnitAuthorizationResponse.class);
        when(organizationAuthorization.apply(1L, prepared, 4L)).thenReturn(updated);

        Object result = service.commit(
            1L,
            new AuthorizationChangeCommitRequest(
                "organization-token",
                new AuthorizationChangePreviewRequest(
                    "ORGANIZATION_MANAGEMENT",
                    null,
                    List.of(),
                    List.of(),
                    List.of(),
                    12L,
                    true
                )
            )
        );

        assertThat(result).isSameAs(updated);
        verify(organizationAuthorization).apply(1L, prepared, 4L);
    }

    @Test
    void projectRoleTemplateUsesTheSameSignedPreviewAndCommitFlow() {
        var change = new ProjectRoleTemplateChangeItem(
            "COST_MANAGER",
            "成本负责人",
            "管理项目成本资料",
            "ACTIVE",
            List.of(new ProjectRoleTemplatePermissionItem(
                "DATA_STEWARD_FILE_READ",
                "PROJECT"
            ))
        );
        var summary = new AuthorizationChangeSummary(
            "PROJECT_ROLE_TEMPLATE",
            null,
            "成本负责人",
            0,
            1,
            List.of("COST_MANAGER"),
            "PROJECT_ROLE_TEMPLATE",
            null,
            2,
            null
        );
        var prepared = new PreparedProjectRoleTemplateChange(
            901L,
            3L,
            change,
            Map.of("DATA_STEWARD_FILE_READ", 11L),
            List.of(7L, 8L),
            "template-digest",
            summary
        );
        when(roleTemplates.prepareChange(1L, change)).thenReturn(prepared);
        when(tokens.issue(
            1L,
            901L,
            "PROJECT_ROLE_TEMPLATE",
            "template-digest",
            3L
        )).thenReturn(new AuthorizationChangeToken(
            "template-token",
            Instant.parse("2026-08-01T00:05:00Z")
        ));
        var request = new AuthorizationChangePreviewRequest(
            "PROJECT_ROLE_TEMPLATE",
            null,
            List.of(),
            List.of(),
            List.of(),
            null,
            null,
            List.of(),
            change
        );

        var preview = service.preview(1L, request);
        assertThat(preview.summary()).isEqualTo(summary);

        when(tokens.parse("template-token")).thenReturn(
            new AuthorizationChangeTokenClaims(
                1L,
                901L,
                "PROJECT_ROLE_TEMPLATE",
                "template-digest",
                3L,
                Instant.parse("2026-08-01T00:05:00Z")
            )
        );
        ProjectRoleTemplateResponse updated =
            org.mockito.Mockito.mock(ProjectRoleTemplateResponse.class);
        when(roleTemplates.applyChange(1L, prepared, 3L)).thenReturn(updated);

        assertThat(service.commit(
            1L,
            new AuthorizationChangeCommitRequest("template-token", request)
        )).isSameAs(updated);
        verify(roleTemplates).applyChange(1L, prepared, 3L);
    }

    @Test
    void previewIssuesShortLivedTokenForTheNormalizedProjectRoleChange() {
        var assignments = List.of(new EmployeeProjectRoleItem(
            503L,
            List.of("BIM_LEAD", "DELIVERY_MEMBER"),
            null
        ));
        var summary = new AuthorizationChangeSummary(
            "EMPLOYEE_PROJECT_ROLES",
            2L,
            "员工二",
            1,
            2,
            List.of("BIM_LEAD", "DELIVERY_MEMBER")
        );
        var prepared = new PreparedProjectRoleChange(
            2L,
            7L,
            assignments,
            "request-digest",
            summary
        );
        when(employees.prepareProjectRoleChange(1L, 2L, assignments)).thenReturn(prepared);
        Instant expiresAt = Instant.parse("2026-08-01T00:05:00Z");
        when(tokens.issue(
            1L,
            2L,
            "EMPLOYEE_PROJECT_ROLES",
            "request-digest",
            7L
        )).thenReturn(new AuthorizationChangeToken("signed-change-token", expiresAt));

        var response = service.preview(
            1L,
            new AuthorizationChangePreviewRequest(
                "EMPLOYEE_PROJECT_ROLES",
                2L,
                assignments
            )
        );

        assertThat(response.changeToken()).isEqualTo("signed-change-token");
        assertThat(response.expiresAt()).isEqualTo(expiresAt);
        assertThat(response.targetAuthVersion()).isEqualTo(7L);
        assertThat(response.summary()).isEqualTo(summary);
    }

    @Test
    void commitAppliesOnlyTheRequestBoundToTheCurrentTargetAuthorizationVersion() {
        var assignments = List.of(new EmployeeProjectRoleItem(
            503L,
            List.of("BIM_LEAD"),
            null
        ));
        var summary = new AuthorizationChangeSummary(
            "EMPLOYEE_PROJECT_ROLES",
            2L,
            "员工二",
            1,
            1,
            List.of("BIM_LEAD")
        );
        var prepared = new PreparedProjectRoleChange(
            2L,
            7L,
            assignments,
            "request-digest",
            summary
        );
        when(tokens.parse("signed-change-token")).thenReturn(new AuthorizationChangeTokenClaims(
            1L,
            2L,
            "EMPLOYEE_PROJECT_ROLES",
            "request-digest",
            7L,
            Instant.parse("2026-08-01T00:05:00Z")
        ));
        when(employees.prepareProjectRoleChange(1L, 2L, assignments)).thenReturn(prepared);
        EmployeeDetailResponse updated = org.mockito.Mockito.mock(EmployeeDetailResponse.class);
        when(employees.applyPreparedProjectRoleChange(1L, prepared, 7L)).thenReturn(updated);

        var result = service.commit(
            1L,
            new AuthorizationChangeCommitRequest(
                "signed-change-token",
                new AuthorizationChangePreviewRequest(
                    "EMPLOYEE_PROJECT_ROLES",
                    2L,
                    assignments
                )
            )
        );

        assertThat(result).isSameAs(updated);
        verify(employees).applyPreparedProjectRoleChange(1L, prepared, 7L);
    }

    @Test
    void commitRejectsARequestThatDiffersFromTheSignedPreview() {
        var assignments = List.of(new EmployeeProjectRoleItem(
            503L,
            List.of("OBSERVER"),
            null
        ));
        when(tokens.parse("signed-change-token")).thenReturn(new AuthorizationChangeTokenClaims(
            1L,
            2L,
            "EMPLOYEE_PROJECT_ROLES",
            "signed-digest",
            7L,
            Instant.parse("2026-08-01T00:05:00Z")
        ));
        when(employees.prepareProjectRoleChange(1L, 2L, assignments)).thenReturn(
            new PreparedProjectRoleChange(
                2L,
                7L,
                assignments,
                "different-digest",
                new AuthorizationChangeSummary(
                    "EMPLOYEE_PROJECT_ROLES",
                    2L,
                    "员工二",
                    1,
                    1,
                    List.of("OBSERVER")
                )
            )
        );

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.commit(
            1L,
            new AuthorizationChangeCommitRequest(
                "signed-change-token",
                new AuthorizationChangePreviewRequest(
                    "EMPLOYEE_PROJECT_ROLES",
                    2L,
                    assignments
                )
            )
        ))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_AUTHORIZATION_CONFIRMATION_REQUIRED");

        verify(employees, never()).applyPreparedProjectRoleChange(
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyLong()
        );
    }
}
