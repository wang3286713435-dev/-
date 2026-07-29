package com.zhuoyu.delivery.core.user.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectRoleItem;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectRoleUpdateRequest;
import com.zhuoyu.delivery.core.user.dto.EmployeeStatusUpdateRequest;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository.EmployeeBaseRecord;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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

    private EmployeeManagementApplicationService service;

    @BeforeEach
    void setUp() {
        service = new EmployeeManagementApplicationService(
            repository,
            audit,
            passwordEncoder,
            systemRoles,
            sessionRevocations
        );
        lenient().when(repository.findEmployeeBase(1L))
            .thenReturn(java.util.Optional.of(employee(1L)));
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
        verify(repository).replaceProjectRoles(
            eq(2L),
            assignments.capture(),
            eq(Map.of("BIM_LEAD", 12L, "DELIVERY_MEMBER", 13L)),
            eq(1L)
        );
        org.assertj.core.api.Assertions.assertThat(assignments.getValue())
            .extracting(EmployeeProjectRoleItem::roleCode)
            .containsExactly("BIM_LEAD", "DELIVERY_MEMBER");
        verify(systemRoles).invalidateAuthorizationSessions(2L, 1L);
    }

    @Test
    void projectRoleReplacementRequiresExplicitConfirmation() {
        when(repository.findEmployeeBase(2L)).thenReturn(java.util.Optional.of(employee(2L)));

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
        Instant now = Instant.parse("2026-07-26T00:00:00Z");
        return new EmployeeBaseRecord(
            id,
            "employee",
            "13800138000",
            "员工",
            "BIM",
            "ACTIVE",
            now,
            now,
            now
        );
    }
}
