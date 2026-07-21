package com.zhuoyu.delivery.datasteward.revision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FileRevisionApplicationServiceTest {

    private static final String CHECKSUM = "a".repeat(64);

    private FileRevisionRepository revisions;
    private RevisionObjectBindingService bindings;
    private FileRevisionApplicationService service;

    @BeforeEach
    void setUp() {
        revisions = mock(FileRevisionRepository.class);
        bindings = mock(RevisionObjectBindingService.class);
        service = new FileRevisionApplicationService(revisions, bindings);
    }

    @Test
    void repeatedFinalizeWithSameImmutableContentReturnsExistingRevision() {
        FileRevisionRepository.RevisionRecord existing = revision(31L, 2, "READY");
        when(revisions.findBySourceUploadSession("session-1")).thenReturn(Optional.of(existing));

        FileRevisionRepository.RevisionRecord result = service.finalizeRevision(command("session-1", CHECKSUM));

        assertThat(result).isSameAs(existing);
        verify(revisions, never()).insert(any());
        verify(bindings, never()).bindCurrent(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void repeatedFinalizeWithDifferentDigestFailsWithConflict() {
        when(revisions.findBySourceUploadSession("session-1"))
            .thenReturn(Optional.of(revision(31L, 2, "READY")));

        assertThatThrownBy(() -> service.finalizeRevision(command("session-1", "b".repeat(64))))
            .isInstanceOfSatisfying(BusinessException.class, error -> {
                assertThat(error.getCode()).isEqualTo("FILE_REVISION_FINALIZE_CONFLICT");
                assertThat(error.getStatus().value()).isEqualTo(409);
            });
    }

    @Test
    void lockedFileAllocatesNextRevisionAndBindsExactlyOneObject() {
        when(revisions.findBySourceUploadSession("session-1"))
            .thenReturn(Optional.empty(), Optional.empty());
        when(revisions.lockFile(503L, 900L))
            .thenReturn(new FileRevisionRepository.FileState(503L, 900L, 20L));
        when(revisions.nextRevisionNo(503L, 900L)).thenReturn(3);
        when(revisions.insert(any())).thenReturn(31L);
        when(revisions.findById(503L, 900L, 31L)).thenReturn(Optional.of(revision(31L, 3, "PROCESSING")));

        FileRevisionRepository.RevisionRecord result = service.finalizeRevision(command("session-1", CHECKSUM));

        assertThat(result.revisionNo()).isEqualTo(3);
        verify(bindings).bindCurrent(503L, 900L, 31L, 701L, CHECKSUM, "UPLOAD_SOURCE", 1L);
        verify(revisions, never()).updateCurrentRevision(any(), any(), any(), any());
    }

    @Test
    void lateReadyRevisionCannotMoveCurrentPointerBackwards() {
        FileRevisionRepository.RevisionRecord candidate = revision(31L, 2, "PROCESSING");
        FileRevisionRepository.RevisionRecord readyCandidate = revision(31L, 2, "READY");
        FileRevisionRepository.RevisionRecord current = revision(32L, 3, "READY");
        when(revisions.lockFile(503L, 900L))
            .thenReturn(new FileRevisionRepository.FileState(503L, 900L, 32L));
        when(revisions.findById(503L, 900L, 31L))
            .thenReturn(Optional.of(candidate), Optional.of(readyCandidate));
        when(revisions.findById(503L, 900L, 32L)).thenReturn(Optional.of(current));

        FileRevisionRepository.RevisionRecord result = service.markReady(503L, 900L, 31L, 1L);

        assertThat(result.status()).isEqualTo("READY");
        verify(revisions, never()).updateCurrentRevision(any(), any(), any(), any());
    }

    @Test
    void failedRevisionNeverChangesCurrentPointer() {
        when(revisions.lockFile(503L, 900L))
            .thenReturn(new FileRevisionRepository.FileState(503L, 900L, 20L));
        when(revisions.findById(503L, 900L, 31L))
            .thenReturn(Optional.of(revision(31L, 2, "PROCESSING")), Optional.of(revision(31L, 2, "FAILED")));

        FileRevisionRepository.RevisionRecord result = service.markFailed(
            503L, 900L, 31L, "VIEWER_FAILED", "conversion failed");

        assertThat(result.status()).isEqualTo("FAILED");
        verify(revisions, never()).updateCurrentRevision(any(), any(), any(), any());
    }

    private static FileRevisionApplicationService.FinalizeRevisionCommand command(String sessionId, String checksum) {
        return new FileRevisionApplicationService.FinalizeRevisionCommand(
            503L, 900L, 701L, sessionId, "model.rvt", "application/x-rvt",
            1024L, checksum, "initial upload", "PROCESSING", 1L,
            Instant.parse("2026-07-21T00:00:00Z"));
    }

    private static FileRevisionRepository.RevisionRecord revision(Long id, int number, String status) {
        return new FileRevisionRepository.RevisionRecord(
            id, 503L, 900L, number, "V" + number, number == 1 ? null : 20L,
            "session-1", "model.rvt", "application/x-rvt", 1024L, CHECKSUM,
            "initial upload", status, null, null, 1L,
            Instant.parse("2026-07-21T00:00:00Z"), null);
    }
}
