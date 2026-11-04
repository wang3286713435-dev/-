package com.zhuoyu.delivery.datasteward.revision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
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
    void listsRepositoryRevisionsWithoutChangingTheirOrder() {
        FileRevisionRepository.RevisionRecord newest = revision(32L, 3, "READY");
        FileRevisionRepository.RevisionRecord older = revision(31L, 2, "READY");
        when(revisions.listByFile(503L, 900L)).thenReturn(List.of(newest, older));

        List<FileRevisionRepository.RevisionRecord> result = service.listRevisions(503L, 900L);

        assertThat(result).containsExactly(newest, older);
    }

    @Test
    void switchesReadyOrdinaryRevisionAndSynchronizesPointersSummaryAndLedgers() {
        FileRevisionRepository.RevisionRecord target = revision(31L, 2, "READY");
        when(revisions.lockFile(503L, 900L)).thenReturn(
            new FileRevisionRepository.FileState(503L, 900L, 20L, 7L, "DOCUMENT", false));
        when(revisions.findById(503L, 900L, 31L)).thenReturn(Optional.of(target));
        when(revisions.lockReadableObjectVersion(503L, 900L, 31L)).thenReturn(Optional.of(701L));
        when(revisions.switchCurrentRevision(503L, 900L, 31L, 7L, 1L)).thenReturn(1);

        FileRevisionRepository.RevisionRecord result = service.switchCurrentRevision(
            503L, 900L, 31L, 7L, 1L);

        assertThat(result).isSameAs(target);
        verify(revisions).activateObjectVersion(900L, 701L, 1L);
        verify(revisions).switchCurrentRevision(503L, 900L, 31L, 7L, 1L);
        verify(revisions).recordSwitchAudit(503L, 900L, 20L, 31L, 7L, 8L, 701L, 1L);
        verify(revisions).recordSwitchEvent(503L, 900L, 20L, 31L, 7L, 8L, 701L, 1L);
        verify(revisions, never()).markReady(any(), any(), any());
        verify(revisions, never()).markFailed(any(), any(), any(), any(), any());
    }

    @Test
    void rejectsModelFileKindBeforeLookingUpTargetRevision() {
        when(revisions.lockFile(503L, 900L)).thenReturn(
            new FileRevisionRepository.FileState(503L, 900L, 20L, 7L, "MODEL", false));

        assertSwitchFailsWithCode("FILE_REVISION_MODEL_SWITCH_UNSUPPORTED", 31L, 7L);

        verify(revisions, never()).findById(any(), any(), any());
        verify(revisions, never()).activateObjectVersion(any(), any(), any());
    }

    @Test
    void rejectsOrdinaryKindFileRegisteredAsModelIntegration() {
        when(revisions.lockFile(503L, 900L)).thenReturn(
            new FileRevisionRepository.FileState(503L, 900L, 20L, 7L, "DOCUMENT", true));

        assertSwitchFailsWithCode("FILE_REVISION_MODEL_SWITCH_UNSUPPORTED", 31L, 7L);

        verify(revisions, never()).findById(any(), any(), any());
    }

    @Test
    void rejectsStaleFileRowVersionBeforeLookingUpTargetRevision() {
        when(revisions.lockFile(503L, 900L)).thenReturn(
            new FileRevisionRepository.FileState(503L, 900L, 20L, 8L, "DOCUMENT", false));

        assertSwitchFailsWithCode("FILE_REVISION_ROW_VERSION_STALE", 31L, 7L);

        verify(revisions, never()).findById(any(), any(), any());
        verify(revisions, never()).activateObjectVersion(any(), any(), any());
    }

    @Test
    void rejectsNonReadyTargetWithoutChangingObjectActivation() {
        when(revisions.lockFile(503L, 900L)).thenReturn(ordinaryFile(20L, 7L));
        when(revisions.findById(503L, 900L, 31L))
            .thenReturn(Optional.of(revision(31L, 2, "PROCESSING")));

        assertSwitchFailsWithCode("FILE_REVISION_NOT_READY", 31L, 7L);

        verify(revisions, never()).lockReadableObjectVersion(any(), any(), any());
        verify(revisions, never()).activateObjectVersion(any(), any(), any());
    }

    @Test
    void rejectsRevisionFromAnotherFileThroughExactLookup() {
        when(revisions.lockFile(503L, 900L)).thenReturn(ordinaryFile(20L, 7L));
        when(revisions.findById(503L, 900L, 31L)).thenReturn(Optional.empty());

        assertSwitchFailsWithCode("FILE_REVISION_NOT_FOUND", 31L, 7L);

        verify(revisions, never()).activateObjectVersion(any(), any(), any());
        verify(revisions, never()).switchCurrentRevision(any(), any(), any(), any(), any());
    }

    @Test
    void rejectsReadyRevisionWithoutReadableBoundObject() {
        when(revisions.lockFile(503L, 900L)).thenReturn(ordinaryFile(20L, 7L));
        when(revisions.findById(503L, 900L, 31L))
            .thenReturn(Optional.of(revision(31L, 2, "READY")));
        when(revisions.lockReadableObjectVersion(503L, 900L, 31L)).thenReturn(Optional.empty());

        assertSwitchFailsWithCode("FILE_REVISION_OBJECT_UNAVAILABLE", 31L, 7L);

        verify(revisions, never()).activateObjectVersion(any(), any(), any());
        verify(revisions, never()).switchCurrentRevision(any(), any(), any(), any(), any());
    }

    @Test
    void repeatIsIdempotentOnlyAtMatchingCurrentRowVersion() {
        FileRevisionRepository.RevisionRecord target = revision(31L, 2, "READY");
        when(revisions.lockFile(503L, 900L)).thenReturn(ordinaryFile(31L, 8L));
        when(revisions.findById(503L, 900L, 31L)).thenReturn(Optional.of(target));
        when(revisions.lockReadableObjectVersion(503L, 900L, 31L)).thenReturn(Optional.of(701L));

        FileRevisionRepository.RevisionRecord result = service.switchCurrentRevision(
            503L, 900L, 31L, 8L, 1L);

        assertThat(result).isSameAs(target);
        verify(revisions, never()).activateObjectVersion(any(), any(), any());
        verify(revisions, never()).switchCurrentRevision(any(), any(), any(), any(), any());
        verify(revisions, never()).recordSwitchAudit(any(), any(), any(), any(), any(), any(), any(), any());
        verify(revisions, never()).recordSwitchEvent(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void repeatWithPreSwitchExpectedVersionIsRejectedAsStale() {
        when(revisions.lockFile(503L, 900L)).thenReturn(ordinaryFile(31L, 8L));

        assertSwitchFailsWithCode("FILE_REVISION_ROW_VERSION_STALE", 31L, 7L);

        verify(revisions, never()).findById(any(), any(), any());
    }

    @Test
    void failedAtomicFileUpdateDoesNotWriteAuditOrEvent() {
        when(revisions.lockFile(503L, 900L)).thenReturn(ordinaryFile(20L, 7L));
        when(revisions.findById(503L, 900L, 31L))
            .thenReturn(Optional.of(revision(31L, 2, "READY")));
        when(revisions.lockReadableObjectVersion(503L, 900L, 31L)).thenReturn(Optional.of(701L));
        when(revisions.switchCurrentRevision(503L, 900L, 31L, 7L, 1L)).thenReturn(0);

        assertSwitchFailsWithCode("FILE_REVISION_ROW_VERSION_STALE", 31L, 7L);

        verify(revisions, never()).recordSwitchAudit(any(), any(), any(), any(), any(), any(), any(), any());
        verify(revisions, never()).recordSwitchEvent(any(), any(), any(), any(), any(), any(), any(), any());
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
    void onlyProvenObjectificationMayPublishTheEmptyFileDigest() {
        var empty=new FileRevisionApplicationService.FinalizeRevisionCommand(503L,900L,701L,"empty-proof","zero.bin",
            "application/octet-stream",0,"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            null,"READY",1L,Instant.now());
        assertThatThrownBy(()->service.finalizeRevision(empty)).hasFieldOrPropertyWithValue("code","REVISION_SIZE_INVALID");
        when(revisions.lockFile(503L,900L)).thenReturn(null);
        assertThatThrownBy(()->service.finalizeObjectifiedRevision(empty)).hasFieldOrPropertyWithValue("code","DATA_FILE_NOT_FOUND");
        var forged=new FileRevisionApplicationService.FinalizeRevisionCommand(503L,900L,701L,"forged","zero.bin",
            "application/octet-stream",0,"a".repeat(64),null,"READY",1L,Instant.now());
        assertThatThrownBy(()->service.finalizeObjectifiedRevision(forged)).hasFieldOrPropertyWithValue("code","REVISION_SIZE_INVALID");
    }

    @Test
    void provenObjectificationReusesHistoricalNameButUploadsAndChangedBytesStillConflict() {
        var existing=revision(31L,2,"READY");
        when(revisions.findBySourceUploadSession("session-1")).thenReturn(Optional.of(existing));
        var original=command("session-1",CHECKSUM);
        var renamed=new FileRevisionApplicationService.FinalizeRevisionCommand(original.projectId(),original.fileId(),original.objectVersionId(),
            original.sourceUploadSessionId(),"renamed.txt",original.mimeType(),original.sizeBytes(),original.checksum(),
            original.remark(),original.initialStatus(),original.uploadedBy(),original.uploadedAt());
        when(revisions.lockReadableObjectVersion(503L,900L,31L)).thenReturn(Optional.of(701L));
        assertThat(service.finalizeObjectifiedRevision(renamed)).isSameAs(existing);
        assertThatThrownBy(()->service.finalizeRevision(renamed)).hasFieldOrPropertyWithValue("code","FILE_REVISION_FINALIZE_CONFLICT");
        assertThatThrownBy(()->service.finalizeObjectifiedRevision(command("session-1","b".repeat(64))))
            .hasFieldOrPropertyWithValue("code","FILE_REVISION_FINALIZE_CONFLICT");
        when(revisions.lockReadableObjectVersion(503L,900L,31L)).thenReturn(Optional.of(702L));
        assertThatThrownBy(()->service.finalizeObjectifiedRevision(renamed)).hasFieldOrPropertyWithValue("code","FILE_REVISION_FINALIZE_CONFLICT");
        for(var identity:List.of(new Long[]{504L,900L},new Long[]{503L,901L})) {
            var foreign=new FileRevisionApplicationService.FinalizeRevisionCommand(identity[0],identity[1],701L,"session-1",
                renamed.originalName(),renamed.mimeType(),renamed.sizeBytes(),renamed.checksum(),renamed.remark(),"READY",1L,Instant.now());
            assertThatThrownBy(()->service.finalizeObjectifiedRevision(foreign)).hasFieldOrPropertyWithValue("code","FILE_REVISION_FINALIZE_CONFLICT");
        }
        verify(revisions,never()).insert(any());
        verify(bindings,never()).bindCurrent(any(),any(),any(),any(),any(),any(),any());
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

    private void assertSwitchFailsWithCode(String code, Long revisionId, Long expectedRowVersion) {
        assertThatThrownBy(() -> service.switchCurrentRevision(
            503L, 900L, revisionId, expectedRowVersion, 1L))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo(code));
    }

    private static FileRevisionRepository.FileState ordinaryFile(Long currentRevisionId, Long rowVersion) {
        return new FileRevisionRepository.FileState(
            503L, 900L, currentRevisionId, rowVersion, "DOCUMENT", false);
    }

    private static FileRevisionRepository.RevisionRecord revision(Long id, int number, String status) {
        return new FileRevisionRepository.RevisionRecord(
            id, 503L, 900L, number, "V" + number, number == 1 ? null : 20L,
            "session-1", "model.rvt", "application/x-rvt", 1024L, CHECKSUM,
            "initial upload", status, null, null, 1L,
            Instant.parse("2026-07-21T00:00:00Z"), null);
    }
}
