package com.zhuoyu.delivery.datasteward.revision;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FileRevisionApplicationService {

    private final FileRevisionRepository revisions;
    private final RevisionObjectBindingService objectBindings;

    public FileRevisionApplicationService(
        FileRevisionRepository revisions,
        RevisionObjectBindingService objectBindings
    ) {
        this.revisions = revisions;
        this.objectBindings = objectBindings;
    }

    @Transactional(readOnly = true)
    public List<FileRevisionRepository.RevisionRecord> listRevisions(Long projectId, Long fileId) {
        return revisions.listByFile(projectId, fileId);
    }

    @Transactional
    public FileRevisionRepository.RevisionRecord finalizeRevision(FinalizeRevisionCommand command) {
        return finalizeRevision(command, "UPLOAD_SOURCE");
    }

    @Transactional
    FileRevisionRepository.RevisionRecord finalizeObjectifiedRevision(
        FinalizeRevisionCommand command
    ) {
        return finalizeRevision(command, "OBJECTIFICATION_PROVEN");
    }

    private FileRevisionRepository.RevisionRecord finalizeRevision(
        FinalizeRevisionCommand command,
        String bindingType
    ) {
        validate(command, "OBJECTIFICATION_PROVEN".equals(bindingType));
        FileRevisionRepository.RevisionRecord existing = revisions
            .findBySourceUploadSession(command.sourceUploadSessionId())
            .orElse(null);
        if (existing != null) {
            return requireSameFinalize(existing, command, "OBJECTIFICATION_PROVEN".equals(bindingType));
        }

        FileRevisionRepository.FileState file = revisions.lockFile(command.projectId(), command.fileId());
        if (file == null) {
            throw new BusinessException("DATA_FILE_NOT_FOUND", "文件资源不存在", HttpStatus.NOT_FOUND);
        }

        existing = revisions.findBySourceUploadSession(command.sourceUploadSessionId()).orElse(null);
        if (existing != null) {
            return requireSameFinalize(existing, command, "OBJECTIFICATION_PROVEN".equals(bindingType));
        }

        int revisionNo = revisions.nextRevisionNo(command.projectId(), command.fileId());
        String initialStatus = normalizeInitialStatus(command.initialStatus());
        Long revisionId = revisions.insert(new FileRevisionRepository.CreateRevision(
            command.projectId(),
            command.fileId(),
            revisionNo,
            "V" + revisionNo,
            file.currentRevisionId(),
            command.sourceUploadSessionId().trim(),
            command.originalName().trim(),
            blankToNull(command.mimeType()),
            command.sizeBytes(),
            command.checksum().trim(),
            blankToNull(command.remark()),
            initialStatus,
            command.uploadedBy(),
            command.uploadedAt() == null ? Instant.now() : command.uploadedAt()
        ));

        objectBindings.bindCurrent(
            command.projectId(), command.fileId(), revisionId, command.objectVersionId(),
            command.checksum(), bindingType, command.uploadedBy());
        FileRevisionRepository.RevisionRecord created = revisions
            .findById(command.projectId(), command.fileId(), revisionId)
            .orElseThrow(() -> new IllegalStateException("Created revision cannot be reloaded"));
        if ("READY".equals(initialStatus)) {
            advanceCurrentIfNewer(created, command.uploadedBy());
        }
        return created;
    }

    @Transactional
    public FileRevisionRepository.RevisionRecord markReady(
        Long projectId,
        Long fileId,
        Long revisionId,
        Long operatorId
    ) {
        FileRevisionRepository.FileState file = revisions.lockFile(projectId, fileId);
        if (file == null) {
            throw new BusinessException("DATA_FILE_NOT_FOUND", "文件资源不存在", HttpStatus.NOT_FOUND);
        }
        FileRevisionRepository.RevisionRecord revision = requireRevision(projectId, fileId, revisionId);
        revisions.markReady(projectId, fileId, revisionId);
        FileRevisionRepository.RevisionRecord ready = requireRevision(projectId, fileId, revisionId);
        advanceCurrentIfNewer(ready, operatorId);
        return ready;
    }

    @Transactional
    public FileRevisionRepository.RevisionRecord markFailed(
        Long projectId,
        Long fileId,
        Long revisionId,
        String failureCode,
        String failureMessage
    ) {
        revisions.lockFile(projectId, fileId);
        requireRevision(projectId, fileId, revisionId);
        revisions.markFailed(projectId, fileId, revisionId,
            requireText(failureCode, "REVISION_FAILURE_CODE_REQUIRED", "失败代码不能为空"),
            requireText(failureMessage, "REVISION_FAILURE_MESSAGE_REQUIRED", "失败原因不能为空"));
        return requireRevision(projectId, fileId, revisionId);
    }

    @Transactional
    public void appendNote(Long projectId, Long fileId, Long revisionId, String note, Long userId) {
        requireRevision(projectId, fileId, revisionId);
        revisions.appendNote(projectId, revisionId,
            requireText(note, "REVISION_NOTE_REQUIRED", "补充说明不能为空"), userId);
    }

    public FileRevisionRepository.RevisionRecord requireRevision(Long projectId, Long fileId, Long revisionId) {
        return revisions.findById(projectId, fileId, revisionId)
            .orElseThrow(() -> new BusinessException("FILE_REVISION_NOT_FOUND", "文件业务版本不存在", HttpStatus.NOT_FOUND));
    }

    public void requireReadableRevision(Long projectId, Long fileId, Long revisionId) {
        requireRevision(projectId, fileId, revisionId);
        revisions.lockReadableObjectVersion(projectId, fileId, revisionId)
            .orElseThrow(() -> new BusinessException(
                "FILE_REVISION_NOT_READABLE", "文件版本当前不可读取", HttpStatus.CONFLICT
            ));
    }

    @Transactional
    public FileRevisionRepository.RevisionRecord switchCurrentRevision(
        Long projectId,
        Long fileId,
        Long revisionId,
        Long expectedFileRowVersion,
        Long operatorId
    ) {
        requirePositive(projectId, "REVISION_PROJECT_REQUIRED", "项目不能为空");
        requirePositive(fileId, "REVISION_FILE_REQUIRED", "文件不能为空");
        requirePositive(revisionId, "REVISION_ID_REQUIRED", "业务版本不能为空");
        requirePositive(operatorId, "REVISION_OPERATOR_REQUIRED", "操作人不能为空");
        if (expectedFileRowVersion == null || expectedFileRowVersion < 0) {
            throw new BusinessException("FILE_REVISION_ROW_VERSION_REQUIRED",
                "文件并发版本不能为空", HttpStatus.BAD_REQUEST);
        }

        FileRevisionRepository.FileState file = revisions.lockFile(projectId, fileId);
        if (file == null) {
            throw new BusinessException("DATA_FILE_NOT_FOUND", "文件资源不存在", HttpStatus.NOT_FOUND);
        }
        if (file.fileKind() == null
            || "MODEL".equalsIgnoreCase(file.fileKind())
            || file.modelManaged()) {
            throw new BusinessException("FILE_REVISION_MODEL_SWITCH_UNSUPPORTED",
                "模型文件必须使用模型版本发布流程", HttpStatus.CONFLICT);
        }
        if (!Objects.equals(file.rowVersion(), expectedFileRowVersion)) {
            throw staleFileVersion();
        }

        FileRevisionRepository.RevisionRecord target = requireRevision(projectId, fileId, revisionId);
        if (!"READY".equals(target.status())) {
            throw new BusinessException("FILE_REVISION_NOT_READY",
                "只能切换到已就绪的文件版本", HttpStatus.CONFLICT);
        }
        Long objectVersionId = revisions.lockReadableObjectVersion(projectId, fileId, revisionId)
            .orElseThrow(() -> new BusinessException("FILE_REVISION_OBJECT_UNAVAILABLE",
                "目标版本没有可读取的对象副本", HttpStatus.PRECONDITION_FAILED));

        if (Objects.equals(file.currentRevisionId(), revisionId)) {
            return target;
        }

        revisions.activateObjectVersion(fileId, objectVersionId, operatorId);
        int updated = revisions.switchCurrentRevision(
            projectId, fileId, revisionId, expectedFileRowVersion, operatorId);
        if (updated != 1) {
            throw staleFileVersion();
        }
        Long resultingFileRowVersion = expectedFileRowVersion + 1;
        revisions.recordSwitchAudit(projectId, fileId, file.currentRevisionId(), revisionId,
            expectedFileRowVersion, resultingFileRowVersion, objectVersionId, operatorId);
        revisions.recordSwitchEvent(projectId, fileId, file.currentRevisionId(), revisionId,
            expectedFileRowVersion, resultingFileRowVersion, objectVersionId, operatorId);
        return target;
    }

    private void advanceCurrentIfNewer(FileRevisionRepository.RevisionRecord candidate, Long operatorId) {
        FileRevisionRepository.FileState file = revisions.lockFile(candidate.projectId(), candidate.fileId());
        if (!"READY".equals(candidate.status())) {
            return;
        }
        if (file.currentRevisionId() == null) {
            revisions.updateCurrentRevision(candidate.projectId(), candidate.fileId(), candidate.id(), operatorId);
            return;
        }
        FileRevisionRepository.RevisionRecord current = revisions
            .findById(candidate.projectId(), candidate.fileId(), file.currentRevisionId())
            .orElse(null);
        if (current == null || candidate.revisionNo() > current.revisionNo()) {
            revisions.updateCurrentRevision(candidate.projectId(), candidate.fileId(), candidate.id(), operatorId);
        }
    }

    private FileRevisionRepository.RevisionRecord requireSameFinalize(
        FileRevisionRepository.RevisionRecord existing,
        FinalizeRevisionCommand command,
        boolean provenObjectification
    ) {
        // An immutable revision preserves its historical name when the same NAS file is renamed.
        boolean same = Objects.equals(existing.projectId(), command.projectId())
            && Objects.equals(existing.fileId(), command.fileId())
            && (provenObjectification || Objects.equals(existing.originalName(), command.originalName().trim()))
            && Objects.equals(blankToNull(existing.mimeType()), blankToNull(command.mimeType()))
            && existing.sizeBytes() == command.sizeBytes()
            && sameChecksum(existing.checksum(), command.checksum())
            && Objects.equals(blankToNull(existing.remark()), blankToNull(command.remark()));
        if(same && provenObjectification) {
            same=revisions.lockReadableObjectVersion(command.projectId(),command.fileId(),existing.id())
                .filter(command.objectVersionId()::equals).isPresent();
        }
        if (!same) {
            throw new BusinessException("FILE_REVISION_FINALIZE_CONFLICT",
                "同一上传会话已使用不同内容完成", HttpStatus.CONFLICT);
        }
        return existing;
    }

    private static void validate(FinalizeRevisionCommand command, boolean provenObjectification) {
        if (command == null) {
            throw new BusinessException("REVISION_FINALIZE_REQUIRED", "版本完成请求不能为空", HttpStatus.BAD_REQUEST);
        }
        requirePositive(command.projectId(), "REVISION_PROJECT_REQUIRED", "项目不能为空");
        requirePositive(command.fileId(), "REVISION_FILE_REQUIRED", "文件不能为空");
        requirePositive(command.objectVersionId(), "REVISION_OBJECT_REQUIRED", "对象版本不能为空");
        requirePositive(command.uploadedBy(), "REVISION_UPLOADER_REQUIRED", "上传人不能为空");
        requireText(command.sourceUploadSessionId(), "REVISION_UPLOAD_SESSION_REQUIRED", "上传会话不能为空");
        requireText(command.originalName(), "REVISION_FILE_NAME_REQUIRED", "文件名不能为空");
        requireText(command.checksum(), "REVISION_CHECKSUM_REQUIRED", "版本校验值不能为空");
        if (command.sizeBytes() < 0 || command.sizeBytes() == 0 && (!provenObjectification
            || !"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855".equals(normalizeChecksum(command.checksum())))) {
            throw new BusinessException("REVISION_SIZE_INVALID", "文件大小必须大于 0", HttpStatus.BAD_REQUEST);
        }
    }

    private static String normalizeInitialStatus(String value) {
        String normalized = value == null || value.isBlank()
            ? "PROCESSING"
            : value.trim().toUpperCase(Locale.ROOT);
        if (!"PROCESSING".equals(normalized) && !"READY".equals(normalized)) {
            throw new BusinessException("REVISION_INITIAL_STATUS_INVALID",
                "版本初始状态只能是 PROCESSING 或 READY", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private static boolean sameChecksum(String left, String right) {
        return left != null && right != null
            && normalizeChecksum(left).equals(normalizeChecksum(right));
    }

    private static String normalizeChecksum(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("sha256:") ? normalized.substring("sha256:".length()) : normalized;
    }

    private static String requireText(String value, String code, String message) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(code, message, HttpStatus.BAD_REQUEST);
        }
        return value.trim();
    }

    private static void requirePositive(Long value, String code, String message) {
        if (value == null || value <= 0) {
            throw new BusinessException(code, message, HttpStatus.BAD_REQUEST);
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static BusinessException staleFileVersion() {
        return new BusinessException("FILE_REVISION_ROW_VERSION_STALE",
            "文件已被其他操作更新，请刷新后重试", HttpStatus.CONFLICT);
    }

    public record FinalizeRevisionCommand(
        Long projectId,
        Long fileId,
        Long objectVersionId,
        String sourceUploadSessionId,
        String originalName,
        String mimeType,
        long sizeBytes,
        String checksum,
        String remark,
        String initialStatus,
        Long uploadedBy,
        Instant uploadedAt
    ) {
    }
}
