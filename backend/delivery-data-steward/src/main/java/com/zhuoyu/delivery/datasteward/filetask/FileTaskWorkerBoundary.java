package com.zhuoyu.delivery.datasteward.filetask;

import com.zhuoyu.delivery.datasteward.maintenance.FileWork;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;

import com.zhuoyu.delivery.datasteward.filetask.FileTaskCleanupPort.CleanupReason;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskItemSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskLease;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskResult;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskState;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskType;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(
    prefix = "delivery.file-task",
    name = "worker-enabled",
    havingValue = "true",
    matchIfMissing = false
)
@FileWork(FileWorkGate.Kind.FILE_TASK)
public class FileTaskWorkerBoundary {

    private static final Duration DEFAULT_LEASE_DURATION = Duration.ofSeconds(30);
    private static final Duration ATOMIC_DIRECTORY_COPY_LEASE_DURATION =
        Duration.ofMinutes(30);
    private static final String ITEMS_FAILED_CODE = "FILE_TASK_ITEMS_FAILED";
    private static final String ITEMS_FAILED_MESSAGE =
        "One or more file task items failed.";

    private final FileTaskStore tasks;
    private final ZipTaskArtifactStore artifacts;
    private final DirectoryCopyTaskPort directoryCopies;
    private final ZipTaskGenerationPort zipGeneration;
    private final BatchTaskItemPort batches;
    private final FileTaskCleanupPort cleanup;
    private final TransactionOperations directoryCopyTransactions;
    private final Clock clock;
    private final Duration leaseDuration;
    private final Supplier<String> leaseTokens;

    @Autowired
    public FileTaskWorkerBoundary(
        FileTaskStore tasks,
        ZipTaskArtifactStore artifacts,
        DirectoryCopyTaskPort directoryCopies,
        ZipTaskGenerationPort zipGeneration,
        BatchTaskItemPort batches,
        FileTaskCleanupPort cleanup,
        PlatformTransactionManager transactionManager
    ) {
        this(
            tasks,
            artifacts,
            directoryCopies,
            zipGeneration,
            batches,
            cleanup,
            new TransactionTemplate(transactionManager),
            Clock.systemUTC(),
            DEFAULT_LEASE_DURATION,
            secureLeaseTokenSupplier()
        );
    }

    FileTaskWorkerBoundary(
        FileTaskStore tasks,
        ZipTaskArtifactStore artifacts,
        DirectoryCopyTaskPort directoryCopies,
        ZipTaskGenerationPort zipGeneration,
        BatchTaskItemPort batches,
        FileTaskCleanupPort cleanup,
        TransactionOperations directoryCopyTransactions,
        Clock clock,
        Duration leaseDuration,
        Supplier<String> leaseTokens
    ) {
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
        this.directoryCopies = Objects.requireNonNull(directoryCopies, "directoryCopies");
        this.zipGeneration = Objects.requireNonNull(zipGeneration, "zipGeneration");
        this.batches = Objects.requireNonNull(batches, "batches");
        this.cleanup = Objects.requireNonNull(cleanup, "cleanup");
        this.directoryCopyTransactions = Objects.requireNonNull(
            directoryCopyTransactions, "directoryCopyTransactions"
        );
        this.clock = Objects.requireNonNull(clock, "clock");
        this.leaseDuration = Objects.requireNonNull(leaseDuration, "leaseDuration");
        if (leaseDuration.isZero() || leaseDuration.isNegative()) {
            throw new IllegalArgumentException("leaseDuration must be positive");
        }
        this.leaseTokens = Objects.requireNonNull(leaseTokens, "leaseTokens");
    }

    private OfficePreviewTaskPort officePreviews;

    @Autowired
    public void configureOfficePreview(org.springframework.beans.factory.ObjectProvider<OfficePreviewTaskPort> previews) {
        this.officePreviews = previews.getIfAvailable();
    }

    public Optional<RunResult> runNextOfficePreview(String leaseOwner) {
        return officePreviews == null ? Optional.empty()
            : runNextItems(TaskType.OFFICE_PREVIEW, leaseOwner, officePreviews::convert, false);
    }

    public Optional<RunResult> runNextBatch(String leaseOwner) {
        return runNextItems(TaskType.BATCH, leaseOwner, batches::execute, false);
    }

    public Optional<RunResult> runNextDirectoryCopy(String leaseOwner) {
        return runNextItems(
            TaskType.DIRECTORY_COPY, leaseOwner, directoryCopies::copy, true
        );
    }

