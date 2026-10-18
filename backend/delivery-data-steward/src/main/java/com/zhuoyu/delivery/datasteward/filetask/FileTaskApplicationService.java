package com.zhuoyu.delivery.datasteward.filetask;

import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.CreateTask;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskItemInput;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskItemSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskType;
import com.zhuoyu.delivery.datasteward.filetask.ZipTaskArtifactStore.DownloadGrant;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;

@Service
public class FileTaskApplicationService {

    static final Duration DOWNLOAD_TICKET_TTL = Duration.ofMinutes(5);
    private static final int DOWNLOAD_TICKET_BYTES = 32;

    private final FileTaskStore tasks;
    private final ZipTaskArtifactStore artifacts;
    private final Clock clock;
    private final Supplier<UUID> taskIds;
    private final TicketTokenGenerator ticketTokens;

    @Autowired
    public FileTaskApplicationService(
        FileTaskStore tasks,
        ZipTaskArtifactStore artifacts
    ) {
        this(
            tasks,
            artifacts,
            Clock.systemUTC(),
            UUID::randomUUID,
            secureTicketGenerator()
        );
    }

    FileTaskApplicationService(
        FileTaskStore tasks,
        ZipTaskArtifactStore artifacts,
        Clock clock,
        Supplier<UUID> taskIds,
        TicketTokenGenerator ticketTokens
    ) {
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.taskIds = Objects.requireNonNull(taskIds, "taskIds");
        this.ticketTokens = Objects.requireNonNull(ticketTokens, "ticketTokens");
    }

    public TaskView createDirectoryCopy(CreateTaskCommand command) {
        return create(TaskType.DIRECTORY_COPY, command);
    }

    public TaskView createZip(CreateTaskCommand command) {
        return create(TaskType.ZIP, command);
    }

    public TaskView createBatch(CreateTaskCommand command) {
        return create(TaskType.BATCH, command);
    }

    public Optional<TaskView> find(long projectId, UUID taskUuid) {
        return tasks.find(projectId, taskUuid).map(this::view);
    }

    public TaskView read(long projectId, UUID taskUuid) {
        return find(projectId, taskUuid).orElseThrow(FileTaskApplicationService::notFound);
    }

    public TaskView cancel(long projectId, UUID taskUuid, long expectedRowVersion) {
        TaskSnapshot current = tasks.find(projectId, taskUuid)
            .orElseThrow(FileTaskApplicationService::notFound);
        Instant now = clock.instant();
        try {
            tasks.cancel(projectId, taskUuid, expectedRowVersion, now);
        } catch (BusinessException exception) {
            if ("FILE_TASK_VERSION_CONFLICT".equals(exception.getCode())) {
                throw taskStateInvalid();
            }
            throw exception;
        }
        if (current.taskType() == TaskType.ZIP) {
            artifacts.revokeDownloadTickets(projectId, taskUuid, now);
        }
        return read(projectId, taskUuid);
    }

    public IssuedDownloadTicket issueZipDownloadTicket(
        long projectId,
        UUID taskUuid,
        long issuedTo
    ) {
        Instant now = clock.instant();
        DownloadGrant artifact = artifacts.findReadyArtifact(projectId, taskUuid, now)
            .orElseThrow(FileTaskApplicationService::artifactNotReady);
        return issueZipDownloadTicket(projectId, taskUuid, artifact, issuedTo, now);
    }

    public IssuedDownloadTicket issueZipDownloadTicket(
        long projectId,
        UUID taskUuid,
        UUID artifactUuid,
        long issuedTo
    ) {
        Instant now = clock.instant();
        DownloadGrant artifact = artifacts.findReadyArtifact(
            projectId, taskUuid, artifactUuid, now
        ).orElseThrow(FileTaskApplicationService::artifactNotReady);
        return issueZipDownloadTicket(projectId, taskUuid, artifact, issuedTo, now);
    }

