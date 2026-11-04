package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NasProjectIntakeQueryServiceTest {
    @Test void invalidOrUnboundedListsNeverReadProjectOrTaskData() {
        var repository = mock(NasInitializationRepository.class);
        var projects = mock(ProjectAccessApplicationService.class);
        var roles = mock(SystemRoleApplicationService.class);
        var queries = new NasProjectIntakeQueryService(repository, projects, roles, true);
        var invalid = new java.util.ArrayList<List<Long>>();
        invalid.add(null);
        invalid.add(List.of());
        invalid.add(List.of(1L, 1L));
        invalid.add(List.of(0L));
        invalid.add(java.util.Arrays.asList(1L, null));
        invalid.add(java.util.stream.LongStream.rangeClosed(1, 51).boxed().toList());
        for (var ids : invalid) assertThatThrownBy(() -> queries.batch(7, ids))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_REQUEST_INVALID");
        verifyNoInteractions(repository, projects, roles);
    }

    @Test void oneUnauthorizedProjectRejectsTheWholePageBeforeAnyTaskIsRead() {
        var repository = mock(NasInitializationRepository.class);
        var projects = mock(ProjectAccessApplicationService.class);
        var roles = mock(SystemRoleApplicationService.class);
        when(projects.requireAccessibleProject(7L, 11L)).thenThrow(new com.zhuoyu.delivery.shared.exception.BusinessException(
            "CORE_PROJECT_NOT_FOUND", "fixture denied", org.springframework.http.HttpStatus.NOT_FOUND));
        var queries = new NasProjectIntakeQueryService(repository, projects, roles, true);
        assertThatThrownBy(() -> queries.batch(7, List.of(23L, 11L)))
            .hasFieldOrPropertyWithValue("code", "CORE_PROJECT_NOT_FOUND");
        verifyNoInteractions(repository, roles);
    }

    @Test void aRevokedMemberCannotReceiveTheSnapshotThatWasReadBeforeRevocation() {
        var repository = mock(NasInitializationRepository.class);
        var projects = mock(ProjectAccessApplicationService.class);
        var roles = mock(SystemRoleApplicationService.class);
        when(repository.findRootsByProjects(List.of(23L))).thenReturn(List.of());
        when(repository.currentRuns(List.of())).thenReturn(Map.of());
        when(projects.requireAccessibleProject(7L, 23L)).thenReturn(null).thenThrow(
            new com.zhuoyu.delivery.shared.exception.BusinessException("CORE_PROJECT_NOT_FOUND", "fixture denied", org.springframework.http.HttpStatus.NOT_FOUND));
        var queries = new NasProjectIntakeQueryService(repository, projects, roles, true);
        assertThatThrownBy(() -> queries.batch(7, List.of(23L)))
            .hasFieldOrPropertyWithValue("code", "CORE_PROJECT_NOT_FOUND");
        verify(projects, times(2)).requireAccessibleProject(7L, 23L);
    }

    @Test void aMemberSeesProgressButNeverReceivesManagementCapabilities() {
        var repository = mock(NasInitializationRepository.class);
        var projects = mock(ProjectAccessApplicationService.class);
        var roles = mock(SystemRoleApplicationService.class);
        var root = new NasInitializationRepository.Root(23, "nsp_" + java.util.UUID.randomUUID(), 2,
            "a".repeat(64), "b".repeat(64), "nas-v1", 1, 0, 1);
        var run = new com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun(root.handle(), "nsr_" + java.util.UUID.randomUUID(),
            1, 2, "INITIALIZE", com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus.RUNNING,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase.INVENTORY,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress.empty(), java.time.Instant.EPOCH,
            true, true, true, true, "/data-steward/assets/23").withDeferred(
                new com.zhuoyu.delivery.shared.contract.nas.NasInitializationDeferred(true,1L,
                    List.of(new com.zhuoyu.delivery.shared.contract.nas.NasInitializationDeferredReason("CAPACITY_LIMIT",1,java.time.Instant.EPOCH)),
                    java.time.Instant.EPOCH,new com.zhuoyu.delivery.shared.contract.nas.NasInitializationCapacityDetail(
                        "delivery.storage.nas-intake.content.max-file-bytes",34359738368L,40000000000L)));
        when(repository.findRootByProject(23)).thenReturn(root);
        when(repository.currentRun(root)).thenReturn(run);
        var result = new NasProjectIntakeQueryService(repository, projects, roles, true).current(7, 23);
        assertThat(result.canInitialize()).isFalse();
        assertThat(result.currentRun().canPause()).isFalse();
        assertThat(result.currentRun().canCancel()).isFalse();
        assertThat(result.currentRun().canResume()).isFalse();
        assertThat(result.currentRun().canRetry()).isFalse();
        assertThat(result.currentRun().projectNavigationPath()).isEqualTo("/data-steward/assets/23");
        assertThat(result.currentRun().runHandle()).isEqualTo(run.runHandle());
        assertThat(result.currentRun().deferred().deferredFiles()).isEqualTo(1);
        assertThat(result.currentRun().deferred().reasons()).isEqualTo(run.deferred().reasons());
        assertThat(result.currentRun().deferred().nextRetryAt()).isEqualTo(java.time.Instant.EPOCH);
        assertThat(result.currentRun().deferred().capacity()).isNull();
    }

    @Test void aCurrentPageUsesBoundedQueriesAndPreservesRequestOrderWithoutStartingWork() {
        var repository = mock(NasInitializationRepository.class);
        var projects = mock(ProjectAccessApplicationService.class);
        var roles = mock(SystemRoleApplicationService.class);
        when(roles.isSuperAdmin(7L)).thenReturn(true);
        when(repository.findRootsByProjects(List.of(23L, 11L))).thenReturn(List.of());
        when(repository.currentRuns(List.of())).thenReturn(Map.of());
        var queries = new NasProjectIntakeQueryService(repository, projects, roles, true);

        var result = queries.batch(7, List.of(23L, 11L));
        assertThat(result.items()).extracting(item -> item.projectId()).containsExactly(23L, 11L);
        assertThat(result.items()).allSatisfy(item -> {
            assertThat(item.projectHandle()).isNull();
            assertThat(item.currentRun()).isNull();
            assertThat(item.canInitialize()).isTrue();
        });
        verify(repository).findRootsByProjects(List.of(23L, 11L));
        verify(repository).currentRuns(List.of());
        verifyNoMoreInteractions(repository);
        verify(projects, times(2)).requireAccessibleProject(7L, 23L);
        verify(projects, times(2)).requireAccessibleProject(7L, 11L);
    }
}
