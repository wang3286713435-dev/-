package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.nas.metadata.ProjectMetadataBoundary;
import com.zhuoyu.delivery.datasteward.nas.metadata.ProjectMetadataIntentRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageMigrationApplicationService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.stubbing.Answer;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.TransactionSystemException;

class NasIntakePreflightTimeoutTest {
    private final NasInitializationApplicationService initialization = mock(NasInitializationApplicationService.class);
    private final NasInitializationRepository runs = mock(NasInitializationRepository.class);
    private final NasIntakeInventoryRepository inventory = mock(NasIntakeInventoryRepository.class);
    private final NasInitializationRepository.Root root = mock(NasInitializationRepository.Root.class);
    private final NasInitializationRun run = mock(NasInitializationRun.class);
    private final NasInitializationLease lease = new NasInitializationLease("project", "run", 1, 1, 0, "test-token");
    private final ProjectMetadataIntentRepository metadata = mock(ProjectMetadataIntentRepository.class);
    private final ProjectMetadataBoundary boundary = mock(ProjectMetadataBoundary.class);
    private final StorageMigrationApplicationService objects = mock(StorageMigrationApplicationService.class);
    private final NasGenerationContentSafetyVerifier safety = mock(NasGenerationContentSafetyVerifier.class);
    private final NasProjectIntakeProcessor processor;
    private final Answer<Object> execute = invocation -> {
        BiFunction<NasInitializationRepository.Root, NasInitializationRun, Object> action = invocation.getArgument(1);
        return action.apply(root, run);
    };