    private IssuedDownloadTicket issueZipDownloadTicket(
        long projectId,
        UUID taskUuid,
        DownloadGrant artifact,
        long issuedTo,
        Instant now
    ) {
        String token = ticketTokens.generate(DOWNLOAD_TICKET_BYTES);
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("Ticket token generator returned no token");
        }
        Instant expiresAt = now.plus(DOWNLOAD_TICKET_TTL);
        artifacts.issueDownloadTicket(
            projectId,
            taskUuid,
            artifact.artifactUuid(),
            ticketDigest(token),
            issuedTo,
            now,
            expiresAt
        );
        return new IssuedDownloadTicket(token, expiresAt, artifact);
    }

    public Optional<DownloadGrant> consumeZipDownloadTicket(String token, long issuedTo) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        return artifacts.consumeDownloadTicket(ticketDigest(token), issuedTo, clock.instant());
    }

    private TaskView create(TaskType taskType, CreateTaskCommand command) {
        Objects.requireNonNull(command, "command");
        Instant now = clock.instant();
        String actionCode = command.actionCode();
        Long targetDirectoryId = command.targetDirectoryId();
        String targetName = command.targetName();
        Long expectedTargetRowVersion = command.expectedTargetRowVersion();
        if (taskType == TaskType.DIRECTORY_COPY && actionCode == null) {
            actionCode = "COPY";
            targetDirectoryId = 1L;
            targetName = "copy";
            expectedTargetRowVersion = 0L;
        } else if (taskType == TaskType.BATCH && actionCode == null) {
            actionCode = "TRASH";
        }
        CreateTaskCommand effective = new CreateTaskCommand(
            command.projectId(), command.idempotencyKey(), command.requestedBy(),
            command.items(), actionCode, targetDirectoryId, targetName,
            expectedTargetRowVersion
        );
        CreateTask request = new CreateTask(
            taskIds.get(),
            command.projectId(),
            taskType,
            command.idempotencyKey(),
            requestHash(taskType, effective),
            command.requestedBy(),
            now,
            taskType == TaskType.ZIP ? now.plus(FileTaskStore.ZIP_RETENTION) : null,
            command.items(),
            effective.actionCode(),
            effective.targetDirectoryId(),
            effective.targetName(),
            effective.expectedTargetRowVersion()
        );
        TaskSnapshot task = tasks.createOrFind(request);
        return view(task);
    }

    private TaskView view(TaskSnapshot task) {
        return new TaskView(task, tasks.items(task.projectId(), task.taskUuid()));
    }

    private static String requestHash(TaskType taskType, CreateTaskCommand command) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                writeText(output, taskType.name());
                writeText(output, command.actionCode());
                writeLong(output, command.targetDirectoryId());
                writeText(output, command.targetName());
                writeLong(output, command.expectedTargetRowVersion());
                List<TaskItemInput> ordered = command.items().stream()
                    .sorted(Comparator.comparingInt(TaskItemInput::ordinal))
                    .toList();
                output.writeInt(ordered.size());
                for (TaskItemInput item : ordered) {
                    output.writeInt(item.ordinal());
                    writeText(output, item.resourceType().name());
                    writeLong(output, item.sourceFileId());
                    writeLong(output, item.sourceDirectoryId());
                    writeLong(output, item.sourceRevisionId());
                    writeText(output, item.sourceChecksum());
                    writeLong(output, item.sourceSizeBytes());
                    writeText(output, item.relativePath());
                    writeText(output, item.targetRelativePath());
                    output.writeLong(item.expectedRowVersion());
                }
            }
            return HexFormat.of().formatHex(sha256(bytes.toByteArray()));
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to hash file task request", exception);
        }
    }

    private static void writeLong(DataOutputStream output, Long value) throws IOException {
        output.writeBoolean(value != null);
        if (value != null) {
            output.writeLong(value);
        }
    }

    private static void writeText(DataOutputStream output, String value) throws IOException {
        output.writeBoolean(value != null);
        if (value != null) {
            output.writeUTF(value);
        }
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String ticketDigest(String token) {
        return HexFormat.of().formatHex(sha256(token.getBytes(StandardCharsets.UTF_8)));
    }

    private static TicketTokenGenerator secureTicketGenerator() {
        SecureRandom random = new SecureRandom();
        return byteCount -> {
            byte[] bytes = new byte[byteCount];
            random.nextBytes(bytes);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        };
    }

    private static BusinessException notFound() {
        return new BusinessException(
            "FILE_TASK_NOT_FOUND",
            "The file task does not exist or is outside the current project.",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException artifactNotReady() {
        return new BusinessException(
            "FILE_ZIP_NOT_READY",
            "The ZIP artifact is unavailable or has expired.",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException taskStateInvalid() {
        return new BusinessException(
            "FILE_TASK_STATE_INVALID",
            "The file task state changed before this operation could be applied.",
            HttpStatus.CONFLICT
        );
    }

    public record CreateTaskCommand(
        long projectId,
        String idempotencyKey,
        long requestedBy,
        List<TaskItemInput> items,
        String actionCode,
        Long targetDirectoryId,
        String targetName,
        Long expectedTargetRowVersion
    ) {

        public CreateTaskCommand(
            long projectId,
            String idempotencyKey,
            long requestedBy,
            List<TaskItemInput> items
        ) {
            this(projectId, idempotencyKey, requestedBy, items, null, null, null, null);
        }

        public CreateTaskCommand {
            items = List.copyOf(Objects.requireNonNull(items, "items"));
        }
    }

    public record TaskView(TaskSnapshot task, List<TaskItemSnapshot> items) {

        public TaskView {
            Objects.requireNonNull(task, "task");
            items = List.copyOf(Objects.requireNonNull(items, "items"));
        }
    }

    public record IssuedDownloadTicket(
        String token,
        Instant expiresAt,
        DownloadGrant artifact
    ) {
    }

    @FunctionalInterface
    interface TicketTokenGenerator {
        String generate(int byteCount);
    }
}
