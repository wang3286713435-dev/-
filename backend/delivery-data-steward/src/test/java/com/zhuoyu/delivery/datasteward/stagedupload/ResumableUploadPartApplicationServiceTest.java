package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ResumableUploadPartApplicationServiceTest {

    private static final String SESSION_ID = "bf7037d0-7ddc-45b6-b809-887d50326a31";
    private static final String CHECKSUM = "a".repeat(64);

    private ProjectAccessApplicationService projectAccess;
    private AuthorizationGateway authorization;
    private ResumableUploadSessionRepository repository;
    private StorageService storage;
    private ResumableUploadPartApplicationService service;

    @BeforeEach
    void setUp() {
        projectAccess = mock(ProjectAccessApplicationService.class);
        authorization = mock(AuthorizationGateway.class);
        repository = mock(ResumableUploadSessionRepository.class);
        storage = mock(StorageService.class);
        service = new ResumableUploadPartApplicationService(
            new ResumableUploadPolicy(), projectAccess, authorization, repository, storage,
            Clock.fixed(Instant.parse("2026-08-09T12:00:00Z"), ZoneOffset.UTC)
        );
    }

    @Test
    void storesAValidatedPartOnlyWithinTheAuthenticatedProjectUploadSession() {
        byte[] content = "upload-part".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(repository.requirePartTarget(503L, 7L, SESSION_ID, 81L)).thenReturn(target(content.length));
        when(storage.writeResumableUploadPart(
            eq(SESSION_ID), eq(81L), eq(1), eq(CHECKSUM), eq("application/pdf"),
            eq((long) content.length), any()
        )).thenReturn(object(content.length));
        when(repository.recordPart(any(), eq(1), any())).thenReturn(new ResumableUploadSessionRepository.PartReceipt(
            301L, 701L, CHECKSUM, content.length, false
        ));

        var response = service.store(new ResumableUploadPartApplicationService.StorePartCommand(
            7L, 503L, SESSION_ID, 81L, 1, CHECKSUM, "application/pdf", content.length
        ), new ByteArrayInputStream(content));

        assertThat(response.partId()).isEqualTo(301L);
        assertThat(response.alreadyStored()).isFalse();
        verify(projectAccess).requireAccessibleProject(7L, 503L);
        verify(authorization).requireAllowed(7L, 503L, FileAction.UPLOAD.permissionCode(), "PROJECT");
        verify(repository).requirePartTarget(503L, 7L, SESSION_ID, 81L);
        verify(repository).recordPart(any(), eq(1), any());
    }

    @Test
    void removesTheFreshTemporaryObjectWhenARetryFindsTheSamePartAlreadyStored() {
        byte[] content = "upload-part".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        StorageService.ObjectWriteResult storedObject = object(content.length);
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(repository.requirePartTarget(503L, 7L, SESSION_ID, 81L)).thenReturn(target(content.length));
        when(storage.writeResumableUploadPart(
            eq(SESSION_ID), eq(81L), eq(1), eq(CHECKSUM), eq("application/pdf"),
            eq((long) content.length), any()
        )).thenReturn(storedObject);
        when(repository.recordPart(any(), eq(1), any())).thenReturn(new ResumableUploadSessionRepository.PartReceipt(
            301L, 700L, CHECKSUM, content.length, true
        ));

        var response = service.store(new ResumableUploadPartApplicationService.StorePartCommand(
            7L, 503L, SESSION_ID, 81L, 1, CHECKSUM, "application/pdf", content.length
        ), new ByteArrayInputStream(content));

        assertThat(response.alreadyStored()).isTrue();
        verify(storage).removeUncommittedUploadObject(storedObject);
    }

    @Test
    void removesTheFreshTemporaryObjectWhenThePartConflictsWithARecordedPart() {
        byte[] content = "upload-part".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        StorageService.ObjectWriteResult storedObject = object(content.length);
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(repository.requirePartTarget(503L, 7L, SESSION_ID, 81L)).thenReturn(target(content.length));
        when(storage.writeResumableUploadPart(
            eq(SESSION_ID), eq(81L), eq(1), eq(CHECKSUM), eq("application/pdf"),
            eq((long) content.length), any()
        )).thenReturn(storedObject);
        when(repository.recordPart(any(), eq(1), any())).thenThrow(new BusinessException(
            "UPLOAD_PART_CONFLICT", "同一分片编号已使用不同内容上传", org.springframework.http.HttpStatus.CONFLICT
        ));

        assertThatThrownBy(() -> service.store(new ResumableUploadPartApplicationService.StorePartCommand(
            7L, 503L, SESSION_ID, 81L, 1, CHECKSUM, "application/pdf", content.length
        ), new ByteArrayInputStream(content)))
            .isInstanceOf(BusinessException.class)
            .extracting(exception -> ((BusinessException) exception).getCode())
            .isEqualTo("UPLOAD_PART_CONFLICT");

        verify(storage).removeUncommittedUploadObject(storedObject);
    }

    @Test
    void refusesExpiredSessionsBeforeWritingAnyTemporaryObject() {
        byte[] content = "upload-part".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(project());
        when(repository.requirePartTarget(503L, 7L, SESSION_ID, 81L)).thenReturn(new ResumableUploadSessionRepository.PartTarget(
            SESSION_ID, 503L, 7L, 81L, "UPLOADING", "PREPARED", content.length,
            ResumableUploadPolicy.DEFAULT_CHUNK_SIZE_BYTES, 1, Instant.parse("2026-08-09T11:59:59Z")
        ));

        assertThatThrownBy(() -> service.store(new ResumableUploadPartApplicationService.StorePartCommand(
            7L, 503L, SESSION_ID, 81L, 1, CHECKSUM, "application/pdf", content.length
        ), new ByteArrayInputStream(content)))
            .isInstanceOf(BusinessException.class)
            .extracting(exception -> ((BusinessException) exception).getCode())
            .isEqualTo("UPLOAD_SESSION_EXPIRED");

        verify(storage, org.mockito.Mockito.never()).writeResumableUploadPart(
            any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any(), org.mockito.ArgumentMatchers.anyLong(), any()
        );
    }

    private static AccessibleProject project() {
        return new AccessibleProject(503L, "P-503", "测试项目", "OTHER", "ACTIVE", null,
            "PROJECT_MEMBER", "项目成员");
    }

    private static ResumableUploadSessionRepository.PartTarget target(long sizeBytes) {
        return new ResumableUploadSessionRepository.PartTarget(
            SESSION_ID, 503L, 7L, 81L, "UPLOADING", "PREPARED",
            sizeBytes, ResumableUploadPolicy.DEFAULT_CHUNK_SIZE_BYTES, 1,
            Instant.parse("2026-08-10T12:00:00Z")
        );
    }

    private static StorageService.ObjectWriteResult object(long sizeBytes) {
        return new StorageService.ObjectWriteResult(
            "MINIO", "private", "staging/resumable/" + "a".repeat(64) + "/81/1/" + "b".repeat(32),
            "etag", CHECKSUM, "application/pdf", sizeBytes, "source-digest",
            Instant.parse("2026-08-09T12:00:00Z")
        );
    }
}
