package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.ScanResult;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.io.ByteArrayInputStream;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ResumableUploadFinalizationApplicationServiceTest {

    private static final String SESSION_ID = "bf7037d0-7ddc-45b6-b809-887d50326a31";
    private static final String CHECKSUM = "a".repeat(64);

    private ProjectAccessApplicationService projectAccess;
    private AuthorizationGateway authorization;
    private ResumableUploadSessionRepository repository;
    private StorageService storage;
    private ResumableUploadContentSafetyScanner scanner;
    private ResumableUploadLedgerCommitService commits;
    private ResumableUploadFinalizationApplicationService service;

    @BeforeEach
    void setUp() {
        projectAccess = mock(ProjectAccessApplicationService.class);
        authorization = mock(AuthorizationGateway.class);
        repository = mock(ResumableUploadSessionRepository.class);
        storage = mock(StorageService.class);
        scanner = mock(ResumableUploadContentSafetyScanner.class);
        commits = mock(ResumableUploadLedgerCommitService.class);
        service = new ResumableUploadFinalizationApplicationService(
            projectAccess,
            authorization,
            repository,
            storage,
            scanner,
            commits,
            Clock.fixed(Instant.parse("2026-08-09T12:00:00Z"), ZoneOffset.UTC)
        );
    }

    @Test
    void deniedUploadDoesNotEvenResolveItsParts() {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        org.mockito.Mockito.doThrow(new BusinessException("TEST_FORBIDDEN", "Fixture denial",
            org.springframework.http.HttpStatus.FORBIDDEN))
            .when(authorization).requireAllowed(7L, 503L, FileAction.UPLOAD.permissionCode(), "PROJECT");

        assertThatThrownBy(() -> service.verify(new ResumableUploadFinalizationApplicationService.FinalizeCommand(
            7L, 503L, SESSION_ID, 81L
        ))).isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", "TEST_FORBIDDEN");
        org.mockito.Mockito.verifyNoInteractions(repository, storage, scanner, commits);
    }

    @Test
    void composesOnlyTheStoredPartsOfTheAuthorizedUploadEntry() throws Exception {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(repository.claimForVerification(503L, 7L, SESSION_ID, 81L, Instant.parse("2026-08-09T12:00:00Z")))
            .thenReturn(claim());
        when(storage.composeResumableUploadObject(any(), eq("document.pdf"), eq("application/pdf"),
            eq(11L), eq(CHECKSUM))).thenReturn(object());
        when(repository.recordComposedObject(any(), any(), eq(Instant.parse("2026-08-09T12:00:00Z"))))
            .thenReturn(new ResumableUploadSessionRepository.ComposedObjectReceipt(701L, "SCANNING"));
        when(storage.openResumableUploadObject(any())).thenReturn(new ByteArrayInputStream("upload-part".getBytes()));
        when(scanner.scan(any(), eq("document.pdf"), eq("application/pdf"), eq(11L))).thenReturn(ScanResult.safe());
        when(repository.markScanPassed(any(), eq(701L), eq(Instant.parse("2026-08-09T12:00:00Z"))))
            .thenReturn("COMMITTING");
        when(commits.commit(any())).thenReturn(new ResumableUploadLedgerCommitService.CommitResult(
            91L, 411L, 211L, "AVAILABLE"
        ));

        var response = service.verify(new ResumableUploadFinalizationApplicationService.FinalizeCommand(
            7L, 503L, SESSION_ID, 81L
        ));

        assertThat(response.storageObjectId()).isEqualTo(701L);
        assertThat(response.state()).isEqualTo("AVAILABLE");
        verify(authorization).requireAllowed(7L, 503L, FileAction.UPLOAD.permissionCode(), "PROJECT");
        verify(storage).composeResumableUploadObject(any(), eq("document.pdf"), eq("application/pdf"),
            eq(11L), eq(CHECKSUM));
        verify(scanner).scan(any(), eq("document.pdf"), eq("application/pdf"), eq(11L));
        verify(commits).commit(new ResumableUploadLedgerCommitService.CommitCommand(
            7L, 503L, SESSION_ID, 81L, Instant.parse("2026-08-09T12:00:00Z")
        ));
    }

    @Test
    void returnsTheEntryToRetryingWhenMinioCannotComposeTheFinalObject() throws Exception {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        ResumableUploadSessionRepository.FinalizationClaim claim = claim();
        when(repository.claimForVerification(503L, 7L, SESSION_ID, 81L, Instant.parse("2026-08-09T12:00:00Z")))
            .thenReturn(claim);
        when(storage.composeResumableUploadObject(any(), any(), any(), eq(11L), eq(CHECKSUM)))
            .thenThrow(new BusinessException(
                "UPLOAD_FINAL_STORAGE_UNAVAILABLE", "对象存储暂不可用", org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE
            ));

        assertThatThrownBy(() -> service.verify(new ResumableUploadFinalizationApplicationService.FinalizeCommand(
            7L, 503L, SESSION_ID, 81L
        )))
            .isInstanceOf(BusinessException.class)
            .extracting(exception -> ((BusinessException) exception).getCode())
            .isEqualTo("UPLOAD_FINAL_STORAGE_UNAVAILABLE");

        verify(repository).markRetrying(claim);
    }

    @Test
    void retainsTheComposedObjectInScanningWhenClamAvIsUnavailable() throws Exception {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(repository.claimForVerification(503L, 7L, SESSION_ID, 81L, Instant.parse("2026-08-09T12:00:00Z")))
            .thenReturn(claim());
        when(storage.composeResumableUploadObject(any(), any(), any(), eq(11L), eq(CHECKSUM))).thenReturn(object());
        when(repository.recordComposedObject(any(), any(), eq(Instant.parse("2026-08-09T12:00:00Z"))))
            .thenReturn(new ResumableUploadSessionRepository.ComposedObjectReceipt(701L, "SCANNING"));
        when(storage.openResumableUploadObject(any())).thenReturn(new ByteArrayInputStream("upload-part".getBytes()));
        when(scanner.scan(any(), eq("document.pdf"), eq("application/pdf"), eq(11L)))
            .thenReturn(ScanResult.unavailable("扫描服务暂不可用"));

        var response = service.verify(new ResumableUploadFinalizationApplicationService.FinalizeCommand(
            7L, 503L, SESSION_ID, 81L
        ));

        assertThat(response.storageObjectId()).isEqualTo(701L);
        assertThat(response.state()).isEqualTo("SCANNING");
        verify(repository, never()).markScanPassed(any(), any(), any());
    }

    @Test
    void retainsTheComposedObjectInScanningWhenTheObjectCannotBeReadForScanning() throws Exception {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(repository.claimForVerification(503L, 7L, SESSION_ID, 81L, Instant.parse("2026-08-09T12:00:00Z")))
            .thenReturn(claim());
        when(storage.composeResumableUploadObject(any(), any(), any(), eq(11L), eq(CHECKSUM))).thenReturn(object());
        when(repository.recordComposedObject(any(), any(), eq(Instant.parse("2026-08-09T12:00:00Z"))))
            .thenReturn(new ResumableUploadSessionRepository.ComposedObjectReceipt(701L, "SCANNING"));
        when(storage.openResumableUploadObject(any())).thenThrow(new BusinessException(
            "UPLOAD_FINAL_STORAGE_UNAVAILABLE", "对象存储暂不可用", org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE
        ));

        var response = service.verify(new ResumableUploadFinalizationApplicationService.FinalizeCommand(
            7L, 503L, SESSION_ID, 81L
        ));

        assertThat(response.storageObjectId()).isEqualTo(701L);
        assertThat(response.state()).isEqualTo("SCANNING");
        verify(storage, never()).removeUncommittedUploadObject(any());
        verify(repository, never()).markRetrying(any());
    }

    @Test
    void allowsVerifiedTemporaryIfcWhenClamAvCoverageIsExceeded() throws Exception {
        var policy = mock(TemporaryModelUploadPolicy.class);
        when(policy.isTemporary(503L)).thenReturn(true);
        service.setTemporaryModelUploads(policy);
        byte[] ifcBytes = ("ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION(('ViewDefinition [CoordinationView]'),'2;1');\n"
            + "FILE_NAME('m.ifc','2026-01-01T00:00:00',(''),(''),'','','');\n"
            + "FILE_SCHEMA(('IFC4'));\nENDSEC;\nDATA;\nENDSEC;\nEND-ISO-10303-21;\n")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var ifcClaim = new ResumableUploadSessionRepository.FinalizationClaim(
            new ResumableUploadSessionRepository.FinalizationTarget(
                SESSION_ID, 503L, 7L, 81L, 44L, null, "tower.ifc", "application/ifc", (long) ifcBytes.length,
                CHECKSUM, null, "UPLOADING", "UPLOADING", 1, 32L * 1024L * 1024L,
                Instant.parse("2026-08-10T12:00:00Z")
            ),
            List.of(new StorageService.ResumableUploadPartReference(
                1, "MINIO", "private", "staging/resumable/" + "a".repeat(64) + "/81/1/" + "b".repeat(32),
                CHECKSUM, (long) ifcBytes.length
            ))
        );
        var ifcObject = new StorageService.ObjectWriteResult(
            "MINIO", "private", "objects/ab/" + "b".repeat(32), "etag", CHECKSUM,
            "application/ifc", (long) ifcBytes.length, "c".repeat(64), Instant.parse("2026-08-09T12:00:00Z")
        );
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(repository.claimForVerification(503L, 7L, SESSION_ID, 81L, Instant.parse("2026-08-09T12:00:00Z")))
            .thenReturn(ifcClaim);
        when(storage.composeResumableUploadObject(any(), eq("tower.ifc"), eq("application/ifc"),
            eq((long) ifcBytes.length), eq(CHECKSUM))).thenReturn(ifcObject);
        when(repository.recordComposedObject(any(), any(), eq(Instant.parse("2026-08-09T12:00:00Z"))))
            .thenReturn(new ResumableUploadSessionRepository.ComposedObjectReceipt(702L, "SCANNING"));
        when(storage.openResumableUploadObject(any())).thenAnswer(ignored -> new ByteArrayInputStream(ifcBytes));
        when(scanner.scan(any(), eq("tower.ifc"), eq("application/ifc"), eq((long) ifcBytes.length)))
            .thenReturn(ScanResult.coverageExceeded());
        when(repository.markScanPassed(any(), eq(702L), eq(Instant.parse("2026-08-09T12:00:00Z")), eq("application/ifc")))
            .thenReturn("COMMITTING");
        when(commits.commit(any())).thenReturn(new ResumableUploadLedgerCommitService.CommitResult(
            91L, 411L, 211L, "AVAILABLE"
        ));

        var response = service.verify(new ResumableUploadFinalizationApplicationService.FinalizeCommand(
            7L, 503L, SESSION_ID, 81L
        ));

        assertThat(response.storageObjectId()).isEqualTo(702L);
        assertThat(response.state()).isEqualTo("AVAILABLE");
        verify(repository).markScanPassed(any(), eq(702L), eq(Instant.parse("2026-08-09T12:00:00Z")), eq("application/ifc"));
    }

    @Test
    void rejectsNonIfcFileWhenClamAvCoverageIsExceededInsteadOfHangingInScanning() throws Exception {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(repository.claimForVerification(503L, 7L, SESSION_ID, 81L, Instant.parse("2026-08-09T12:00:00Z")))
            .thenReturn(claim());
        when(storage.composeResumableUploadObject(any(), any(), any(), eq(11L), eq(CHECKSUM))).thenReturn(object());
        when(repository.recordComposedObject(any(), any(), eq(Instant.parse("2026-08-09T12:00:00Z"))))
            .thenReturn(new ResumableUploadSessionRepository.ComposedObjectReceipt(703L, "SCANNING"));
        when(storage.openResumableUploadObject(any())).thenReturn(new ByteArrayInputStream("upload-part".getBytes()));
        when(scanner.scan(any(), eq("document.pdf"), eq("application/pdf"), eq(11L)))
            .thenReturn(ScanResult.coverageExceeded());

        assertThatThrownBy(() -> service.verify(new ResumableUploadFinalizationApplicationService.FinalizeCommand(
            7L, 503L, SESSION_ID, 81L
        )))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getCode())
            .isEqualTo(ScanResult.COVERAGE_EXCEEDED_CODE);

        verify(repository).markScanRejected(any(), eq(703L), eq(ScanResult.COVERAGE_EXCEEDED_CODE), any(),
            eq(Instant.parse("2026-08-09T12:00:00Z")));
    }

    @Test
    void bypassesClamAvStreamImmediatelyForVerifiedTemporaryIfcAboveConfiguredLimit() throws Exception {
        var policy = mock(TemporaryModelUploadPolicy.class);
        when(policy.isTemporary(503L)).thenReturn(true);
        service.setTemporaryModelUploads(policy);
        service.setClamavStreamMaxBytes(100L);
        byte[] ifcBytes = ("ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION(('ViewDefinition [CoordinationView]'),'2;1');\n"
            + "FILE_NAME('m.ifc','2026-01-01T00:00:00',(''),(''),'','','');\n"
            + "FILE_SCHEMA(('IFC4'));\nENDSEC;\nDATA;\nENDSEC;\nEND-ISO-10303-21;\n")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(ifcBytes.length).isGreaterThan(100);
        var ifcClaim = new ResumableUploadSessionRepository.FinalizationClaim(
            new ResumableUploadSessionRepository.FinalizationTarget(
                SESSION_ID, 503L, 7L, 81L, 44L, null, "big.ifc", "application/ifc", (long) ifcBytes.length,
                CHECKSUM, null, "UPLOADING", "UPLOADING", 1, 32L * 1024L * 1024L,
                Instant.parse("2026-08-10T12:00:00Z")
            ),
            List.of(new StorageService.ResumableUploadPartReference(
                1, "MINIO", "private", "staging/resumable/" + "a".repeat(64) + "/81/1/" + "b".repeat(32),
                CHECKSUM, (long) ifcBytes.length
            ))
        );
        var ifcObject = new StorageService.ObjectWriteResult(
            "MINIO", "private", "objects/ab/" + "b".repeat(32), "etag", CHECKSUM,
            "application/ifc", (long) ifcBytes.length, "c".repeat(64), Instant.parse("2026-08-09T12:00:00Z")
        );
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(repository.claimForVerification(503L, 7L, SESSION_ID, 81L, Instant.parse("2026-08-09T12:00:00Z")))
            .thenReturn(ifcClaim);
        when(storage.composeResumableUploadObject(any(), eq("big.ifc"), eq("application/ifc"),
            eq((long) ifcBytes.length), eq(CHECKSUM))).thenReturn(ifcObject);
        when(repository.recordComposedObject(any(), any(), eq(Instant.parse("2026-08-09T12:00:00Z"))))
            .thenReturn(new ResumableUploadSessionRepository.ComposedObjectReceipt(704L, "SCANNING"));
        when(storage.openResumableUploadObject(any())).thenAnswer(ignored -> new ByteArrayInputStream(ifcBytes));
        when(repository.markScanPassed(any(), eq(704L), eq(Instant.parse("2026-08-09T12:00:00Z")), eq("application/ifc")))
            .thenReturn("COMMITTING");
        when(commits.commit(any())).thenReturn(new ResumableUploadLedgerCommitService.CommitResult(
            92L, 412L, 212L, "AVAILABLE"
        ));

        var response = service.verify(new ResumableUploadFinalizationApplicationService.FinalizeCommand(
            7L, 503L, SESSION_ID, 81L
        ));

        assertThat(response.storageObjectId()).isEqualTo(704L);
        assertThat(response.state()).isEqualTo("AVAILABLE");
        verify(scanner, never()).scan(any(), any(), any(), any(Long.class));
        verify(repository).markScanPassed(any(), eq(704L), eq(Instant.parse("2026-08-09T12:00:00Z")), eq("application/ifc"));
    }

    @Test
    void skipsRedundantMinioReadAndClamAvWhenScannerIsBypassed() throws Exception {
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(repository.claimForVerification(503L, 7L, SESSION_ID, 81L, Instant.parse("2026-08-09T12:00:00Z")))
            .thenReturn(claim());
        when(storage.composeResumableUploadObject(any(), eq("document.pdf"), eq("application/pdf"),
            eq(11L), eq(CHECKSUM))).thenReturn(object());
        when(repository.recordComposedObject(any(), any(), eq(Instant.parse("2026-08-09T12:00:00Z"))))
            .thenReturn(new ResumableUploadSessionRepository.ComposedObjectReceipt(705L, "SCANNING"));
        when(scanner.isScanBypassed()).thenReturn(true);
        when(repository.markScanPassed(any(), eq(705L), eq(Instant.parse("2026-08-09T12:00:00Z"))))
            .thenReturn("COMMITTING");
        when(commits.commit(any())).thenReturn(new ResumableUploadLedgerCommitService.CommitResult(
            93L, 413L, 213L, "AVAILABLE"
        ));

        var response = service.verify(new ResumableUploadFinalizationApplicationService.FinalizeCommand(
            7L, 503L, SESSION_ID, 81L
        ));

        assertThat(response.storageObjectId()).isEqualTo(705L);
        assertThat(response.state()).isEqualTo("AVAILABLE");
        verify(storage, never()).openResumableUploadObject(any());
        verify(scanner, never()).scan(any(), any(), any(), any(Long.class));
        verify(repository).markScanPassed(any(), eq(705L), eq(Instant.parse("2026-08-09T12:00:00Z")));
    }

    private static AccessibleProject project() {
        return new AccessibleProject(503L, "P-503", "测试项目", "OTHER", "ACTIVE", null,
            "PROJECT_MEMBER", "项目成员");
    }

    private static ResumableUploadSessionRepository.FinalizationClaim claim() {
        return new ResumableUploadSessionRepository.FinalizationClaim(
            new ResumableUploadSessionRepository.FinalizationTarget(
                SESSION_ID, 503L, 7L, 81L, 44L, null, "document.pdf", "application/pdf", 11L,
                CHECKSUM, null, "UPLOADING", "UPLOADING", 1, 32L * 1024L * 1024L,
                Instant.parse("2026-08-10T12:00:00Z")
            ),
            List.of(new StorageService.ResumableUploadPartReference(
                1, "MINIO", "private", "staging/resumable/" + "a".repeat(64) + "/81/1/" + "b".repeat(32),
                CHECKSUM, 11L
            ))
        );
    }

    private static StorageService.ObjectWriteResult object() {
        return new StorageService.ObjectWriteResult(
            "MINIO", "private", "objects/ab/" + "b".repeat(32), "etag", CHECKSUM,
            "application/pdf", 11L, "c".repeat(64), Instant.parse("2026-08-09T12:00:00Z")
        );
    }
}
