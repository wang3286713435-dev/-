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
import java.time.Instant;
import java.util.List;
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
    private AuthorizationChangeTokenService tokens;

    private AuthorizationChangeApplicationService service;

    @BeforeEach
    void setUp() {
        service = new AuthorizationChangeApplicationService(employees, tokens);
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
