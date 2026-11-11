package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.RowMapper;
import java.util.List;
import java.util.Set;

class BimLwV2TemporaryPreviewPolicyTest {

    @Test
    void locksWorkspaceBeforeExclusiveActorToMatchExistingCollabReconciliationOrder() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var permissions = mock(PermissionRepository.class);
        var roles = mock(SystemRoleApplicationService.class);
        var locks = mock(JdbcAuthorizationMutationLockRepository.class);
        when(locks.lockActiveProjectsForShare(List.of(900L))).thenReturn(List.of(900L));
        when(locks.lockActiveCompanyUsersForUpdate(List.of(1L))).thenReturn(List.of(1L));
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class), eq(Long.class))).thenReturn(List.of(1L));
        when(permissions.findDeniedPermissionCodes(1L, 900L)).thenReturn(Set.of());
        when(roles.isSuperAdmin(1L)).thenReturn(true);
        var policy = new BimLwV2TemporaryPreviewPolicy(configured(), jdbc, permissions, roles, locks);
        org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThat(policy.assess(1L, new BimLwV2TemporaryPreviewPolicy.Source(900L, 901L, 902L, 903L, 904L,
                "a".repeat(64), 1024L), true)).isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
        } finally { org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(false); }
        var order = org.mockito.Mockito.inOrder(locks, jdbc);
        order.verify(locks).lockActiveProjectsForShare(List.of(900L));
        order.verify(jdbc).queryForList(org.mockito.ArgumentMatchers.argThat(sql -> sql.contains("FROM collab_project_spaces")
            && !sql.contains("JOIN") && sql.endsWith(" FOR UPDATE")), any(SqlParameterSource.class), eq(Long.class));
        order.verify(jdbc).queryForList(org.mockito.ArgumentMatchers.argThat(sql -> sql.contains("collab_project_spaces") && sql.endsWith(" FOR SHARE")),
            any(SqlParameterSource.class), eq(Long.class));
        order.verify(locks).lockActiveCompanyUsersForUpdate(List.of(1L));
        order.verify(locks).lockProjectAssignmentsForUpdate(List.of(1L), List.of(900L));
    }

    @Test
    void everyFixedSourceDimensionIsRecheckedBeforeAuthorityOrWorkerReads() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var permissions = mock(PermissionRepository.class);
        var roles = mock(SystemRoleApplicationService.class);
        var locks = mock(JdbcAuthorizationMutationLockRepository.class);
        var policy = new BimLwV2TemporaryPreviewPolicy(configured(), jdbc, permissions, roles, locks);
        for (var changed : List.of(
            new BimLwV2TemporaryPreviewPolicy.Source(900L, 901L, 999L, 903L, 904L, "a".repeat(64), 1024L),
            new BimLwV2TemporaryPreviewPolicy.Source(900L, 901L, 902L, 999L, 904L, "a".repeat(64), 1024L),
            new BimLwV2TemporaryPreviewPolicy.Source(900L, 901L, 902L, 903L, 999L, "a".repeat(64), 1024L),
            new BimLwV2TemporaryPreviewPolicy.Source(900L, 901L, 902L, 903L, 904L, "b".repeat(64), 1024L),
            new BimLwV2TemporaryPreviewPolicy.Source(900L, 901L, 902L, 903L, 904L, "a".repeat(64), 2048L))) {
            assertThat(policy.assess(700L, changed, false)).isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.SOURCE_CHANGED);
        }
        verifyNoInteractions(jdbc, permissions, roles, locks);
    }

    @Test
    void defaultOffDoesNotReadOrLockAnyAuthorityOrWorkerLedger() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var permissions = mock(PermissionRepository.class);
        var roles = mock(SystemRoleApplicationService.class);
        var locks = mock(JdbcAuthorizationMutationLockRepository.class);
        var policy = new BimLwV2TemporaryPreviewPolicy(
            new BimLwV2TemporaryPreviewProperties(), jdbc, permissions, roles, locks
        );
        var source = new BimLwV2TemporaryPreviewPolicy.Source(
            900L, 901L, 902L, 903L, 904L, "a".repeat(64), 1024L
        );

        assertThat(policy.assess(700L, source, false))
            .isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.PAUSED);
        verifyNoInteractions(jdbc, permissions, roles, locks);
    }

    @Test
    void anotherFileInTheApprovedProjectCannotReuseTheSingleSourcePin() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var permissions = mock(PermissionRepository.class);
        var roles = mock(SystemRoleApplicationService.class);
        var locks = mock(JdbcAuthorizationMutationLockRepository.class);
        var policy = new BimLwV2TemporaryPreviewPolicy(configured(), jdbc, permissions, roles, locks);

        assertThat(policy.assess(700L, new BimLwV2TemporaryPreviewPolicy.Source(
            900L, 999L, 902L, 903L, 904L, "a".repeat(64), 1024L
        ), false)).isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.SOURCE_CHANGED);
        verifyNoInteractions(jdbc, permissions, roles, locks);
    }

    @Test
    void currentAdministratorCanUseThePinnedSourceWithoutAnOrdinaryMembership() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var permissions = mock(PermissionRepository.class);
        var roles = mock(SystemRoleApplicationService.class);
        var locks = mock(JdbcAuthorizationMutationLockRepository.class);
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class), eq(Long.class)))
            .thenReturn(List.of(1L));
        when(permissions.findDeniedPermissionCodes(1L, 900L)).thenReturn(Set.of());
        when(roles.isSuperAdmin(1L)).thenReturn(true);
        var policy = new BimLwV2TemporaryPreviewPolicy(configured(), jdbc, permissions, roles, locks);

        assertThat(policy.assess(1L, new BimLwV2TemporaryPreviewPolicy.Source(
            900L, 901L, 902L, 903L, 904L, "a".repeat(64), 1024L
        ), false)).isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
        verify(permissions, never()).hasActiveProjectMembership(1L, 900L);
        verifyNoInteractions(locks);
        var queries = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.atLeastOnce()).queryForList(queries.capture(), any(SqlParameterSource.class), eq(Long.class));
        assertThat(queries.getAllValues().stream().filter(sql -> sql.contains("data_project_storage_workspaces")).findFirst().orElseThrow())
            .contains("directory.root_node=1", "directory.status='ACTIVE'");
    }

    @Test
    void explicitSourceReadDenialOverridesAdministratorGovernance() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var permissions = mock(PermissionRepository.class);
        var roles = mock(SystemRoleApplicationService.class);
        var locks = mock(JdbcAuthorizationMutationLockRepository.class);
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class), eq(Long.class)))
            .thenReturn(List.of(1L));
        when(permissions.findDeniedPermissionCodes(1L, 900L))
            .thenReturn(Set.of("DATA_STEWARD_FILE_READ"));
        when(roles.isSuperAdmin(1L)).thenReturn(true);
        var policy = new BimLwV2TemporaryPreviewPolicy(configured(), jdbc, permissions, roles, locks);

        assertThat(policy.assess(1L, new BimLwV2TemporaryPreviewPolicy.Source(
            900L, 901L, 902L, 903L, 904L, "a".repeat(64), 1024L
        ), false)).isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.FORBIDDEN);
        verify(permissions, never()).hasActiveProjectMembership(1L, 900L);
    }

    @Test
    void pausingNewIntakeRetainsAuthorizedInFlightWorkOnTheExactNode() {
        var properties = configured();
        properties.setEnabled(false);
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var permissions = mock(PermissionRepository.class);
        var roles = mock(SystemRoleApplicationService.class);
        var locks = mock(JdbcAuthorizationMutationLockRepository.class);
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class), eq(Long.class)))
            .thenReturn(List.of(1L));
        when(permissions.findDeniedPermissionCodes(1L, 900L)).thenReturn(Set.of());
        when(roles.isSuperAdmin(1L)).thenReturn(true);
        var policy = new BimLwV2TemporaryPreviewPolicy(properties, jdbc, permissions, roles, locks);
        var source = new BimLwV2TemporaryPreviewPolicy.Source(
            900L, 901L, 902L, 903L, 904L, "a".repeat(64), 1024L
        );

        assertThat(policy.assess(1L, source, false))
            .isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.PAUSED);
        assertThat(policy.assessInFlight(1L, source, properties.getNodeHandle(), false))
            .isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
    }

    @Test
    void missingOrDifferentClaimNodeCannotBorrowTheConfiguredNode() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var permissions = mock(PermissionRepository.class);
        var roles = mock(SystemRoleApplicationService.class);
        var locks = mock(JdbcAuthorizationMutationLockRepository.class);
        var policy = new BimLwV2TemporaryPreviewPolicy(configured(), jdbc, permissions, roles, locks);
        var source = new BimLwV2TemporaryPreviewPolicy.Source(
            900L, 901L, 902L, 903L, 904L, "a".repeat(64), 1024L
        );

        assertThat(policy.assessClaim(700L, source, null, false))
            .isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.FORBIDDEN);
        assertThat(policy.assessClaim(700L, source, "bimnode_" + "b".repeat(64), false))
            .isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.FORBIDDEN);
        verifyNoInteractions(jdbc, permissions, roles, locks);
    }

    @Test
    void jobCannotBorrowTheSourceApprovalWithDifferentRuntimePins() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var permissions = mock(PermissionRepository.class);
        var roles = mock(SystemRoleApplicationService.class);
        var locks = mock(JdbcAuthorizationMutationLockRepository.class);
        var policy = new BimLwV2TemporaryPreviewPolicy(configured(), jdbc, permissions, roles, locks);

        assertThat(policy.matchesRuntime(900L, "sha256:" + "d".repeat(64),
            "ifc-runtime-v1", "c".repeat(64))).isFalse();
        assertThat(policy.matchesRuntime(900L, "sha256:" + "b".repeat(64),
            "ifc-runtime-v1", "c".repeat(64))).isTrue();
        assertThat(policy.intakeScope()).isPresent();
        verifyNoInteractions(jdbc, permissions, roles, locks);
    }

    @Test
    void persistedJobWithDifferentRuntimeCannotStartOrContinue() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var permissions = mock(PermissionRepository.class);
        var roles = mock(SystemRoleApplicationService.class);
        var locks = mock(JdbcAuthorizationMutationLockRepository.class);
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class)))
            .thenReturn(List.of(new BimLwV2TemporaryPreviewPolicy.JobAuthority(700L,
                new BimLwV2TemporaryPreviewPolicy.Source(900L, 901L, 902L, 903L, 904L, "a".repeat(64), 1024L),
                "sha256:" + "d".repeat(64), "ifc-runtime-v1", "c".repeat(64))));
        var policy = new BimLwV2TemporaryPreviewPolicy(configured(), jdbc, permissions, roles, locks);

        assertThat(policy.assessJob(1L, "bimnode_" + "a".repeat(64), true, false))
            .isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.SOURCE_CHANGED);
        verifyNoInteractions(permissions, roles, locks);
    }

    private static BimLwV2TemporaryPreviewProperties configured() {
        var properties = new BimLwV2TemporaryPreviewProperties();
        properties.setEnabled(true);
        properties.setProjectId(900L);
        properties.setNodeHandle("bimnode_" + "a".repeat(64));
        properties.setWorkerBuildId("sha256:" + "b".repeat(64));
        properties.setConverterVersion("ifc-runtime-v1");
        properties.setConfigDigest("c".repeat(64));
        properties.setFileId(901L);
        properties.setRevisionId(902L);
        properties.setRevisionObjectId(903L);
        properties.setObjectVersionId(904L);
        properties.setSourceChecksum("a".repeat(64));
        properties.setSourceSizeBytes(1024L);
        return properties;
    }
}
