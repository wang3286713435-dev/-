package com.zhuoyu.delivery.datasteward.filetask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.change.ProjectChangeApplicationService;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskExecutionControl.Fence;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ItemState;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ResourceType;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskItemSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskState;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskType;
import com.zhuoyu.delivery.datasteward.nas.application.ControlledNasApplicationService;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionContentAccessService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.io.ByteArrayResource;

class DataHubFileTaskExecutionAdapterTest {

    private static final long PROJECT_ID = 503L;
    private static final long USER_ID = 41L;
    private static final long TASK_ID = 91L;
    private static final long FILE_ID = 801L;
    private static final long REVISION_ID = 811L;
    private static final long TARGET_DIRECTORY_ID = 701L;
    private static final String CHECKSUM =
        "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08";
    private static final Instant NOW = Instant.parse("2026-08-16T08:00:00Z");
    private static final UUID TASK_UUID =
        UUID.fromString("00000000-0000-0000-0000-000000000091");

    private FileTaskStore tasks;
    private ControlledNasApplicationService nas;
    private LogicalDirectoryRepository directories;
    private ControlledNasRepository files;
    private FileRevisionRepository revisions;
    private RevisionContentAccessService revisionContent;
    private StorageService storage;
    private FileTaskZipObjectLedger zipLedger;
    private ZipTaskArtifactStore zipArtifacts;
    private ProjectChangeApplicationService changes;
    private DataHubFileTaskExecutionAdapter adapter;

