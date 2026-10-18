package com.zhuoyu.delivery.datasteward.nas.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.FileCopyRequest;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository.FileRecord;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.LogicalDirectoryRecord;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectBindingService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.InputStream;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;

class ControlledNasObjectFileCopyTest {

    private ProjectAccessApplicationService projectAccess;
    private ControlledNasRepository repository;
    private AuditLogApplicationService auditLog;
    private LogicalDirectoryRepository directories;
    private FileRevisionRepository revisions;
    private RevisionObjectBindingService revisionObjects;
    private StorageService storageService;
    private ControlledNasApplicationService service;

    @BeforeEach
    void setUp() {
        projectAccess = mock(ProjectAccessApplicationService.class);
        repository = mock(ControlledNasRepository.class);
        auditLog = mock(AuditLogApplicationService.class);
        directories = mock(LogicalDirectoryRepository.class);
        revisions = mock(FileRevisionRepository.class);
        revisionObjects = mock(RevisionObjectBindingService.class);
        storageService = mock(StorageService.class);
        service = new ControlledNasApplicationService(
            projectAccess,
            mock(ProjectAuthorizationApplicationService.class),
            mock(AssetPathMappingRepository.class),
            repository,
            auditLog,
            new ObjectMapper(),
            storageService,
            directories,
            revisions,
            revisionObjects,
            new ObjectFileLogicalDirectoryPathResolver()
        );
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(new AccessibleProject(
            503L, "503", "project", "BUILDING", "ACTIVE", null,
            "PROJECT_ADMIN", "Project administrator"));
    }

    @Test
    void copiesOnlyTheLedgerAndReusesTheImmutableStorageObject() {
        FileRecord source = objectFile(41L, 11L, "source.pdf", "source.pdf", 301L, 401L, 501L);
        LogicalDirectoryRecord target = new LogicalDirectoryRecord(
            12L, 503L, 10L, "deliverables", "deliverables", "", 0,
            "LOGICAL_OBJECT", false, "ACTIVE");
        when(repository.findFile(503L, 41L)).thenReturn(Optional.of(source));
        mockReadableSource(source);
        when(directories.findActiveByPath(503L, "deliverables")).thenReturn(Optional.of(target));
        when(repository.findCopyOrigin(503L, 7L, "copy-1")).thenReturn(Optional.empty());
        when(repository.findActiveFileByDirectoryAndName(503L, 12L, "copy.pdf"))
            .thenReturn(Optional.empty());
        when(repository.insertObjectUploadedFile(
            anyString(), anyLong(), anyLong(), anyString(), anyString(), any(), anyLong(),
            anyString(), anyString(), anyString(), any(), anyString(), anyLong()
        )).thenReturn(42L);
        when(repository.insertCopiedObjectVersion(
            42L, 401L, "V1", "abc123", "application/pdf", 12L, 7L
        )).thenReturn(402L);
        when(revisions.insert(any())).thenReturn(502L);
        var response = service.copyFile(7L, 503L, 41L,
            new FileCopyRequest("deliverables", "copy.pdf", "copy-1", true));

        assertThat(response.fileId()).isEqualTo(42L);
        assertThat(response.displayPath()).isEqualTo("deliverables/copy.pdf");
        verify(repository).insertCopiedObjectVersion(
            42L, 401L, "V1", "abc123", "application/pdf", 12L, 7L);
        verify(repository).insertCopyOrigin(
            503L, 41L, 501L, 301L, 42L, 502L, 402L, "copy-1", 7L);
        verify(revisionObjects).bindCurrent(
            503L, 42L, 502L, 402L, "abc123", "COPY_REUSE", 7L);
        verify(storageService).openExactObjectVersion(
            41L, 301L, "abc123", "application/pdf");
        verify(storageService, never()).writeUploadToObject(
            anyLong(), anyString(), anyString(), anyString(), anyString(), anyLong(), any(), any());
    }

    @Test
    void rejectsNasOnlySourcesWithoutCreatingASecondLedgerEntry() {
        FileRecord nasOnly = new FileRecord(
            51L, "asset-nas", 503L, "legacy.pdf", "DOCUMENT", "application/pdf",
            12L, "nas://legacy", "NAS", "legacy.pdf", 11L, "abc123", null,
            null, "V1", "PROCESSED", null, null, null, null, null, null);
        when(repository.findFile(503L, 51L)).thenReturn(Optional.of(nasOnly));

        assertThatThrownBy(() -> service.copyFile(7L, 503L, 51L,
            new FileCopyRequest("deliverables", "legacy-copy.pdf", "copy-nas", true)))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("NAS_SOURCE_MUTATION_FORBIDDEN");

        verify(repository, never()).insertObjectUploadedFile(
            anyString(), anyLong(), anyLong(), anyString(), anyString(), any(), anyLong(),
            anyString(), anyString(), anyString(), any(), anyString(), anyLong());
        verify(storageService, never()).openExactObjectVersion(anyLong(), anyLong(), anyString(), any());
    }

    private void mockReadableSource(FileRecord source) {
        StorageService.StoredResource stored = mock(StorageService.StoredResource.class);
        Resource resource = mock(Resource.class);
        when(storageService.openExactObjectVersion(
            source.id(), source.activeObjectVersionId(), "abc123", source.mimeType()))
            .thenReturn(stored);
        when(stored.resource()).thenReturn(resource);
        try {
            when(resource.getInputStream()).thenReturn(InputStream.nullInputStream());
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }

    private static FileRecord objectFile(
        Long id,
        Long directoryId,
        String name,
        String logicalPath,
        Long objectVersionId,
        Long storageObjectId,
        Long currentRevisionId
    ) {
        return new FileRecord(
            id,
            "asset-source",
            503L,
            name,
            "DOCUMENT",
            "application/pdf",
            12L,
            "object://asset/source",
            "OBJECT_STORAGE",
            logicalPath,
            directoryId,
            "abc123",
            null,
            null,
            "V1",
            "PROCESSED",
            objectVersionId,
            storageObjectId,
            "abc123",
            12L,
            "MINIO",
            currentRevisionId
        );
    }
}
