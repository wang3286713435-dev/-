package com.zhuoyu.delivery.datasteward.fieldupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.domain.PermissionGrant;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.ScanResult;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.Artifact;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.ArtifactRole;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.ArtifactState;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.BatchKind;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.Upload;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.UploadState;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.storage.StorageService.MobileUploadArtifactReference;
import com.zhuoyu.delivery.datasteward.storage.StorageService.MobileUploadObjectPlan;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

class FieldUploadApplicationServiceTest {

    private static final Long USER_ID = 7L;
    private static final Long PROJECT_ID = 503L;
    private static final Long UPLOAD_ID = 41L;
    private static final Instant NOW = Instant.parse("2026-07-23T05:00:00Z");
    private static final byte[] PDF =
        "%PDF-1.7\nsafe field report\n%%EOF".getBytes();
    private static final String IDEMPOTENCY_KEY = "idem-20260723-0001";
    private static final String BATCH_ID = "batch-20260723-0001";
    private static final String CHECKSUM = "a".repeat(64);

    private final ProjectAccessApplicationService projectAccess =
        mock(ProjectAccessApplicationService.class);
    private final PermissionRepository permissions = mock(PermissionRepository.class);
    private final FieldUploadRepository repository = mock(FieldUploadRepository.class);
    private final FieldContentSafetyScanner scanner =
        mock(FieldContentSafetyScanner.class);
    private final StorageService storage = mock(StorageService.class);
    private final FieldUploadCommitService commit = mock(FieldUploadCommitService.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private FieldUploadApplicationService service;

    @BeforeEach
    void setUp() {
        service = new FieldUploadApplicationService(
            projectAccess,
            permissions,
            repository,
            new FieldUploadPolicy(),
            new FieldUploadBatchPolicy(),
            new FieldUploadDocumentTypeDetector(),
            scanner,
            storage,
            commit,
            clock
        );
        when(permissions.findByUserAndProject(USER_ID, PROJECT_ID)).thenReturn(
            List.of(new PermissionGrant(
                "DATA_STEWARD_FIELD_UPLOAD",
                "现场资料上传"
            ))
        );
    }

    @Test
    void uploadsToQuarantineScansPromotesCommitsAndCleansQuarantine() throws Exception {
        Upload reserved = upload(UploadState.UPLOADING, null, null, null);
        MobileUploadObjectPlan plan = plan();
        when(repository.reserve(
            eq(PROJECT_ID),
            eq(USER_ID),
            eq(BATCH_ID),
            eq(BatchKind.PDF),
            eq(1),
            eq(0),
            eq(IDEMPOTENCY_KEY),
            eq("report.pdf"),
            anyString(),
            eq("application/pdf"),
            eq((long) PDF.length),
            eq("现场记录")
        )).thenReturn(reserved);
        when(repository.markScanning(PROJECT_ID, USER_ID, UPLOAD_ID)).thenReturn(1);
        when(storage.planMobileUploadObjects()).thenReturn(plan);
        when(repository.planArtifact(
            PROJECT_ID,
            USER_ID,
            UPLOAD_ID,
            ArtifactRole.QUARANTINE,
            plan.quarantine().bucket(),
            plan.quarantine().objectKey(),
            plan.quarantine().objectKeyDigest()
        )).thenReturn(artifact(ArtifactRole.QUARANTINE, ArtifactState.PLANNED));
        when(repository.planArtifact(
            PROJECT_ID,
            USER_ID,
            UPLOAD_ID,
            ArtifactRole.PROMOTED,
            plan.promoted().bucket(),
            plan.promoted().objectKey(),
            plan.promoted().objectKeyDigest()
        )).thenReturn(artifact(ArtifactRole.PROMOTED, ArtifactState.PLANNED));
        when(storage.writeMobileUploadQuarantine(
            any(MobileUploadObjectPlan.class),
            eq("application/pdf"),
            eq((long) PDF.length),
            any()
        )).thenReturn(writeResult(plan.quarantine()));
        when(storage.openMobileUploadQuarantine(any()))
            .thenReturn(new ByteArrayInputStream(PDF));
        when(scanner.scan(any(), anyString(), eq("application/pdf"), eq((long) PDF.length)))
            .thenReturn(ScanResult.safe());
        when(storage.promoteMobileUploadQuarantine(
            any(MobileUploadObjectPlan.class),
            eq(CHECKSUM),
            eq("application/pdf"),
            eq((long) PDF.length)
        )).thenReturn(writeResult(plan.promoted()));
        when(commit.commit(
            UPLOAD_ID,
            USER_ID,
            PROJECT_ID,
            "report_uploaded.pdf",
            "application/pdf",
            FieldUploadPolicy.UploadKind.PDF,
            "现场记录",
            writeResult(plan.promoted())
        )).thenReturn(new FieldUploadCommitService.CommitResult(91L, 19L, 301L));
        when(repository.findArtifact(
            PROJECT_ID,
            USER_ID,
            UPLOAD_ID,
            ArtifactRole.QUARANTINE
        )).thenReturn(java.util.Optional.of(
            artifact(ArtifactRole.QUARANTINE, ArtifactState.CLEANUP_PENDING)
        ));
        when(storage.tryRemoveMobileUploadArtifact(any())).thenReturn(true);
        when(repository.transitionArtifact(
            eq(PROJECT_ID),
            eq(USER_ID),
            eq(UPLOAD_ID),
            any(),
            any(),
            any()
        )).thenReturn(1);

        var response = service.upload(
            USER_ID,
            PROJECT_ID,
            IDEMPOTENCY_KEY,
            BATCH_ID,
            1,
            0,
            pdf(),
            "现场记录"
        );

        assertThat(response.state())
            .isEqualTo(FieldUploadDtos.UploadState.AVAILABLE);
        assertThat(response.fileId()).isEqualTo(91L);
        assertThat(response.changeCursor()).isEqualTo(301L);
        assertThat(response.directoryKey()).isEqualTo("FIELD_UPLOAD_INBOX");
        InOrder order = inOrder(storage, scanner, commit);
        order.verify(storage).writeMobileUploadQuarantine(
            any(),
            eq("application/pdf"),
            eq((long) PDF.length),
            any()
        );
        order.verify(storage).openMobileUploadQuarantine(any());
        order.verify(scanner).scan(
            any(),
            eq("report_uploaded.pdf"),
            eq("application/pdf"),
            eq((long) PDF.length)
        );
        order.verify(storage).promoteMobileUploadQuarantine(
            any(),
            eq(CHECKSUM),
            eq("application/pdf"),
            eq((long) PDF.length)
        );
        order.verify(commit).commit(
            eq(UPLOAD_ID),
            eq(USER_ID),
            eq(PROJECT_ID),
            eq("report_uploaded.pdf"),
            eq("application/pdf"),
            eq(FieldUploadPolicy.UploadKind.PDF),
            eq("现场记录"),
            any()
        );
        verify(storage).tryRemoveMobileUploadArtifact(plan.quarantine());
        verify(storage, never()).tryRemoveMobileUploadArtifact(plan.promoted());
        verify(permissions, times(2)).findByUserAndProject(USER_ID, PROJECT_ID);
    }

    @Test
    void uploadsGeneralDocumentWithServerDetectedTypeAndUnifiedCommit() throws Exception {
        byte[] text = "weekly coordination note\n".getBytes();
        MockMultipartFile file = new MockMultipartFile(
            "file", "wx-temp.bin", "application/octet-stream", text
        );
        Upload reserved = new Upload(
            UPLOAD_ID, PROJECT_ID, USER_ID, IDEMPOTENCY_KEY, 51L, 2, BATCH_ID,
            BatchKind.DOCUMENT, 3, UploadState.UPLOADING, null,
            "周报.txt", "周报_uploaded.txt", "application/octet-stream", text.length,
            null, 1, "协调记录", null, null, NOW.minusSeconds(10), NOW
        );
        MobileUploadObjectPlan plan = plan();
        when(repository.reserve(
            eq(PROJECT_ID), eq(USER_ID), eq(BATCH_ID), eq(BatchKind.DOCUMENT),
            eq(3), eq(2), eq(IDEMPOTENCY_KEY), eq("周报.txt"), anyString(),
            eq("application/octet-stream"), eq((long) text.length), eq("协调记录")
        )).thenReturn(reserved);
        when(repository.markScanning(PROJECT_ID, USER_ID, UPLOAD_ID)).thenReturn(1);
        when(storage.planMobileUploadObjects()).thenReturn(plan);
        when(repository.planArtifact(
            eq(PROJECT_ID), eq(USER_ID), eq(UPLOAD_ID), any(),
            anyString(), anyString(), anyString()
        )).thenAnswer(invocation -> artifact(
            invocation.getArgument(3), ArtifactState.PLANNED
        ));
        StorageService.ObjectWriteResult quarantine = writeResult(
            plan.quarantine(), "application/octet-stream", text.length
        );
        StorageService.ObjectWriteResult promoted = writeResult(
            plan.promoted(), "text/plain", text.length
        );
        when(storage.writeMobileUploadQuarantine(
            any(), eq("application/octet-stream"), eq((long) text.length), any()
        )).thenReturn(quarantine);
        when(storage.openMobileUploadQuarantine(any()))
            .thenAnswer(invocation -> new ByteArrayInputStream(text));
        when(repository.recordDetectedContentType(
            PROJECT_ID, USER_ID, UPLOAD_ID, "text/plain"
        )).thenReturn(1);
        when(scanner.scan(any(), anyString(), eq("text/plain"), eq((long) text.length)))
            .thenReturn(ScanResult.safe());
        when(storage.promoteMobileUploadQuarantine(
            any(), eq(CHECKSUM), eq("text/plain"), eq((long) text.length)
        )).thenReturn(promoted);
        when(commit.commit(
            eq(UPLOAD_ID), eq(USER_ID), eq(PROJECT_ID), anyString(),
            eq("text/plain"), eq(FieldUploadPolicy.UploadKind.DOCUMENT),
            eq("协调记录"), eq(promoted)
        )).thenReturn(new FieldUploadCommitService.CommitResult(92L, 19L, 302L));
        when(repository.findArtifact(
            PROJECT_ID, USER_ID, UPLOAD_ID, ArtifactRole.QUARANTINE
        )).thenReturn(java.util.Optional.of(
            artifact(ArtifactRole.QUARANTINE, ArtifactState.CLEANUP_PENDING)
        ));
        when(storage.tryRemoveMobileUploadArtifact(any())).thenReturn(true);

        FieldUploadDtos.FieldUploadResponse response = service.upload(
            USER_ID, PROJECT_ID, IDEMPOTENCY_KEY, BATCH_ID, 3, 2,
            file, "../../周报.txt", "协调记录"
        );

        assertThat(response.state()).isEqualTo(FieldUploadDtos.UploadState.AVAILABLE);
        assertThat(response.fileId()).isEqualTo(92L);
        assertThat(response.contentType()).isEqualTo("text/plain");
        InOrder order = inOrder(storage, scanner, commit);
        order.verify(storage).writeMobileUploadQuarantine(
            any(), eq("application/octet-stream"), eq((long) text.length), any()
        );
        order.verify(storage, times(2)).openMobileUploadQuarantine(any());
        order.verify(scanner).scan(
            any(), eq("周报_uploaded.txt"), eq("text/plain"), eq((long) text.length)
        );
        order.verify(storage).promoteMobileUploadQuarantine(
            any(), eq(CHECKSUM), eq("text/plain"), eq((long) text.length)
        );
        order.verify(commit).commit(
            eq(UPLOAD_ID), eq(USER_ID), eq(PROJECT_ID), eq("周报_uploaded.txt"),
            eq("text/plain"), eq(FieldUploadPolicy.UploadKind.DOCUMENT),
            eq("协调记录"), eq(promoted)
        );
        verify(repository).recordDetectedContentType(
            PROJECT_ID, USER_ID, UPLOAD_ID, "text/plain"
        );
        verify(permissions, times(2)).findByUserAndProject(USER_ID, PROJECT_ID);
    }

    @Test
    void permissionRevokedDuringScanPreventsPromotionAndCommit() throws Exception {
        Upload reserved = upload(UploadState.UPLOADING, null, null, null);
        MobileUploadObjectPlan plan = plan();
        stubUntilScan(reserved, plan);
        when(scanner.scan(any(), anyString(), anyString(), anyLong()))
            .thenReturn(ScanResult.safe());
        when(permissions.findByUserAndProject(USER_ID, PROJECT_ID))
            .thenReturn(
                List.of(new PermissionGrant("DATA_STEWARD_FIELD_UPLOAD", "现场资料上传")),
                List.of()
            );

        assertThatThrownBy(() -> service.upload(
            USER_ID, PROJECT_ID, IDEMPOTENCY_KEY, BATCH_ID, 1, 0, pdf(), null
        )).isInstanceOfSatisfying(BusinessException.class, error ->
            assertThat(error.getCode()).isEqualTo("FIELD_UPLOAD_FORBIDDEN"));

        verify(storage, never()).promoteMobileUploadQuarantine(
            any(), anyString(), anyString(), anyLong()
        );
        verify(commit, never()).commit(
            anyLong(), anyLong(), anyLong(), anyString(), anyString(), any(), any(), any()
        );
    }

    @Test
    void idempotentAvailableRetryNeverWritesAnotherObject() {
        Upload available = upload(UploadState.AVAILABLE, 91L, CHECKSUM, null);
        when(repository.reserve(
            anyLong(),
            anyLong(),
            anyString(),
            any(),
            anyInt(),
            anyInt(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            any()
        )).thenReturn(available);

        var response = service.upload(
            USER_ID,
            PROJECT_ID,
            IDEMPOTENCY_KEY,
            BATCH_ID,
            1,
            0,
            pdf(),
            null
        );

        assertThat(response.state())
            .isEqualTo(FieldUploadDtos.UploadState.AVAILABLE);
        assertThat(response.fileId()).isEqualTo(91L);
        assertThat(response.message()).contains("未重复");
        verify(repository, never()).markScanning(anyLong(), anyLong(), anyLong());
        verify(storage, never()).planMobileUploadObjects();
    }

    @Test
    void concurrentRetryReturnsCurrentScanningStateWhenClaimWasLost() {
        Upload reserved = upload(UploadState.UPLOADING, null, null, null);
        Upload scanning = upload(UploadState.SCANNING, null, null, null);
        when(repository.reserve(
            anyLong(),
            anyLong(),
            anyString(),
            any(),
            anyInt(),
            anyInt(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            any()
        )).thenReturn(reserved);
        when(repository.markScanning(PROJECT_ID, USER_ID, UPLOAD_ID))
            .thenThrow(new BusinessException(
                "FIELD_UPLOAD_STATE_CONFLICT",
                "上传账本状态已发生变化",
                HttpStatus.CONFLICT
            ));
        when(repository.find(PROJECT_ID, USER_ID, UPLOAD_ID))
            .thenReturn(java.util.Optional.of(scanning));

        var response = service.upload(
            USER_ID,
            PROJECT_ID,
            IDEMPOTENCY_KEY,
            BATCH_ID,
            1,
            0,
            pdf(),
            null
        );

        assertThat(response.state())
            .isEqualTo(FieldUploadDtos.UploadState.SCANNING);
        verify(storage, never()).planMobileUploadObjects();
    }

    @Test
    void rejectedScanNeverPromotesAndLeavesBothPlansCleanedOrTraceable() throws Exception {
        Upload reserved = upload(UploadState.UPLOADING, null, null, null);
        MobileUploadObjectPlan plan = plan();
        stubUntilScan(reserved, plan);
        when(scanner.scan(any(), anyString(), anyString(), anyLong()))
            .thenReturn(ScanResult.rejected(
                "FIELD_UPLOAD_FILE_STRUCTURE_INVALID",
                "PDF 结构无效"
            ));
        when(repository.findArtifact(
            PROJECT_ID,
            USER_ID,
            UPLOAD_ID,
            ArtifactRole.QUARANTINE
        )).thenReturn(java.util.Optional.of(
            artifact(ArtifactRole.QUARANTINE, ArtifactState.HELD)
        ));
        when(repository.findArtifact(
            PROJECT_ID,
            USER_ID,
            UPLOAD_ID,
            ArtifactRole.PROMOTED
        )).thenReturn(java.util.Optional.of(
            artifact(ArtifactRole.PROMOTED, ArtifactState.PLANNED)
        ));
        when(repository.transitionArtifact(
            anyLong(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            any()
        )).thenReturn(1);
        when(storage.tryRemoveMobileUploadArtifact(any())).thenReturn(true);

        assertThatThrownBy(() -> service.upload(
            USER_ID,
            PROJECT_ID,
            IDEMPOTENCY_KEY,
            BATCH_ID,
            1,
            0,
            pdf(),
            null
        )).isInstanceOfSatisfying(
            BusinessException.class,
            error -> {
                assertThat(error.getCode())
                    .isEqualTo("FIELD_UPLOAD_FILE_STRUCTURE_INVALID");
                assertThat(error.getStatus())
                    .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
            }
        );

        verify(repository).reject(
            PROJECT_ID,
            USER_ID,
            UPLOAD_ID,
            UploadState.SCANNING,
            "FIELD_UPLOAD_FILE_STRUCTURE_INVALID",
            "PDF 结构无效"
        );
        verify(storage, never()).promoteMobileUploadQuarantine(
            any(),
            anyString(),
            anyString(),
            anyLong()
        );
        verify(commit, never()).commit(
            anyLong(),
            anyLong(),
            anyLong(),
            anyString(),
            anyString(),
            any(),
            any(),
            any()
        );
        verify(storage).tryRemoveMobileUploadArtifact(plan.quarantine());
        verify(storage).tryRemoveMobileUploadArtifact(plan.promoted());
    }

    @Test
    void checksProjectPermissionBeforeReadingOrReservingFile() {
        when(permissions.findByUserAndProject(USER_ID, PROJECT_ID))
            .thenReturn(List.of());

        assertThatThrownBy(() -> service.upload(
            USER_ID,
            PROJECT_ID,
            IDEMPOTENCY_KEY,
            BATCH_ID,
            1,
            0,
            pdf(),
            null
        )).isInstanceOfSatisfying(
            BusinessException.class,
            error -> {
                assertThat(error.getCode()).isEqualTo("FIELD_UPLOAD_FORBIDDEN");
                assertThat(error.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
            }
        );

        verify(projectAccess).requireAccessibleProject(USER_ID, PROJECT_ID);
        verify(repository, never()).reserve(
            anyLong(),
            anyLong(),
            anyString(),
            any(),
            anyInt(),
            anyInt(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            any()
        );
        verify(storage, never()).planMobileUploadObjects();
    }

    private void stubUntilScan(
        Upload reserved,
        MobileUploadObjectPlan plan
    ) throws Exception {
        when(repository.reserve(
            anyLong(),
            anyLong(),
            anyString(),
            any(),
            anyInt(),
            anyInt(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            any()
        )).thenReturn(reserved);
        when(repository.markScanning(PROJECT_ID, USER_ID, UPLOAD_ID)).thenReturn(1);
        when(storage.planMobileUploadObjects()).thenReturn(plan);
        when(repository.planArtifact(
            eq(PROJECT_ID),
            eq(USER_ID),
            eq(UPLOAD_ID),
            eq(ArtifactRole.QUARANTINE),
            anyString(),
            anyString(),
            anyString()
        )).thenReturn(artifact(ArtifactRole.QUARANTINE, ArtifactState.PLANNED));
        when(repository.planArtifact(
            eq(PROJECT_ID),
            eq(USER_ID),
            eq(UPLOAD_ID),
            eq(ArtifactRole.PROMOTED),
            anyString(),
            anyString(),
            anyString()
        )).thenReturn(artifact(ArtifactRole.PROMOTED, ArtifactState.PLANNED));
        when(storage.writeMobileUploadQuarantine(
            any(),
            eq("application/pdf"),
            eq((long) PDF.length),
            any()
        )).thenReturn(writeResult(plan.quarantine()));
        when(storage.openMobileUploadQuarantine(any()))
            .thenReturn(new ByteArrayInputStream(PDF));
        when(repository.transitionArtifact(
            anyLong(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            any()
        )).thenReturn(1);
    }

    private MockMultipartFile pdf() {
        return new MockMultipartFile(
            "file",
            "report.pdf",
            "application/octet-stream",
            PDF
        );
    }

    private Upload upload(
        UploadState state,
        Long fileId,
        String contentSha256,
        String error
    ) {
        return new Upload(
            UPLOAD_ID,
            PROJECT_ID,
            USER_ID,
            IDEMPOTENCY_KEY,
            51L,
            0,
            BATCH_ID,
            BatchKind.PDF,
            1,
            state,
            fileId,
            "report.pdf",
            "report_uploaded.pdf",
            "application/pdf",
            PDF.length,
            contentSha256,
            1,
            null,
            error == null ? null : "FIELD_UPLOAD_REJECTED",
            error,
            NOW.minusSeconds(10),
            NOW
        );
    }

    private MobileUploadObjectPlan plan() {
        return new MobileUploadObjectPlan(
            new MobileUploadArtifactReference(
                "QUARANTINE",
                "MINIO",
                "company-private",
                "quarantine/mobile/aa/" + "a".repeat(32),
                "1".repeat(64)
            ),
            new MobileUploadArtifactReference(
                "PROMOTED",
                "MINIO",
                "company-private",
                "objects/bb/" + "b".repeat(32),
                "2".repeat(64)
            )
        );
    }

    private Artifact artifact(ArtifactRole role, ArtifactState state) {
        MobileUploadArtifactReference ref = role == ArtifactRole.QUARANTINE
            ? plan().quarantine()
            : plan().promoted();
        return new Artifact(
            role == ArtifactRole.QUARANTINE ? 61L : 62L,
            UPLOAD_ID,
            role,
            "MINIO",
            ref.bucket(),
            ref.objectKey(),
            ref.objectKeyDigest(),
            state,
            0,
            NOW,
            NOW
        );
    }

    private StorageService.ObjectWriteResult writeResult(
        MobileUploadArtifactReference ref
    ) {
        return writeResult(ref, "application/pdf", PDF.length);
    }

    private StorageService.ObjectWriteResult writeResult(
        MobileUploadArtifactReference ref,
        String contentType,
        long sizeBytes
    ) {
        return new StorageService.ObjectWriteResult(
            "MINIO",
            ref.bucket(),
            ref.objectKey(),
            "etag",
            CHECKSUM,
            contentType,
            sizeBytes,
            ref.objectKeyDigest(),
            NOW
        );
    }
}
