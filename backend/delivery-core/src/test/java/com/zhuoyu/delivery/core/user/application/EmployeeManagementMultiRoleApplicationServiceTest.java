package com.zhuoyu.delivery.core.user.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.user.dto.EmployeeCreateRequest;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectRoleItem;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectRoleUpdateRequest;
import com.zhuoyu.delivery.core.user.dto.EmployeeStatusUpdateRequest;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository.EmployeeBaseRecord;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class EmployeeManagementMultiRoleApplicationServiceTest {

    @Mock
    private EmployeeManagementRepository repository;
    @Mock
    private AuditLogApplicationService audit;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private SystemRoleApplicationService systemRoles;
    @Mock
    private UnifiedSessionRevocationService sessionRevocations;
    @Mock
    private AuthorizationMutationLockService authorizationLocks;

    private EmployeeManagementApplicationService service;

    @BeforeEach
    void setUp() {
        service = new EmployeeManagementApplicationService(
            repository,
            audit,
            passwordEncoder,
            systemRoles,
            sessionRevocations,
            authorizationLocks
        );
        lenient().when(repository.findEmployeeBase(1L))
            .thenReturn(java.util.Optional.of(employee(1L)));
    }

    @Test
    void simpleModeStoresOnlyMembershipEvenWhenOldRoleNamesAreSubmitted() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "simpleProjectMembership", true);
        when(repository.findEmployeeBase(2L)).thenReturn(Optional.of(employee(2L)));
        when(repository.findAllActiveProjectIds()).thenReturn(List.of(503L));
        when(repository.resolveActiveTemplateRoleIds(List.of("DELIVERY_MEMBER"))).thenReturn(Map.of("DELIVERY_MEMBER", 4L));
        var prepared = service.prepareProjectRoleChange(1L, 2L,
            List.of(new EmployeeProjectRoleItem(503L, "PROJECT_OWNER")));
        assertThat(prepared.assignments()).containsExactly(new EmployeeProjectRoleItem(503L,"DELIVERY_MEMBER"));
        assertThat(service.listProjectRoleOptions(1L)).extracting(option -> option.code()).containsExactly("DELIVERY_MEMBER");
    }

    @Test
    void disablingAnEmployeeRevokesEveryTerminalInTheSameLifecycleOperation() {
        when(repository.findEmployeeBase(2L))
            .thenReturn(java.util.Optional.of(employee(2L)));

        service.updateStatus(1L, 2L, new EmployeeStatusUpdateRequest("DISABLED"));

        var ordered = org.mockito.Mockito.inOrder(repository, sessionRevocations);
        ordered.verify(repository).updateUserStatus(2L, "DISABLED", 1L);
        ordered.verify(sessionRevocations).revokeAllTerminals(
            2L,
            1L,
            "ACCOUNT_DISABLED"
        );
    }

    @Test
    void employeeCreationRechecksCurrentManagementRoleImmediatelyBeforeInsert() {
        when(passwordEncoder.encode("StrongPwd!8")).thenReturn("{bcrypt}encoded");
        when(repository.findOrCreateActiveOrganizationUnitId("BIM"))
            .thenReturn(Optional.of(77L));
        when(repository.insertEmployee(
            "employee.two",
            "13800138001",
            "{bcrypt}encoded",
            "员工二",
            "BIM",
            77L,
            1L
        )).thenReturn(2L);
        when(repository.findEmployeeBase(2L))
            .thenReturn(java.util.Optional.of(employee(2L)));

        service.createEmployee(
            1L,
            new EmployeeCreateRequest(
                "employee.two",
                "13800138001",
                "员工二",
                "BIM",
                "StrongPwd!8"
            )
        );

        var ordered = org.mockito.Mockito.inOrder(systemRoles, repository);
        ordered.verify(systemRoles)
            .lockManagementWrite(1L, List.of());
        ordered.verify(repository).findOrCreateActiveOrganizationUnitId("BIM");
        ordered.verify(repository).insertEmployee(
            "employee.two",
            "13800138001",
            "{bcrypt}encoded",
            "员工二",
            "BIM",
            77L,
            1L
        );
    }

    @Test
    void employeeCreationFailsClosedWhenTheNamedDepartmentIsDisabled() {
        when(repository.findOrCreateActiveOrganizationUnitId("停用部门"))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createEmployee(
            1L,
            new EmployeeCreateRequest(
                "employee.disabled.department",
                "13800138003",
                "员工三",
                "停用部门",
                "StrongPwd!8"
            )
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("CORE_ORGANIZATION_UNIT_UNAVAILABLE")
        );

        verify(repository, never()).insertEmployee(
            eq("employee.disabled.department"),
            eq("13800138003"),
            org.mockito.ArgumentMatchers.anyString(),
            eq("员工三"),
            eq("停用部门"),
            org.mockito.ArgumentMatchers.anyLong(),
            eq(1L)
        );
    }

    @Test
    void statusWriteLocksAndRechecksCurrentManagementRoleBeforeTargetStateRules() {
        when(repository.findEmployeeBase(2L))
            .thenReturn(java.util.Optional.of(employee(2L)));

        service.updateStatus(1L, 2L, new EmployeeStatusUpdateRequest("DISABLED"));

        var ordered = org.mockito.Mockito.inOrder(systemRoles, repository);
        ordered.verify(systemRoles)
            .lockManagementWrite(1L, List.of(2L));
        ordered.verify(systemRoles).lockAccountStateChange(2L, false);
        ordered.verify(repository).updateUserStatus(2L, "DISABLED", 1L);
    }

    @Test
    void repeatedDisabledStatusIsIdempotentAfterTheCurrentManagementLock() {
        when(repository.findEmployeeBase(2L))
            .thenReturn(java.util.Optional.of(employee(2L, "DISABLED")));

        service.updateStatus(1L, 2L, new EmployeeStatusUpdateRequest("DISABLED"));

        verify(systemRoles).lockManagementWrite(1L, List.of(2L));
        verify(systemRoles, never()).lockAccountStateChange(2L, false);
        verify(repository, never()).updateUserStatus(2L, "DISABLED", 1L);
        verify(sessionRevocations, never()).revokeAllTerminals(
            2L,
            1L,
            "ACCOUNT_DISABLED"
        );
    }

    @Test
    void deletingAnEmployeeRevokesBeforeTheSoftDeleteHidesTheAccount() {
        when(repository.findEmployeeBase(2L))
            .thenReturn(java.util.Optional.of(employee(2L)));

        service.deleteEmployee(1L, 2L);

        var ordered = org.mockito.Mockito.inOrder(sessionRevocations, repository);
        ordered.verify(sessionRevocations).revokeAllTerminals(
            2L,
            1L,
            "ACCOUNT_DELETED"
        );
        ordered.verify(repository).softDeleteUser(2L, 1L);
    }

    @Test
    void deletionRechecksCurrentManagementRoleUnderTheCommonManagementPrefix() {
        when(repository.findEmployeeBase(2L))
            .thenReturn(java.util.Optional.of(employee(2L)));

        service.deleteEmployee(1L, 2L);

        var ordered = org.mockito.Mockito.inOrder(systemRoles, repository);
        ordered.verify(systemRoles)
            .lockManagementWrite(1L, List.of(2L));
        ordered.verify(systemRoles).lockAccountDeletion(2L);
        ordered.verify(repository).softDeleteUser(2L, 1L);
    }

    @Test
    void oneProjectAcceptsMultipleDistinctActiveTemplates() {
        when(repository.findEmployeeBase(2L)).thenReturn(java.util.Optional.of(employee(2L)));
        when(repository.findAllActiveProjectIds()).thenReturn(List.of(503L));
        when(repository.resolveActiveTemplateRoleIds(List.of("BIM_LEAD", "DELIVERY_MEMBER")))
            .thenReturn(Map.of("BIM_LEAD", 12L, "DELIVERY_MEMBER", 13L));
        when(repository.findProjectRoleAssignments(2L)).thenReturn(List.of());
        when(systemRoles.listSystemRoleCodes(2L)).thenReturn(List.of());

        service.updateProjectRoles(
            1L,
            2L,
            new EmployeeProjectRoleUpdateRequest(
                List.of(new EmployeeProjectRoleItem(
                    503L,
                    List.of("BIM_LEAD", "DELIVERY_MEMBER"),
                    null
                )),
                true
            )
        );

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<EmployeeProjectRoleItem>> assignments = ArgumentCaptor.forClass(List.class);
        var ordered = org.mockito.Mockito.inOrder(
            authorizationLocks,
            repository,
            systemRoles
        );
        ordered.verify(authorizationLocks).lockProjectRoleChange(
            eq(2L),
            eq(List.of(503L, 503L)),
            org.mockito.ArgumentMatchers.anyCollection()
        );
        ordered.verify(repository).replaceProjectRoles(
            eq(2L),
            assignments.capture(),
            eq(Map.of("BIM_LEAD", 12L, "DELIVERY_MEMBER", 13L)),
            eq(1L)
        );
        org.assertj.core.api.Assertions.assertThat(assignments.getValue())
            .extracting(EmployeeProjectRoleItem::roleCode)
            .containsExactly("BIM_LEAD", "DELIVERY_MEMBER");
        ordered.verify(systemRoles).invalidateAuthorizationSessions(2L, 1L);
    }

    @Test
    void employeeDetailSeparatesEffectiveAndDirectSystemRoleSources() {
        when(repository.findEmployeeBase(2L))
            .thenReturn(java.util.Optional.of(employee(2L)));
        when(repository.findProjectRoleAssignments(2L)).thenReturn(List.of());
        when(systemRoles.listSystemRoleCodes(2L))
            .thenReturn(List.of("COMPANY_MANAGEMENT"));
        when(systemRoles.listDirectSystemRoleCodes(2L)).thenReturn(List.of());

        var detail = service.getEmployee(1L, 2L);

        assertThat(detail.systemRoleCodes()).containsExactly("COMPANY_MANAGEMENT");
        assertThat(detail.directSystemRoleCodes()).isEmpty();
    }

    @Test
    void projectRoleWriteRechecksCurrentManagementRoleBeforeAuthorizationRows() {
        when(repository.findEmployeeBase(2L)).thenReturn(java.util.Optional.of(employee(2L)));
        when(repository.findAllActiveProjectIds()).thenReturn(List.of(503L));
        when(repository.resolveActiveTemplateRoleIds(List.of("BIM_LEAD")))
            .thenReturn(Map.of("BIM_LEAD", 12L));

        service.updateProjectRoles(
            1L,
            2L,
            new EmployeeProjectRoleUpdateRequest(
                List.of(new EmployeeProjectRoleItem(
                    503L,
                    List.of("BIM_LEAD"),
                    null
                )),
                true
            )
        );

        var ordered = org.mockito.Mockito.inOrder(systemRoles, authorizationLocks);
        ordered.verify(systemRoles)
            .lockManagementWrite(1L, List.of(2L));
        ordered.verify(authorizationLocks).lockProjectRoleChange(
            eq(2L),
            eq(List.of(503L)),
            org.mockito.ArgumentMatchers.anyCollection()
        );
    }

    @Test
    void projectRoleCommitRejectsAChangedTargetVersionAfterTheWriteLocks() {
        var assignments = List.of(new EmployeeProjectRoleItem(503L, "BIM_LEAD"));
        var prepared = new PreparedProjectRoleChange(
            2L,
            7L,
            assignments,
            "request-digest",
            new com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary(
                "EMPLOYEE_PROJECT_ROLES",
                2L,
                "员工",
                1,
                1,
                List.of("BIM_LEAD")
            )
        );
        when(repository.resolveActiveTemplateRoleIds(List.of("BIM_LEAD")))
            .thenReturn(Map.of("BIM_LEAD", 12L));
        when(repository.findEmployeeBase(2L))
            .thenReturn(java.util.Optional.of(employee(2L, "ACTIVE", 8L)));

        assertThatThrownBy(() -> service.applyPreparedProjectRoleChange(
            1L,
            prepared,
            7L
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_AUTHORIZATION_VERSION_CONFLICT");

        var ordered = org.mockito.Mockito.inOrder(systemRoles, authorizationLocks, repository);
        ordered.verify(systemRoles).lockManagementWrite(1L, List.of(2L));
        ordered.verify(authorizationLocks).lockProjectRoleChange(
            eq(2L),
            eq(List.of(503L)),
            org.mockito.ArgumentMatchers.anyCollection()
        );
        ordered.verify(repository).findEmployeeBase(2L);
        verify(repository, never()).replaceProjectRoles(
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyList(),
            org.mockito.ArgumentMatchers.anyMap(),
            org.mockito.ArgumentMatchers.anyLong()
        );
        verify(systemRoles, never()).invalidateAuthorizationSessions(2L, 1L);
    }

    @Test
    void projectRoleReplacementRequiresExplicitConfirmation() {
        assertThatThrownBy(() -> service.updateProjectRoles(
            1L,
            2L,
            new EmployeeProjectRoleUpdateRequest(List.of(), false)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_PROJECT_ROLE_CONFIRMATION_REQUIRED");
    }

    @Test
    void duplicateRoleInsideOneProjectIsRejected() {
        when(repository.findEmployeeBase(2L)).thenReturn(java.util.Optional.of(employee(2L)));

        assertThatThrownBy(() -> service.updateProjectRoles(
            1L,
            2L,
            new EmployeeProjectRoleUpdateRequest(
                List.of(new EmployeeProjectRoleItem(
                    503L,
                    List.of("BIM_LEAD", "BIM_LEAD"),
                    null
                )),
                true
            )
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_PROJECT_ROLE_DUPLICATED");
    }

    @Test
    void inactiveOrUnknownTemplateIsRejected() {
        when(repository.findEmployeeBase(2L)).thenReturn(java.util.Optional.of(employee(2L)));
        when(repository.findAllActiveProjectIds()).thenReturn(List.of(503L));
        when(repository.resolveActiveTemplateRoleIds(List.of("BIM_LEAD", "DISABLED_ROLE")))
            .thenReturn(Map.of("BIM_LEAD", 12L));

        assertThatThrownBy(() -> service.updateProjectRoles(
            1L,
            2L,
            new EmployeeProjectRoleUpdateRequest(
                List.of(new EmployeeProjectRoleItem(
                    503L,
                    List.of("BIM_LEAD", "DISABLED_ROLE"),
                    null
                )),
                true
            )
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_PROJECT_ROLE_INVALID");
    }

    private static EmployeeBaseRecord employee(Long id) {
        return employee(id, "ACTIVE");
    }

    private static EmployeeBaseRecord employee(Long id, String status) {
        return employee(id, status, 1L);
    }

    private static EmployeeBaseRecord employee(Long id, String status, long authVersion) {
        Instant now = Instant.parse("2026-07-26T00:00:00Z");
        return new EmployeeBaseRecord(
            id,
            "employee",
            "13800138000",
            "员工",
            "BIM",
            status,
            now,
            now,
            now,
            authVersion
        );
    }
}
