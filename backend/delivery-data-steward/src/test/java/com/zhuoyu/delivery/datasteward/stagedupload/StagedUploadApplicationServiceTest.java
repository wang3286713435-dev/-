package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.revision.FileRevisionApplicationService;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.io.InputStream;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class StagedUploadApplicationServiceTest {

    private static final String CHECKSUM = "a".repeat(64);
    private static final Instant NOW = Instant.parse("2026-07-22T00:00:00Z");

    private StagedUploadRepository repository;
    private StorageService storageService;
    private FileRevisionApplicationService revisionService;
    private StagedUploadApplicationService service;

    @BeforeEach
    void setUp() {
        repository = mock(StagedUploadRepository.class);
        storageService = mock(StorageService.class);
        revisionService = mock(FileRevisionApplicationService.class);
        service = new StagedUploadApplicationService(repository, storageService, revisionService);
    }

    @Test
    void uploadPassesOriginalStreamToObjectStorageBeforeRecordingUploadedSession() {
        InputStream content = mock(InputStream.class);
        StagedUploadRepository.UploadSession prepared = preparedSession();
        StorageService.ObjectWriteResult object = objectWriteResult();
        when(repository.findSession("session-1")).thenReturn(prepared);
        when(storageService.writeUploadToObject(
            eq(503L), eq("session-1"), eq("model.rvt"), eq(CHECKSUM),
            eq("application/x-rvt"), eq(1024L), eq(content), eq("MINIO")
        )).thenReturn(object);
        when(repository.recordUploaded(prepared, object, NOW)).thenReturn(701L);

        StagedUploadApplicationService.UploadResult result = service.upload("session-1", content, NOW);

        assertThat(result.storageObjectId()).isEqualTo(701L);
        assertThat(result.checksum()).isEqualTo(CHECKSUM);
        verify(repository).recordUploaded(prepared, object, NOW);
    }

    @Test
    void uploadWithoutClientChecksumUsesServerVerifiedDigest() {
        InputStream content = mock(InputStream.class);
        StagedUploadRepository.UploadSession prepared = new StagedUploadRepository.UploadSession(
            "session-1", 503L, 1L, "d".repeat(64), "model.rvt",
            "application/x-rvt", 1024L, null, null, "PREPARED",
            NOW.plusSeconds(600), null, null);
        StorageService.ObjectWriteResult object = objectWriteResult();
        when(repository.findSession("session-1")).thenReturn(prepared);
        when(storageService.writeUploadToObject(
            eq(503L), eq("session-1"), eq("model.rvt"), eq(null),
            eq("application/x-rvt"), eq(1024L), eq(content), eq("MINIO")
        )).thenReturn(object);
        when(repository.recordUploaded(prepared, object, NOW)).thenReturn(701L);

        StagedUploadApplicationService.UploadResult result = service.upload("session-1", content, NOW);

        assertThat(result.checksum()).isEqualTo(CHECKSUM);
    }

    @Test
    void uploadedObjectIsCompensatedWhenDatabaseRegistrationFails() {
        InputStream content = mock(InputStream.class);
        StagedUploadRepository.UploadSession prepared = preparedSession();
        StorageService.ObjectWriteResult object = objectWriteResult();
        when(repository.findSession("session-1")).thenReturn(prepared);
        when(storageService.writeUploadToObject(
            eq(503L), eq("session-1"), eq("model.rvt"), eq(CHECKSUM),
            eq("application/x-rvt"), eq(1024L), eq(content), eq("MINIO")
        )).thenReturn(object);
        when(repository.recordUploaded(prepared, object, NOW))
            .thenThrow(new IllegalStateException("db unavailable"));

        assertThatThrownBy(() -> service.upload("session-1", content, NOW))
            .isInstanceOf(IllegalStateException.class);

        verify(storageService).removeUncommittedUploadObject(object);
    }

    @Test
    void finalizeCreatesObjectVersionThenReadyBusinessRevision() {
        StagedUploadRepository.UploadSession uploaded = uploadedSession();
        StagedUploadRepository.StagingObject object = new StagedUploadRepository.StagingObject(
            601L, CHECKSUM, "application/x-rvt", 1024L, "OBJECT_STORED", false);
        FileRevisionRepository.RevisionRecord revision = revision();
        when(repository.lockSession("session-1")).thenReturn(uploaded);
        when(repository.requireStagingObject(601L)).thenReturn(object);
        when(repository.ensureObjectVersion(900L, object, 1L)).thenReturn(701L);
        when(revisionService.finalizeRevision(any())).thenReturn(revision);

        StagedUploadApplicationService.FinalizeResult result = service.finalizeUpload(
            new StagedUploadApplicationService.FinalizeCommand(
                "session-1", 503L, 900L, 1L, "d".repeat(64), "initial upload"), NOW);

        assertThat(result.revisionId()).isEqualTo(31L);
        assertThat(result.objectVersionId()).isEqualTo(701L);
        assertThat(result.status()).isEqualTo("READY");
        verify(repository).markObjectVersionLabel(701L, "V2", 1L);
        verify(repository).markFinalized("session-1", NOW);
    }

    @Test
    void repeatedFinalizeWithSameDigestReturnsOriginalResult() {
        StagedUploadRepository.UploadSession finalized = finalizedSession();
        StagedUploadRepository.FinalizedUpload existing = new StagedUploadRepository.FinalizedUpload(
            "session-1", 31L, 701L, "V2", CHECKSUM, "READY");
        when(repository.lockSession("session-1")).thenReturn(finalized);
        when(repository.findFinalized("session-1", 900L)).thenReturn(existing);

        StagedUploadApplicationService.FinalizeResult result = service.finalizeUpload(
            new StagedUploadApplicationService.FinalizeCommand(
                "session-1", 503L, 900L, 1L, "d".repeat(64), "initial upload"), NOW);

        assertThat(result.revisionId()).isEqualTo(31L);
        assertThat(result.objectVersionId()).isEqualTo(701L);
        verify(repository, never()).ensureObjectVersion(any(), any(), any());
        verify(revisionService, never()).finalizeRevision(any());
    }

    @Test
    void repeatedFinalizeWithDifferentDigestFailsBeforeReturningOldResult() {
        when(repository.lockSession("session-1")).thenReturn(finalizedSession());

        assertThatThrownBy(() -> service.finalizeUpload(
            new StagedUploadApplicationService.FinalizeCommand(
                "session-1", 503L, 900L, 1L, "e".repeat(64), "initial upload"), NOW))
            .isInstanceOfSatisfying(com.zhuoyu.delivery.shared.exception.BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo("STAGED_UPLOAD_FINALIZE_CONFLICT"));

        verify(repository, never()).findFinalized(any(), any());
        verify(revisionService, never()).finalizeRevision(any());
    }

    @Test
    void cleanupFailureRetainsTraceableObjectForRetry() {
        StagedUploadRepository.UploadSession aborted = abortedSession();
        StagedUploadRepository.CleanupObject object = cleanupObject();
        when(repository.lockSession("session-1")).thenReturn(aborted);
        when(repository.requireCleanupObject(601L)).thenReturn(object);
        when(repository.hasObjectVersion(601L)).thenReturn(false);
        when(storageService.tryRemoveUncommittedUploadObject(object.asWriteResult())).thenReturn(false);

        StagedUploadApplicationService.CleanupResult result = service.cleanup("session-1", NOW);

        assertThat(result.status()).isEqualTo("CLEANUP_RETRY_REQUIRED");
        assertThat(result.storageObjectId()).isEqualTo(601L);
        verify(repository).markCleanupFailed(601L, NOW);
        verify(repository, never()).completeCleanup(any(), any(), any());
    }

    @Test
    void cleanupSuccessDetachesAndSoftDeletesOnlyUncommittedStagingObject() {
        StagedUploadRepository.UploadSession expired = expiredSession();
        StagedUploadRepository.CleanupObject object = cleanupObject();
        when(repository.lockSession("session-1")).thenReturn(expired);
        when(repository.requireCleanupObject(601L)).thenReturn(object);
        when(repository.hasObjectVersion(601L)).thenReturn(false);
        when(storageService.tryRemoveUncommittedUploadObject(object.asWriteResult())).thenReturn(true);

        StagedUploadApplicationService.CleanupResult result = service.cleanup("session-1", NOW);

        assertThat(result.status()).isEqualTo("CLEANED");
        verify(repository).completeCleanup("session-1", 601L, NOW);
        verify(repository, never()).markCleanupFailed(any(), any());
    }

    @Test
    void cleanupNeverDeletesObjectAlreadyBoundToAFileVersion() {
        when(repository.lockSession("session-1")).thenReturn(abortedSession());
        when(repository.requireCleanupObject(601L)).thenReturn(cleanupObject());
        when(repository.hasObjectVersion(601L)).thenReturn(true);

        assertThatThrownBy(() -> service.cleanup("session-1", NOW))
            .isInstanceOfSatisfying(com.zhuoyu.delivery.shared.exception.BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo("STAGED_UPLOAD_OBJECT_COMMITTED"));

        verify(storageService, never()).tryRemoveUncommittedUploadObject(any());
        verify(repository, never()).completeCleanup(any(), any(), any());
    }

    private static StagedUploadRepository.UploadSession preparedSession() {
        return new StagedUploadRepository.UploadSession(
            "session-1", 503L, 1L, "d".repeat(64), "model.rvt",
            "application/x-rvt", 1024L, CHECKSUM, null, "PREPARED",
            NOW.plusSeconds(600), null, null
        );
    }

    private static StagedUploadRepository.UploadSession uploadedSession() {
        return new StagedUploadRepository.UploadSession(
            "session-1", 503L, 1L, "d".repeat(64), "model.rvt",
            "application/x-rvt", 1024L, CHECKSUM, 601L, "UPLOADED",
            NOW.plusSeconds(600), NOW.minusSeconds(5), null
        );
    }

    private static StagedUploadRepository.UploadSession finalizedSession() {
        return new StagedUploadRepository.UploadSession(
            "session-1", 503L, 1L, "d".repeat(64), "model.rvt",
            "application/x-rvt", 1024L, CHECKSUM, 601L, "FINALIZED",
            NOW.minusSeconds(10), NOW.minusSeconds(20), NOW.minusSeconds(15)
        );
    }

    private static StagedUploadRepository.UploadSession abortedSession() {
        return new StagedUploadRepository.UploadSession(
            "session-1", 503L, 1L, "d".repeat(64), "model.rvt",
            "application/x-rvt", 1024L, CHECKSUM, 601L, "ABORTED",
            NOW.minusSeconds(10), NOW.minusSeconds(20), null
        );
    }

    private static StagedUploadRepository.UploadSession expiredSession() {
        return new StagedUploadRepository.UploadSession(
            "session-1", 503L, 1L, "d".repeat(64), "model.rvt",
            "application/x-rvt", 1024L, CHECKSUM, 601L, "EXPIRED",
            NOW.minusSeconds(10), NOW.minusSeconds(20), null
        );
    }

    private static StagedUploadRepository.CleanupObject cleanupObject() {
        return new StagedUploadRepository.CleanupObject(
            601L, "MINIO", "private", "objects/ab/abcdef0123456789abcdef0123456789",
            "etag", CHECKSUM, "application/x-rvt", 1024L, "source-digest", NOW,
            "OBJECT_STORED", false
        );
    }

    private static FileRevisionRepository.RevisionRecord revision() {
        return new FileRevisionRepository.RevisionRecord(
            31L, 503L, 900L, 2, "V2", 20L, "session-1", "model.rvt",
            "application/x-rvt", 1024L, CHECKSUM, "initial upload", "READY",
            null, null, 1L, NOW, NOW
        );
    }

    private static StorageService.ObjectWriteResult objectWriteResult() {
        return new StorageService.ObjectWriteResult(
            "MINIO", "private", "objects/ab/abcdef0123456789abcdef0123456789",
            "etag", CHECKSUM, "application/x-rvt", 1024L, "source-digest", NOW
        );
    }
}
