package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.asset.application.EventApplicationService;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.LogicalDirectoryRecord;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionApplicationService;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ResumableUploadLedgerCommitServiceTest {

    private static final Long USER_ID = 7L;
    private static final Long PROJECT_ID = 503L;
    private static final String SESSION_ID = "bf7037d0-7ddc-45b6-b809-887d50326a31";
    private static final Long ENTRY_ID = 81L;
    private static final Long DIRECTORY_ID = 44L;
    private static final String CHECKSUM = "a".repeat(64);

    private final ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
    private final AuthorizationGateway authorization = mock(AuthorizationGateway.class);
    private final ResumableUploadSessionRepository uploads = mock(ResumableUploadSessionRepository.class);
    private final ResumableUploadDirectoryResolver directoryResolver = mock(ResumableUploadDirectoryResolver.class);
    private final ControlledNasRepository files = mock(ControlledNasRepository.class);
    private final FileRevisionApplicationService revisions = mock(FileRevisionApplicationService.class);
    private final EventApplicationService events = mock(EventApplicationService.class);
    private final AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
    private final ResumableUploadModelRoutingService modelRouting = mock(ResumableUploadModelRoutingService.class);
    private final ResumableUploadLedgerCommitService service = new ResumableUploadLedgerCommitService(
        projectAccess, authorization, uploads, directoryResolver, files, revisions, events, audit, modelRouting
    );

    @Test
    void temporaryScannedIfcCompletesItsExactStorageReceiptBeforeBecomingAvailable() {
        Instant now = Instant.parse("2026-08-09T12:00:00Z");
        var policy = mock(TemporaryModelUploadPolicy.class);
        when(policy.isTemporary(PROJECT_ID)).thenReturn(true);
        service.setTemporaryModelUploads(policy);
        when(projectAccess.requireAccessibleProject(USER_ID, PROJECT_ID)).thenReturn(project());
        when(uploads.claimForCommit(PROJECT_ID, USER_ID, SESSION_ID, ENTRY_ID, now)).thenReturn(modelClaim());
        when(directoryResolver.resolveTargetDirectory(PROJECT_ID, DIRECTORY_ID, null, "structure.ifc", USER_ID)).thenReturn(directory());
        when(files.findActiveFileByDirectoryAndName(PROJECT_ID, DIRECTORY_ID, "structure.ifc")).thenReturn(Optional.empty());
        when(files.insertObjectUploadedFile(anyString(), eq(PROJECT_ID), eq(DIRECTORY_ID), eq("structure.ifc"), eq("MODEL"),
            eq("application/ifc"), eq(11L), anyString(), eq("交付/structure.ifc"), eq(CHECKSUM), isNull(), eq("V1"), eq(USER_ID)))
            .thenReturn(92L);
        when(files.insertActiveObjectVersion(eq(92L), eq(702L), eq("V1"), any(), eq(USER_ID))).thenReturn(213L);
        when(revisions.finalizeRevision(any())).thenReturn(modelRevision());
        when(events.record(anyString(), eq(PROJECT_ID), anyString(), anyString(), anyString(), eq(USER_ID),
            anyString(), anyString(), anyString())).thenReturn(303L);
        when(uploads.completeTemporaryIfcSource(modelClaim(), 92L, 413L, 213L, now)).thenReturn(true);
        when(uploads.markAvailable(any(), eq(92L), eq(413L), eq(213L), eq(303L), eq(now))).thenReturn("AVAILABLE");

        assertThat(service.commit(new ResumableUploadLedgerCommitService.CommitCommand(USER_ID, PROJECT_ID, SESSION_ID, ENTRY_ID, now)).state())
            .isEqualTo("AVAILABLE");

        var order = org.mockito.Mockito.inOrder(uploads, modelRouting);
        order.verify(uploads).completeTemporaryIfcSource(modelClaim(), 92L, 413L, 213L, now);
        order.verify(modelRouting).registerStoredSource(any());
        order.verify(uploads).markAvailable(any(), eq(92L), eq(413L), eq(213L), eq(303L), eq(now));
        verify(audit).record(eq(PROJECT_ID), eq("data-steward"), eq("file.upload.temporary-ifc-source-ready"),
            eq("FILE"), eq("92"), eq(USER_ID), any());
    }

    @Test
    void temporaryProjectAllowsExplicitCreateRevisionOnExistingIfcModel() {
        Instant now = Instant.parse("2026-08-09T12:00:00Z");
        var policy = mock(TemporaryModelUploadPolicy.class);
        when(policy.isTemporary(PROJECT_ID)).thenReturn(true);
        service.setTemporaryModelUploads(policy);
        var claim = new ResumableUploadSessionRepository.CommitClaim(
            new ResumableUploadSessionRepository.FinalizationTarget(
                SESSION_ID, PROJECT_ID, USER_ID, ENTRY_ID, DIRECTORY_ID, null,
                "structure.ifc", "application/ifc", 11L, CHECKSUM, "OVERWRITE",
                "CREATE_REVISION", 2L, "UPLOADING", "COMMITTING", 1,
                32L * 1024L * 1024L, Instant.parse("2026-08-10T12:00:00Z")
            ),
            702L,
            new StorageService.ObjectWriteResult(
                "MINIO", "private", "objects/ab/" + "d".repeat(32), "etag", CHECKSUM,
                "application/ifc", 11L, "e".repeat(64), Instant.parse("2026-08-09T12:00:00Z")
            ),
            92L
        );
        var existingModel = new ControlledNasRepository.FileRecord(
            92L, "uuid-92", PROJECT_ID, "structure.ifc", "MODEL", "application/ifc", 11L,
            null, "OBJECT_STORAGE", "交付/structure.ifc", DIRECTORY_ID, CHECKSUM,
            null, null, "V1", "ACTIVE", 1L, 1L, CHECKSUM, 11L, "MINIO", 412L, 2L
        );
        when(projectAccess.requireAccessibleProject(USER_ID, PROJECT_ID)).thenReturn(project());
        when(uploads.claimForCommit(PROJECT_ID, USER_ID, SESSION_ID, ENTRY_ID, now)).thenReturn(claim);
        when(directoryResolver.resolveTargetDirectory(PROJECT_ID, DIRECTORY_ID, null, "structure.ifc", USER_ID)).thenReturn(directory());
        when(files.findActiveFileByDirectoryAndName(PROJECT_ID, DIRECTORY_ID, "structure.ifc")).thenReturn(Optional.of(existingModel));
        when(files.findFileForUpdate(PROJECT_ID, 92L)).thenReturn(Optional.of(existingModel));
        when(files.insertActiveObjectVersion(eq(92L), eq(702L), eq("PENDING"), any(), eq(USER_ID))).thenReturn(214L);
        when(revisions.finalizeRevision(any())).thenReturn(revision(414L, 92L, 2, "V2"));
        when(events.record(anyString(), eq(PROJECT_ID), anyString(), anyString(), anyString(), eq(USER_ID),
            anyString(), anyString(), anyString())).thenReturn(304L);
        when(uploads.completeTemporaryIfcSource(claim, 92L, 414L, 214L, now)).thenReturn(true);
        when(uploads.markAvailable(any(), eq(92L), eq(414L), eq(214L), eq(304L), eq(now))).thenReturn("AVAILABLE");

        var result = service.commit(new ResumableUploadLedgerCommitService.CommitCommand(USER_ID, PROJECT_ID, SESSION_ID, ENTRY_ID, now));

        assertThat(result.state()).isEqualTo("AVAILABLE");
        verify(uploads).completeTemporaryIfcSource(claim, 92L, 414L, 214L, now);
        verify(modelRouting).registerStoredSource(any());
    }

    @Test
    void makesAScannedNewFileVisibleOnlyAfterItsRevisionAndEventAreCommitted() {
        Instant now = Instant.parse("2026-08-09T12:00:00Z");
        when(projectAccess.requireAccessibleProject(USER_ID, PROJECT_ID)).thenReturn(project());
        when(uploads.claimForCommit(PROJECT_ID, USER_ID, SESSION_ID, ENTRY_ID, now)).thenReturn(claim());
        when(directoryResolver.resolveTargetDirectory(PROJECT_ID, DIRECTORY_ID, null, "document.pdf", USER_ID))
            .thenReturn(directory());
        when(files.findActiveFileByDirectoryAndName(PROJECT_ID, DIRECTORY_ID, "document.pdf"))
            .thenReturn(Optional.empty());
        when(files.insertObjectUploadedFile(
            anyString(), eq(PROJECT_ID), eq(DIRECTORY_ID), eq("document.pdf"), eq("DOCUMENT"),
            eq("application/pdf"), eq(11L), anyString(), eq("交付/document.pdf"), eq(CHECKSUM),
            isNull(), eq("V1"), eq(USER_ID)
        )).thenReturn(91L);
        when(files.insertActiveObjectVersion(eq(91L), eq(701L), eq("V1"), any(), eq(USER_ID)))
            .thenReturn(211L);
        when(revisions.finalizeRevision(any())).thenReturn(revision());
        when(events.record(
            eq("FILE"), eq(PROJECT_ID), eq("FILE_RESOURCE"), eq("91"), eq("file.upload.available"),
            eq(USER_ID), eq("WEB"), eq("文件上传已完成"), anyString()
        )).thenReturn(301L);
        when(uploads.markAvailable(any(), eq(91L), eq(411L), eq(211L), eq(301L), eq(now)))
            .thenReturn("AVAILABLE");

        var result = service.commit(new ResumableUploadLedgerCommitService.CommitCommand(
            USER_ID, PROJECT_ID, SESSION_ID, ENTRY_ID, now
        ));

        assertThat(result).isEqualTo(new ResumableUploadLedgerCommitService.CommitResult(
            91L, 411L, 211L, "AVAILABLE"
        ));
        verify(authorization).requireAllowed(USER_ID, PROJECT_ID, FileAction.UPLOAD.permissionCode(), "PROJECT");
        verify(files).insertActiveObjectVersion(eq(91L), eq(701L), eq("V1"), any(), eq(USER_ID));
        verify(audit).record(eq(PROJECT_ID), eq("data-steward"), eq("file.upload.commit"),
            eq("FILE"), eq("91"), eq(USER_ID), any());
        org.mockito.Mockito.verify(uploads, org.mockito.Mockito.never()).completeTemporaryIfcSource(any(), any(), any(), any(), any());
    }

    @Test
    void commitsAModelThroughTheSameLedgerWithAProcessingRevision() {
        Instant now = Instant.parse("2026-08-09T12:00:00Z");
        when(projectAccess.requireAccessibleProject(USER_ID, PROJECT_ID)).thenReturn(project());
        when(uploads.claimForCommit(PROJECT_ID, USER_ID, SESSION_ID, ENTRY_ID, now)).thenReturn(modelClaim());
        when(directoryResolver.resolveTargetDirectory(PROJECT_ID, DIRECTORY_ID, null, "structure.ifc", USER_ID))
            .thenReturn(directory());
        when(files.findActiveFileByDirectoryAndName(PROJECT_ID, DIRECTORY_ID, "structure.ifc"))
            .thenReturn(Optional.empty());
        when(files.insertObjectUploadedFile(
            anyString(), eq(PROJECT_ID), eq(DIRECTORY_ID), eq("structure.ifc"), eq("MODEL"),
            eq("application/ifc"), eq(11L), anyString(), eq("交付/structure.ifc"), eq(CHECKSUM),
            isNull(), eq("V1"), eq(USER_ID)
        )).thenReturn(92L);
        when(files.insertActiveObjectVersion(eq(92L), eq(702L), eq("V1"), any(), eq(USER_ID)))
            .thenReturn(213L);
        when(revisions.finalizeRevision(any())).thenReturn(modelRevision());
        when(events.record(
            eq("FILE"), eq(PROJECT_ID), eq("FILE_RESOURCE"), eq("92"), eq("file.upload.available"),
            eq(USER_ID), eq("WEB"), eq("文件上传已完成"), anyString()
        )).thenReturn(303L);
        when(modelRouting.route(any())).thenReturn(
            new ResumableUploadModelRoutingService.RouteResult(812L, 304L)
        );
        when(uploads.markAvailable(any(), eq(92L), eq(413L), eq(213L), eq(303L), eq(now)))
            .thenReturn("AVAILABLE");

        var result = service.commit(new ResumableUploadLedgerCommitService.CommitCommand(
            USER_ID, PROJECT_ID, SESSION_ID, ENTRY_ID, now
        ));

        assertThat(result).isEqualTo(new ResumableUploadLedgerCommitService.CommitResult(
            92L, 413L, 213L, "AVAILABLE"
        ));
        verify(revisions).finalizeRevision(org.mockito.ArgumentMatchers.argThat(command ->
            "PROCESSING".equals(command.initialStatus())
        ));
        verify(modelRouting).route(org.mockito.ArgumentMatchers.argThat(command ->
            command.projectId().equals(PROJECT_ID)
                && command.fileId().equals(92L)
                && command.revisionId().equals(413L)
                && command.objectVersionId().equals(213L)
                && command.sourceUploadSessionId().equals(SESSION_ID + ":" + ENTRY_ID)
        ));
        org.mockito.Mockito.verify(uploads, org.mockito.Mockito.never()).completeTemporaryIfcSource(any(), any(), any(), any(), any());
    }

    @Test
    void holdsTheVerifiedObjectForAnExplicitSameNameDecision() {
        Instant now = Instant.parse("2026-08-09T12:00:00Z");
        when(projectAccess.requireAccessibleProject(USER_ID, PROJECT_ID)).thenReturn(project());
        when(uploads.claimForCommit(PROJECT_ID, USER_ID, SESSION_ID, ENTRY_ID, now)).thenReturn(claim());
        when(directoryResolver.resolveTargetDirectory(PROJECT_ID, DIRECTORY_ID, null, "document.pdf", USER_ID))
            .thenReturn(directory());
        when(files.findActiveFileByDirectoryAndName(PROJECT_ID, DIRECTORY_ID, "document.pdf"))
            .thenReturn(Optional.of(existingFile()));
        when(uploads.markWaitingForConflict(any(), eq(61L), eq(now))).thenReturn("WAITING_FOR_CONFLICT");

        var result = service.commit(new ResumableUploadLedgerCommitService.CommitCommand(
            USER_ID, PROJECT_ID, SESSION_ID, ENTRY_ID, now
        ));

        assertThat(result).isEqualTo(new ResumableUploadLedgerCommitService.CommitResult(
            61L, null, null, "WAITING_FOR_CONFLICT"
        ));
        verify(authorization).requireAllowed(USER_ID, PROJECT_ID, FileAction.UPLOAD.permissionCode(), "PROJECT");
    }

    @Test
    void overwritesByCreatingANewRevisionForTheExistingFile() {
        Instant now = Instant.parse("2026-08-09T12:00:00Z");
        when(projectAccess.requireAccessibleProject(USER_ID, PROJECT_ID)).thenReturn(project());
        when(uploads.claimForCommit(PROJECT_ID, USER_ID, SESSION_ID, ENTRY_ID, now))
            .thenReturn(claim("OVERWRITE"));
        when(directoryResolver.resolveTargetDirectory(PROJECT_ID, DIRECTORY_ID, null, "document.pdf", USER_ID))
            .thenReturn(directory());
        when(files.findActiveFileByDirectoryAndName(PROJECT_ID, DIRECTORY_ID, "document.pdf"))
            .thenReturn(Optional.of(existingFile()));
        when(files.insertActiveObjectVersion(eq(61L), eq(701L), eq("PENDING"), any(), eq(USER_ID)))
            .thenReturn(212L);
        when(revisions.finalizeRevision(any())).thenReturn(revision(412L, 61L, 2, "V2"));
        when(events.record(
            eq("FILE"), eq(PROJECT_ID), eq("FILE_RESOURCE"), eq("61"), eq("file.upload.available"),
            eq(USER_ID), eq("WEB"), eq("文件上传已完成"), anyString()
        )).thenReturn(302L);
        when(uploads.markAvailable(any(), eq(61L), eq(412L), eq(212L), eq(302L), eq(now)))
            .thenReturn("AVAILABLE");

        var result = service.commit(new ResumableUploadLedgerCommitService.CommitCommand(
            USER_ID, PROJECT_ID, SESSION_ID, ENTRY_ID, now
        ));

        assertThat(result).isEqualTo(new ResumableUploadLedgerCommitService.CommitResult(
            61L, 412L, 212L, "AVAILABLE"
        ));
        verify(authorization).requireAllowed(USER_ID, PROJECT_ID, FileAction.UPLOAD_VERSION.permissionCode(), "PROJECT");
        verify(files).insertActiveObjectVersion(eq(61L), eq(701L), eq("PENDING"), any(), eq(USER_ID));
        verify(files).updateObjectVersionLabel(212L, "V2", USER_ID);
        verify(files).updateObjectFileContent(PROJECT_ID, 61L, "V2", "application/pdf", 11L, CHECKSUM, USER_ID);
    }

    @Test
    void exactVersionUploadRechecksTheFrozenFileIdentityAndRowVersion() {
        Instant now = Instant.parse("2026-08-09T12:00:00Z");
        when(projectAccess.requireAccessibleProject(USER_ID, PROJECT_ID)).thenReturn(project());
        when(uploads.claimForCommit(PROJECT_ID, USER_ID, SESSION_ID, ENTRY_ID, now))
            .thenReturn(explicitVersionClaim());
        when(directoryResolver.resolveTargetDirectory(PROJECT_ID, DIRECTORY_ID, null, "document.pdf", USER_ID))
            .thenReturn(directory());
        when(files.findActiveFileByDirectoryAndName(PROJECT_ID, DIRECTORY_ID, "document.pdf"))
            .thenReturn(Optional.of(existingFile()));
        when(files.findFileForUpdate(PROJECT_ID, 61L)).thenReturn(Optional.of(existingFile()));
        when(files.insertActiveObjectVersion(eq(61L), eq(701L), eq("PENDING"), any(), eq(USER_ID)))
            .thenReturn(212L);
        when(revisions.finalizeRevision(any())).thenReturn(revision(412L, 61L, 2, "V2"));
        when(events.record(anyString(), eq(PROJECT_ID), anyString(), anyString(), anyString(),
            eq(USER_ID), anyString(), anyString(), anyString())).thenReturn(302L);
        when(uploads.markAvailable(any(), eq(61L), eq(412L), eq(212L), eq(302L), eq(now)))
            .thenReturn("AVAILABLE");

        var result = service.commit(new ResumableUploadLedgerCommitService.CommitCommand(
            USER_ID, PROJECT_ID, SESSION_ID, ENTRY_ID, now
        ));

        assertThat(result.fileId()).isEqualTo(61L);
        verify(authorization).requireAllowed(
            USER_ID, PROJECT_ID, FileAction.UPLOAD_VERSION.permissionCode(), "PROJECT"
        );
        var ordered = org.mockito.Mockito.inOrder(files, revisions);
        ordered.verify(files).findFileForUpdate(PROJECT_ID, 61L);
        ordered.verify(files).insertActiveObjectVersion(eq(61L), eq(701L), eq("PENDING"), any(), eq(USER_ID));
        ordered.verify(revisions).finalizeRevision(any());
    }

    @Test
    void concurrentVersionBumpAfterNameLookupRejectsBeforeAnyRevisionWrite() {
        assertLockedVersionTargetRejected(44L, "document.pdf", 1L, true);
    }

    @Test
    void concurrentMoveOrRenameAfterNameLookupRejectsBeforeAnyRevisionWrite() {
        assertLockedVersionTargetRejected(45L, "document.pdf", 0L, true);
        assertLockedVersionTargetRejected(44L, "renamed.pdf", 0L, true);
    }

    @Test
    void sameNameReplacementNeverBecomesTheSelectedVersionTarget() {
        assertLockedVersionTargetRejected(44L, "document.pdf", 0L, false);
    }

    private void assertLockedVersionTargetRejected(long dir, String name, long rowVersion, boolean sameIdentity) {
        Instant now = Instant.parse("2026-08-09T12:00:00Z");
        when(uploads.claimForCommit(PROJECT_ID, USER_ID, SESSION_ID, ENTRY_ID, now))
            .thenReturn(explicitVersionClaim());
        when(directoryResolver.resolveTargetDirectory(PROJECT_ID, DIRECTORY_ID, null, "document.pdf", USER_ID))
            .thenReturn(directory());
        var replacement = mock(ControlledNasRepository.FileRecord.class);
        when(replacement.id()).thenReturn(62L);
        when(files.findActiveFileByDirectoryAndName(PROJECT_ID, DIRECTORY_ID, "document.pdf"))
            .thenReturn(Optional.of(sameIdentity ? existingFile() : replacement));
        var locked = mock(ControlledNasRepository.FileRecord.class);
        when(locked.id()).thenReturn(61L);
        when(locked.logicalDirectoryId()).thenReturn(dir);
        when(locked.originalName()).thenReturn(name);
        when(locked.fileKind()).thenReturn("DOCUMENT");
        when(locked.rowVersion()).thenReturn(rowVersion);
        when(files.findFileForUpdate(PROJECT_ID, 61L)).thenReturn(Optional.of(locked));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.commit(
            new ResumableUploadLedgerCommitService.CommitCommand(USER_ID, PROJECT_ID, SESSION_ID, ENTRY_ID, now)))
            .isInstanceOfSatisfying(com.zhuoyu.delivery.shared.exception.BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo("FILE_VERSION_UPLOAD_TARGET_CHANGED"));
        org.mockito.Mockito.verifyNoInteractions(revisions);
        verify(files, org.mockito.Mockito.never()).insertActiveObjectVersion(any(), any(), any(), any(), any());
    }

    @Test
    void skipsAConflictWithoutMakingTheComposedObjectVisible() {
        Instant now = Instant.parse("2026-08-09T12:00:00Z");
        when(projectAccess.requireAccessibleProject(USER_ID, PROJECT_ID)).thenReturn(project());
        when(uploads.claimForConflictDecision(PROJECT_ID, USER_ID, SESSION_ID, ENTRY_ID, now))
            .thenReturn(conflictClaim());
        when(uploads.applyConflictDecision(any(), eq("SKIP"), eq(now))).thenReturn("SKIPPED");

        var result = service.resolveConflict(new ResumableUploadLedgerCommitService.ConflictDecisionCommand(
            USER_ID, PROJECT_ID, SESSION_ID, ENTRY_ID, "SKIP", now
        ));

        assertThat(result).isEqualTo(new ResumableUploadLedgerCommitService.CommitResult(
            61L, null, null, "SKIPPED"
        ));
        verify(authorization).requireAllowed(USER_ID, PROJECT_ID, FileAction.UPLOAD.permissionCode(), "PROJECT");
    }

    private static AccessibleProject project() {
        return new AccessibleProject(PROJECT_ID, "P-503", "测试项目", "OTHER", "ACTIVE", null,
            "PROJECT_MEMBER", "项目成员");
    }

    private static LogicalDirectoryRecord directory() {
        return new LogicalDirectoryRecord(
            DIRECTORY_ID, PROJECT_ID, null, "交付", "交付", null, 0, "LOGICAL_OBJECT", false, "ACTIVE"
        );
    }

    private static ResumableUploadSessionRepository.CommitClaim claim() {
        return claim(null);
    }

    private static ResumableUploadSessionRepository.CommitClaim claim(String conflictAction) {
        return new ResumableUploadSessionRepository.CommitClaim(
            new ResumableUploadSessionRepository.FinalizationTarget(
                SESSION_ID, PROJECT_ID, USER_ID, ENTRY_ID, DIRECTORY_ID, null, "document.pdf", "application/pdf",
                11L, CHECKSUM, conflictAction, "UPLOADING", "COMMITTING", 1, 32L * 1024L * 1024L,
                Instant.parse("2026-08-10T12:00:00Z")
            ),
            701L,
            new StorageService.ObjectWriteResult(
                "MINIO", "private", "objects/ab/" + "b".repeat(32), "etag", CHECKSUM,
                "application/pdf", 11L, "c".repeat(64), Instant.parse("2026-08-09T12:00:00Z")
            ),
            null
        );
    }

    private static ResumableUploadSessionRepository.CommitClaim modelClaim() {
        return new ResumableUploadSessionRepository.CommitClaim(
            new ResumableUploadSessionRepository.FinalizationTarget(
                SESSION_ID, PROJECT_ID, USER_ID, ENTRY_ID, DIRECTORY_ID, null, "structure.ifc", "application/ifc",
                11L, CHECKSUM, null, "UPLOADING", "COMMITTING", 1, 32L * 1024L * 1024L,
                Instant.parse("2026-08-10T12:00:00Z")
            ),
            702L,
            new StorageService.ObjectWriteResult(
                "MINIO", "private", "objects/ab/" + "d".repeat(32), "etag", CHECKSUM,
                "application/ifc", 11L, "e".repeat(64), Instant.parse("2026-08-09T12:00:00Z")
            ),
            null
        );
    }

    private static ResumableUploadSessionRepository.CommitClaim explicitVersionClaim() {
        return new ResumableUploadSessionRepository.CommitClaim(
            new ResumableUploadSessionRepository.FinalizationTarget(
                SESSION_ID, PROJECT_ID, USER_ID, ENTRY_ID, DIRECTORY_ID, null,
                "document.pdf", "application/pdf", 11L, CHECKSUM, "OVERWRITE",
                "CREATE_REVISION", 0L, "UPLOADING", "COMMITTING", 1,
                32L * 1024L * 1024L, Instant.parse("2026-08-10T12:00:00Z")
            ),
            701L,
            new StorageService.ObjectWriteResult(
                "MINIO", "private", "objects/ab/" + "b".repeat(32), "etag",
                CHECKSUM, "application/pdf", 11L, "c".repeat(64),
                Instant.parse("2026-08-09T12:00:00Z")
            ),
            61L
        );
    }

    private static ResumableUploadSessionRepository.CommitClaim conflictClaim() {
        return new ResumableUploadSessionRepository.CommitClaim(
            new ResumableUploadSessionRepository.FinalizationTarget(
                SESSION_ID, PROJECT_ID, USER_ID, ENTRY_ID, DIRECTORY_ID, null, "document.pdf", "application/pdf",
                11L, CHECKSUM, null, "UPLOADING", "WAITING_FOR_CONFLICT", 1, 32L * 1024L * 1024L,
                Instant.parse("2026-08-10T12:00:00Z")
            ),
            701L,
            new StorageService.ObjectWriteResult(
                "MINIO", "private", "objects/ab/" + "b".repeat(32), "etag", CHECKSUM,
                "application/pdf", 11L, "c".repeat(64), Instant.parse("2026-08-09T12:00:00Z")
            ),
            61L
        );
    }

    private static FileRevisionRepository.RevisionRecord revision() {
        return revision(411L, 91L, 1, "V1");
    }

    private static FileRevisionRepository.RevisionRecord revision(
        Long revisionId,
        Long fileId,
        int revisionNo,
        String versionLabel
    ) {
        return new FileRevisionRepository.RevisionRecord(
            revisionId, PROJECT_ID, fileId, revisionNo, versionLabel, null, SESSION_ID + ":" + ENTRY_ID, "document.pdf",
            "application/pdf", 11L, CHECKSUM, null, "READY", null, null, USER_ID,
            Instant.parse("2026-08-09T12:00:00Z"), Instant.parse("2026-08-09T12:00:00Z")
        );
    }

    private static FileRevisionRepository.RevisionRecord modelRevision() {
        return new FileRevisionRepository.RevisionRecord(
            413L, PROJECT_ID, 92L, 1, "V1", null, SESSION_ID + ":" + ENTRY_ID, "structure.ifc",
            "application/ifc", 11L, CHECKSUM, null, "PROCESSING", null, null, USER_ID,
            Instant.parse("2026-08-09T12:00:00Z"), null
        );
    }

    private static ControlledNasRepository.FileRecord existingFile() {
        return new ControlledNasRepository.FileRecord(
            61L, "a5c1c6d0-1d15-4e09-b15d-283c7d7bc0da", PROJECT_ID, "document.pdf", "DOCUMENT",
            "application/pdf", 10L, "object://asset/existing", "OBJECT_STORAGE", "交付/document.pdf",
            DIRECTORY_ID, CHECKSUM, null, "RESUMABLE_UPLOAD", "V1", "PROCESSED", 61L, 601L,
            CHECKSUM, 10L, "MINIO", 401L
        );
    }
}
