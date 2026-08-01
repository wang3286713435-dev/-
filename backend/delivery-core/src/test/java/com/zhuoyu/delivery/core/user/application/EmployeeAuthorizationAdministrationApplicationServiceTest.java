package com.zhuoyu.delivery.core.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.user.dto.EmployeeDetailResponse;
import com.zhuoyu.delivery.core.user.dto.EmployeePermissionDenialItem;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectDenialItem;
import com.zhuoyu.delivery.core.user.repository.AuthorizationExceptionRepository;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository.EmployeeBaseRecord;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class EmployeeAuthorizationAdministrationApplicationServiceTest {

    @Mock
    private EmployeeManagementRepository employees;
    @Mock
    private AuthorizationExceptionRepository exceptions;
    @Mock
    private EmployeeManagementApplicationService employeeManagement;
    @Mock
    private SystemRoleApplicationService systemRoles;
    @Mock
    private AuditLogApplicationService audit;

    private EmployeeAuthorizationAdministrationApplicationService service;

    @BeforeEach
    void setUp() {
        service = new EmployeeAuthorizationAdministrationApplicationService(
            employees,
            exceptions,
            employeeManagement,
            systemRoles,
            audit
        );
        lenient().when(employees.findEmployeeBase(1L))
            .thenReturn(Optional.of(employee(1L, 3L)));
    }

    @Test
    void previewCanonicalizesProjectAndPermissionDenials() {
        when(employees.findEmployeeBase(2L)).thenReturn(Optional.of(employee(2L, 7L)));
        when(exceptions.findActiveProjectIds(Set.of(501L, 503L)))
            .thenReturn(Set.of(501L, 503L));
        when(exceptions.findActivePermissionIds(Set.of("DATA_STEWARD_FILE_MANAGE")))
            .thenReturn(Map.of("DATA_STEWARD_FILE_MANAGE", 11L));

        var prepared = service.prepare(
            1L,
            2L,
            List.of(new EmployeeProjectDenialItem(503L, " 暂停参与 ")),
            List.of(new EmployeePermissionDenialItem(
                "data_steward_file_manage",
                501L,
                "只保留查看"
            ))
        );

        assertThat(prepared.targetAuthVersion()).isEqualTo(7L);
        assertThat(prepared.projectDenials())
            .containsExactly(new EmployeeProjectDenialItem(503L, "暂停参与"));
        assertThat(prepared.permissionDenials())
            .containsExactly(new EmployeePermissionDenialItem(
                "DATA_STEWARD_FILE_MANAGE",
                501L,
                "只保留查看"
            ));
        assertThat(prepared.summary().projectCount()).isEqualTo(1);
        assertThat(prepared.summary().roleAssignmentCount()).isEqualTo(1);
        assertThat(prepared.requestDigest()).isNotBlank();
    }

    @Test
    void commitRejectsAChangedTargetVersionBeforeReplacingAnyDenial() {
        var prepared = new PreparedEmployeeDenialChange(
            2L,
            7L,
            List.of(new EmployeeProjectDenialItem(503L, "暂停参与")),
            List.of(),
            "digest",
            null
        );
        when(employees.findEmployeeBase(2L)).thenReturn(Optional.of(employee(2L, 8L)));

        assertThatThrownBy(() -> service.apply(1L, prepared, 7L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_AUTHORIZATION_VERSION_CONFLICT");

        verify(exceptions, never()).replaceProjectDenials(
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyList(),
            org.mockito.ArgumentMatchers.anyLong()
        );
    }

    @Test
    void commitReplacesBothExceptionSetsAndRevokesEverySession() {
        var projectDenials = List.of(new EmployeeProjectDenialItem(503L, "暂停参与"));
        var permissionDenials = List.of(new EmployeePermissionDenialItem(
            "DATA_STEWARD_FILE_MANAGE",
            null,
            "禁用删除"
        ));
        var prepared = new PreparedEmployeeDenialChange(
            2L,
            7L,
            projectDenials,
            permissionDenials,
            "digest",
            null
        );
        when(employees.findEmployeeBase(2L)).thenReturn(Optional.of(employee(2L, 7L)));
        when(exceptions.findActivePermissionIds(List.of("DATA_STEWARD_FILE_MANAGE")))
            .thenReturn(Map.of("DATA_STEWARD_FILE_MANAGE", 11L));
        EmployeeDetailResponse response = org.mockito.Mockito.mock(EmployeeDetailResponse.class);
        when(employeeManagement.getEmployee(1L, 2L)).thenReturn(response);

        assertThat(service.apply(1L, prepared, 7L)).isSameAs(response);

        verify(exceptions).replaceProjectDenials(2L, projectDenials, 1L);
        verify(exceptions).replacePermissionDenials(
            2L,
            permissionDenials,
            Map.of("DATA_STEWARD_FILE_MANAGE", 11L),
            1L
        );
        verify(systemRoles).invalidateAuthorizationSessions(
            2L,
            1L,
            "AUTHORIZATION_DENIAL_CHANGED"
        );
    }

    private static EmployeeBaseRecord employee(Long id, long authVersion) {
        Instant now = Instant.parse("2026-08-01T00:00:00Z");
        return new EmployeeBaseRecord(
            id,
            "employee" + id,
            "13800138000",
            "员工" + id,
            "项目部",
            "ACTIVE",
            now,
            now,
            now,
            authVersion
        );
    }
}