    @BeforeEach
    void setUp() {
        tasks = mock(FileTaskStore.class);
        nas = mock(ControlledNasApplicationService.class);
        directories = mock(LogicalDirectoryRepository.class);
        files = mock(ControlledNasRepository.class);
        revisions = mock(FileRevisionRepository.class);
        revisionContent = mock(RevisionContentAccessService.class);
        storage = mock(StorageService.class);
        zipLedger = mock(FileTaskZipObjectLedger.class);
        zipArtifacts = mock(ZipTaskArtifactStore.class);
        changes = mock(ProjectChangeApplicationService.class);
        adapter = new DataHubFileTaskExecutionAdapter(
            tasks, nas, directories, files, revisions, revisionContent, storage,
            zipLedger, zipArtifacts, changes, Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void productionBeansAreDisabledUnlessWorkerFlagIsExplicitlyEnabled() {
        assertWorkerCondition(DataHubFileTaskExecutionAdapter.class);
        assertWorkerCondition(JdbcFileTaskZipObjectLedger.class);
    }

    @Test
    void productionAdapterDeclaresOneUnambiguousAutowiredConstructor() {
        long injectableConstructors = Arrays.stream(
                DataHubFileTaskExecutionAdapter.class.getDeclaredConstructors()
            )
            .filter(constructor -> constructor.isAnnotationPresent(Autowired.class))
            .count();

        assertThat(injectableConstructors).isEqualTo(1L);
    }

    @Test
    void directoryCopyRevalidatesBothSnapshotsAndUsesIdempotentNasDirectoryCreate() {
        TaskItemSnapshot item = directoryItem(1, 801L, "source", 7L);
        stubTask(TaskType.DIRECTORY_COPY, "COPY", TARGET_DIRECTORY_ID, "Archive", 9L,
            List.of(item));
        when(directories.findById(PROJECT_ID, TARGET_DIRECTORY_ID))
            .thenReturn(Optional.of(directory(TARGET_DIRECTORY_ID, null, "target", "target", 9L)));
        when(directories.findById(PROJECT_ID, 801L))
            .thenReturn(Optional.of(directory(801L, null, "source", "source", 7L)));
        when(nas.createLogicalDirectoryIdempotent(
            eq(USER_ID), eq(PROJECT_ID), any(), any()
        )).thenReturn(new ControlledNasDtos.LogicalDirectoryResponse(
            901L, PROJECT_ID, TARGET_DIRECTORY_ID, "Archive", "target/Archive",
            "Archive", 0, "ACTIVE", "LOGICAL_OBJECT", false
        ));

        FileTaskItemOutcome outcome = adapter.copy(control(TaskType.DIRECTORY_COPY), item);

        assertThat(outcome.succeeded()).isTrue();
        assertThat(outcome.result().directoryId()).isEqualTo(901L);
        verify(nas).createLogicalDirectoryIdempotent(
            eq(USER_ID), eq(PROJECT_ID), any(),
            eq(new ControlledNasDtos.LogicalDirectoryCreateRequest(
                TARGET_DIRECTORY_ID, "Archive", null, true
            ))
        );
        verify(changes).recordCommandChange(
            USER_ID, PROJECT_ID, "DIRECTORY", 901L, "directory.changed",
            "file-task:" + TASK_UUID + ":directory_copy:1:copy"
        );
    }

    @Test
    void directoryCopyAcceptsTheAuthoritativeWorkspaceRootAsItsTarget() {
        TaskItemSnapshot item = directoryItem(1, 801L, "source", 7L);
        stubTask(TaskType.DIRECTORY_COPY, "COPY", TARGET_DIRECTORY_ID, "Archive", 9L,
            List.of(item));
        when(directories.findById(PROJECT_ID, TARGET_DIRECTORY_ID))
            .thenReturn(Optional.of(new LogicalDirectoryRepository.LogicalDirectoryRecord(
                TARGET_DIRECTORY_ID, PROJECT_ID, null, "", "root", null, 0,
                "LEGACY_NAS", true, "ACTIVE", 9L
            )));
        when(directories.findWorkspace(PROJECT_ID)).thenReturn(Optional.of(
            new LogicalDirectoryRepository.WorkspaceRecord(
                PROJECT_ID, TARGET_DIRECTORY_ID, "LEGACY_HYBRID",
                "LEGACY_COMPATIBLE", 34L, true, 4L
            )
        ));
        when(directories.findById(PROJECT_ID, 801L))
            .thenReturn(Optional.of(directory(801L, null, "source", "source", 7L)));
        when(nas.createLogicalDirectoryIdempotent(
            eq(USER_ID), eq(PROJECT_ID), any(), any()
        )).thenReturn(new ControlledNasDtos.LogicalDirectoryResponse(
            901L, PROJECT_ID, TARGET_DIRECTORY_ID, "Archive", "Archive",
            "Archive", 0, "ACTIVE", "LOGICAL_OBJECT", false
        ));

        FileTaskItemOutcome outcome = adapter.copy(
            control(TaskType.DIRECTORY_COPY), item
        );

        assertThat(outcome.succeeded()).isTrue();
        assertThat(outcome.result().directoryId()).isEqualTo(901L);
    }

    @Test
    void directoryCopyStillRejectsAnOrdinaryLegacyNasTarget() {
        TaskItemSnapshot item = directoryItem(1, 801L, "source", 7L);
        stubTask(TaskType.DIRECTORY_COPY, "COPY", TARGET_DIRECTORY_ID, "Archive", 9L,
            List.of(item));
        when(directories.findById(PROJECT_ID, TARGET_DIRECTORY_ID))
            .thenReturn(Optional.of(new LogicalDirectoryRepository.LogicalDirectoryRecord(
                TARGET_DIRECTORY_ID, PROJECT_ID, 700L, "legacy", "legacy", "", 0,
                "LEGACY_NAS", false, "ACTIVE", 9L
            )));

        FileTaskItemOutcome outcome = adapter.copy(
            control(TaskType.DIRECTORY_COPY), item
        );

        assertThat(outcome.succeeded()).isFalse();
        assertThat(outcome.errorCode()).isEqualTo("FILE_TASK_TARGET_CHANGED");
        verifyNoInteractions(nas);
    }

    @Test
    void changedDirectorySnapshotFailsClosedBeforeNasMutation() {
        TaskItemSnapshot item = directoryItem(1, 801L, "source", 7L);
        stubTask(TaskType.DIRECTORY_COPY, "COPY", TARGET_DIRECTORY_ID, "Archive", 9L,
            List.of(item));
        when(directories.findById(PROJECT_ID, TARGET_DIRECTORY_ID))
            .thenReturn(Optional.of(directory(TARGET_DIRECTORY_ID, null, "target", "target", 9L)));
        when(directories.findById(PROJECT_ID, 801L))
            .thenReturn(Optional.of(directory(801L, null, "source", "source", 8L)));

        FileTaskItemOutcome outcome = adapter.copy(control(TaskType.DIRECTORY_COPY), item);

        assertThat(outcome.succeeded()).isFalse();
        assertThat(outcome.errorCode()).isEqualTo("FILE_TASK_SOURCE_CHANGED");
        verifyNoInteractions(nas);
    }

    @Test
    void directoryCopyCopiesAFileDirectlyUnderTheNewTargetRoot() {
        TaskItemSnapshot root = directoryItem(1, 801L, "source", 7L);
        TaskItemSnapshot file = fileItem(2, "source/test.txt", 7L);
        stubTask(TaskType.DIRECTORY_COPY, "COPY", TARGET_DIRECTORY_ID, "Archive", 9L,
            List.of(root, file));
        stubReadyFile(file, "test".getBytes());
        when(directories.findById(PROJECT_ID, TARGET_DIRECTORY_ID))
            .thenReturn(Optional.of(directory(TARGET_DIRECTORY_ID, null, "target", "target", 9L)));
        when(nas.createLogicalDirectoryIdempotent(
            eq(USER_ID), eq(PROJECT_ID), any(), any()
        )).thenReturn(new ControlledNasDtos.LogicalDirectoryResponse(
            901L, PROJECT_ID, TARGET_DIRECTORY_ID, "Archive", "target/Archive",
            "Archive", 0, "ACTIVE", "LOGICAL_OBJECT", false
        ));
        when(nas.copyFile(eq(USER_ID), eq(PROJECT_ID), eq(FILE_ID), any()))
            .thenReturn(operation("FILE_COPY", 9011L, 901L));
        when(files.findFile(PROJECT_ID, 9011L)).thenReturn(Optional.of(
            fileRecord(9011L, 901L)
        ));

        FileTaskItemOutcome outcome = adapter.copy(control(TaskType.DIRECTORY_COPY), file);

        assertThat(outcome.succeeded()).isTrue();
        verify(nas).copyFile(
            eq(USER_ID), eq(PROJECT_ID), eq(FILE_ID),
            eq(new ControlledNasDtos.FileCopyRequest(
                "target/Archive", "test.txt",
                "ft." + TASK_UUID.toString().replace("-", "") + ".i.2", true
            ))
        );
    }

    @Test
    void batchRejectsModelBeforeCallingNas() {
        TaskItemSnapshot item = fileItem(1, "docs/test.txt", 7L);
        stubTask(TaskType.BATCH, "MOVE", TARGET_DIRECTORY_ID, null, 9L, List.of(item));
        when(directories.findById(PROJECT_ID, TARGET_DIRECTORY_ID))
            .thenReturn(Optional.of(directory(TARGET_DIRECTORY_ID, null, "target", "target", 9L)));
        when(revisions.lockFile(PROJECT_ID, FILE_ID)).thenReturn(
            new FileRevisionRepository.FileState(
                PROJECT_ID, FILE_ID, REVISION_ID, 7L, "MODEL", false
            )
        );

        FileTaskExecutionControl control = control(TaskType.BATCH);
        FileTaskItemOutcome outcome = adapter.execute(control, item);

        assertThat(outcome.succeeded()).isFalse();
        assertThat(outcome.errorCode()).isEqualTo("FILE_TASK_MODEL_UNSUPPORTED");
        verifyNoInteractions(nas);
        verify(revisionContent, never()).openRevision(any(), any(), any(), any());
    }

    @Test
    void batchMoveUsesControlledNasAfterCurrentReadyRevisionRevalidation() {
        TaskItemSnapshot item = fileItem(1, "docs/test.txt", 7L);
        stubTask(TaskType.BATCH, "MOVE", TARGET_DIRECTORY_ID, null, 9L, List.of(item));
        stubReadyFile(item, "test".getBytes());
        when(directories.findById(PROJECT_ID, TARGET_DIRECTORY_ID))
            .thenReturn(Optional.of(directory(TARGET_DIRECTORY_ID, null, "target", "target", 9L)));
        when(nas.moveFile(eq(USER_ID), eq(PROJECT_ID), eq(FILE_ID), any()))
            .thenReturn(operation("FILE_MOVE", FILE_ID, TARGET_DIRECTORY_ID));
        when(files.findFile(PROJECT_ID, FILE_ID)).thenReturn(Optional.of(fileRecord()));

        FileTaskExecutionControl control = control(TaskType.BATCH);
        FileTaskItemOutcome outcome = adapter.execute(control, item);

        assertThat(outcome.succeeded()).isTrue();
        assertThat(outcome.result().fileId()).isEqualTo(FILE_ID);
        assertThat(outcome.result().revisionId()).isEqualTo(REVISION_ID);
        verify(nas).moveFile(
            USER_ID, PROJECT_ID, FILE_ID,
            new ControlledNasDtos.FileMoveRequest("target", true)
        );
        verify(control).recordAppliedEffect(
            1, new FileTaskStore.ItemResult(FILE_ID, null, REVISION_ID, 831L, 821L)
        );
        verify(changes).recordCommandChange(
            USER_ID, PROJECT_ID, "FILE", FILE_ID, "file.updated",
            "file-task:" + TASK_UUID + ":batch:1:move"
        );
    }

    @Test
    void batchCopyAllowsAFileTargetDirectlyUnderTheProjectRoot() {
        TaskItemSnapshot item = withTargetRelativePath(
            fileItem(1, "docs/test.txt", 7L), "renamed.txt"
        );
        stubTask(TaskType.BATCH, "COPY", TARGET_DIRECTORY_ID, null, 9L, List.of(item));
        stubReadyFile(item, "test".getBytes());
        when(directories.findById(PROJECT_ID, TARGET_DIRECTORY_ID))
            .thenReturn(Optional.of(directory(TARGET_DIRECTORY_ID, null, "", "root", 9L)));
        when(nas.copyFile(eq(USER_ID), eq(PROJECT_ID), eq(FILE_ID), any()))
            .thenReturn(operation("FILE_COPY", 9011L, TARGET_DIRECTORY_ID));
        when(files.findFile(PROJECT_ID, 9011L)).thenReturn(Optional.of(
            fileRecord(9011L, TARGET_DIRECTORY_ID)
        ));

        FileTaskItemOutcome outcome = adapter.execute(control(TaskType.BATCH), item);

        assertThat(outcome.succeeded()).isTrue();
        verify(nas).copyFile(
            eq(USER_ID), eq(PROJECT_ID), eq(FILE_ID),
            eq(new ControlledNasDtos.FileCopyRequest(
                "", "renamed.txt",
                "ft." + TASK_UUID.toString().replace("-", "") + ".i.1", true
            ))
        );
    }

    @Test
    void replaysACommittedItemEffectWithoutRepeatingTheNasMutation() {
        FileTaskStore.ItemResult committed = new FileTaskStore.ItemResult(
            FILE_ID, null, REVISION_ID, 831L, 821L
        );
        TaskItemSnapshot item = withResult(
            fileItem(1, "docs/test.txt", 7L), committed
        );
        stubTask(TaskType.BATCH, "MOVE", TARGET_DIRECTORY_ID, null, 9L, List.of(item));
        when(directories.findById(PROJECT_ID, TARGET_DIRECTORY_ID))
            .thenReturn(Optional.of(directory(TARGET_DIRECTORY_ID, null, "target", "target", 9L)));

        FileTaskItemOutcome outcome = adapter.execute(control(TaskType.BATCH), item);

        assertThat(outcome.succeeded()).isTrue();
        assertThat(outcome.result()).isEqualTo(committed);
        verifyNoInteractions(nas, revisions, revisionContent, files);
    }

    @Test
    void batchRejectsRevisionThatIsNoLongerReady() {
        TaskItemSnapshot item = fileItem(1, "docs/test.txt", 7L);
        stubTask(TaskType.BATCH, "TRASH", null, null, null, List.of(item));
        stubReadyFile(item, "test".getBytes());
        when(revisions.findById(PROJECT_ID, FILE_ID, REVISION_ID)).thenReturn(Optional.of(
            new FileRevisionRepository.RevisionRecord(
                REVISION_ID, PROJECT_ID, FILE_ID, 1, "V1", null, "upload-1",
                "test.txt", "text/plain", 4L, CHECKSUM, null, "PROCESSING",
                null, null, USER_ID, NOW.minusSeconds(60), null
            )
        ));

        FileTaskItemOutcome outcome = adapter.execute(control(TaskType.BATCH), item);

        assertThat(outcome.succeeded()).isFalse();
        assertThat(outcome.errorCode()).isEqualTo("FILE_TASK_REVISION_NOT_READY");
        verifyNoInteractions(nas);
    }

    @Test
    void zipReadsFixedRevisionAndRegistersOnlyInternalLedgerIdentity() throws Exception {
        byte[] content = "test".getBytes();
        TaskItemSnapshot item = fileItem(1, "docs/test.txt", 7L);
        stubTask(TaskType.ZIP, null, null, null, null, List.of(item));
        stubReadyFile(item, content);
        AtomicReference<byte[]> zipBytes = new AtomicReference<>();
        when(storage.writeDerivedObject(
            any(), eq("application/zip"), any(), any(), eq(null), eq("zip")
        )).thenAnswer(invocation -> {
            try (InputStream input = invocation.getArgument(3)) {
                zipBytes.set(input.readAllBytes());
            }
            return objectWrite(invocation.getArgument(0), invocation.getArgument(2));
        });
        when(zipLedger.register(any(), eq(USER_ID), any(), eq(NOW))).thenReturn(990L);

        FileTaskExecutionControl control = control(TaskType.ZIP);
        ZipTaskGenerationPort.ZipOutput output = adapter.generate(control, List.of(item));

        assertThat(output.storageObjectId()).isEqualTo(990L);
        assertThat(output.objectVersionId()).isNull();
        assertThat(output.checksum()).matches("[0-9a-f]{64}");
        verify(control, atLeastOnce()).heartbeat();
        verifyNoInteractions(changes);
        try (ZipInputStream zip = new ZipInputStream(
            new ByteArrayInputStream(zipBytes.get())
        )) {
            assertThat(zip.getNextEntry().getName()).isEqualTo("docs/test.txt");
            assertThat(zip.readAllBytes()).isEqualTo(content);
            assertThat(zip.getNextEntry()).isNull();
        }
    }

    @Test
    void zipRemovesNewDerivativeWhenLedgerRegistrationFails() {
        TaskItemSnapshot item = fileItem(1, "docs/test.txt", 7L);
        stubTask(TaskType.ZIP, null, null, null, null, List.of(item));
        stubReadyFile(item, "test".getBytes());
        AtomicReference<StorageService.ObjectWriteResult> written = new AtomicReference<>();
        when(storage.writeDerivedObject(any(), any(), any(), any(), any(), any()))
            .thenAnswer(invocation -> {
                StorageService.ObjectWriteResult result = objectWrite(
                    invocation.getArgument(0), invocation.getArgument(2)
                );
                written.set(result);
                return result;
            });
        when(zipLedger.register(any(), any(Long.class), any(), any()))
            .thenThrow(new IllegalStateException("ledger unavailable"));

        assertThatThrownBy(() -> adapter.generate(control(TaskType.ZIP), List.of(item)))
            .isInstanceOf(FileTaskExecutionException.class)
            .hasMessageContaining("ledger");
        verify(storage).removeDerivedObject(written.get());
    }

    @Test
    void cleanupMarksOnlyConfirmedMissingZipObjectsAsCleaned() {
        StorageService.ObjectWriteResult written = objectWrite(CHECKSUM, 128L);
        FileTaskZipObjectLedger.CleanupObject cleanupObject =
            new FileTaskZipObjectLedger.CleanupObject(990L, written);
        Fence fence = control(TaskType.ZIP).fence();
        when(zipLedger.claimCleanup(fence, NOW)).thenReturn(List.of(cleanupObject));
        when(storage.probeObject(
            written.provider(), written.bucket(), written.objectKey(), written.sizeBytes()
        )).thenReturn(new StorageService.ObjectProbeResult(
            true, false, true, null, null, null
        ));

        adapter.onCleanupRequired(new FileTaskCleanupPort.CleanupRequest(
            fence, FileTaskCleanupPort.CleanupReason.FAILURE, "ZIP_FAILED", "failed"
        ));

        verify(storage).removeDerivedObject(written);
        verify(zipLedger).markCleaned(cleanupObject, NOW);
    }

    @Test
    void maintenanceDeletesExpiredZipAndClosesBothLedgersOnlyAfterMissingProbe() {
        UUID artifactUuid = UUID.fromString("10000000-0000-0000-0000-000000000091");
        StorageService.ObjectWriteResult written = objectWrite(CHECKSUM, 128L);
        FileTaskZipObjectLedger.CleanupObject cleanupObject =
            new FileTaskZipObjectLedger.CleanupObject(990L, written);
        ZipTaskArtifactStore.CleanupCandidate candidate =
            new ZipTaskArtifactStore.CleanupCandidate(
                PROJECT_ID, TASK_UUID, artifactUuid, "READY", 990L, null,
                CHECKSUM, 128L, 5L, NOW.minusSeconds(1)
            );
        when(zipArtifacts.listExpiredCleanupCandidates(NOW, 100))
            .thenReturn(List.of(candidate));
        when(zipLedger.claimCleanup(990L, NOW)).thenReturn(Optional.of(cleanupObject));
        when(storage.probeObject(
            written.provider(), written.bucket(), written.objectKey(), written.sizeBytes()
        )).thenReturn(new StorageService.ObjectProbeResult(
            true, false, true, null, null, null
        ));

        int cleaned = adapter.cleanupExpired(100);

        assertThat(cleaned).isEqualTo(1);
        verify(zipArtifacts).markCleanupPending(
            PROJECT_ID, TASK_UUID, artifactUuid, 5L, NOW
        );
        verify(storage).removeDerivedObject(written);
        verify(zipLedger).markCleaned(cleanupObject, NOW);
        verify(zipArtifacts).markCleaned(
            PROJECT_ID, TASK_UUID, artifactUuid, 6L, NOW
        );
    }

    @Test
    void maintenanceDoesNotCloseArtifactWhileZipBytesRemainReadable() {
        UUID artifactUuid = UUID.fromString("10000000-0000-0000-0000-000000000091");
        StorageService.ObjectWriteResult written = objectWrite(CHECKSUM, 128L);
        FileTaskZipObjectLedger.CleanupObject cleanupObject =
            new FileTaskZipObjectLedger.CleanupObject(990L, written);
        when(zipArtifacts.listExpiredCleanupCandidates(NOW, 100)).thenReturn(List.of(
            new ZipTaskArtifactStore.CleanupCandidate(
                PROJECT_ID, TASK_UUID, artifactUuid, "CLEANUP_PENDING", 990L, null,
                CHECKSUM, 128L, 6L, NOW.minusSeconds(1)
            )
        ));
        when(zipLedger.claimCleanup(990L, NOW)).thenReturn(Optional.of(cleanupObject));
        when(storage.probeObject(any(), any(), any(), any()))
            .thenReturn(new StorageService.ObjectProbeResult(
                false, true, false, 128L, "etag", null
            ));

        assertThat(adapter.cleanupExpired(100)).isZero();

        verify(zipLedger, never()).markCleaned(any(), any());
        verify(zipArtifacts, never()).markCleaned(
            anyLong(), any(), any(), anyLong(), any()
        );
    }

    private void stubTask(
        TaskType type,
        String action,
        Long targetDirectoryId,
        String targetName,
        Long expectedTargetRowVersion,
        List<TaskItemSnapshot> items
    ) {
        TaskSnapshot task = task(type, action, targetDirectoryId, targetName,
            expectedTargetRowVersion, items.size());
        when(tasks.find(PROJECT_ID, TASK_UUID)).thenReturn(Optional.of(task));
        when(tasks.items(PROJECT_ID, TASK_UUID)).thenReturn(items);
    }

    private void stubReadyFile(TaskItemSnapshot item, byte[] bytes) {
        when(revisions.lockFile(PROJECT_ID, FILE_ID)).thenReturn(
            new FileRevisionRepository.FileState(
                PROJECT_ID, FILE_ID, REVISION_ID, item.expectedRowVersion(), "DOCUMENT", false
            )
        );
        when(revisions.findById(PROJECT_ID, FILE_ID, REVISION_ID)).thenReturn(Optional.of(
            new FileRevisionRepository.RevisionRecord(
                REVISION_ID, PROJECT_ID, FILE_ID, 1, "V1", null, "upload-1",
                "test.txt", "text/plain", bytes.length, CHECKSUM, null, "READY",
                null, null, USER_ID, NOW.minusSeconds(60), NOW.minusSeconds(30)
            )
        ));
        when(revisionContent.openRevision(PROJECT_ID, FILE_ID, REVISION_ID, CHECKSUM))
            .thenReturn(new RevisionContentAccessService.FixedContent(
                PROJECT_ID, FILE_ID, REVISION_ID, 821L, CHECKSUM,
                new StorageService.StoredResource(
                    new ByteArrayResource(bytes), "text/plain", (long) bytes.length,
                    "MINIO", "OBJECT_STORED", "OBJECT", false, null,
                    "READY", true, null
                )
            ));
    }

    private static FileTaskExecutionControl control(TaskType type) {
        FileTaskExecutionControl control = mock(FileTaskExecutionControl.class);
        when(control.fence()).thenReturn(new Fence(
            PROJECT_ID, TASK_UUID, type, "worker-1", 2L, "lease-token"
        ));
        return control;
    }

    private static TaskSnapshot task(
        TaskType type,
        String action,
        Long targetDirectoryId,
        String targetName,
        Long expectedTargetRowVersion,
        int itemCount
    ) {
        return new TaskSnapshot(
            TASK_ID, TASK_UUID, PROJECT_ID, type, "idem-1", "a".repeat(64), USER_ID,
            TaskState.RUNNING, 0L, itemCount, 4L, "worker-1", 2L, "lease-token",
            NOW.plusSeconds(30), NOW, null, null, null, null,
            type == TaskType.ZIP ? NOW.plusSeconds(3600) : null,
            NOW.minusSeconds(60), NOW.minusSeconds(30), null,
            NOW.minusSeconds(60), NOW, action, targetDirectoryId, targetName,
            expectedTargetRowVersion
        );
    }

    private static TaskItemSnapshot fileItem(int ordinal, String path, long rowVersion) {
        return new TaskItemSnapshot(
            100L + ordinal, PROJECT_ID, TASK_ID, ordinal, ResourceType.FILE,
            FILE_ID, null, REVISION_ID, CHECKSUM, 4L, path, rowVersion,
            ItemState.RUNNING, null, null, null, null, null, null, null,
            1L, NOW.minusSeconds(10), null, NOW.minusSeconds(60), NOW
        );
    }

    private static TaskItemSnapshot directoryItem(
        int ordinal,
        long directoryId,
        String path,
        long rowVersion
    ) {
        return new TaskItemSnapshot(
            100L + ordinal, PROJECT_ID, TASK_ID, ordinal, ResourceType.DIRECTORY,
            null, directoryId, null, null, null, path, rowVersion,
            ItemState.RUNNING, null, null, null, null, null, null, null,
            1L, NOW.minusSeconds(10), null, NOW.minusSeconds(60), NOW
        );
    }

    private static TaskItemSnapshot withResult(
        TaskItemSnapshot item,
        FileTaskStore.ItemResult result
    ) {
        return new TaskItemSnapshot(
            item.databaseId(), item.projectId(), item.taskDatabaseId(), item.ordinal(),
            item.resourceType(), item.sourceFileId(), item.sourceDirectoryId(),
            item.sourceRevisionId(), item.sourceChecksum(), item.sourceSizeBytes(),
            item.relativePath(), item.expectedRowVersion(), item.state(), item.errorCode(),
            item.errorMessage(), result.fileId(), result.directoryId(), result.revisionId(),
            result.storageObjectId(), result.objectVersionId(), item.rowVersion(),
            item.startedAt(), item.completedAt(), item.createdAt(), item.updatedAt()
        );
    }

    private static TaskItemSnapshot withTargetRelativePath(
        TaskItemSnapshot item,
        String targetRelativePath
    ) {
        return new TaskItemSnapshot(
            item.databaseId(), item.projectId(), item.taskDatabaseId(), item.ordinal(),
            item.resourceType(), item.sourceFileId(), item.sourceDirectoryId(),
            item.sourceRevisionId(), item.sourceChecksum(), item.sourceSizeBytes(),
            item.relativePath(), targetRelativePath, item.expectedRowVersion(), item.state(),
            item.errorCode(), item.errorMessage(), item.resultFileId(),
            item.resultDirectoryId(), item.resultRevisionId(), item.resultStorageObjectId(),
            item.resultObjectVersionId(), item.rowVersion(), item.startedAt(),
            item.completedAt(), item.createdAt(), item.updatedAt()
        );
    }

    private static LogicalDirectoryRepository.LogicalDirectoryRecord directory(
        long id,
        Long parentId,
        String path,
        String name,
        long rowVersion
    ) {
        return new LogicalDirectoryRepository.LogicalDirectoryRecord(
            id, PROJECT_ID, parentId, path, name, "", 0,
            "LOGICAL_OBJECT", false, "ACTIVE", rowVersion
        );
    }

    private static ControlledNasDtos.NasOperationResponse operation(
        String operation,
        Long fileId,
        Long directoryId
    ) {
        return new ControlledNasDtos.NasOperationResponse(
            1L, PROJECT_ID, operation, "FILE", fileId, fileId, directoryId,
            null, "SUCCEEDED", "test.txt", "target/test.txt", "test.txt",
            "ok", "trace", NOW
        );
    }

    private static ControlledNasRepository.FileRecord fileRecord() {
        return fileRecord(FILE_ID, TARGET_DIRECTORY_ID);
    }

    private static ControlledNasRepository.FileRecord fileRecord(
        long fileId,
        long directoryId
    ) {
        return new ControlledNasRepository.FileRecord(
            fileId, "asset-1", PROJECT_ID, "test.txt", "DOCUMENT", "text/plain",
            4L, "internal", "OBJECT_STORAGE", "target/test.txt", directoryId,
            CHECKSUM, null, null, "V1", "PROCESSED", 821L, 831L, CHECKSUM,
            4L, "MINIO", REVISION_ID, 8L
        );
    }

    private static StorageService.ObjectWriteResult objectWrite(
        String checksum,
        Long sizeBytes
    ) {
        return new StorageService.ObjectWriteResult(
            "MINIO", "internal", "derivatives/internal.zip", "etag", checksum,
            "application/zip", sizeBytes, "b".repeat(64), NOW
        );
    }

    private static void assertWorkerCondition(Class<?> beanType) {
        ConditionalOnProperty condition = AnnotatedElementUtils.findMergedAnnotation(
            beanType, ConditionalOnProperty.class
        );
        assertThat(condition).isNotNull();
        assertThat(condition.prefix()).isEqualTo("delivery.file-task");
        assertThat(condition.name()).containsExactly("worker-enabled");
        assertThat(condition.havingValue()).isEqualTo("true");
        assertThat(condition.matchIfMissing()).isFalse();
    }
}
