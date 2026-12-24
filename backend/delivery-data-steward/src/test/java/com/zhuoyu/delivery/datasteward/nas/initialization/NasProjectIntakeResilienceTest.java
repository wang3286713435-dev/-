package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.datasteward.asset.application.NasAutoMountCoordinator;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.HttpStatus;

class NasProjectIntakeResilienceTest {

    private final NasInitializationApplicationService initialization = mock(NasInitializationApplicationService.class);
    private final NasInitializationRepository runs = mock(NasInitializationRepository.class);
    private final NasIntakeInventoryRepository inventory = mock(NasIntakeInventoryRepository.class);
    private final AssetPathMappingRepository mappings = mock(AssetPathMappingRepository.class);
    private final NasProjectRootScanner scanner = mock(NasProjectRootScanner.class);
    private final NasInitializationRepository.Root root = mock(NasInitializationRepository.Root.class);
    private final NasInitializationRun run = mock(NasInitializationRun.class);
    private final PathMappingResponse mapping = mock(PathMappingResponse.class);
    private final NasInitializationLease lease = new NasInitializationLease(
        "nsp_11111111-1111-4111-8111-111111111111",
        "nsr_22222222-2222-4222-8222-222222222222",
        1L, 1L, 10L, "token"
    );
    private final Answer<Object> execute = invocation -> {
        BiFunction<NasInitializationRepository.Root, NasInitializationRun, Object> action = invocation.getArgument(1);
        return action.apply(root, run);
    };

    private NasProjectIntakeProcessor createProcessor() {
        when(root.projectId()).thenReturn(842L);
        when(root.mappingId()).thenReturn(922L);
        when(root.identity()).thenReturn("a".repeat(64));
        when(root.latestGeneration()).thenReturn(6L);
        when(mapping.nasPath()).thenReturn("/Volumes/zyzn/project");
        when(mappings.requireById(922L)).thenReturn(mapping);
        when(run.phase()).thenReturn(NasInitializationPhase.OBJECTIFY);
        when(runs.claimable()).thenReturn(List.of(
            new NasInitializationRepository.Claimable(lease.projectHandle(), lease.runHandle(), 1L, 9L)
        ));
        when(initialization.claim(1L, lease.projectHandle(), lease.runHandle(), 9L, "worker", 120)).thenReturn(lease);
        when(inventory.epoch(lease.runHandle())).thenReturn(1L);
        return new NasProjectIntakeProcessor(
            initialization, runs, inventory, mappings, scanner,
            null, null, null, null, null, null, Path.of("/unused"), 1,
            new FileWorkGate(FileWorkGate.Mode.OPEN)
        );
    }

    @Test
    void preflightDeadlockIsTreatedAsTemporaryAndYieldsInsteadOfFailingRun() {
        var processor = createProcessor();
        when(initialization.withLease(eq(lease), any()))
            .thenThrow(new CannotAcquireLockException("MySQL deadlock 1213"))
            .thenAnswer(execute);

        assertThat(processor.runOne("worker")).isTrue();

        verify(inventory).failure(lease.runHandle(), "NAS_INTAKE_LEASE_CHECK_TIMEOUT", true);
        verify(runs).delay(lease, 30);
        verify(runs).yield(lease);
        verify(runs, never()).fail(any());
    }

    @Test
    void sourceUnavailableTriggersAutoMountAndUsesShortDelayWhenRecovered() {
        var processor = createProcessor();
        var autoMount = mock(NasAutoMountCoordinator.class);
        when(autoMount.ensureMounted(List.of(mapping)))
            .thenReturn(new NasAutoMountCoordinator.MountResult(true, true, "NAS_MOUNT_RECOVERED"));
        processor.configureAutoMount(autoMount);

        when(initialization.withLease(eq(lease), any())).thenAnswer(execute);
        when(scanner.admitWorkerRoot(any(), any(), any()))
            .thenThrow(NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE));

        assertThat(processor.runOne("worker")).isTrue();

        verify(autoMount).ensureMounted(List.of(mapping));
        verify(inventory).failure(lease.runHandle(), "NAS_INITIALIZATION_SOURCE_UNAVAILABLE", true);
        verify(runs).delay(lease, 5);
        verify(runs).yield(lease);
        verify(runs, never()).fail(any());
    }

    @Test
    void sourceUnavailableBacksOffTo120SecondsWhenMountStillUnavailable() {
        var processor = createProcessor();
        var autoMount = mock(NasAutoMountCoordinator.class);
        when(autoMount.ensureMounted(List.of(mapping)))
            .thenReturn(new NasAutoMountCoordinator.MountResult(false, true, "NAS_MOUNT_FAILED"));
        processor.configureAutoMount(autoMount);

        when(initialization.withLease(eq(lease), any())).thenAnswer(execute);
        when(scanner.admitWorkerRoot(any(), any(), any()))
            .thenThrow(NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE));

        assertThat(processor.runOne("worker")).isTrue();

        verify(autoMount).ensureMounted(List.of(mapping));
        verify(runs).delay(lease, 120);
        verify(runs).yield(lease);
        verify(runs, never()).fail(any());
    }

    @Test
    void sourceChangedTriggersAutomaticRemountRecoveryWhenContinuityEnabled() {
        var processor = createProcessor();
        var recovery = mock(NasRemountRecovery.class);
        var nextRun = mock(NasInitializationRun.class);
        when(nextRun.runHandle()).thenReturn("nsr_33333333-3333-4333-8333-333333333333");
        when(nextRun.generation()).thenReturn(7L);
        when(recovery.recoverIfRemounted(1L, lease.projectHandle(), lease.runHandle(), 11L)).thenReturn(nextRun);
        processor.configureRemountContinuity(recovery, true);

        when(initialization.withLease(eq(lease), any())).thenAnswer(execute);
        when(scanner.admitWorkerRoot(any(), any(), any()))
            .thenThrow(NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_CHANGED"));

        assertThat(processor.runOne("worker")).isTrue();

        verify(runs).fail(lease);
        verify(recovery).recoverIfRemounted(1L, lease.projectHandle(), lease.runHandle(), 11L);
    }

    @Test
    void sourceChangedStaysSafelyFailedWhenRemountRecoveryRejectsOrIsDisabled() {
        var processor = createProcessor();
        var recovery = mock(NasRemountRecovery.class);
        when(recovery.recoverIfRemounted(anyLong(), anyString(), anyString(), anyLong()))
            .thenThrow(new BusinessException("NAS_REMOUNT_DOCUMENT_CHANGED", "rejected", HttpStatus.CONFLICT));
        processor.configureRemountContinuity(recovery, true);

        when(initialization.withLease(eq(lease), any())).thenAnswer(execute);
        when(scanner.admitWorkerRoot(any(), any(), any()))
            .thenThrow(NasInitializationRepository.conflict("NAS_INITIALIZATION_SOURCE_CHANGED"));

        assertThat(processor.runOne("worker")).isTrue();

        verify(runs).fail(lease);
        verify(recovery).recoverIfRemounted(1L, lease.projectHandle(), lease.runHandle(), 11L);
    }
}
