package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class NasInitializationHistoryTest {
    @Test void historyUsesTheCurrentAuthorityAndNeverRunsAnExecutionCommand() {
        var repository = mock(NasInitializationRepository.class);
        var roles = mock(SystemRoleApplicationService.class);
        var locks = mock(AuthorizationMutationLockService.class);
        var audit = mock(AuditLogApplicationService.class);
        var manager = mock(org.springframework.transaction.PlatformTransactionManager.class);
        var mappings = mock(AssetPathMappingRepository.class);
        var root = new NasInitializationRepository.Root(9, "nsp_" + UUID.randomUUID(), 12, "b".repeat(64), "a".repeat(64), "nas-authority-v1", 4, 0, 4);
        when(repository.root(root.handle(), false)).thenReturn(root);
        when(repository.root(root.handle(), true)).thenReturn(root);
        when(repository.requireMapping(root.projectId(), root.mappingId())).thenReturn(root.mappingDigest());
        var expected = new com.zhuoyu.delivery.shared.contract.nas.NasInitializationRunPage(java.util.List.of(), null);
        when(repository.history(root, 3L, 20)).thenReturn(expected);
        var service = new NasInitializationApplicationService(repository, roles, locks, audit, manager, mappings, true);
        assertThat(service.history(7, root.handle(), 3L, 20)).isSameAs(expected);
        var order = inOrder(repository, roles, locks);
        order.verify(roles).requireSuperAdmin(7L);
        order.verify(repository).root(root.handle(), false);
        order.verify(locks).lockSuperAdminMutex();
        order.verify(locks).lockProjectsForSuperAdminMutation(java.util.List.of(9L));
        order.verify(locks).lockUsersForSuperAdminMutation(java.util.List.of(7L));
        order.verify(roles).requireSuperAdmin(7L);
        order.verify(repository).requireMapping(9, 12);
        order.verify(repository).root(root.handle(), true);
        order.verify(repository).history(root, 3L, 20);
        verify(repository, never()).claim(any(), anyString(), anyLong(), anyString(), anyInt(), anyLong());
        verifyNoInteractions(audit, mappings);
    }

    @Test void disabledHistoryAndInvalidBoundsCannotQueryOrAcquireOwnership() {
        var repository = mock(NasInitializationRepository.class);
        var roles = mock(SystemRoleApplicationService.class);
        var locks = mock(AuthorizationMutationLockService.class);
        var audit = mock(AuditLogApplicationService.class);
        var manager = mock(org.springframework.transaction.PlatformTransactionManager.class);
        var mappings = mock(AssetPathMappingRepository.class);
        var service = new NasInitializationApplicationService(repository, roles, locks, audit, manager, mappings, false);
        String project = "nsp_" + UUID.randomUUID();
        assertThatThrownBy(() -> service.history(1, project, null, 20)).hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_DISABLED");
        for (int limit : new int[] {0, -1, 101}) {
            assertThatThrownBy(() -> service.history(1, project, null, limit)).hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_REQUEST_INVALID");
        }
        for (long before : new long[] {0, -1}) {
            assertThatThrownBy(() -> service.history(1, project, before, 20)).hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_REQUEST_INVALID");
        }
        verifyNoInteractions(repository, roles, locks, audit, manager, mappings);
    }

    @Test void repositoryUsesOneProjectIndexKeysetQueryAndCopiesTheBoundedPage() {
        var jdbc = mock(org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate.class);
        var root = new NasInitializationRepository.Root(9, "nsp_" + UUID.randomUUID(), 12, "b".repeat(64), "a".repeat(64), "nas-authority-v1", 4, 0, 4);
        var rows = new java.util.ArrayList<>(java.util.List.of(run(root, 2), run(root, 1)));
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun>>any())).thenReturn(rows);
        var deferred = mock(NasIntakeDeferredSummaryReader.class);
        when(deferred.read(anyList())).thenReturn(java.util.Map.of());
        var page = new NasInitializationRepository(jdbc,deferred).history(root, 3L, 1);
        assertThat(page.items()).containsExactly(rows.getFirst());
        assertThat(page.nextBeforeGeneration()).isEqualTo(2);
        rows.clear();
        assertThat(page.items()).hasSize(1);
        assertThatThrownBy(() -> page.items().clear()).isInstanceOf(UnsupportedOperationException.class);
        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        var params = org.mockito.ArgumentCaptor.forClass(org.springframework.jdbc.core.namedparam.SqlParameterSource.class);
        verify(jdbc).query(sql.capture(), params.capture(),
            org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun>>any());
        assertThat(sql.getValue()).contains("project_id=:project", "generation<=:latest", "generation<:before", "ORDER BY generation DESC LIMIT :limit");
        assertThat(params.getValue().getValue("project")).isEqualTo(9L);
        assertThat(params.getValue().getValue("latest")).isEqualTo(4L);
        assertThat(params.getValue().getValue("before")).isEqualTo(3L);
        assertThat(params.getValue().getValue("limit")).isEqualTo(2);
        verifyNoMoreInteractions(jdbc);
        verify(deferred).read(java.util.List.of(page.items().getFirst().runHandle()));
    }

    private static com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun run(NasInitializationRepository.Root root, long generation) {
        return new com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun(root.handle(), "nsr_" + UUID.randomUUID(), generation, 1, "INITIALIZE",
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus.CANCELLED,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase.DISCOVER,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress.empty(), java.time.Instant.EPOCH, false, false);
    }
}
