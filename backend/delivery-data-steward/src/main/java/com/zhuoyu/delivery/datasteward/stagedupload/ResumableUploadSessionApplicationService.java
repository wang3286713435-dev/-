package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.LogicalDirectoryRecord;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ResumableUploadSessionApplicationService {

    private static final long SESSION_LIFETIME_SECONDS = 24L * 60L * 60L;

    private final ResumableUploadPolicy policy;
    private final ProjectAccessApplicationService projectAccess;
    private final AuthorizationGateway authorization;
    private final LogicalDirectoryRepository directories;
    private final ResumableUploadSessionRepository repository;
    private final Clock clock;

    public ResumableUploadSessionApplicationService(
        ResumableUploadPolicy policy,
        ProjectAccessApplicationService projectAccess,
        AuthorizationGateway authorization,
        LogicalDirectoryRepository directories,
        ResumableUploadSessionRepository repository,
        Clock clock
    ) {
        this.policy = policy;
        this.projectAccess = projectAccess;
        this.authorization = authorization;
        this.directories = directories;
        this.repository = repository;
        this.clock = clock;
    }

    @Transactional
    public PreparedUploadSession prepare(PrepareCommand command) {
        return prepare(command, FileAction.UPLOAD, "CREATE_FILE");
    }

    @Transactional
    public PreparedUploadSession prepareVersion(PrepareCommand command) {
        return prepare(command, FileAction.UPLOAD_VERSION, "CREATE_REVISION");
    }

    private PreparedUploadSession prepare(
        PrepareCommand command,
        FileAction permission,
        String requiredIntent
    ) {
        requireCommand(command);
        if (!requiredIntent.equals(command.uploadIntent())) {
            throw new BusinessException(
                "UPLOAD_INTENT_INVALID", "上传操作类型与当前入口不一致", HttpStatus.BAD_REQUEST
            );
        }
        List<NormalizedEntry> entries = normalizeEntries(command.entries());
        long totalSize = totalSize(entries);
        policy.validateBatch(entries.size(), totalSize);
        projectAccess.requireAccessibleProject(command.userId(), command.projectId());
        authorization.requireAllowed(
            command.userId(), command.projectId(), permission.permissionCode(), "PROJECT"
        );
        entries.forEach(entry -> requireActiveDirectory(command.projectId(), entry.targetDirectoryId()));

        Instant now = clock.instant();
        String requestDigest = requestDigest(command, entries);
        ResumableUploadSessionRepository.PreparedSession prepared = repository.createOrFind(
            new ResumableUploadSessionRepository.CreateSession(
                UUID.randomUUID().toString(), command.projectId(), command.userId(),
                requireText(command.idempotencyKey(), "UPLOAD_IDEMPOTENCY_KEY_REQUIRED", "上传请求标识不能为空"),
                requestDigest, entries.size(), totalSize, now.plusSeconds(SESSION_LIFETIME_SECONDS),
                entries.stream().map(entry -> new ResumableUploadSessionRepository.CreateEntry(
                    entry.targetDirectoryId(), entry.requestedRelativePath(), entry.originalName(),
                    entry.contentType(), entry.sizeBytes(), entry.checksum(),
                    policy.plan(entry.sizeBytes())
                )).toList()
            )
        );
        return new PreparedUploadSession(
            prepared.id(), prepared.status(), prepared.expiresAt(), prepared.entries().stream()
                .map(entry -> new PreparedUploadEntry(
                    entry.entryId(), entry.entryOrdinal(), entry.partCount(), entry.chunkSizeBytes(),
                    entry.state()
                )).toList()
        );
    }

    private void requireActiveDirectory(Long projectId, Long directoryId) {
        if (directoryId == null || directoryId <= 0) {
            throw new BusinessException("UPLOAD_TARGET_DIRECTORY_REQUIRED", "上传目标目录不能为空", HttpStatus.BAD_REQUEST);
        }
        LogicalDirectoryRecord directory = directories.findById(projectId, directoryId)
            .orElseThrow(() -> new BusinessException(
                "UPLOAD_TARGET_DIRECTORY_NOT_FOUND", "上传目标目录不存在或不属于当前项目", HttpStatus.NOT_FOUND
            ));
        if (!"ACTIVE".equals(directory.status())) {
            throw new BusinessException(
                "UPLOAD_TARGET_DIRECTORY_UNAVAILABLE", "上传目标目录当前不可用", HttpStatus.CONFLICT
            );
        }
    }

    private List<NormalizedEntry> normalizeEntries(List<PrepareEntry> values) {
        if (values == null || values.isEmpty()) {
            throw new BusinessException("UPLOAD_ENTRIES_REQUIRED", "至少需要一个待上传文件", HttpStatus.BAD_REQUEST);
        }
        List<NormalizedEntry> entries = new ArrayList<>();
        for (PrepareEntry value : values) {
            if (value == null) {
                throw new BusinessException("UPLOAD_ENTRY_REQUIRED", "上传文件信息不能为空", HttpStatus.BAD_REQUEST);
            }
            String originalName = normalizeName(value.originalName());
            String requestedRelativePath = normalizeRelativePath(value.requestedRelativePath());
            if (requestedRelativePath != null && !requestedRelativePath.endsWith("/" + originalName)) {
                throw new BusinessException(
                    "UPLOAD_RELATIVE_PATH_INVALID", "上传相对路径与文件名不一致", HttpStatus.BAD_REQUEST
                );
            }
            entries.add(new NormalizedEntry(
                value.targetDirectoryId(), requestedRelativePath, originalName,
                blankToNull(value.contentType()), value.declaredSizeBytes(),
                normalizeChecksum(value.declaredChecksum())
            ));
        }
        return List.copyOf(entries);
    }

    private long totalSize(List<NormalizedEntry> entries) {
        try {
            long total = 0L;
            for (NormalizedEntry entry : entries) {
                policy.plan(entry.sizeBytes());
                total = Math.addExact(total, entry.sizeBytes());
            }
            return total;
        } catch (ArithmeticException exception) {
            throw new BusinessException("UPLOAD_BATCH_LIMIT_EXCEEDED",
                "上传批次总大小超出限制", HttpStatus.PAYLOAD_TOO_LARGE);
        }
    }

    private static void requireCommand(PrepareCommand command) {
        if (command == null || command.userId() == null || command.userId() <= 0
            || command.projectId() == null || command.projectId() <= 0) {
            throw new BusinessException("UPLOAD_SESSION_REQUIRED", "创建上传会话所需参数不完整", HttpStatus.BAD_REQUEST);
        }
    }

    private static String normalizeRelativePath(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().replace('\\', '/');
        if (normalized.startsWith("/") || normalized.endsWith("/") || normalized.contains("//")) {
            throw new BusinessException("UPLOAD_RELATIVE_PATH_INVALID", "上传相对路径格式不正确", HttpStatus.BAD_REQUEST);
        }
        for (String segment : normalized.split("/")) {
            if (segment.isBlank() || ".".equals(segment) || "..".equals(segment)) {
                throw new BusinessException("UPLOAD_RELATIVE_PATH_INVALID", "上传相对路径格式不正确", HttpStatus.BAD_REQUEST);
            }
        }
        return normalized;
    }

    private static String normalizeName(String value) {
        String name = requireText(value, "UPLOAD_FILE_NAME_REQUIRED", "上传文件名不能为空");
        if (name.length() > 255 || name.contains("/") || name.contains("\\") || ".".equals(name) || "..".equals(name)) {
            throw new BusinessException("UPLOAD_FILE_NAME_INVALID", "上传文件名格式不正确", HttpStatus.BAD_REQUEST);
        }
        return name;
    }

    private static String normalizeChecksum(String value) {
        String checksum = blankToNull(value);
        if (checksum == null) {
            return null;
        }
        String normalized = checksum.toLowerCase(Locale.ROOT).replaceFirst("^sha256:", "");
        if (!normalized.matches("[0-9a-f]{64}")) {
            throw new BusinessException("UPLOAD_CHECKSUM_INVALID", "上传文件校验值格式不正确", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private static String requestDigest(PrepareCommand command, List<NormalizedEntry> entries) {
        StringBuilder canonical = new StringBuilder()
            .append(command.uploadIntent()).append('|')
            .append(command.targetFileId()).append('|')
            .append(command.expectedTargetFileRowVersion()).append('\n');
        for (NormalizedEntry entry : entries) {
            canonical.append(entry.targetDirectoryId()).append('|')
                .append(entry.requestedRelativePath()).append('|')
                .append(entry.originalName()).append('|')
                .append(entry.contentType()).append('|')
                .append(entry.sizeBytes()).append('|')
                .append(entry.checksum()).append('\n');
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", exception);
        }
    }

    private static String requireText(String value, String code, String message) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(code, message, HttpStatus.BAD_REQUEST);
        }
        return value.trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public record PrepareCommand(
        Long userId,
        Long projectId,
        String idempotencyKey,
        List<PrepareEntry> entries,
        String uploadIntent,
        Long targetFileId,
        Long expectedTargetFileRowVersion
    ) {
        public PrepareCommand(Long userId, Long projectId, String idempotencyKey, List<PrepareEntry> entries) {
            this(userId, projectId, idempotencyKey, entries, "CREATE_FILE", null, null);
        }
    }

    public record PrepareEntry(
        Long targetDirectoryId,
        String requestedRelativePath,
        String originalName,
        String contentType,
        long declaredSizeBytes,
        String declaredChecksum
    ) {
    }

    public record PreparedUploadSession(
        String id,
        String status,
        Instant expiresAt,
        List<PreparedUploadEntry> entries
    ) {
    }

    public record PreparedUploadEntry(
        Long entryId,
        int entryOrdinal,
        int partCount,
        long chunkSizeBytes,
        String state
    ) {
    }

    private record NormalizedEntry(
        Long targetDirectoryId,
        String requestedRelativePath,
        String originalName,
        String contentType,
        long sizeBytes,
        String checksum
    ) {
    }
}