    public Optional<RunResult> runNextZip(String leaseOwner) {
        Instant now = clock.instant();
        Optional<TaskLease> claimed = claim(TaskType.ZIP, leaseOwner, now);
        if (claimed.isEmpty()) {
            return Optional.empty();
        }
        TaskLease lease = claimed.get();
        ExecutionControl control = new ExecutionControl(lease);
        TaskSnapshot task = tasks.find(lease.projectId(), lease.taskUuid())
            .filter(snapshot -> snapshot.taskType() == TaskType.ZIP)
            .orElseThrow(() -> new IllegalStateException("Claimed ZIP task is unavailable"));
        if (task.expiresAt() == null || !task.expiresAt().isAfter(now)) {
            throw new IllegalStateException("Claimed ZIP task has no active expiry");
        }
        List<TaskItemSnapshot> items = tasks.items(lease.projectId(), lease.taskUuid());
        for (TaskItemSnapshot item : items) {
            control.heartbeat();
            tasks.startItem(control.lease(), item.ordinal(), now);
        }
        try {
            ZipTaskGenerationPort.ZipOutput output = Objects.requireNonNull(
                zipGeneration.generate(control, List.copyOf(items)), "ZIP output"
            );
            control.heartbeat();
            artifacts.registerReadyArtifact(
                control.lease(),
                new ZipTaskArtifactStore.ArtifactInput(
                    output.artifactUuid(),
                    output.storageObjectId(),
                    output.objectVersionId(),
                    output.checksum(),
                    output.sizeBytes(),
                    now,
                    task.expiresAt()
                )
            );
            FileTaskStore.ItemResult emptyResult = new FileTaskStore.ItemResult(
                null, null, null, null, null
            );
            int completed = 0;
            for (TaskItemSnapshot item : items) {
                tasks.succeedItem(control.lease(), item.ordinal(), emptyResult, now);
                tasks.updateProgress(control.lease(), ++completed, items.size(), now);
            }
            tasks.succeed(
                control.lease(),
                new TaskResult(output.storageObjectId(), output.objectVersionId()),
                now
            );
            return Optional.of(new RunResult(
                lease.taskUuid(), TaskType.ZIP, TaskState.SUCCEEDED, items.size(), 0
            ));
        } catch (FileTaskCancelledException cancelled) {
            cleanup.onCleanupRequired(new FileTaskCleanupPort.CleanupRequest(
                control.fence(), CleanupReason.CANCELLED, null, null
            ));
            return Optional.of(new RunResult(
                lease.taskUuid(), TaskType.ZIP, TaskState.CANCELLED, 0, 0
            ));
        } catch (FileTaskExecutionException failure) {
            return failZip(control, items, failure.errorCode(), failure.getMessage(), now);
        } catch (BusinessException failure) {
            return handleLeaseLoss(control, TaskType.ZIP, 0, 0, failure);
        } catch (RuntimeException failure) {
            return failZip(
                control,
                items,
                "FILE_TASK_EXECUTION_FAILED",
                "Unexpected execution failure: " + failure.getClass().getSimpleName(),
                now
            );
        }
    }

    public MaintenanceResult runMaintenance(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        Instant now = clock.instant();
        MaintenanceResult result = new MaintenanceResult(
            tasks.recoverStaleLeases(now, safeLimit),
            tasks.expireDueTasks(now, safeLimit),
            artifacts.expireDownloadTickets(now, safeLimit),
            0
        );
        return new MaintenanceResult(
            result.recoveredLeases(), result.expiredTasks(),
            result.expiredDownloadTickets(), cleanup.cleanupExpired(safeLimit)
        );
    }

    private Optional<RunResult> runNextItems(
        TaskType taskType,
        String leaseOwner,
        ItemExecutor executor,
        boolean atomic
    ) {
        Instant now = clock.instant();
        Optional<TaskLease> claimed = claim(taskType, leaseOwner, now);
        if (claimed.isEmpty()) {
            return Optional.empty();
        }
        TaskLease lease = claimed.get();
        if (!atomic) {
            return runClaimedItems(taskType, lease, executor, false);
        }
        try {
            return directoryCopyTransactions.execute(
                status -> runClaimedItems(taskType, lease, executor, true)
            );
        } catch (AtomicDirectoryCopyFailure failure) {
            return failAtomicDirectoryCopy(
                lease, failure.errorCode(), failure.errorMessage()
            );
        }
    }

