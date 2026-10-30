package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectBindingService;
import java.time.Instant;
import java.util.Map;
import java.util.HashMap;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class SameContentReadRepairApplicationServiceTest {

    @Test
    void aConcurrentCommitBetweenReceiptLookupAndSnapshotReadStillReturnsTheSameExecution() {
        var fixture = new Fixture();
        String previewId = UUID.randomUUID().toString();
        var preview = fixture.service.preview(505, 7,
            new SameContentReadRepairApplicationService.PreviewRequest(previewId, 100, 701));
        String executionId = UUID.randomUUID().toString();
        when(fixture.repository.snapshot(505, 100, 701, false)).thenAnswer(call -> {
            fixture.repaired.set(true);
            fixture.rowVersion.set(2);
            var details = new ObjectMapper().createObjectNode();
            details.set("after", new ObjectMapper().valueToTree(fixture.state()));
            fixture.receipts.put("READ_REPAIR_EXECUTE:" + executionId,
                new ExactFileMaintenanceJournal.Receipt(999L, 100L, "SUCCEEDED",
                    SameContentReadRepairVerifier.digest(previewId + ":" + preview.previewHash()), details));
            return fixture.state();
        });

        var response = fixture.service.execute(505, 7,
            new SameContentReadRepairApplicationService.ExecuteRequest(executionId, previewId, preview.previewHash(), true));

        assertThat(response.reused()).isTrue();
        assertThat(response.objectVersionId()).isEqualTo(701);
        verify(fixture.bindings, never()).bindCurrent(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aFileVersionChangeAfterPreviewRejectsBeforeAnyBindingWrite() {
        var fixture = new Fixture();
        String previewId = UUID.randomUUID().toString();
        var preview = fixture.service.preview(505, 7,
            new SameContentReadRepairApplicationService.PreviewRequest(previewId, 100, 701));
        fixture.rowVersion.incrementAndGet();

        assertThatThrownBy(() -> fixture.service.execute(505, 7,
            new SameContentReadRepairApplicationService.ExecuteRequest(UUID.randomUUID().toString(),
                previewId, preview.previewHash(), true)))
            .isInstanceOfSatisfying(com.zhuoyu.delivery.shared.exception.BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo("READ_REPAIR_PREVIEW_CHANGED"));
        verify(fixture.bindings, never()).bindCurrent(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void reusingAPreviewRequestForAnotherTargetIsAConflict() {
        var fixture = new Fixture();
        String previewId = UUID.randomUUID().toString();
        fixture.service.preview(505, 7,
            new SameContentReadRepairApplicationService.PreviewRequest(previewId, 100, 701));
        assertThatThrownBy(() -> fixture.service.preview(505, 7,
            new SameContentReadRepairApplicationService.PreviewRequest(previewId, 100, 702)))
            .isInstanceOfSatisfying(com.zhuoyu.delivery.shared.exception.BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo("FILE_MAINTENANCE_IDEMPOTENCY_CONFLICT"));
        verify(fixture.bindings, never()).bindCurrent(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void disabledMaintenanceNeverReadsAFileOrAnObject() {
        var repository = mock(SameContentReadRepairRepository.class);
        var verifier = mock(SameContentReadRepairVerifier.class);
        var service = new SameContentReadRepairApplicationService(repository, mock(ExactFileMaintenanceJournal.class),
            verifier, mock(RevisionObjectBindingService.class), mock(SystemRoleApplicationService.class),
            mock(AuthorizationMutationLockService.class), mock(PlatformTransactionManager.class), new ObjectMapper(), false);
        assertThatThrownBy(() -> service.preview(505, 7,
            new SameContentReadRepairApplicationService.PreviewRequest(UUID.randomUUID().toString(), 100, 701)))
            .isInstanceOfSatisfying(com.zhuoyu.delivery.shared.exception.BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo("READ_REPAIR_MAINTENANCE_DISABLED"));
        verify(repository, never()).snapshot(anyLong(), anyLong(), anyLong(), anyBoolean());
        verify(verifier, never()).verify(any());
    }

    @Test
    void executionReusesTheSameReceiptAndRollbackRestoresOnlyTheRecordedBinding() {
        var fixture = new Fixture();
        String previewId = UUID.randomUUID().toString();
        var preview = fixture.service.preview(505, 7,
            new SameContentReadRepairApplicationService.PreviewRequest(previewId, 100, 701));
        String executeId = UUID.randomUUID().toString();
        var command = new SameContentReadRepairApplicationService.ExecuteRequest(executeId, previewId,
            preview.previewHash(), true);

        var first = fixture.service.execute(505, 7, command);
        var repeated = fixture.service.execute(505, 7, command);

        assertThat(first.objectVersionId()).isEqualTo(701);
        assertThat(first.revisionId()).isEqualTo(41);
        assertThat(repeated.reused()).isTrue();
        assertThat(repeated.bindingId()).isEqualTo(first.bindingId());
        verify(fixture.bindings, times(1)).bindCurrent(505L, 100L, 41L, 701L, "a".repeat(64), "SAME_CONTENT_REPAIR", 7L);
        String rollbackId = UUID.randomUUID().toString();
        var rollback = new SameContentReadRepairApplicationService.RollbackRequest(rollbackId, executeId, true);
        var restored = fixture.service.rollback(505, 7, rollback);
        var restoredAgain = fixture.service.rollback(505, 7, rollback);
        assertThat(restored.objectVersionId()).isEqualTo(700);
        assertThat(restored.bindingId()).isEqualTo(17);
        assertThat(restored.fileRowVersion()).isEqualTo(3);
        assertThat(restoredAgain.reused()).isTrue();
        verify(fixture.repository, times(1)).restoreBinding(any(), any());
        assertThatThrownBy(() -> fixture.service.execute(505, 7, command))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
    }

    @Test
    void previewCreatesOnlyADurableRedactedPlanAndNeverRebindsContent() {
        var repository = mock(SameContentReadRepairRepository.class);
        var journal = mock(ExactFileMaintenanceJournal.class);
        var verifier = mock(SameContentReadRepairVerifier.class);
        var bindings = mock(RevisionObjectBindingService.class);
        var roles = mock(SystemRoleApplicationService.class);
        var locks = mock(AuthorizationMutationLockService.class);
        var transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(journal.find(anyLong(), anyLong(), anyString(), anyString(), anyBoolean())).thenReturn(Optional.empty());
        var state = SameContentReadRepairPolicyTest.snapshot();
        state.putAll(Map.of("project_id", "505", "file_id", "100", "revision_id", "41", "old_version_id", "700",
            "target_version_id", "701", "file_row_version", "1", "source_row_version", "2", "binding_id", "17"));
        state.put("mapping_root", "/private-source-root");
        state.put("source_locator", "/private-source-root/file");
        state.put("target_bucket", "private-bucket");
        state.put("target_key", "private-object-key");
        when(repository.snapshot(505, 100, 701, false)).thenReturn(state);
        when(repository.snapshot(505, 100, 701, true)).thenReturn(state);
        when(verifier.verify(state)).thenReturn(new SameContentReadRepairVerifier.Proof(
            "a".repeat(64), 1024L, "b".repeat(64), "c".repeat(64), Instant.now()));
        var service = new SameContentReadRepairApplicationService(repository, journal, verifier, bindings,
            roles, locks, transactions, new ObjectMapper().findAndRegisterModules(), true);

        var result = service.preview(505, 7, new SameContentReadRepairApplicationService.PreviewRequest(
            UUID.randomUUID().toString(), 100L, 701L));

        assertThat(result.fileId()).isEqualTo(100L);
        assertThat(result.previewHash()).hasSize(64);
        var snapshot = ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        verify(journal).record(anyLong(), anyLong(), anyLong(), anyString(), anyString(), anyString(), snapshot.capture());
        assertThat(snapshot.getValue().toString()).doesNotContain("/private-source-root", "private-bucket", "private-object-key");
        verify(bindings, never()).bindCurrent(any(), any(), any(), any(), any(), any(), any());
        verify(roles, times(2)).requireSuperAdmin(7L);
    }

    private static final class Fixture {
        final SameContentReadRepairRepository repository = mock(SameContentReadRepairRepository.class);
        final RevisionObjectBindingService bindings = mock(RevisionObjectBindingService.class);
        final ExactFileMaintenanceJournal journal = mock(ExactFileMaintenanceJournal.class);
        final SameContentReadRepairApplicationService service;
        final Map<String, ExactFileMaintenanceJournal.Receipt> receipts = new HashMap<>();
        final AtomicBoolean repaired = new AtomicBoolean();
        final AtomicInteger rowVersion = new AtomicInteger(1);

        Fixture() {
            var verifier = mock(SameContentReadRepairVerifier.class);
            var manager = mock(PlatformTransactionManager.class);
            when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
            when(repository.snapshot(eq(505L), eq(100L), eq(701L), anyBoolean())).thenAnswer(call -> state());
            when(verifier.verify(any())).thenReturn(new SameContentReadRepairVerifier.Proof(
                "a".repeat(64), 1024, "b".repeat(64), "c".repeat(64), Instant.now()));
            when(bindings.bindCurrent(any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
                repaired.set(true);
                return null;
            });
            doAnswer(call -> { rowVersion.incrementAndGet(); return null; })
                .when(repository).advanceReadEpochs(any(), anyLong());
            doAnswer(call -> { repaired.set(false); return null; }).when(repository).restoreBinding(any(), any());
            when(journal.find(anyLong(), anyLong(), anyString(), anyString(), anyBoolean()))
                .thenAnswer(call -> Optional.ofNullable(receipts.get(call.getArgument(2) + ":" + call.getArgument(3))));
            when(journal.record(anyLong(), anyLong(), anyLong(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(call -> {
                    var receipt = new ExactFileMaintenanceJournal.Receipt(receipts.size() + 1, call.getArgument(2),
                        "SUCCEEDED", call.getArgument(5), call.getArgument(6));
                    receipts.put(call.getArgument(3) + ":" + call.getArgument(4), receipt);
                    return receipt;
                });
            doAnswer(call -> {
                receipts.replaceAll((key, value) -> value.operationId() == call.<Long>getArgument(0)
                    ? new ExactFileMaintenanceJournal.Receipt(value.operationId(), value.fileId(), "ROLLED_BACK",
                        value.requestHash(), value.details()) : value);
                return null;
            }).when(journal).markRolledBack(anyLong());
            service = new SameContentReadRepairApplicationService(repository, journal, verifier, bindings,
                mock(SystemRoleApplicationService.class), mock(AuthorizationMutationLockService.class), manager,
                new ObjectMapper().findAndRegisterModules(), true);
        }

        Map<String, String> state() {
            var state = SameContentReadRepairPolicyTest.snapshot();
            state.putAll(Map.of("project_id", "505", "file_id", "100", "revision_id", "41", "old_version_id", "700",
                "target_version_id", "701", "file_row_version", Integer.toString(rowVersion.get()),
                "source_row_version", "2", "binding_id", "17"));
            state.put("current_revision_epoch", Integer.toString(rowVersion.get() - 1));
            state.put("lifecycle_epoch", Integer.toString(rowVersion.get() - 1));
            if (repaired.get()) {
                state.put("binding_id", "18");
                state.put("old_version_id", "701");
                state.put("old_version_active", "1");
                state.put("old_version_state", "OBJECT_STORED");
                state.put("old_migration_status", "COMPLETED");
                state.put("target_binding_count", "1");
            }
            return state;
        }
    }
}
