package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ResumableUploadPartApplicationService {

    private final ResumableUploadPolicy policy;
    private final ProjectAccessApplicationService projectAccess;
    private final AuthorizationGateway authorization;
    private final ResumableUploadSessionRepository repository;
    private final StorageService storage;
    private final Clock clock;

    public ResumableUploadPartApplicationService(
        ResumableUploadPolicy policy,
        ProjectAccessApplicationService projectAccess,
        AuthorizationGateway authorization,
        ResumableUploadSessionRepository repository,
        StorageService storage,
        Clock clock
    ) {
        this.policy = policy;
        this.projectAccess = projectAccess;
        this.authorization = authorization;
        this.repository = repository;
        this.storage = storage;
        this.clock = clock;
    }

    public StoredUploadPart store(StorePartCommand command, InputStream content) {
        requireCommand(command, content);
        projectAccess.requireAccessibleProject(command.userId(), command.projectId());
        authorization.requireAllowed(
            command.userId(), command.projectId(), FileAction.UPLOAD.permissionCode(), "PROJECT"
        );
        ResumableUploadSessionRepository.PartTarget target = repository.requirePartTarget(
            command.projectId(), command.userId(), command.sessionId(), command.entryId()
        );
        requireActiveTarget(target, clock.instant());
        ResumableUploadPolicy.UploadPlan plan = policy.plan(target.declaredSizeBytes());
        policy.validatePart(plan, command.partNumber(), command.partSizeBytes());

        StorageService.ObjectWriteResult object = storage.writeResumableUploadPart(
            target.sessionId(), target.entryId(), command.partNumber(), normalizeChecksum(command.partChecksum()),
            command.contentType(), command.partSizeBytes(), content
        );
        try {
            ResumableUploadSessionRepository.PartReceipt receipt = repository.recordPart(
                target, command.partNumber(), object
            );
            if (receipt.alreadyStored()) {
                storage.removeUncommittedUploadObject(object);
            }
            return new StoredUploadPart(receipt.partId(), command.partNumber(), receipt.checksum(),
                receipt.sizeBytes(), receipt.alreadyStored());
        } catch (RuntimeException exception) {
            storage.removeUncommittedUploadObject(object);
            throw exception;
        }
    }

    private static void requireCommand(StorePartCommand command, InputStream content) {
        if (command == null || command.userId() == null || command.userId() <= 0
            || command.projectId() == null || command.projectId() <= 0
            || command.entryId() == null || command.entryId() <= 0
            || command.sessionId() == null || command.sessionId().isBlank()
            || command.partNumber() <= 0 || command.partSizeBytes() <= 0 || content == null) {
            throw new BusinessException("UPLOAD_PART_REQUIRED", "上传分片所需参数不完整", HttpStatus.BAD_REQUEST);
        }
        normalizeChecksum(command.partChecksum());
    }

    private static void requireActiveTarget(ResumableUploadSessionRepository.PartTarget target, Instant now) {
        if (!target.expiresAt().isAfter(now)) {
            throw new BusinessException("UPLOAD_SESSION_EXPIRED", "上传会话已过期", HttpStatus.GONE);
        }
        if (!("PREPARED".equals(target.sessionStatus()) || "UPLOADING".equals(target.sessionStatus()))
            || !("PREPARED".equals(target.entryState()) || "UPLOADING".equals(target.entryState())
                || "RETRYING".equals(target.entryState()))) {
            throw new BusinessException("UPLOAD_ENTRY_NOT_WRITABLE", "当前上传文件不能继续接收分片", HttpStatus.CONFLICT);
        }
    }

    private static String normalizeChecksum(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException("UPLOAD_PART_CHECKSUM_REQUIRED", "上传分片校验值不能为空", HttpStatus.BAD_REQUEST);
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT).replaceFirst("^sha256:", "");
        if (!normalized.matches("[0-9a-f]{64}")) {
            throw new BusinessException("UPLOAD_PART_CHECKSUM_INVALID", "上传分片校验值格式不正确", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    public record StorePartCommand(
        Long userId,
        Long projectId,
        String sessionId,
        Long entryId,
        int partNumber,
        String partChecksum,
        String contentType,
        long partSizeBytes
    ) {
    }

    public record StoredUploadPart(
        Long partId,
        int partNumber,
        String checksum,
        long sizeBytes,
        boolean alreadyStored
    ) {
    }
}
