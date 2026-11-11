package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class TemporaryIfcSourceCommitTest {
    static final Instant NOW = Instant.parse("2026-11-06T00:00:00Z");

    @Test
    void cannotCompleteOutsideTheExistingUploadTransaction() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        assertThatThrownBy(() -> new ResumableUploadSessionRepository(jdbc)
            .completeTemporaryIfcSource(claim(), 91L, 411L, 211L, NOW)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(jdbc);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"SCAN", "DECLARED_CHECKSUM", "DECLARED_SIZE", "EXTENSION",
        "PROVIDER", "MIME", "KEY", "ETAG", "CHECKSUM", "SIZE", "DIGEST", "VERIFIED_AT", "NATIVE_VERSION"})
    void rejectsMissingScanOrUntrustedReceiptBeforeAnyDatabaseWrite(String changed) {
        var original = claim(); var t = original.target(); var o = original.object();
        var target = new ResumableUploadSessionRepository.FinalizationTarget(t.sessionId(), t.projectId(), t.userId(), t.entryId(),
            t.targetDirectoryId(), null, changed.equals("EXTENSION") ? "model.rvt" : t.originalName(), t.declaredContentType(),
            changed.equals("DECLARED_SIZE") ? 12L : t.declaredSizeBytes(), changed.equals("DECLARED_CHECKSUM") ? "b".repeat(64) : t.declaredChecksum(),
            null, t.sessionStatus(), changed.equals("SCAN") ? "SCANNING" : t.entryState(), 1, t.chunkSizeBytes(), t.expiresAt());
        var object = new StorageService.ObjectWriteResult(changed.equals("PROVIDER") ? "NAS" : o.provider(), o.bucket(),
            changed.equals("KEY") ? "client/model.ifc" : o.objectKey(), changed.equals("ETAG") ? "\n" : o.etag(),
            changed.equals("CHECKSUM") ? "invalid" : o.checksum(), changed.equals("MIME") ? "application/octet-stream" : o.contentType(),
            changed.equals("SIZE") ? 0L : o.sizeBytes(), changed.equals("DIGEST") ? null : o.sourceUriDigest(),
            changed.equals("VERIFIED_AT") ? null : o.verifiedAt(), changed.equals("NATIVE_VERSION") ? "not-a-platform-version" : null);
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> new ResumableUploadSessionRepository(jdbc).completeTemporaryIfcSource(
                new ResumableUploadSessionRepository.CommitClaim(target, original.storageObjectId(), object, null), 91L, 411L, 211L, NOW))
                .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
        } finally { TransactionSynchronizationManager.setActualTransactionActive(false); }
        verifyNoInteractions(jdbc);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"SCOPE_MISSING", "COMPLETED", "CAS_LOST"})
    void idempotentOrRejectedScopeNeverReportsAPromotion(String outcome) {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class), eq(String.class)))
            .thenReturn(outcome.equals("SCOPE_MISSING") ? List.of() : List.of(outcome.equals("COMPLETED") ? "COMPLETED" : "STAGED"));
        var repository = new ResumableUploadSessionRepository(jdbc);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            if (outcome.equals("COMPLETED")) assertThat(repository.completeTemporaryIfcSource(claim(), 91L, 411L, 211L, NOW)).isFalse();
            else assertThatThrownBy(() -> repository.completeTemporaryIfcSource(claim(), 91L, 411L, 211L, NOW))
                .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
                .extracting("code").isEqualTo(outcome.equals("CAS_LOST") ? "UPLOAD_ENTRY_CHANGED" : "UPLOAD_FINAL_OBJECT_INVALID");
        } finally { TransactionSynchronizationManager.setActualTransactionActive(false); }
        verify(jdbc, times(outcome.equals("CAS_LOST") ? 1 : 0)).update(anyString(), any(SqlParameterSource.class));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.NullAndEmptySource
    @org.junit.jupiter.params.provider.ValueSource(strings={"PAUSED", "CANCELLED", "EXPIRED"})
    void missingOrNonActiveSessionIsRejectedBeforeAnyStorageRead(String state) {
        var original = claim();
        var target = original.target();
        var changed = new ResumableUploadSessionRepository.CommitClaim(new ResumableUploadSessionRepository.FinalizationTarget(
            target.sessionId(), target.projectId(), target.userId(), target.entryId(), target.targetDirectoryId(), null,
            target.originalName(), target.declaredContentType(), target.declaredSizeBytes(), target.declaredChecksum(),
            null, state, "COMMITTING", 1, target.chunkSizeBytes(), target.expiresAt()), original.storageObjectId(), original.object(), null);
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var repository = new ResumableUploadSessionRepository(jdbc);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> repository.completeTemporaryIfcSource(changed, 91L, 411L, 211L, NOW))
                .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
        } finally { TransactionSynchronizationManager.setActualTransactionActive(false); }
        verifyNoInteractions(jdbc);
    }

    @Test
    void completesOnlyTheLockedExactTemporaryIfcReceipt() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class), eq(String.class))).thenReturn(List.of("STAGED"));
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        var repository = new ResumableUploadSessionRepository(jdbc);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThat(repository.completeTemporaryIfcSource(claim(), 91L, 411L, 211L, NOW)).isTrue();
        } finally { TransactionSynchronizationManager.setActualTransactionActive(false); }
        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForList(sql.capture(), any(SqlParameterSource.class), eq(String.class));
        assertThat(sql.getValue()).contains("FOR UPDATE", "project.asset_source='TEMPORARY'", "entry.state='COMMITTING'",
            "source.exact_source_pin", "entry.declared_checksum", "source.last_verified_at", "other_version", "other_entry");
    }

    static ResumableUploadSessionRepository.CommitClaim claim() {
        return new ResumableUploadSessionRepository.CommitClaim(new ResumableUploadSessionRepository.FinalizationTarget(
            "bf7037d0-7ddc-45b6-b809-887d50326a31", 503L, 7L, 81L, 44L, null, "model.ifc", "application/octet-stream",
            11L, "a".repeat(64), null, "UPLOADING", "COMMITTING", 1, 33554432L, NOW.plusSeconds(3600)),
            701L, new StorageService.ObjectWriteResult("MINIO", "isolated", "objects/ab/" + "b".repeat(32), "c".repeat(32),
                "a".repeat(64), "application/ifc", 11L, "d".repeat(64), NOW), null);
    }
}
