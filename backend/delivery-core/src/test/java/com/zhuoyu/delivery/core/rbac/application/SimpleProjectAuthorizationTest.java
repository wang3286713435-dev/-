package com.zhuoyu.delivery.core.rbac.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import com.zhuoyu.delivery.core.rbac.domain.ScopedPermissionGrant;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SimpleProjectAuthorizationTest {
    PermissionRepository repository = mock(PermissionRepository.class);
    SystemRoleApplicationService roles = mock(SystemRoleApplicationService.class);
    ProjectAuthorizationApplicationService service = new ProjectAuthorizationApplicationService(repository, roles, true);

    @BeforeEach void setup() {
        when(repository.findActiveUserAuthVersion(8L)).thenReturn(Optional.of(7L));
        when(repository.isActiveProject(503L)).thenReturn(true);
        when(repository.isActiveProject(504L)).thenReturn(true);
        when(repository.findAllEffective()).thenReturn(List.of(
            grant("CORE_PROJECT_SWITCH"), grant("FILE:VIEW:PROJECT"), grant("FILE:UPLOAD"),
            grant("FILE:RENAME"), grant("CORE_USER_MANAGE"), grant("TEAM:MANAGE:PROJECT")));
    }
    private ScopedPermissionGrant grant(String code) { return new ScopedPermissionGrant(code,code,List.of("PROJECT")); }

    @Test void memberGetsFixedFileCapabilitiesDespiteLegacyObserverRoleButNoAdministration() {
        when(repository.hasActiveProjectMembership(8L,503L)).thenReturn(true);
        assertThat(service.isAllowed(8L,503L,"FILE:UPLOAD","PROJECT")).isTrue();
        assertThat(service.isAllowed(8L,503L,"FILE:RENAME","SELF")).isTrue();
        assertThat(service.isAllowed(8L,503L,"TEAM:MANAGE:PROJECT","PROJECT")).isFalse();
        assertThat(service.isAllowed(8L,503L,"CORE_USER_MANAGE","PROJECT")).isFalse();
        verify(repository,never()).findEffectiveByUserAndProject(anyLong(),anyLong());
    }
    @Test void oldCompanyManagerAndProjectOwnerCannotBypassMembership() {
        when(roles.isCompanyManagement(8L)).thenReturn(true);
        assertThat(service.isAllowed(8L,503L,"FILE:VIEW:PROJECT","PROJECT")).isFalse();
        assertThat(service.isAllowed(8L,null,"CORE_USER_MANAGE","PROJECT")).isFalse();
        verify(roles,never()).isCompanyManagement(anyLong());
    }
    @Test void removalTakesEffectImmediatelyForSingleBatchAndEffectiveLists() {
        when(repository.hasActiveProjectMembership(8L,503L)).thenReturn(true);
        assertThat(service.listAllowedProjectIds(8L,List.of(503L,504L),"FILE:UPLOAD","PROJECT")).containsExactly(503L);
        assertThat(service.listAllowedUserIds(503L,List.of(8L),"FILE:UPLOAD","PROJECT")).containsExactly(8L);
        when(repository.hasActiveProjectMembership(8L,503L)).thenReturn(false);
        assertThat(service.isAllowed(8L,503L,"FILE:UPLOAD","PROJECT")).isFalse();
        assertThat(service.listEffectivePermissions(8L,503L)).isEmpty();
        assertThat(service.listAllowedProjectIds(8L,List.of(503L),"FILE:UPLOAD","PROJECT")).isEmpty();
        assertThat(service.listAllowedUserIds(503L,List.of(8L),"FILE:UPLOAD","PROJECT")).isEmpty();
    }
    @Test void explicitDenyStillRestrictsMember() {
        when(repository.hasActiveProjectMembership(8L,503L)).thenReturn(true);
        when(repository.findDeniedPermissionCodes(8L,503L)).thenReturn(Set.of("FILE:UPLOAD"));
        assertThat(service.isAllowed(8L,503L,"FILE:UPLOAD","PROJECT")).isFalse();
        when(repository.isProjectDenied(8L,503L)).thenReturn(true);
        assertThat(service.isAllowed(8L,503L,"FILE:VIEW:PROJECT","PROJECT")).isFalse();
    }
    @Test void adminNeedsActiveAccountAndProjectAndUnknownActionsStayDenied() {
        when(roles.isSuperAdmin(8L)).thenReturn(true);
        assertThat(service.isAllowed(8L,503L,"CORE_USER_MANAGE","PROJECT")).isTrue();
        assertThat(service.isAllowed(8L,503L,"NEW_UNKNOWN_ACTION","PROJECT")).isFalse();
        when(repository.isActiveProject(503L)).thenReturn(false);
        assertThat(service.isAllowed(8L,503L,"CORE_USER_MANAGE","PROJECT")).isFalse();
        when(repository.findActiveUserAuthVersion(8L)).thenReturn(Optional.empty());
        assertThat(service.isAllowed(8L,null,"CORE_USER_MANAGE","PROJECT")).isFalse();
    }
}
