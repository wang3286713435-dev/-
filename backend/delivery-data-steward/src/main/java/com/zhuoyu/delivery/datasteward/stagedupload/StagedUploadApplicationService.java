package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.datasteward.revision.FileRevisionApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.InputStream;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StagedUploadApplicationService {

    private final StagedUploadRepository repository;
    private final StorageService storageService;
    private final FileRevisionApplicationService revisionService;

    public StagedUploadApplicationService(
        StagedUploadRepository repository,
        StorageService storageService,
        FileRevisionApplicationService revisionService
    ) {
        this.repository = repository;
        this.storageService = storageService;
        this.revisionService = revisionService;
    }

    public UploadResult upload(String sessionId, InputStream content, Instant now) {
        StagedUploadRepository.UploadSession session = requireSession(sessionId);
        requirePrepared(session, now);
        StorageService.ObjectWriteResult object = storageService.writeUploadToObject(
            session.projectId(), session.id(), session.declaredName(), session.clientChecksum(),
            session.declaredContentType(), session.declaredSizeBytes(), content, "MINIO");
        try {
            Long storageObjectId = repository.recordUploaded(session, object, now);
            return new UploadResult(session.id(), storageObjectId, object.checksum(),
                object.sizeBytes(), "UPLOADED");
        } catch (RuntimeException exception) {
            storageService.removeUncommittedUploadObject(object);
            throw exception;
        }
    }

    @Transactional
    public FinalizeResult finalizeUpload(FinalizeCommand command, Instant now) {
        return finalizeUpload(command, now, "READY");
    }

    @Transactional
    public FinalizeResult finalizeUpload(
        FinalizeCommand command,
        Instant now,
        String initialRevisionStatus
    ) {
        requireFinalizeCommand(command);
        StagedUploadRepository.UploadSession session = repository.lockSession(command.sessionId().trim());
        if (session == null) {
            throw new BusinessException("STAGED_UPLOAD_SESSION_NOT_FOUND",
                "上传会话不存在", HttpStatus.NOT_FOUND);
        }
        requireFinalizeTarget(session, command, now);
        if ("FINALIZED".equals(session.status())) {
            StagedUploadRepository.FinalizedUpload existing = repository.findFinalized(
                session.id(), command.fileId());
            if (existing == null) {
                throw new BusinessException("STAGED_UPLOAD_FINALIZED_RESULT_MISSING",
                    "已完成上传缺少固定版本结果", HttpStatus.CONFLICT);
            }
            return new FinalizeResult(existing.sessionId(), existing.revisionId(),
                existing.objectVersionId(), existing.versionLabel(), existing.checksum(), existing.status());
        }
        StagedUploadRepository.StagingObject object = repository.requireStagingObject(session.stagingObjectId());
        requireReadableStagingObject(session, object);

        Long objectVersionId = repository.ensureObjectVersion(command.fileId(), object, session.userId());
        FileRevisionApplicationService.FinalizeRevisionCommand revisionCommand =
            new FileRevisionApplicationService.FinalizeRevisionCommand(
                session.projectId(), command.fileId(), objectVersionId, session.id(),
                session.declaredName(), session.declaredContentType(), session.declaredSizeBytes(),
                object.checksum(), command.remark(), initialRevisionStatus,
                session.userId(), session.uploadedAt());
        var revision = revisionService.finalizeRevision(revisionCommand);
        repository.markObjectVersionLabel(objectVersionId, revision.versionLabel(), session.userId());
        repository.markFinalized(session.id(), now);
        return new FinalizeResult(session.id(), revision.id(), objectVersionId,
            revision.versionLabel(), revision.checksum(), revision.status());
    }

    public CleanupResult cleanup(String sessionId, Instant now) {
        StagedUploadRepository.UploadSession session = repository.lockSession(sessionId);
        if (session == null) {
            throw new BusinessException("STAGED_UPLOAD_SESSION_NOT_FOUND",
                "上传会话不存在", HttpStatus.NOT_FOUND);
        }
        if (!"ABORTED".equals(session.status()) && !"EXPIRED".equals(session.status())) {
            throw new BusinessException("STAGED_UPLOAD_CLEANUP_NOT_ALLOWED",
                "只有已中止或已过期的暂存上传可以清理", HttpStatus.CONFLICT);
        }
        if (session.stagingObjectId() == null) {
            return new CleanupResult(session.id(), null, "CLEANED");
        }
        StagedUploadRepository.CleanupObject object = repository.requireCleanupObject(session.stagingObjectId());
        if (repository.hasObjectVersion(object.id())) {
            throw new BusinessException("STAGED_UPLOAD_OBJECT_COMMITTED",
                "已绑定业务版本的对象不能按暂存对象清理", HttpStatus.CONFLICT);
        }
        if (!storageService.tryRemoveUncommittedUploadObject(object.asWriteResult())) {
            repository.markCleanupFailed(object.id(), now);
            return new CleanupResult(session.id(), object.id(), "CLEANUP_RETRY_REQUIRED");
        }
        repository.completeCleanup(session.id(), object.id(), now);
        return new CleanupResult(session.id(), object.id(), "CLEANED");
    }

    private StagedUploadRepository.UploadSession requireSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new BusinessException("STAGED_UPLOAD_SESSION_REQUIRED",
                "上传会话不能为空", HttpStatus.BAD_REQUEST);
        }
        StagedUploadRepository.UploadSession session = repository.findSession(sessionId.trim());
        if (session == null) {
            throw new BusinessException("STAGED_UPLOAD_SESSION_NOT_FOUND",
                "上传会话不存在", HttpStatus.NOT_FOUND);
        }
        return session;
    }

    private static void requirePrepared(StagedUploadRepository.UploadSession session, Instant now) {
        if (!"PREPARED".equals(session.status()) || session.stagingObjectId() != null) {
            throw new BusinessException("STAGED_UPLOAD_SESSION_NOT_PREPARED",
                "上传会话已被处理", HttpStatus.CONFLICT);
        }
        if (!session.expiresAt().isAfter(now)) {
            throw new BusinessException("STAGED_UPLOAD_SESSION_EXPIRED",
                "上传会话已过期", HttpStatus.GONE);
        }
    }

    private static void requireFinalizeCommand(FinalizeCommand command) {
        if (command == null || command.sessionId() == null || command.sessionId().isBlank()
            || command.projectId() == null || command.projectId() <= 0
            || command.fileId() == null || command.fileId() <= 0
            || command.userId() == null || command.userId() <= 0
            || command.requestDigest() == null || command.requestDigest().isBlank()) {
            throw new BusinessException("STAGED_UPLOAD_FINALIZE_REQUIRED",
                "完成上传所需参数不完整", HttpStatus.BAD_REQUEST);
        }
    }

    private static void requireFinalizeTarget(
        StagedUploadRepository.UploadSession session,
        FinalizeCommand command,
        Instant now
    ) {
        if (!Objects.equals(session.projectId(), command.projectId())
            || !Objects.equals(session.userId(), command.userId())) {
            throw new BusinessException("STAGED_UPLOAD_SCOPE_MISMATCH",
                "上传会话不属于当前项目或用户", HttpStatus.FORBIDDEN);
        }
        if (!sameDigest(session.requestDigest(), command.requestDigest())) {
            throw new BusinessException("STAGED_UPLOAD_FINALIZE_CONFLICT",
                "同一上传会话的完成摘要不一致", HttpStatus.CONFLICT);
        }
        if (!"UPLOADED".equals(session.status()) && !"FINALIZED".equals(session.status())) {
            throw new BusinessException("STAGED_UPLOAD_NOT_UPLOADED",
                "上传内容尚未完成暂存", HttpStatus.CONFLICT);
        }
        if ("UPLOADED".equals(session.status()) && session.stagingObjectId() == null) {
            throw new BusinessException("STAGED_UPLOAD_NOT_UPLOADED",
                "上传内容尚未完成暂存", HttpStatus.CONFLICT);
        }
        if ("UPLOADED".equals(session.status()) && !session.expiresAt().isAfter(now)) {
            throw new BusinessException("STAGED_UPLOAD_SESSION_EXPIRED",
                "上传会话已过期", HttpStatus.GONE);
        }
    }

    private static void requireReadableStagingObject(
        StagedUploadRepository.UploadSession session,
        StagedUploadRepository.StagingObject object
    ) {
        if (object.deleted() || !"OBJECT_STORED".equals(object.storageState())) {
            throw new BusinessException("STAGED_UPLOAD_OBJECT_NOT_READY",
                "暂存对象尚不可用于版本完成", HttpStatus.CONFLICT);
        }
        if (object.sizeBytes() == null || object.sizeBytes() != session.declaredSizeBytes()) {
            throw new BusinessException("STAGED_UPLOAD_SIZE_MISMATCH",
                "暂存对象大小与上传声明不一致", HttpStatus.CONFLICT);
        }
        if (session.clientChecksum() != null
            && !sameDigest(session.clientChecksum(), object.checksum())) {
            throw new BusinessException("STAGED_UPLOAD_CHECKSUM_MISMATCH",
                "暂存对象校验值与上传声明不一致", HttpStatus.CONFLICT);
        }
    }

    private static boolean sameDigest(String left, String right) {
        return normalizeDigest(left).equals(normalizeDigest(right));
    }

    private static String normalizeDigest(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("sha256:") ? normalized.substring("sha256:".length()) : normalized;
    }

    public record UploadResult(
        String sessionId,
        Long storageObjectId,
        String checksum,
        Long sizeBytes,
        String status
    ) {
    }

    public record FinalizeCommand(
        String sessionId,
        Long projectId,
        Long fileId,
        Long userId,
        String requestDigest,
        String remark
    ) {
    }

    public record FinalizeResult(
        String sessionId,
        Long revisionId,
        Long objectVersionId,
        String versionLabel,
        String checksum,
        String status
    ) {
    }

    public record CleanupResult(String sessionId, Long storageObjectId, String status) {
    }
}
