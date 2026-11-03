package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader;
import com.zhuoyu.delivery.datasteward.storage.StorageMigrationApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class NasProjectIntakeMaintenanceTest {
    @Test void ownershipLostWhileListingDoesNotStartTheClaimTransaction() {
        var owned = new java.util.concurrent.atomic.AtomicBoolean(true);
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN, 1, state -> { }, () -> {
            if (!owned.get()) throw new IllegalStateException("isolated ownership lost");
        });
        var init = mock(NasInitializationApplicationService.class);
        var runs = mock(NasInitializationRepository.class);
        when(runs.claimable()).thenAnswer(call -> {
            owned.set(false);
            return List.of(new NasInitializationRepository.Claimable("nsp_test", "nsr_test", 1, 1));
        });
        when(init.claim(anyLong(), anyString(), anyString(), anyLong(), anyString(), anyInt()))
            .thenThrow(new com.zhuoyu.delivery.shared.exception.BusinessException("ISOLATED_CLAIM_REJECTED",
                "isolated", org.springframework.http.HttpStatus.CONFLICT));
        var processor = new NasProjectIntakeProcessor(init, runs, mock(NasIntakeInventoryRepository.class),
            mock(AssetPathMappingRepository.class), mock(NasProjectRootScanner.class), mock(ResumableNasInventoryReader.class),
            mock(NasIntakeCanonicalPublisher.class), mock(NasGenerationContentSafetyVerifier.class),
            mock(StorageMigrationApplicationService.class), mock(StorageService.class), new ObjectMapper(), Path.of("/unused"), 1, gate);
        assertThat(processor.runOne("isolated-worker")).isFalse();
        verifyNoInteractions(init);
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.RECOVERY_REQUIRED);
        assertThat(gate.snapshot().activeWork()).isZero();
    }
    @Test void ownershipLossDoesNotStartAFailureBookkeepingTransaction() {
        var owned = new java.util.concurrent.atomic.AtomicBoolean(true);
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN, 1, state -> { }, () -> {
            if (!owned.get()) throw new IllegalStateException("isolated ownership lost");
        });
        var init = mock(NasInitializationApplicationService.class);
        var runs = mock(NasInitializationRepository.class);
        var inventory = mock(NasIntakeInventoryRepository.class);
        var scanner = mock(NasProjectRootScanner.class);
        var objects = mock(StorageMigrationApplicationService.class);
        var storage = mock(StorageService.class);
        var lease = new NasInitializationLease("nsp_test", "nsr_test", 1, 1, 1, "private-test-token");
        when(runs.claimable()).thenReturn(List.of(new NasInitializationRepository.Claimable("nsp_test", "nsr_test", 1, 1)));
        when(init.claim(1, "nsp_test", "nsr_test", 1, "isolated-worker", 120)).thenReturn(lease);
        when(init.withLease(eq(lease), any())).thenAnswer(call -> {
            owned.set(false);
            throw new com.zhuoyu.delivery.shared.exception.BusinessException("PLATFORM_FILE_MAINTENANCE",
                "isolated test", org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
        });
        var processor = new NasProjectIntakeProcessor(init, runs, inventory, mock(AssetPathMappingRepository.class),
            scanner, mock(ResumableNasInventoryReader.class), mock(NasIntakeCanonicalPublisher.class),
            mock(NasGenerationContentSafetyVerifier.class), objects, storage, new ObjectMapper(), Path.of("/unused"), 1, gate);
        assertThat(processor.runOne("isolated-worker")).isTrue();
        verify(init, times(1)).withLease(eq(lease), any());
        verifyNoInteractions(inventory, scanner, objects, storage);
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.RECOVERY_REQUIRED);
        assertThat(gate.snapshot().activeWork()).isZero();
    }
    @Test void admittedQuantumMayFinishNestedWorkDuringDrainThenTheNextTickIsClosed() {
        var runs = mock(NasInitializationRepository.class);
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var processor = new NasProjectIntakeProcessor(mock(NasInitializationApplicationService.class), runs,
            mock(NasIntakeInventoryRepository.class), mock(AssetPathMappingRepository.class),
            mock(NasProjectRootScanner.class), mock(ResumableNasInventoryReader.class),
            mock(NasIntakeCanonicalPublisher.class), mock(NasGenerationContentSafetyVerifier.class),
            mock(StorageMigrationApplicationService.class), mock(StorageService.class),
            new ObjectMapper(), Path.of("/unused"), 1, gate);
        when(runs.claimable()).thenAnswer(call -> {
            assertThat(gate.snapshot().activeWork()).isEqualTo(1);
            assertThat(gate.drain().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
            try (var nested = gate.open(FileWorkGate.Kind.STORE_WRITE)) {
                assertThat(gate.snapshot().activeWork()).isEqualTo(2);
            }
            return List.of();
        });
        assertThat(processor.runOne("isolated-worker")).isFalse();
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
        assertThat(gate.snapshot().activeWork()).isZero();
        assertThat(processor.runOne("next-worker")).isFalse();
        verify(runs, times(1)).claimable();
        gate.resume(gate.snapshot().rowVersion());
        assertThat(processor.runOne("resumed-worker")).isFalse();
        verify(runs, times(2)).claimable();
    }
    @Test void closedModesDoNotEvenReadClaimableTasksOrTouchSourceAndStorage() {
        for (var mode : List.of(FileWorkGate.Mode.QUIESCENT, FileWorkGate.Mode.DRAINING,
            FileWorkGate.Mode.RECOVERY_REQUIRED)) {
            var runs = mock(NasInitializationRepository.class);
            var init = mock(NasInitializationApplicationService.class);
            var inventory = mock(NasIntakeInventoryRepository.class);
            var mappings = mock(AssetPathMappingRepository.class);
            var scanner = mock(NasProjectRootScanner.class);
            var reader = mock(ResumableNasInventoryReader.class);
            var publisher = mock(NasIntakeCanonicalPublisher.class);
            var safety = mock(NasGenerationContentSafetyVerifier.class);
            var objects = mock(StorageMigrationApplicationService.class);
            var storage = mock(StorageService.class);
            var gate = new FileWorkGate(mode);
            var processor = new NasProjectIntakeProcessor(init, runs, inventory, mappings, scanner,
                reader, publisher, safety, objects, storage, new ObjectMapper(), Path.of("/unused"), 1, gate);
            when(runs.claimable()).thenReturn(List.of());
            assertThat(processor.runOne("isolated-worker")).isFalse();
            verifyNoInteractions(runs, init, inventory, mappings, scanner, reader, publisher, safety, objects, storage);
            assertThat(gate.snapshot().activeWork()).isZero();
        }
    }
}