    private Optional<RunResult> runClaimedItems(
        TaskType taskType,
        TaskLease lease,
        ItemExecutor executor,
        boolean failFast
    ) {
        Instant now = clock.instant();
        ExecutionControl control = new ExecutionControl(lease);
        List<TaskItemSnapshot> items = tasks.items(lease.projectId(), lease.taskUuid());
        int succeeded = (int) items.stream()
            .filter(item -> item.state() == FileTaskStore.ItemState.SUCCEEDED)
            .count();
        int failed = (int) items.stream()
            .filter(item -> item.state() == FileTaskStore.ItemState.FAILED)
            .count();
        try {
            for (TaskItemSnapshot item : items) {
                if (item.state() == FileTaskStore.ItemState.SUCCEEDED
                    || item.state() == FileTaskStore.ItemState.FAILED) {
                    continue;
                }
                if (item.state() == FileTaskStore.ItemState.CANCELLED) {
                    throw new FileTaskCancelledException();
                }
                control.heartbeat();
                if (item.state() == FileTaskStore.ItemState.PENDING) {
                    tasks.startItem(control.lease(), item.ordinal(), now);
                }
                FileTaskItemOutcome outcome;
                try {
                    outcome = Objects.requireNonNull(
                        executor.execute(control, item), "item outcome"
                    );
                } catch (FileTaskCancelledException cancelled) {
                    throw cancelled;
                } catch (FileTaskExecutionException failure) {
                    outcome = FileTaskItemOutcome.failed(
                        failure.errorCode(), failure.getMessage()
                    );
                } catch (RuntimeException failure) {
                    outcome = FileTaskItemOutcome.failed(
                        "FILE_TASK_EXECUTION_FAILED",
                        "Unexpected execution failure: " + failure.getClass().getSimpleName()
                    );
                }
                control.heartbeat();
                if (outcome.succeeded()) {
                    tasks.succeedItem(control.lease(), item.ordinal(), outcome.result(), now);
                    succeeded++;
                } else {
                    if (failFast) {
                        throw new AtomicDirectoryCopyFailure(
                            outcome.errorCode(), outcome.errorMessage()
                        );
                    }
                    tasks.failItem(
                        control.lease(),
                        item.ordinal(),
                        outcome.errorCode(),
                        outcome.errorMessage(),
                        now
                    );
                    failed++;
                }
                tasks.updateProgress(control.lease(), succeeded + failed, items.size(), now);
            }
        } catch (FileTaskCancelledException cancelled) {
            cleanup.onCleanupRequired(new FileTaskCleanupPort.CleanupRequest(
                control.fence(), CleanupReason.CANCELLED, null, null
            ));
            return Optional.of(new RunResult(
                lease.taskUuid(), taskType, TaskState.CANCELLED, succeeded, failed
            ));
        } catch (BusinessException failure) {
            return handleLeaseLoss(control, taskType, succeeded, failed, failure);
        }
        try {
            if (failed == 0) {
                tasks.succeed(control.lease(), new TaskResult(null, null), now);
                return Optional.of(new RunResult(
                    lease.taskUuid(), taskType, TaskState.SUCCEEDED, succeeded, 0
                ));
            }
            tasks.fail(control.lease(), ITEMS_FAILED_CODE, ITEMS_FAILED_MESSAGE, now);
        } catch (BusinessException failure) {
            return handleLeaseLoss(control, taskType, succeeded, failed, failure);
        }
        cleanup.onCleanupRequired(new FileTaskCleanupPort.CleanupRequest(
            control.fence(),
            CleanupReason.FAILURE,
            ITEMS_FAILED_CODE,
            ITEMS_FAILED_MESSAGE
        ));
        return Optional.of(new RunResult(
            lease.taskUuid(), taskType, TaskState.FAILED, succeeded, failed
        ));
    }

    private Optional<RunResult> failAtomicDirectoryCopy(
        TaskLease lease,
        String errorCode,
        String errorMessage
    ) {
        Instant now = clock.instant();
        List<TaskItemSnapshot> items = tasks.items(lease.projectId(), lease.taskUuid());
        int failed = 0;
        for (TaskItemSnapshot item : items) {
            if (item.state() == FileTaskStore.ItemState.SUCCEEDED
                || item.state() == FileTaskStore.ItemState.FAILED
                || item.state() == FileTaskStore.ItemState.CANCELLED) {
                continue;
            }
            tasks.failItem(
                lease, item.ordinal(), errorCode, errorMessage, now
            );
            tasks.updateProgress(lease, ++failed, items.size(), now);
        }
        tasks.fail(lease, errorCode, errorMessage, now);
        cleanup.onCleanupRequired(new FileTaskCleanupPort.CleanupRequest(
            new FileTaskExecutionControl.Fence(
                lease.projectId(), lease.taskUuid(), lease.taskType(),
                lease.leaseOwner(), lease.leaseEpoch(), lease.leaseToken()
            ),
            CleanupReason.FAILURE,
            errorCode,
            errorMessage
        ));
        return Optional.of(new RunResult(
            lease.taskUuid(), TaskType.DIRECTORY_COPY, TaskState.FAILED, 0, failed
        ));
    }

