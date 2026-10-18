package com.zhuoyu.delivery.mobile.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.mobile.api.MobileDtos.ApproveEmployeeRegistrationRequest;
import com.zhuoyu.delivery.mobile.api.MobileDtos.ProjectRoleAssignmentRequest;
import com.zhuoyu.delivery.mobile.api.MobileDtos.RegistrationOptionDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.RegistrationProjectOptionDto;
import com.zhuoyu.delivery.mobile.api.RegistrationState;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MobileRegistrationAdminServiceTest {

    @Test
    void approvalAtomicallyCreatesEmployeeRolesAndExistingCollaborationIdentityWithoutSensitiveAuditData() {
        MobileRegistrationAdminStore store = mock(MobileRegistrationAdminStore.class);
        AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
        Instant now = Instant.parse("2026-07-20T05:00:00Z");
        when(store.findOperator(1L)).thenReturn(Optional.of(new MobileRegistrationAdminStore.OperatorRecord(1L, "admin")));
        when(store.findForUpdate(88L)).thenReturn(Optional.of(new MobileRegistrationAdminStore.ApprovalRecord(
            88L, "WECHAT_MINIPROGRAM", "wx-app", "subject-hash", "13800138000",
            "张三", "小张", "交付部", "{bcrypt}hash", "PENDING", now.minusSeconds(60)
        )));
        var assignments = List.of(new ProjectRoleAssignmentRequest(7L, 3L));
        when(store.validateApprovalSelections(10L, 20L, assignments)).thenReturn(
            new MobileRegistrationAdminStore.ApprovalSelection("数字交付部", "交付工程师")
        );
        when(store.insertEmployee(any())).thenReturn(42L);
        var service = new MobileRegistrationAdminService(
            store,
            audit,
            Clock.fixed(now, ZoneOffset.UTC),
            superAdminRoles()
        );

        var result = service.approve(
            1L,
            88L,
            new ApproveEmployeeRegistrationRequest(null, 10L, 20L, assignments)
        );

        assertThat(result.state()).isEqualTo(RegistrationState.APPROVED);
        assertThat(result.employeeId()).isEqualTo(42L);
        var ordered = org.mockito.Mockito.inOrder(store);
        ordered.verify(store).lockApprovalAuthorization(assignments);
        ordered.verify(store).insertEmployee(any());
        verify(store).insertProjectAssignments(42L, assignments, 1L);
        verify(store).bindWechatIdentity("wx-app", "subject-hash", 42L, 1L, now);
        verify(store).markApproved(88L, 42L, 10L, 20L, 1L, now);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> details = ArgumentCaptor.forClass(Map.class);
        verify(audit).record(eq(null), eq("mobile"), eq("mobile.registration.approve"),
            eq("EMPLOYEE_REGISTRATION"), eq("88"), eq(1L), details.capture());
        assertThat(details.getValue().toString())
            .doesNotContain("13800138000", "subject-hash", "{bcrypt}hash");
    }

    @Test
    void approvalRechecksCurrentSuperAdminBeforeLockingTheRegistrationRow() {
        MobileRegistrationAdminStore store = mock(MobileRegistrationAdminStore.class);
        Instant now = Instant.parse("2026-07-20T05:00:00Z");
        when(store.findOperator(1L)).thenReturn(Optional.of(
            new MobileRegistrationAdminStore.OperatorRecord(1L, "admin")
        ));
        when(store.findForUpdate(88L)).thenReturn(Optional.of(
            new MobileRegistrationAdminStore.ApprovalRecord(
                88L, "WECHAT_MINIPROGRAM", "wx-app", "subject-hash",
                "13800138000", "张三", "小张", "交付部",
                "{bcrypt}hash", "PENDING", now.minusSeconds(60)
            )
        ));
        var assignments = List.of(new ProjectRoleAssignmentRequest(7L, 3L));
        when(store.validateApprovalSelections(10L, 20L, assignments)).thenReturn(
            new MobileRegistrationAdminStore.ApprovalSelection("数字交付部", "交付工程师")
        );
        when(store.insertEmployee(any())).thenReturn(42L);
        SystemRoleApplicationService systemRoles = superAdminRoles();
        var service = new MobileRegistrationAdminService(
            store,
            mock(AuditLogApplicationService.class),
            Clock.fixed(now, ZoneOffset.UTC),
            systemRoles
        );

        service.approve(
            1L,
            88L,
            new ApproveEmployeeRegistrationRequest(null, 10L, 20L, assignments)
        );

        var ordered = org.mockito.Mockito.inOrder(systemRoles, store);
        ordered.verify(systemRoles)
            .lockSuperAdminManagementWrite(1L, List.of());
        ordered.verify(store).findForUpdate(88L);
    }

    @Test
    void pendingListUsesBoundedCursorPaginationAndMasksPhone() {
        MobileRegistrationAdminStore store = mock(MobileRegistrationAdminStore.class);
        when(store.findOperator(1L)).thenReturn(Optional.of(new MobileRegistrationAdminStore.OperatorRecord(1L, "admin")));
        Instant now = Instant.parse("2026-07-20T05:00:00Z");
        when(store.list("PENDING", 100L, 3)).thenReturn(List.of(
            registration(99L, "13800138000", now),
            registration(98L, "13900139000", now.minusSeconds(1)),
            registration(97L, "13700137000", now.minusSeconds(2))
        ));
        var service = new MobileRegistrationAdminService(
            store,
            mock(AuditLogApplicationService.class),
            Clock.fixed(now, ZoneOffset.UTC),
            superAdminRoles()
        );

        var page = service.list(1L, "PENDING", "100", 2);

        assertThat(page.items()).hasSize(2);
        assertThat(page.items().getFirst().phoneMasked()).isEqualTo("138****8000");
        assertThat(page.nextCursor()).isEqualTo("98");
        assertThat(page.hasMore()).isTrue();
    }

    private MobileRegistrationAdminStore.ApprovalRecord registration(Long id, String phone, Instant submittedAt) {
        return new MobileRegistrationAdminStore.ApprovalRecord(
            id, "WECHAT_MINIPROGRAM", "wx-app", "subject-" + id, phone,
            "申请人" + id, null, "数字交付部", "hash", "PENDING", submittedAt
        );
    }

    @Test
    void approvalOptionsComeFromActiveOrganizationPositionProjectAndRoleCatalogs() {
        MobileRegistrationAdminStore store = mock(MobileRegistrationAdminStore.class);
        when(store.findOperator(1L)).thenReturn(Optional.of(new MobileRegistrationAdminStore.OperatorRecord(1L, "admin")));
        when(store.organizationOptions()).thenReturn(List.of(new RegistrationOptionDto(10L, "DELIVERY", "数字交付部")));
        when(store.positionOptions()).thenReturn(List.of(new RegistrationOptionDto(20L, "ENGINEER", "交付工程师")));
        when(store.projectOptions()).thenReturn(List.of(new RegistrationProjectOptionDto(
            7L,
            "P-7",
            "项目七",
            List.of(new RegistrationOptionDto(3L, "PROJECT_ADMIN", "管理"))
        )));
        var service = new MobileRegistrationAdminService(
            store,
            mock(AuditLogApplicationService.class),
            Clock.systemUTC(),
            superAdminRoles()
        );

        var options = service.options(1L);

        assertThat(options.organizationUnits()).extracting(RegistrationOptionDto::id).containsExactly(10L);
        assertThat(options.positions()).extracting(RegistrationOptionDto::id).containsExactly(20L);
        assertThat(options.projects()).singleElement().satisfies(project ->
            assertThat(project.roleOptions()).extracting(RegistrationOptionDto::code).containsExactly("PROJECT_ADMIN")
        );
    }

    @Test
    void rejectionLocksPendingRegistrationAndRecordsOnlyTheDecisionReason() {
        MobileRegistrationAdminStore store = mock(MobileRegistrationAdminStore.class);
        AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
        Instant now = Instant.parse("2026-07-20T05:00:00Z");
        when(store.findOperator(1L)).thenReturn(Optional.of(new MobileRegistrationAdminStore.OperatorRecord(1L, "admin")));
        when(store.findForUpdate(88L)).thenReturn(Optional.of(registration(88L, "13800138000", now.minusSeconds(60))));
        var service = new MobileRegistrationAdminService(
            store,
            audit,
            Clock.fixed(now, ZoneOffset.UTC),
            superAdminRoles()
        );

        var result = service.reject(1L, 88L, "请补充组织信息");

        assertThat(result.state()).isEqualTo(RegistrationState.REJECTED);
        assertThat(result.rejectionReason()).isEqualTo("请补充组织信息");
        verify(store).markRejected(88L, "请补充组织信息", 1L, now);
        verify(audit).record(eq(null), eq("mobile"), eq("mobile.registration.reject"),
            eq("EMPLOYEE_REGISTRATION"), eq("88"), eq(1L), any());
    }

    @Test
    void rejectionRechecksCurrentSuperAdminBeforeLockingTheRegistrationRow() {
        MobileRegistrationAdminStore store = mock(MobileRegistrationAdminStore.class);
        Instant now = Instant.parse("2026-07-20T05:00:00Z");
        when(store.findOperator(1L)).thenReturn(Optional.of(
            new MobileRegistrationAdminStore.OperatorRecord(1L, "admin")
        ));
        when(store.findForUpdate(88L)).thenReturn(Optional.of(
            registration(88L, "13800138000", now.minusSeconds(60))
        ));
        SystemRoleApplicationService systemRoles = superAdminRoles();
        var service = new MobileRegistrationAdminService(
            store,
            mock(AuditLogApplicationService.class),
            Clock.fixed(now, ZoneOffset.UTC),
            systemRoles
        );

        service.reject(1L, 88L, "请补充组织信息");

        var ordered = org.mockito.Mockito.inOrder(systemRoles, store);
        ordered.verify(systemRoles)
            .lockSuperAdminManagementWrite(1L, List.of());
        ordered.verify(store).findForUpdate(88L);
    }

    private SystemRoleApplicationService superAdminRoles() {
        SystemRoleApplicationService systemRoles = mock(SystemRoleApplicationService.class);
        when(systemRoles.isSuperAdmin(1L)).thenReturn(true);
        return systemRoles;
    }
}
