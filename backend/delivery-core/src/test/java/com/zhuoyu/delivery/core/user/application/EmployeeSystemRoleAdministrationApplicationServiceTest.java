package com.zhuoyu.delivery.core.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.user.dto.EmployeeDetailResponse;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository.EmployeeBaseRecord;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class EmployeeSystemRoleAdministrationApplicationServiceTest {

    @Mock
    private EmployeeManagementRepository employees;
    @Mock
    private EmployeeManagementApplicationService employeeManagement;
    @Mock
    private SystemRoleApplicationService systemRoles;
    @Mock
    private AuditLogApplicationService audit;

    private EmployeeSystemRoleAdministrationApplicationService service;

    @BeforeEach
    void setUp() {
        service = new EmployeeSystemRoleAdministrationApplicationService(
            employees,
            employeeManagement,
            systemRoles,
            audit
        );
    }

    @Test
    void previewAcceptsOnlyTheTwoPersistedCompanySystemRoles() {
        when(employees.findEmployeeBase(9L)).thenReturn(java.util.Optional.of(employee(7L)));

        PreparedEmployeeSystemRoleChange prepared = service.prepare(
            1L,
            9L,
            List.of("company_management", "SUPER_ADMIN", "COMPANY_MANAGEMENT")
        );

        assertThat(prepared.systemRoleCodes())
            .containsExactly("COMPANY_MANAGEMENT", "SUPER_ADMIN");
        assertThat(prepared.targetAuthVersion()).isEqualTo(7L);
        verify(systemRoles).requireSuperAdmin(1L);
    }

    @Test
    void previewRejectsUnknownSystemRoles() {
        when(employees.findEmployeeBase(9L)).thenReturn(java.util.Optional.of(employee(7L)));

        assertThatThrownBy(() -> service.prepare(1L, 9L, List.of("PLATFORM_OWNER")))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_SYSTEM_ROLE_INVALID");
    }

    @Test
    void commitRejectsAStaleEmployeeAuthorizationVersion() {
        PreparedEmployeeSystemRoleChange prepared = preparedChange(7L);
        when(employees.findEmployeeBase(9L)).thenReturn(java.util.Optional.of(employee(8L)));

        assertThatThrownBy(() -> service.apply(1L, prepared, 7L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_AUTHORIZATION_VERSION_CONFLICT");

        verify(systemRoles, never()).replaceDirectSystemRolesAfterLock(
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyList()
        );
    }

    @Test
    void commitChangesBothDirectRolesAndReturnsTheUnifiedEmployeeDetail() {
        PreparedEmployeeSystemRoleChange prepared = preparedChange(7L);
        when(employees.findEmployeeBase(9L)).thenReturn(java.util.Optional.of(employee(7L)));
        when(systemRoles.replaceDirectSystemRolesAfterLock(
            1L,
            9L,
            List.of("COMPANY_MANAGEMENT", "SUPER_ADMIN")
        )).thenReturn(true);
        EmployeeDetailResponse detail = org.mockito.Mockito.mock(EmployeeDetailResponse.class);
        when(employeeManagement.getEmployee(1L, 9L)).thenReturn(detail);

        var result = service.apply(1L, prepared, 7L);

        assertThat(result).isSameAs(detail);
        verify(systemRoles).lockSuperAdminManagementWrite(1L, List.of(9L));
        verify(systemRoles).invalidateAuthorizationSessions(
            9L,
            1L,
            "SYSTEM_ROLE_CHANGED"
        );
    }

    private static PreparedEmployeeSystemRoleChange preparedChange(long version) {
        return new PreparedEmployeeSystemRoleChange(
            9L,
            version,
            List.of("COMPANY_MANAGEMENT", "SUPER_ADMIN"),
            "system-role-digest",
            new com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary(
                "EMPLOYEE_SYSTEM_ROLES",
                9L,
                "员工九",
                0,
                2,
                List.of("COMPANY_MANAGEMENT", "SUPER_ADMIN")
            )
        );
    }

    private static EmployeeBaseRecord employee(long authVersion) {
        return new EmployeeBaseRecord(
            9L,
            "employee9",
            "18900000009",
            "员工九",
            "数字交付部",
            "ACTIVE",
            null,
            Instant.parse("2026-08-01T00:00:00Z"),
            Instant.parse("2026-08-01T00:00:00Z"),
            authVersion
        );
    }
}