    private Optional<RunResult> handleLeaseLoss(
        ExecutionControl control,
        TaskType taskType,
        int succeeded,
        int failed,
        BusinessException failure
    ) {
        if (!"FILE_TASK_STALE_LEASE".equals(failure.getCode())) {
            throw failure;
        }
        boolean cancelled = tasks.find(
            control.lease().projectId(), control.lease().taskUuid()
        ).map(task -> task.state() == TaskState.CANCELLED).orElse(false);
        TaskState observedState = cancelled ? TaskState.CANCELLED : TaskState.RUNNING;
        CleanupReason reason = cancelled
            ? CleanupReason.CANCELLED
            : CleanupReason.LEASE_LOST;
        cleanup.onCleanupRequired(new FileTaskCleanupPort.CleanupRequest(
            control.fence(), reason, failure.getCode(), failure.getMessage()
        ));
        return Optional.of(new RunResult(
            control.lease().taskUuid(), taskType, observedState, succeeded, failed
        ));
    }

    private Optional<TaskLease> claim(TaskType taskType, String leaseOwner, Instant now) {
        Duration duration = leaseDuration(taskType);
        return tasks.claimNext(
            taskType,
            leaseOwner,
            leaseTokens.get(),
            now,
            now.plus(duration)
        );
    }

    private Duration leaseDuration(TaskType taskType) {
        if (taskType == TaskType.DIRECTORY_COPY
            && leaseDuration.compareTo(ATOMIC_DIRECTORY_COPY_LEASE_DURATION) < 0) {
            return ATOMIC_DIRECTORY_COPY_LEASE_DURATION;
        }
        return leaseDuration;
    }

    private Optional<RunResult> failZip(
        ExecutionControl control,
        List<TaskItemSnapshot> items,
        String errorCode,
        String errorMessage,
        Instant now
    ) {
        try {
            int failed = 0;
            for (TaskItemSnapshot item : items) {
                tasks.failItem(
                    control.lease(), item.ordinal(), errorCode, errorMessage, now
                );
                tasks.updateProgress(control.lease(), ++failed, items.size(), now);
            }
            tasks.fail(control.lease(), errorCode, errorMessage, now);
            cleanup.onCleanupRequired(new FileTaskCleanupPort.CleanupRequest(
                control.fence(), CleanupReason.FAILURE, errorCode, errorMessage
            ));
            return Optional.of(new RunResult(
                control.lease().taskUuid(), TaskType.ZIP, TaskState.FAILED, 0, failed
            ));
        } catch (BusinessException failure) {
            return handleLeaseLoss(control, TaskType.ZIP, 0, 0, failure);
        }
    }

    private static Supplier<String> secureLeaseTokenSupplier() {
        SecureRandom random = new SecureRandom();
        return () -> {
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            try {
                return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes)
                );
            } catch (NoSuchAlgorithmException exception) {
                throw new IllegalStateException("SHA-256 is unavailable", exception);
            }
        };
    }

    public record RunResult(
        java.util.UUID taskUuid,
        TaskType taskType,
        TaskState state,
        int succeededItems,
        int failedItems
    ) {
    }

    public record MaintenanceResult(
        int recoveredLeases,
        int expiredTasks,
        int expiredDownloadTickets,
        int cleanedZipArtifacts
    ) {
    }

    @FunctionalInterface
    private interface ItemExecutor {
        FileTaskItemOutcome execute(
            FileTaskExecutionControl control,
            TaskItemSnapshot item
        );
    }

    private final class ExecutionControl implements FileTaskExecutionControl {

        private TaskLease lease;

        private ExecutionControl(TaskLease lease) {
            this.lease = lease;
        }

        private TaskLease lease() {
            return lease;
        }

        @Override
        public Fence fence() {
            return new Fence(
                lease.projectId(),
                lease.taskUuid(),
                lease.taskType(),
                lease.leaseOwner(),
                lease.leaseEpoch(),
                lease.leaseToken()
            );
        }

        @Override
        public void heartbeat() {
            Instant now = clock.instant();
            lease = tasks.heartbeat(lease, now, now.plus(leaseDuration(lease.taskType())));
        }

        @Override
        public void recordAppliedEffect(int ordinal, FileTaskStore.ItemResult result) {
            tasks.recordAppliedEffect(lease, ordinal, result, clock.instant());
        }

        @Override
        public boolean cancellationRequested() {
            return tasks.find(lease.projectId(), lease.taskUuid())
                .map(task -> task.state() == TaskState.CANCELLED)
                .orElse(true);
        }

        @Override
        public void throwIfCancellationRequested() {
            if (cancellationRequested()) {
                throw new FileTaskCancelledException();
            }
        }
    }

    private static final class FileTaskCancelledException extends RuntimeException {
    }

    private static final class AtomicDirectoryCopyFailure extends RuntimeException {

        private final String errorCode;
        private final String errorMessage;

        private AtomicDirectoryCopyFailure(String errorCode, String errorMessage) {
            this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
            this.errorMessage = Objects.requireNonNull(errorMessage, "errorMessage");
        }

        private String errorCode() {
            return errorCode;
        }

        private String errorMessage() {
            return errorMessage;
        }
    }
}