    NasIntakePreflightTimeoutTest() {
        var mappings = mock(AssetPathMappingRepository.class);
        var mapping = mock(PathMappingResponse.class);
        when(mappings.requireById(anyLong())).thenReturn(mapping);
        when(mapping.nasPath()).thenReturn("/unused");
        when(run.phase()).thenReturn(NasInitializationPhase.OBJECTIFY);
        when(runs.claimable()).thenReturn(List.of(new NasInitializationRepository.Claimable("project", "run", 1, 0)));
        when(initialization.claim(1, "project", "run", 0, "worker", 120)).thenReturn(lease);
        processor = new NasProjectIntakeProcessor(initialization, runs, inventory, mappings, mock(NasProjectRootScanner.class),
            null, null, safety, objects, null, null, Path.of("/unused"), 1, new FileWorkGate(FileWorkGate.Mode.OPEN));
        processor.configureMetadata(metadata, boundary);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void queryTimeoutBeforeMetadataAuthorizationYieldsAtTheCurrentCheckpoint(boolean rollbackFailed) {
        var timeout = new QueryTimeoutException("test statement timeout");
        RuntimeException failure = rollbackFailed ? failedRollback(timeout) : timeout;
        when(initialization.withLease(eq(lease), any())).thenAnswer(execute).thenThrow(failure).thenAnswer(execute);

        processor.runOne("worker");

        verify(inventory).failure("run", "NAS_INTAKE_LEASE_CHECK_TIMEOUT", true);
        verify(runs).delay(lease, 30);
        verify(runs).yield(lease);
        verify(runs, never()).fail(any());
        verifyNoInteractions(metadata, boundary);
        verify(inventory, never()).verified(any());
    }

    @Test void rollbackFailureWithNoOriginalTimeoutRemainsTerminal() {
        when(initialization.withLease(eq(lease), any())).thenAnswer(execute)
            .thenThrow(new TransactionSystemException("unknown commit state", new SQLException())).thenAnswer(execute);
        processor.runOne("worker");
        verify(runs).fail(lease);
        verify(runs, never()).delay(any(), anyInt());
    }

    @Test void revokedAccessDuringRetryBookkeepingForbidsCheckpointWrites() {
        var timeout = failedRollback(new QueryTimeoutException("timeout during authorization"));
        var denied = new BusinessException("ACCESS_DENIED", "revoked", HttpStatus.FORBIDDEN);
        when(initialization.withLease(eq(lease), any())).thenAnswer(execute)
            .thenThrow(timeout).thenThrow(denied);
        processor.runOne("worker");
        verify(initialization, times(3)).withLease(eq(lease), any());
        verify(inventory, never()).failure(anyString(), anyString(), anyBoolean());
        verify(runs, never()).delay(any(), anyInt());
        verify(runs, never()).yield(any());
        verifyNoInteractions(metadata, boundary);
    }

    @Test void timeoutAfterMetadataOperationStartedIsNotRetriedAsAnAuthorizationTimeout() {
        when(initialization.withLease(eq(lease), any())).thenAnswer(execute).thenAnswer(call -> {
            execute.answer(call);
            throw failedRollback(new QueryTimeoutException("indeterminate later state"));
        }).thenAnswer(execute);
        processor.runOne("worker");
        verify(metadata).lock(anyLong(), any());
        verify(runs).fail(lease);
        verify(runs, never()).delay(any(), anyInt());
    }

    private static TransactionSystemException failedRollback(RuntimeException applicationFailure) {
        var failure = new TransactionSystemException("rollback", new SQLException());
        failure.initApplicationException(applicationFailure);
        return failure;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void renewalUpdateTimeoutRetainsItsReasonThroughRollback(boolean rollbackFailed) {
        var timeout = new QueryTimeoutException("renew statement");
        doThrow(timeout).when(runs).renew(lease);
        when(initialization.withLease(eq(lease), any())).thenAnswer(call -> {
            try {
                return execute.answer(call);
            } catch (QueryTimeoutException failure) {
                if (rollbackFailed) throw failedRollback(failure);
                throw failure;
            }
        });
        assertThatThrownBy(() -> processor.renewLease(lease))
            .hasFieldOrPropertyWithValue("code", NasIntakeLeaseHeartbeat.RENEWAL_TIMEOUT);
        verify(runs).renew(lease);
        verifyNoInteractions(metadata, boundary, objects);
    }

    @Test void unknownCommitAfterRenewalIsNotClassifiedAsAQueryTimeout() {
        var failure = new TransactionSystemException("commit state unknown", new SQLException());
        when(initialization.withLease(eq(lease), any())).thenAnswer(call -> {
            execute.answer(call);
            throw failure;
        });
        assertThatThrownBy(() -> processor.renewLease(lease)).isSameAs(failure);
        verify(runs).renew(lease);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preparedObjectCannotPublishAfterRenewalTimeoutAndRetryRequiresFreshAuthority(boolean stillOwner)
        throws Exception {
        var entry = new NasIntakeInventoryRepository.WorkEntry("run", 1, "b".repeat(64), "sample.pdf", "FILE",
            1L, java.time.Instant.EPOCH, "a".repeat(64), 7L, 0);
        when(inventory.work("run", "REGISTERED", 1)).thenReturn(List.of(entry));
        var checks = when(initialization.withLease(eq(lease), any())).thenAnswer(execute).thenAnswer(execute);
        if (stillOwner) checks.thenAnswer(execute);
        else checks.thenThrow(NasInitializationRepository.conflict("NAS_INITIALIZATION_LEASE_LOST"));
        try (var mocked = mockConstruction(NasIntakeLeaseHeartbeat.class, (heartbeat, context) ->
            when(heartbeat.prepareForPublication(any())).thenAnswer(call -> {
                Callable<?> prepare = call.getArgument(0);
                prepare.call();
                throw NasInitializationRepository.conflict(NasIntakeLeaseHeartbeat.RENEWAL_TIMEOUT);
            }))) {
            processor.runOne("worker");
        }
        verify(objects).prepareProjectIntakeMirror(anyLong(), anyLong(), eq(7L), any());
        verify(objects, never()).publishProjectIntakeMirror(any());
        verify(inventory, never()).verified(any());
        verify(inventory, never()).fileFailure(any(), anyString(), any());
        verify(runs, never()).fail(any());
        verify(initialization, times(3)).withLease(eq(lease), any());
        if (stillOwner) {
            verify(inventory).failure("run", NasIntakeLeaseHeartbeat.RENEWAL_TIMEOUT, true);
            verify(runs).delay(lease, 30);
            verify(runs).yield(lease);
        } else {
            verify(inventory, never()).failure(anyString(), anyString(), anyBoolean());
            verify(runs, never()).delay(any(), anyInt());
            verify(runs, never()).yield(any());
        }
    }
}
