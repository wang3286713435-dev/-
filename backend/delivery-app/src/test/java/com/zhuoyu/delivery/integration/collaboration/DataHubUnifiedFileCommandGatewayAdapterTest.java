package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessTargetGateway;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.datasteward.change.ProjectChangeApplicationService;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskApplicationService;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore;
import com.zhuoyu.delivery.datasteward.nas.application.ControlledNasApplicationService;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionApplicationService;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.stagedupload.ResumableUploadFacade;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileCommandDtos;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DataHubUnifiedFileCommandGatewayAdapterTest {

    private ControlledNasApplicationService nas;
    private LogicalDirectoryRepository directories;
    private ControlledNasRepository repository;
    private ResumableUploadFacade uploads;
    private ProjectChangeApplicationService changes;
    private FileRevisionApplicationService revisions;
    private FileTaskApplicationService fileTasks;
    private StorageService storage;
    private UnifiedFileAccessTargetGateway accessTargets;
    private UnifiedFileQueryGateway fileQueries;
    private DataHubUnifiedFileCommandGatewayAdapter adapter;

    @BeforeEach
    void setUp() {
        nas = mock(ControlledNasApplicationService.class);
        directories = mock(LogicalDirectoryRepository.class);
        repository = mock(ControlledNasRepository.class);
        uploads = mock(ResumableUploadFacade.class);
        changes = mock(ProjectChangeApplicationService.class);
        revisions = mock(FileRevisionApplicationService.class);
        fileTasks = mock(FileTaskApplicationService.class);
        storage = mock(StorageService.class);
        accessTargets = mock(UnifiedFileAccessTargetGateway.class);
        fileQueries = mock(UnifiedFileQueryGateway.class);
        adapter = new DataHubUnifiedFileCommandGatewayAdapter(
            nas,
            directories,
            repository,
            uploads,
            changes,
            revisions,
            fileTasks,
            storage,
            accessTargets,
            fileQueries,
            new UnifiedFileOpaqueCodec()
        );
    }

    @Test
    void listsImmutableVersionsWithOpaqueRevisionHandles() {
        String fileId = "lfh_8993e618-cbd8-4a0d-bbaf-d209029fd63b";
        String namespace = "0123456789abcdef0123456789abcdef";
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        var current = new UnifiedFileAccessTargetGateway.ResolvedTarget(
            505L, fileId,
            codec.revisionHandle(namespace, 73342L, FileDirectoryIdentityMode.LEGACY_HYBRID),
            18497L, 73342L
        );
        var older = new UnifiedFileAccessTargetGateway.ResolvedTarget(
            505L, fileId,
            codec.revisionHandle(namespace, 73341L, FileDirectoryIdentityMode.LEGACY_HYBRID),
            18497L, 73341L
        );
        when(accessTargets.resolveCurrent(505L, fileId)).thenReturn(current);
        when(directories.requireWorkspaceNamespace(505L))
            .thenReturn(namespace);
        when(repository.findFile(505L, 18497L)).thenReturn(java.util.Optional.of(
            documentFileRecord(8L, 73342L)
        ));
        when(revisions.listRevisions(505L, 18497L)).thenReturn(List.of(
            revision(73342L, 2, "b"), revision(73341L, 1, "a")
        ));
        when(accessTargets.resolveInternal(505L, 18497L, 73342L)).thenReturn(current);
        when(accessTargets.resolveInternal(505L, 18497L, 73341L)).thenReturn(older);

        UnifiedFileCommandDtos.FileVersionPage result = adapter.versions(42L, 505L, fileId);

        assertThat(result.fileId()).isEqualTo(fileId);
        assertThat(result.fileRowVersion()).isEqualTo(8L);
        assertThat(result.currentRevisionId()).isEqualTo(current.revisionId());
        assertThat(result.items()).extracting(UnifiedFileCommandDtos.FileVersion::revisionId)
            .containsExactly(current.revisionId(), older.revisionId());
        assertThat(result.items()).extracting(UnifiedFileCommandDtos.FileVersion::current)
            .containsExactly(true, false);
    }

    @Test
    void preparesVersionUploadAgainstExactFileAndDirectorySnapshot() {
        String fileId = "lfh_8993e618-cbd8-4a0d-bbaf-d209029fd63b";
        String directoryId = "ldh_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        when(fileQueries.detail(505L, fileId)).thenReturn(documentDetail(fileId, "manual.pdf", 8L));
        when(accessTargets.resolveCurrent(505L, fileId)).thenReturn(
            resolved(fileId, 18497L, 73342L, "b")
        );
        when(repository.findFileForUpdate(505L, 18497L)).thenReturn(
            java.util.Optional.of(documentFileRecord(8L, 73342L))
        );
        when(directories.uploadDirectoryHandle(505L, 700L)).thenReturn(directoryId);
        when(uploads.prepareVersion(any())).thenReturn(new ResumableUploadFacade.UploadSessionView(
            "session-1", "505", "OPEN", java.time.Instant.parse("2026-08-17T00:00:00Z"),
            List.of(new ResumableUploadFacade.UploadEntryView(
                1, "", "manual.pdf", "application/pdf", "DECLARED", 1024L,
                256L, 4, List.of(), directoryId
            ))
        ));

        UnifiedFileCommandDtos.UploadSession result = adapter.prepareVersionUpload(
            42L, 505L, fileId, "version-key",
            new UnifiedFileCommandDtos.PrepareVersionUploadRequest(
                8L, "application/pdf", 1024L, "sha256:" + "c".repeat(64)
            )
        );

        assertThat(result.sessionId()).isEqualTo("session-1");
        verify(uploads).prepareVersion(new ResumableUploadFacade.VersionPrepareRequest(
            42L, 505L, "version-key", 18497L, 8L,
            new ResumableUploadFacade.PrepareEntryRequest(
                directoryId, "", "manual.pdf", "application/pdf", 1024L,
                "sha256:" + "c".repeat(64)
            )
        ));
    }

    @Test
    void switchesOnlyTheExactOpaqueRevision() {
        String fileId = "lfh_8993e618-cbd8-4a0d-bbaf-d209029fd63b";
        String revisionId = "lrh_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        when(accessTargets.resolveRevision(505L, fileId, revisionId)).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                505L, fileId, revisionId, 18497L, 73341L
            )
        );
        when(revisions.switchCurrentRevision(505L, 18497L, 73341L, 8L, 42L))
            .thenReturn(revision(73341L, 1, "a"));
        when(repository.findFileForUpdate(505L, 18497L)).thenReturn(
            Optional.of(documentFileRecord(8L, 73342L))
        );
        when(fileQueries.detail(505L, fileId)).thenReturn(documentDetail(fileId, "manual.pdf", 9L));

        UnifiedFileCommandDtos.CommandResult result = adapter.switchCurrentVersion(
            42L, 505L, fileId, revisionId,
            new UnifiedFileCommandDtos.SwitchCurrentVersionRequest(8L)
        );

        assertThat(result.action()).isEqualTo(FileAction.SWITCH_CURRENT);
        assertThat(result.resource().rowVersion()).isEqualTo(9L);
        verify(revisions).switchCurrentRevision(505L, 18497L, 73341L, 8L, 42L);
    }

    @Test
    void translatesStaleRevisionRowVersionToSharedConcurrentModificationCode() {
        String fileId = "lfh_8993e618-cbd8-4a0d-bbaf-d209029fd63b";
        String revisionId = "lrh_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        when(accessTargets.resolveRevision(505L, fileId, revisionId)).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                505L, fileId, revisionId, 18497L, 73341L
            )
        );
        when(repository.findFileForUpdate(505L, 18497L)).thenReturn(
            Optional.of(documentFileRecord(8L, 73342L))
        );
        when(revisions.switchCurrentRevision(505L, 18497L, 73341L, 8L, 42L))
            .thenThrow(new BusinessException(
                "FILE_REVISION_ROW_VERSION_STALE",
                "文件版本已变化",
                HttpStatus.CONFLICT
            ));

        assertThatThrownBy(() -> adapter.switchCurrentVersion(
            42L, 505L, fileId, revisionId,
            new UnifiedFileCommandDtos.SwitchCurrentVersionRequest(8L)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(exception -> ((BusinessException) exception).getCode())
            .isEqualTo("FILE_CONCURRENT_MODIFICATION");
    }

    @Test
    void renameFileLocksExactRevisionAndReturnsOnlyOpaqueResource() {
        String fileId = "lfh_8993e618-cbd8-4a0d-bbaf-d209029fd63b";
        when(fileQueries.detail(505L, fileId))
            .thenReturn(detail(fileId, "old.ifc", 7L))
            .thenReturn(detail(fileId, "new.ifc", 8L));
        when(accessTargets.resolveCurrent(505L, fileId)).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                505L, fileId, "lrh_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                18497L, 73341L
            )
        );
        when(repository.findFileForUpdate(505L, 18497L)).thenReturn(
            java.util.Optional.of(fileRecord(7L, 73341L))
        );
        when(nas.renameFile(any(), any(), any(), any())).thenReturn(operation("new.ifc"));

        UnifiedFileCommandDtos.CommandResult result = adapter.renameFile(
            42L,
            505L,
            fileId,
            new UnifiedFileCommandDtos.RenameRequest("new.ifc", 7L)
        );

        assertThat(result.projectId()).isEqualTo("505");
        assertThat(result.resource().identity().fileId()).isEqualTo(fileId);
        assertThat(result.resource().rowVersion()).isEqualTo(8L);
        assertThat(result.name()).isEqualTo("new.ifc");
        verify(nas).renameFile(
            42L,
            505L,
            18497L,
            new ControlledNasDtos.FileRenameRequest("new.ifc", true)
        );
    }

    @Test
    void staleRowVersionFailsBeforeSharedMutationService() {
        String fileId = "lfh_8993e618-cbd8-4a0d-bbaf-d209029fd63b";
        when(fileQueries.detail(505L, fileId)).thenReturn(detail(fileId, "old.ifc", 7L));
        when(accessTargets.resolveCurrent(505L, fileId)).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                505L, fileId, "lrh_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                18497L, 73341L
            )
        );
        when(repository.findFileForUpdate(505L, 18497L)).thenReturn(
            java.util.Optional.of(fileRecord(7L, 73341L))
        );

        assertThatThrownBy(() -> adapter.renameFile(
            42L,
            505L,
            fileId,
            new UnifiedFileCommandDtos.RenameRequest("new.ifc", 6L)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(exception -> ((BusinessException) exception).getCode())
            .isEqualTo("FILE_CONCURRENT_MODIFICATION");
        verify(nas, never()).renameFile(any(), any(), any(), any());
    }

    @Test
    void nasOnlyFileFailsBeforeIdentityResolutionOrSharedMutation() {
        String fileId = "lfh_8993e618-cbd8-4a0d-bbaf-d209029fd63b";
        when(fileQueries.detail(505L, fileId))
            .thenReturn(detail(fileId, "legacy.ifc", 7L, "NAS_ONLY"));

        assertThatThrownBy(() -> adapter.renameFile(
            42L,
            505L,
            fileId,
            new UnifiedFileCommandDtos.RenameRequest("new.ifc", 7L)
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(exception -> ((BusinessException) exception).getCode())
            .isEqualTo("FILE_NOT_OBJECTIFIED");
        verify(accessTargets, never()).resolveCurrent(any(), any());
        verify(nas, never()).renameFile(any(), any(), any(), any());
    }

    @Test
    void copyResolvesTheNewOpaqueHandleFromTheSharedTargetLedger() {
        String sourceFileId = "lfh_8993e618-cbd8-4a0d-bbaf-d209029fd63b";
        String targetDirectoryId = "ldh_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        String copiedFileId = "lfh_11111111-2222-4333-8444-555555555555";
        when(fileQueries.detail(505L, sourceFileId)).thenReturn(
            detail(sourceFileId, "old.ifc", 7L)
        );
        when(accessTargets.resolveCurrent(505L, sourceFileId)).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                505L, sourceFileId,
                "lrh_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                18497L, 73341L
            )
        );
        when(repository.findFileForUpdate(505L, 18497L)).thenReturn(
            java.util.Optional.of(fileRecord(7L, 73341L))
        );
        when(directories.requireUploadDirectoryId(505L, targetDirectoryId)).thenReturn(701L);
        when(directories.findById(505L, 701L)).thenReturn(java.util.Optional.of(
            new LogicalDirectoryRepository.LogicalDirectoryRecord(
                701L, 505L, 700L, "models", "models", "", 0,
                "LOGICAL_OBJECT", false, "ACTIVE", 3L
            )
        ));
        when(nas.copyFile(any(), any(), any(), any())).thenReturn(
            new ControlledNasDtos.NasOperationResponse(
                2L, 505L, "FILE_COPY", "FILE", 20001L, 20001L, 701L,
                null, "SUCCEEDED", "copy.ifc", "models/copy.ifc", null,
                "ok", "trace", java.time.Instant.EPOCH
            )
        );
        when(repository.findFile(505L, 20001L)).thenReturn(java.util.Optional.of(
            fileRecord(20001L, 1L, 80001L)
        ));
        when(accessTargets.resolveInternal(505L, 20001L, 80001L)).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                505L, copiedFileId,
                "lrh_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                20001L, 80001L
            )
        );
        when(fileQueries.detail(505L, copiedFileId)).thenReturn(
            detail(copiedFileId, "copy.ifc", 1L)
        );

        UnifiedFileCommandDtos.CommandResult result = adapter.copyFile(
            42L,
            505L,
            sourceFileId,
            "copy-key",
            new UnifiedFileCommandDtos.CopyFileRequest(
                targetDirectoryId, "copy.ifc", 7L, 3L
            )
        );

        assertThat(result.resource().identity().fileId()).isEqualTo(copiedFileId);
        assertThat(result.action()).isEqualTo(FileAction.COPY);
    }

    @Test
    void trashDirectorySelfHealsLegacyObjectPrimaryPresetDirectoryAndAcceptsTriggerRowVersionBump() {
        String directoryHandle = "cdh_" + "a".repeat(64);
        when(directories.requireUploadDirectoryId(505L, directoryHandle))
            .thenThrow(new BusinessException("UPLOAD_TARGET_DIRECTORY_INVALID", "invalid", HttpStatus.CONFLICT))
            .thenReturn(702L);
        when(directories.repairLegacyObjectPrimaryDirectories(505L)).thenReturn(6);
        when(directories.findById(505L, 702L)).thenReturn(java.util.Optional.of(
            new LogicalDirectoryRepository.LogicalDirectoryRecord(
                702L, 505L, 700L, "01-建筑", "01-建筑", "", 1,
                "LOGICAL_OBJECT", false, "ACTIVE", 1L
            )
        ));
        when(nas.quarantineDirectory(any(), any(), any())).thenReturn(
            new ControlledNasDtos.NasOperationResponse(
                3L, 505L, "DIRECTORY_QUARANTINE", "DIRECTORY", 702L, null, 702L,
                99L, "SUCCEEDED", "01-建筑", "01-建筑", null,
                "ok", "trace", java.time.Instant.EPOCH
            )
        );
        when(repository.findQuarantineRecord(505L, 99L)).thenReturn(java.util.Optional.of(
            new ControlledNasRepository.QuarantineRecord(
                99L, 505L, "DIRECTORY", null, 702L, "01-建筑", "logical-trash/abc",
                "01-建筑", "QUARANTINED", null, java.time.Instant.EPOCH, 42L, 0L
            )
        ));
        when(directories.requireWorkspaceNamespace(505L)).thenReturn("0123456789abcdef0123456789abcdef");

        UnifiedFileCommandDtos.CommandResult result = adapter.trashDirectory(
            42L,
            505L,
            directoryHandle,
            new UnifiedFileCommandDtos.TrashRequest(null, 0L)
        );

        assertThat(result.action()).isEqualTo(FileAction.TRASH);
        verify(directories).repairLegacyObjectPrimaryDirectories(505L);
        verify(nas).quarantineDirectory(any(), any(), any());
    }

    @Test
    void ordinaryUploadRejectsIfcBeforeDirectoryOrUploadSessionCreation() {
        UnifiedFileCommandDtos.PrepareUploadRequest request =
            new UnifiedFileCommandDtos.PrepareUploadRequest(List.of(
                new UnifiedFileCommandDtos.PrepareUploadEntry(
                    "ldh_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    3L,
                    "",
                    "building.ifc",
                    "application/octet-stream",
                    128L,
                    "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                )
            ));

        assertThatThrownBy(() -> adapter.prepareUpload(42L, 505L, "upload-key", request))
            .isInstanceOf(BusinessException.class)
            .extracting(exception -> ((BusinessException) exception).getCode())
            .isEqualTo("FILE_MODEL_UPLOAD_REQUIRES_MODEL_CONTEXT");
        verify(directories, never()).requireUploadDirectoryId(any(), any());
        verify(uploads, never()).prepare(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "building.RVT", "coordination.nwd", "cache.NWC", "scene.glb",
        "scene.gltf", "mesh.obj", "coordination.fbx", "print.stl"
    })
    void ordinaryUploadRejectsEveryFrozenModelExtension(String originalName) {
        UnifiedFileCommandDtos.PrepareUploadRequest request =
            new UnifiedFileCommandDtos.PrepareUploadRequest(List.of(
                new UnifiedFileCommandDtos.PrepareUploadEntry(
                    "ldh_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    3L,
                    "",
                    originalName,
                    "application/octet-stream",
                    128L,
                    "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                )
            ));

        assertThatThrownBy(() -> adapter.prepareUpload(42L, 505L, "upload-key", request))
            .isInstanceOf(BusinessException.class)
            .extracting(exception -> ((BusinessException) exception).getCode())
            .isEqualTo("FILE_MODEL_UPLOAD_REQUIRES_MODEL_CONTEXT");
    }

    @Test
    void ordinaryVersionUploadRejectsExistingModelEvenWithGenericNewContentType() {
        String fileId = "lfh_8993e618-cbd8-4a0d-bbaf-d209029fd63b";
        when(accessTargets.resolveCurrent(505L, fileId)).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                505L, fileId, "lrh_" + "a".repeat(64), 18497L, 73341L
            )
        );
        when(repository.findFileForUpdate(505L, 18497L)).thenReturn(
            Optional.of(fileRecord(8L, 73341L))
        );

        assertThatThrownBy(() -> adapter.prepareVersionUpload(
            42L, 505L, fileId, "model-version-key",
            new UnifiedFileCommandDtos.PrepareVersionUploadRequest(
                8L, "application/octet-stream", 1024L, "sha256:" + "c".repeat(64)
            )
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode())
                .isEqualTo("FILE_MODEL_UPLOAD_REQUIRES_MODEL_CONTEXT")
        );

        verify(uploads, never()).prepareVersion(any());
    }

    @Test
    void temporaryProjectAllowsIfcModelVersionsPrepareAndSwitch() {
        var policy = mock(com.zhuoyu.delivery.datasteward.stagedupload.TemporaryModelUploadPolicy.class);
        when(policy.isTemporary(505L)).thenReturn(true);
        adapter.setTemporaryModelUploads(policy);
        String fileId = "lfh_8993e618-cbd8-4a0d-bbaf-d209029fd63b";
        String namespace = "0123456789abcdef0123456789abcdef";
        String directoryId = "ldh_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        String currentRev = codec.revisionHandle(namespace, 73342L, FileDirectoryIdentityMode.LEGACY_HYBRID);
        String olderRev = codec.revisionHandle(namespace, 73341L, FileDirectoryIdentityMode.LEGACY_HYBRID);
        var currentTarget = new UnifiedFileAccessTargetGateway.ResolvedTarget(
            505L, fileId, currentRev, 18497L, 73342L
        );
        var olderTarget = new UnifiedFileAccessTargetGateway.ResolvedTarget(
            505L, fileId, olderRev, 18497L, 73341L
        );
        when(directories.requireWorkspaceNamespace(505L)).thenReturn(namespace);
        when(accessTargets.resolveCurrent(505L, fileId)).thenReturn(currentTarget);
        when(accessTargets.resolveInternal(505L, 18497L, 73342L)).thenReturn(currentTarget);
        when(accessTargets.resolveInternal(505L, 18497L, 73341L)).thenReturn(olderTarget);
        when(accessTargets.resolveRevision(505L, fileId, olderRev)).thenReturn(olderTarget);
        when(repository.findFile(505L, 18497L)).thenReturn(Optional.of(fileRecord(8L, 73342L)));
        when(repository.findFileForUpdate(505L, 18497L)).thenReturn(Optional.of(fileRecord(8L, 73342L)));
        when(revisions.listRevisions(505L, 18497L)).thenReturn(List.of(
            revision(73342L, 2, "b"), revision(73341L, 1, "a")
        ));
        when(fileQueries.detail(505L, fileId)).thenReturn(documentDetail(fileId, "old.ifc", 8L));
        when(directories.uploadDirectoryHandle(505L, 700L)).thenReturn(directoryId);
        when(uploads.prepareVersion(any())).thenReturn(new ResumableUploadFacade.UploadSessionView(
            "session-ifc-v2", "505", "OPEN", java.time.Instant.parse("2026-08-17T00:00:00Z"),
            List.of(new ResumableUploadFacade.UploadEntryView(
                1, "", "old.ifc", "application/ifc", "DECLARED", 1024L,
                256L, 4, List.of(), directoryId
            ))
        ));
        when(revisions.switchCurrentRevision(505L, 18497L, 73341L, 8L, 42L))
            .thenReturn(revision(73341L, 1, "a"));

        assertThat(adapter.versions(42L, 505L, fileId).currentRevisionId()).isEqualTo(currentRev);
        assertThat(adapter.prepareVersionUpload(
            42L, 505L, fileId, "temp-ifc-v2-key",
            new UnifiedFileCommandDtos.PrepareVersionUploadRequest(
                8L, "application/ifc", 1024L, "sha256:" + "c".repeat(64)
            )
        ).sessionId()).isEqualTo("session-ifc-v2");
        assertThat(adapter.switchCurrentVersion(
            42L, 505L, fileId, olderRev,
            new UnifiedFileCommandDtos.SwitchCurrentVersionRequest(8L)
        ).action()).isEqualTo(FileAction.SWITCH_CURRENT);
    }

    @Test
    void ordinaryUploadRejectsModelMimeEvenWhenTheExtensionIsDisguised() {
        UnifiedFileCommandDtos.PrepareUploadRequest request =
            new UnifiedFileCommandDtos.PrepareUploadRequest(List.of(
                new UnifiedFileCommandDtos.PrepareUploadEntry(
                    "ldh_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    3L,
                    "",
                    "payload.bin",
                    "application/ifc",
                    128L,
                    "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                )
            ));

        assertThatThrownBy(() -> adapter.prepareUpload(42L, 505L, "upload-key", request))
            .isInstanceOf(BusinessException.class)
            .extracting(exception -> ((BusinessException) exception).getCode())
            .isEqualTo("FILE_MODEL_UPLOAD_REQUIRES_MODEL_CONTEXT");
    }

    @Test
    void directoryCopyFreezesTheExactSourceAndReturnsAPollableTask() {
        String sourceDirectoryId = "ldh_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        String targetDirectoryId = "ldh_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        UUID taskId = UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1");
        when(directories.requireUploadDirectoryId(505L, sourceDirectoryId)).thenReturn(700L);
        when(directories.requireUploadDirectoryId(505L, targetDirectoryId)).thenReturn(701L);
        when(directories.findById(505L, 700L)).thenReturn(java.util.Optional.of(
            directory(700L, null, "source", 4L)
        ));
        when(directories.findById(505L, 701L)).thenReturn(java.util.Optional.of(
            directory(701L, null, "target", 9L)
        ));
        when(fileQueries.entries(505L, sourceDirectoryId, 200, null)).thenReturn(
            emptyPage(sourceDirectoryId, 4L)
        );
        when(fileTasks.createDirectoryCopy(any())).thenReturn(taskView(
            taskId, FileTaskStore.TaskType.DIRECTORY_COPY, "COPY", 701L, "copy", 9L
        ));

        UnifiedFileCommandDtos.FileTask result = adapter.copyDirectory(
            42L, 505L, sourceDirectoryId, "copy-dir-key",
            new UnifiedFileCommandDtos.DirectoryCopyRequest(
                targetDirectoryId, "copy", 4L, 9L
            )
        );

        assertThat(result.taskId()).isEqualTo(taskId.toString());
        assertThat(result.taskType()).isEqualTo("DIRECTORY_COPY");
        verify(fileTasks).createDirectoryCopy(any());
    }

    @Test
    void directoryCopyRejectsCopyingProjectRootIntoItsOwnDescendant() {
        String sourceDirectoryId = "ldh_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        String targetDirectoryId = "ldh_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        when(directories.requireUploadDirectoryId(505L, sourceDirectoryId)).thenReturn(700L);
        when(directories.requireUploadDirectoryId(505L, targetDirectoryId)).thenReturn(701L);
        when(directories.findById(505L, 700L)).thenReturn(java.util.Optional.of(
            new LogicalDirectoryRepository.LogicalDirectoryRecord(
                700L, 505L, null, "", "项目根目录", "", 0,
                "LOGICAL_OBJECT", true, "ACTIVE", 4L
            )
        ));
        when(directories.findById(505L, 701L)).thenReturn(java.util.Optional.of(
            new LogicalDirectoryRepository.LogicalDirectoryRecord(
                701L, 505L, 700L, "资料", "资料", "", 1,
                "LOGICAL_OBJECT", false, "ACTIVE", 9L
            )
        ));

        assertThatThrownBy(() -> adapter.copyDirectory(
            42L, 505L, sourceDirectoryId, "copy-root-key",
            new UnifiedFileCommandDtos.DirectoryCopyRequest(
                targetDirectoryId, "根目录副本", 4L, 9L
            )
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_DIRECTORY_CYCLE")
        );

        verify(fileTasks, never()).createDirectoryCopy(any());
    }

    @Test
    void readyZipIssuesAnOpaqueContentTicketWithoutStorageCoordinates() {
        UUID taskId = UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1");
        when(fileTasks.read(505L, taskId)).thenReturn(succeededZipTaskView(taskId));
        when(fileTasks.issueZipDownloadTicket(505L, taskId, 42L)).thenReturn(
            new FileTaskApplicationService.IssuedDownloadTicket(
                "opaque-download-token",
                java.time.Instant.parse("2026-08-16T03:00:00Z"),
                new com.zhuoyu.delivery.datasteward.filetask.ZipTaskArtifactStore.DownloadGrant(
                    505L, taskId,
                    UUID.fromString("c1f14cc5-d36a-48a9-b967-bbb22def4c86"),
                    301L, 401L, "c".repeat(64), 8192L
                )
            )
        );

        UnifiedFileCommandDtos.ZipDownloadTicket result = adapter.zipDownloadTicket(
            42L, 505L, taskId.toString()
        );

        assertThat(result.contentPath()).isEqualTo(
            "/api/collaboration/projects/505/files-v2/zip-content/opaque-download-token"
        );
        assertThat(result.contentPath()).doesNotContain("bucket", "object", "minio");
    }

    @Test
    void pendingZipReturnsStableNotReadyInsteadOfResourceNotFound() {
        UUID taskId = UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1");
        when(fileTasks.read(505L, taskId)).thenReturn(taskView(
            taskId, FileTaskStore.TaskType.ZIP, "ZIP", null, null, null
        ));

        assertThatThrownBy(() -> adapter.zipDownloadTicket(
            42L, 505L, taskId.toString()
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_ZIP_NOT_READY")
        );

        verify(fileTasks, never()).issueZipDownloadTicket(505L, taskId, 42L);
    }

    @Test
    void successfulZipPollingDoesNotTreatSourceItemsAsBatchCommandResults() {
        UUID taskId = UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1");
        java.time.Instant now = java.time.Instant.parse("2026-08-16T02:00:00Z");
        var task = new FileTaskStore.TaskSnapshot(
            91L, taskId, 505L, FileTaskStore.TaskType.ZIP, "key", "a".repeat(64), 42L,
            FileTaskStore.TaskState.SUCCEEDED, 0L, 1L, 1L,
            null, 0L, null, null, null,
            301L, null, null, null, now.plus(FileTaskStore.ZIP_RETENTION),
            now, now, now, now, now, "ZIP", null, null, null
        );
        var succeeded = new FileTaskStore.TaskItemSnapshot(
            92L, 505L, 91L, 1, FileTaskStore.ResourceType.FILE,
            18497L, null, 73341L, "b".repeat(64), 128L, "one.pdf", 4L,
            FileTaskStore.ItemState.SUCCEEDED, null, null, null, null, null,
            301L, null, 2L, now, now, now, now
        );
        when(fileTasks.read(505L, taskId)).thenReturn(
            new FileTaskApplicationService.TaskView(task, List.of(succeeded))
        );

        UnifiedFileCommandDtos.FileTask result = adapter.task(
            42L, 505L, taskId.toString()
        );

        assertThat(result.state()).isEqualTo("SUCCEEDED");
        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).state()).isEqualTo("SUCCEEDED");
        assertThat(result.items().get(0).result()).isNull();
    }

    @Test
    void taskPollingReturnsEveryBatchItemStateAndOriginalAction() {
        UUID taskId = UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1");
        java.time.Instant now = java.time.Instant.parse("2026-08-16T02:00:00Z");
        var task = new FileTaskStore.TaskSnapshot(
            91L, taskId, 505L, FileTaskStore.TaskType.BATCH, "key", "a".repeat(64), 42L,
            FileTaskStore.TaskState.RUNNING, 1L, 2L, 4L,
            "worker", 1L, "lease", now.plusSeconds(30), now,
            null, null, null, null, null, now, now, null, now, now,
            "MOVE", 701L, null, 9L
        );
        var succeeded = new FileTaskStore.TaskItemSnapshot(
            92L, 505L, 91L, 1, FileTaskStore.ResourceType.FILE,
            18497L, null, 73341L, "b".repeat(64), 128L, "one.pdf", 4L,
            FileTaskStore.ItemState.SUCCEEDED, null, null, 20001L, null, 80001L,
            null, null, 2L, now, now, now, now
        );
        var failed = new FileTaskStore.TaskItemSnapshot(
            93L, 505L, 91L, 2, FileTaskStore.ResourceType.DIRECTORY,
            null, 700L, null, null, null, "docs", 5L,
            FileTaskStore.ItemState.FAILED, "FILE_CONCURRENT_MODIFICATION", "changed",
            null, null, null, null, null, 2L, now, now, now, now
        );
        when(fileTasks.read(505L, taskId)).thenReturn(
            new FileTaskApplicationService.TaskView(task, List.of(succeeded, failed))
        );
        when(accessTargets.resolveInternal(505L, 20001L, 80001L)).thenReturn(
            resolved("lfh_result", 20001L, 80001L, "c")
        );
        when(fileQueries.detail(505L, "lfh_result")).thenReturn(
            documentDetail("lfh_result", "moved.pdf", 3L)
        );
        when(directories.uploadDirectoryHandle(505L, 700L)).thenReturn("ldh_source");

        UnifiedFileCommandDtos.FileTask result = adapter.task(
            42L, 505L, taskId.toString()
        );

        assertThat(result.action()).isEqualTo("MOVE");
        assertThat(result.items()).extracting(UnifiedFileCommandDtos.BatchCommandItemResult::state)
            .containsExactly("SUCCEEDED", "FAILED");
        assertThat(result.items().get(1).errorCode())
            .isEqualTo("FILE_CONCURRENT_MODIFICATION");
    }

    @Test
    void requiredActionForTaskUsesTheFrozenBatchAction() {
        UUID taskId = UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1");
        when(fileTasks.read(505L, taskId)).thenReturn(taskView(
            taskId, FileTaskStore.TaskType.BATCH, "TRASH", null, null, null
        ));

        assertThat(adapter.requiredActionForTask(42L, 505L, taskId.toString()))
            .isEqualTo(FileAction.TRASH);
    }

    @Test
    void zipContentConsumesAnExactProjectBoundTicketAndHonorsRange() {
        UUID taskId = UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1");
        when(fileTasks.read(505L, taskId)).thenReturn(succeededZipTaskView(taskId));
        var grant = new com.zhuoyu.delivery.datasteward.filetask.ZipTaskArtifactStore.DownloadGrant(
            505L, taskId, UUID.fromString("c1f14cc5-d36a-48a9-b967-bbb22def4c86"),
            301L, 401L, "c".repeat(64), 8192L
        );
        when(fileTasks.consumeZipDownloadTicket("opaque-download-token", 42L))
            .thenReturn(Optional.of(grant));
        when(storage.openExactFileTaskZipObjectRange(
            301L, "application/zip", 8192L, "c".repeat(64), 10L, 10L
        )).thenReturn(new StorageService.StoredRangeResource(
            new ByteArrayResource(new byte[10]), "application/zip", 8192L, 10L, 10L
        ));

        var result = adapter.openZipContent(
            42L, 505L, "opaque-download-token", "bytes=10-19"
        );

        assertThat(result.partial()).isTrue();
        assertThat(result.totalLength()).isEqualTo(8192L);
        assertThat(result.offset()).isEqualTo(10L);
        assertThat(result.length()).isEqualTo(10L);
        verify(storage).openExactFileTaskZipObjectRange(
            301L, "application/zip", 8192L, "c".repeat(64), 10L, 10L
        );
    }

    @Test
    void zipContentRejectsCrossProjectTicketBeforeStorageRead() {
        UUID taskId = UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1");
        when(fileTasks.consumeZipDownloadTicket("opaque-download-token", 42L))
            .thenReturn(Optional.of(
                new com.zhuoyu.delivery.datasteward.filetask.ZipTaskArtifactStore.DownloadGrant(
                    506L, taskId, UUID.fromString("c1f14cc5-d36a-48a9-b967-bbb22def4c86"),
                    301L, 401L, "c".repeat(64), 8192L
                )
            ));

        assertThatThrownBy(() -> adapter.openZipContent(
            42L, 505L, "opaque-download-token", null
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_RESOURCE_NOT_FOUND")
        );

        verify(storage, never()).openExactFileTaskZipObjectRange(
            any(), any(), any(), any(), any(), any()
        );
    }

    private static UnifiedFileDtos.FileDetail detail(String fileId, String name, long rowVersion) {
        return detail(fileId, name, rowVersion, "OBJECT_STORED");
    }

    private static UnifiedFileDtos.FileDetail detail(
        String fileId,
        String name,
        long rowVersion,
        String storageState
    ) {
        return new UnifiedFileDtos.FileDetail(
            new UnifiedFileDtos.ResourceAccess(
                "505",
                new UnifiedFileDtos.ResourceIdentity(
                    null, null, fileId,
                    "lrh_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    null, null, null, null
                ),
                "FILE", "ACTIVE", storageState, FileAvailabilityReason.AVAILABLE,
                Set.of(FileAction.VIEW, FileAction.DOWNLOAD), rowVersion
            ),
            name, "ifc", "application/ifc", "MODEL", 128L, 1, "V1",
            null, null, null, null, null, null, "模型", "READY", "READY"
        );
    }

    private static ControlledNasRepository.FileRecord fileRecord(long rowVersion, long revisionId) {
        return fileRecord(18497L, rowVersion, revisionId);
    }

    private static ControlledNasRepository.FileRecord fileRecord(
        long fileId,
        long rowVersion,
        long revisionId
    ) {
        return new ControlledNasRepository.FileRecord(
            fileId, "8993e618-cbd8-4a0d-bbaf-d209029fd63b", 505L, "old.ifc",
            "MODEL", "application/ifc", 128L, null, "OBJECT_STORAGE", "模型/old.ifc",
            700L, "checksum", null, null, "1", "ACTIVE", 11458L, 300L,
            "checksum", 128L, "MINIO", revisionId, rowVersion
        );
    }

    private static ControlledNasRepository.FileRecord documentFileRecord(
        long rowVersion,
        long revisionId
    ) {
        return new ControlledNasRepository.FileRecord(
            18497L, "8993e618-cbd8-4a0d-bbaf-d209029fd63b", 505L, "manual.pdf",
            "DOCUMENT", "application/pdf", 1024L, null, "OBJECT_STORAGE", "docs/manual.pdf",
            700L, "checksum", null, null, "2", "ACTIVE", 11459L, 300L,
            "checksum", 1024L, "MINIO", revisionId, rowVersion
        );
    }

    private static UnifiedFileDtos.FileDetail documentDetail(
        String fileId,
        String name,
        long rowVersion
    ) {
        UnifiedFileDtos.FileDetail value = detail(fileId, name, rowVersion);
        return new UnifiedFileDtos.FileDetail(
            value.access(), name, "pdf", "application/pdf", "DOCUMENT", 1024L,
            2, "V2", null, null, null, null, null, null, null, "READY", "READY"
        );
    }

    private static UnifiedFileAccessTargetGateway.ResolvedTarget resolved(
        String fileId,
        long internalFileId,
        long internalRevisionId,
        String suffix
    ) {
        return new UnifiedFileAccessTargetGateway.ResolvedTarget(
            505L, fileId,
            "lrh_" + suffix.repeat(64), internalFileId, internalRevisionId
        );
    }

    private static FileRevisionRepository.RevisionRecord revision(
        long revisionId,
        int number,
        String suffix
    ) {
        return new FileRevisionRepository.RevisionRecord(
            revisionId, 505L, 18497L, number, "V" + number,
            number == 1 ? null : 73341L, "session-" + number, "manual.pdf",
            "application/pdf", 1024L, suffix.repeat(64), null, "READY", null,
            null, 42L, java.time.Instant.parse("2026-08-16T00:00:00Z"),
            java.time.Instant.parse("2026-08-16T00:01:00Z")
        );
    }

    private static ControlledNasDtos.NasOperationResponse operation(String name) {
        return new ControlledNasDtos.NasOperationResponse(
            1L, 505L, "FILE_RENAME", "FILE", 18497L, 18497L, 700L,
            null, "SUCCEEDED", name, "模型/" + name, null, "ok", "trace",
            java.time.Instant.EPOCH
        );
    }

    private static LogicalDirectoryRepository.LogicalDirectoryRecord directory(
        long id,
        Long parentId,
        String name,
        long rowVersion
    ) {
        return new LogicalDirectoryRepository.LogicalDirectoryRecord(
            id, 505L, parentId, name, name, "", 0,
            "LOGICAL_OBJECT", parentId == null, "ACTIVE", rowVersion
        );
    }

    private static UnifiedFileDtos.BrowserPage emptyPage(String directoryId, long rowVersion) {
        return new UnifiedFileDtos.BrowserPage(
            "505", directoryId,
            new UnifiedFileDtos.ResourceAccess(
                "505",
                new UnifiedFileDtos.ResourceIdentity(
                    directoryId, null, null, null, null, null, null, null
                ),
                "DIRECTORY", "ACTIVE", "NOT_APPLICABLE",
                FileAvailabilityReason.AVAILABLE, Set.of(FileAction.VIEW), rowVersion
            ),
            FileDirectoryIdentityMode.CANONICAL,
            List.of(), List.of(), null, false, 0L
        );
    }

    private static FileTaskApplicationService.TaskView taskView(
        UUID taskId,
        FileTaskStore.TaskType type,
        String action,
        Long targetDirectoryId,
        String targetName,
        Long targetRowVersion
    ) {
        java.time.Instant now = java.time.Instant.parse("2026-08-16T02:00:00Z");
        return new FileTaskApplicationService.TaskView(
            new FileTaskStore.TaskSnapshot(
                91L, taskId, 505L, type, "key", "a".repeat(64), 42L,
                FileTaskStore.TaskState.PENDING, 0L, 1L, 0L,
                null, 0L, null, null, null, null, null, null, null,
                null, now, null, null, now, now,
                action, targetDirectoryId, targetName, targetRowVersion
            ),
            List.of(new FileTaskStore.TaskItemSnapshot(
                92L, 505L, 91L, 1, FileTaskStore.ResourceType.DIRECTORY,
                null, 700L, null, null, null, "copy", 4L,
                FileTaskStore.ItemState.PENDING, null, null, null, null, null, null,
                null, 0L, null, null, now, now
            ))
        );
    }

    private static FileTaskApplicationService.TaskView succeededZipTaskView(UUID taskId) {
        java.time.Instant now = java.time.Instant.parse("2026-08-16T02:00:00Z");
        return new FileTaskApplicationService.TaskView(
            new FileTaskStore.TaskSnapshot(
                91L, taskId, 505L, FileTaskStore.TaskType.ZIP, "key", "a".repeat(64), 42L,
                FileTaskStore.TaskState.SUCCEEDED, 0L, 0L, 0L,
                null, 0L, null, null, null,
                301L, 401L, null, null, now.plus(FileTaskStore.ZIP_RETENTION),
                now, now, now, now, now, null, null, null, null
            ),
            List.of()
        );
    }
}
