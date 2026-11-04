package com.zhuoyu.delivery.datasteward.fieldupload;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.Decision;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.ScanResult;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadDtos.FieldUploadResponse;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.Artifact;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.ArtifactRole;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.ArtifactState;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.BatchKind;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.Upload;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.UploadState;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.storage.StorageService.MobileUploadArtifactReference;
import com.zhuoyu.delivery.datasteward.storage.StorageService.MobileUploadObjectPlan;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class FieldUploadApplicationService {

    static final String FIELD_UPLOAD_INBOX_KEY = "FIELD_UPLOAD_INBOX";
    static final String FIELD_UPLOAD_INBOX_NAME = "移动端上传";
    private static final String FIELD_UPLOAD_PERMISSION =
        "DATA_STEWARD_FIELD_UPLOAD";
    private static final Duration STALE_UPLOAD_AGE = Duration.ofMinutes(30);

    private final ProjectAccessApplicationService projectAccess;
    private final PermissionRepository permissions;
    private com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway sharedAuthorization;

    @org.springframework.beans.factory.annotation.Autowired
    public void setSharedAuthorization(com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway authorization) {
        this.sharedAuthorization = authorization;
    }

    private final FieldUploadRepository repository;
    private final FieldUploadPolicy policy;
    private final FieldUploadBatchPolicy batchPolicy;
    private final FieldUploadDocumentTypeDetector documentTypeDetector;
    private final FieldContentSafetyScanner safetyScanner;
    private final StorageService storage;
    private final FieldUploadCommitService commitService;
    private final Clock clock;

    public FieldUploadApplicationService(
        ProjectAccessApplicationService projectAccess,
        PermissionRepository permissions,
        FieldUploadRepository repository,
        FieldUploadPolicy policy,
        FieldUploadBatchPolicy batchPolicy,
        FieldUploadDocumentTypeDetector documentTypeDetector,
        FieldContentSafetyScanner safetyScanner,
        StorageService storage,
        FieldUploadCommitService commitService,
        Clock clock
    ) {
        this.projectAccess = projectAccess;
        this.permissions = permissions;
        this.repository = repository;
        this.policy = policy;
        this.batchPolicy = batchPolicy;
        this.documentTypeDetector = documentTypeDetector;
        this.safetyScanner = safetyScanner;
        this.storage = storage;
        this.commitService = commitService;
        this.clock = clock;
    }

    public FieldUploadResponse upload(
        Long userId,
        Long projectId,
        String idempotencyKey,
        String batchId,
        int batchSize,
        int batchIndex,
        MultipartFile file,
        String note
    ) {
        return upload(
            userId,
            projectId,
            idempotencyKey,
            batchId,
            batchSize,
            batchIndex,
            file,
            null,
            note
        );
    }

    public FieldUploadResponse upload(
        Long userId,
        Long projectId,
        String idempotencyKey,
        String batchId,
        int batchSize,
        int batchIndex,
        MultipartFile file,
        String originalFileName,
        String note
    ) {
        requireUploadAccess(userId, projectId);
        if (file == null || file.isEmpty()) {
            throw new BusinessException(
                "FIELD_UPLOAD_FILE_REQUIRED",
                "请选择要上传的照片或微信文件",
                HttpStatus.BAD_REQUEST
            );
        }

        String checkedKey = policy.validateIdempotencyKey(idempotencyKey);
        FieldUploadPolicy.ValidatedUpload validated = validateFile(
            file,
            originalFileName,
            note
        );
        FieldUploadBatchPolicy.ValidatedBatch batch = batchPolicy.validate(
            batchId,
            batchSize,
            batchIndex,
            validated.kind()
        );
        String collisionSafeName = policy.collisionSafeName(
            validated.safeFileName(),
            checkedKey
        );
        Upload reserved = repository.reserve(
            projectId,
            userId,
            batch.batchId(),
            BatchKind.valueOf(batch.kind().name()),
            batch.batchSize(),
            batch.batchIndex(),
            checkedKey,
            validated.safeFileName(),
            collisionSafeName,
            validated.contentType(),
            validated.sizeBytes(),
            validated.note()
        );
        if (reserved.state() != UploadState.UPLOADING) {
            return toResponse(reserved, null, retryMessage(reserved));
        }
        try {
            repository.markScanning(projectId, userId, reserved.id());
        } catch (BusinessException exception) {
            if ("FIELD_UPLOAD_STATE_CONFLICT".equals(exception.getCode())) {
                Upload current = requireUpload(userId, projectId, reserved.id());
                return toResponse(current, null, retryMessage(current));
            }
            throw exception;
        }

        return processClaimedUpload(
            userId,
            projectId,
            withState(reserved, UploadState.SCANNING),
            validated,
            file
        );
    }

    public FieldUploadResponse status(
        Long userId,
        Long projectId,
        Long uploadId
    ) {
        requireUploadAccess(userId, projectId);
        Upload record = requireUpload(userId, projectId, uploadId);
        if (isStale(record)) {
            rejectAndCleanup(
                record,
                "FIELD_UPLOAD_STALE",
                "上传处理超时，请重新选择文件上传"
            );
            record = requireUpload(userId, projectId, uploadId);
        }
        return toResponse(record, null, retryMessage(record));
    }

    private FieldUploadResponse processClaimedUpload(
        Long userId,
        Long projectId,
        Upload reserved,
        FieldUploadPolicy.ValidatedUpload validated,
        MultipartFile file
    ) {
        try {
            MobileUploadObjectPlan generated = storage.planMobileUploadObjects();
            Artifact quarantineArtifact = planArtifact(
                projectId,
                userId,
                reserved.id(),
                ArtifactRole.QUARANTINE,
                generated.quarantine()
            );
            Artifact promotedArtifact = planArtifact(
                projectId,
                userId,
                reserved.id(),
                ArtifactRole.PROMOTED,
                generated.promoted()
            );
            MobileUploadObjectPlan plan = new MobileUploadObjectPlan(
                toStorageReference(quarantineArtifact),
                toStorageReference(promotedArtifact)
            );
            StorageService.ObjectWriteResult quarantine = writeQuarantine(
                plan,
                validated,
                file
            );
            repository.transitionArtifact(
                projectId,
                userId,
                reserved.id(),
                ArtifactRole.QUARANTINE,
                ArtifactState.PLANNED,
                ArtifactState.HELD
            );
            FieldUploadPolicy.ValidatedUpload detected = detectDocumentType(
                plan,
                reserved,
                validated
            );
            ScanResult scan = scan(plan, reserved.safeName(), detected);
            requireSafeScan(scan);
            requireUploadAccess(userId, projectId);
            StorageService.ObjectWriteResult promoted =
                storage.promoteMobileUploadQuarantine(
                    plan,
                    quarantine.checksum(),
                    detected.contentType(),
                    detected.sizeBytes()
                );
            repository.transitionArtifact(
                projectId,
                userId,
                reserved.id(),
                ArtifactRole.PROMOTED,
                ArtifactState.PLANNED,
                ArtifactState.HELD
            );
            FieldUploadCommitService.CommitResult committed =
                commitService.commit(
                    reserved.id(),
                    userId,
                    projectId,
                    reserved.safeName(),
                    detected.contentType(),
                    detected.kind(),
                    detected.note(),
                    promoted
                );
            cleanupArtifact(
                projectId,
                userId,
                reserved.id(),
                ArtifactRole.QUARANTINE
            );
            Upload available = new Upload(
                reserved.id(),
                projectId,
                userId,
                reserved.idempotencyKey(),
                reserved.batchId(),
                reserved.batchIndex(),
                reserved.clientBatchId(),
                reserved.kind(),
                reserved.expectedSize(),
                UploadState.AVAILABLE,
                committed.fileId(),
                reserved.originalName(),
                reserved.safeName(),
                detected.contentType(),
                detected.sizeBytes(),
                promoted.checksum(),
                reserved.attemptCount(),
                detected.note(),
                null,
                null,
                reserved.createdAt(),
                clock.instant()
            );
            return toResponse(
                available,
                committed.eventId(),
                "文件已上传到移动端上传目录"
            );
        } catch (BusinessException exception) {
            rejectAndCleanup(
                reserved,
                safeErrorCode(exception),
                safeErrorMessage(exception)
            );
            throw exception;
        } catch (IOException exception) {
            String code = "FIELD_UPLOAD_SCANNER_UNAVAILABLE";
            String message = "文件安全检查暂不可用，请稍后重试";
            rejectAndCleanup(reserved, code, message);
            throw new BusinessException(
                code,
                message,
                HttpStatus.SERVICE_UNAVAILABLE
            );
        } catch (RuntimeException exception) {
            String code = "FIELD_UPLOAD_COMMIT_FAILED";
            String message = "文件登记失败，请重新上传";
            rejectAndCleanup(reserved, code, message);
            throw new BusinessException(
                code,
                message,
                HttpStatus.INTERNAL_SERVER_ERROR
            );
        }
    }

    private Artifact planArtifact(
        Long projectId,
        Long userId,
        Long uploadId,
        ArtifactRole role,
        MobileUploadArtifactReference reference
    ) {
        return repository.planArtifact(
            projectId,
            userId,
            uploadId,
            role,
            reference.bucket(),
            reference.objectKey(),
            reference.objectKeyDigest()
        );
    }

    private StorageService.ObjectWriteResult writeQuarantine(
        MobileUploadObjectPlan plan,
        FieldUploadPolicy.ValidatedUpload validated,
        MultipartFile file
    ) {
        try {
            return storage.writeMobileUploadQuarantine(
                plan,
                validated.contentType(),
                validated.sizeBytes(),
                file.getInputStream()
            );
        } catch (IOException exception) {
            throw new BusinessException(
                "FIELD_UPLOAD_READ_FAILED",
                "上传文件读取失败",
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private ScanResult scan(
        MobileUploadObjectPlan plan,
        String safeName,
        FieldUploadPolicy.ValidatedUpload validated
    ) throws IOException {
        try (InputStream input = storage.openMobileUploadQuarantine(
            plan.quarantine()
        )) {
            return safetyScanner.scan(
                input,
                safeName,
                validated.contentType(),
                validated.sizeBytes()
            );
        }
    }

    private FieldUploadPolicy.ValidatedUpload detectDocumentType(
        MobileUploadObjectPlan plan,
        Upload reserved,
        FieldUploadPolicy.ValidatedUpload validated
    ) throws IOException {
        if (validated.kind() != FieldUploadPolicy.UploadKind.DOCUMENT) {
            return validated;
        }
        FieldUploadPolicy.ValidatedUpload detected;
        try (InputStream input = storage.openMobileUploadQuarantine(plan.quarantine())) {
            detected = policy.withDetectedDocumentType(
                validated,
                documentTypeDetector.detect(
                    input,
                    reserved.originalName(),
                    validated.sizeBytes()
                ).contentType()
            );
        }
        repository.recordDetectedContentType(
            reserved.projectId(),
            reserved.userId(),
            reserved.id(),
            detected.contentType()
        );
        return detected;
    }

    private void requireSafeScan(ScanResult scan) {
        if (scan != null && scan.decision() == Decision.SAFE) {
            return;
        }
        Decision decision = scan == null ? Decision.UNAVAILABLE : scan.decision();
        String code = scan == null || scan.code() == null
            ? "FIELD_UPLOAD_SCANNER_UNAVAILABLE"
            : scan.code();
        String message = scan == null || scan.message() == null
            ? "文件安全检查暂不可用"
            : scan.message();
        throw new BusinessException(
            code,
            message,
            decision == Decision.UNAVAILABLE
                ? HttpStatus.SERVICE_UNAVAILABLE
                : HttpStatus.UNPROCESSABLE_ENTITY
        );
    }

    private FieldUploadPolicy.ValidatedUpload validateFile(
        MultipartFile file,
        String requestedOriginalFileName,
        String note
    ) {
        String originalFileName = requestedOriginalFileName == null
            || requestedOriginalFileName.isBlank()
            ? file.getOriginalFilename()
            : requestedOriginalFileName;
        boolean generalDocumentRequest = requestedOriginalFileName != null
            && !requestedOriginalFileName.isBlank();
        try (InputStream input = file.getInputStream()) {
            return policy.validate(
                originalFileName,
                file.getContentType(),
                file.getSize(),
                input.readNBytes(32),
                note,
                generalDocumentRequest
            );
        } catch (IOException exception) {
            throw new BusinessException(
                "FIELD_UPLOAD_NETWORK_INTERRUPTED",
                "上传传输中断，请重试当前文件",
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private void requireUploadAccess(Long userId, Long projectId) {
        projectAccess.requireAccessibleProject(userId, projectId);
        if (sharedAuthorization != null && sharedAuthorization.usesSimpleProjectMembership()) {
            sharedAuthorization.requireAllowed(userId, projectId, FIELD_UPLOAD_PERMISSION, "PROJECT");
            return;
        }
        boolean allowed = permissions
            .findByUserAndProject(userId, projectId)
            .stream()
            .anyMatch(permission ->
                FIELD_UPLOAD_PERMISSION.equals(permission.code())
            );
        if (!allowed) {
            throw new BusinessException(
                "FIELD_UPLOAD_FORBIDDEN",
                "当前员工没有现场资料上传权限",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private Upload requireUpload(
        Long userId,
        Long projectId,
        Long uploadId
    ) {
        return repository.find(projectId, userId, uploadId)
            .orElseThrow(() -> new BusinessException(
                "FIELD_UPLOAD_NOT_FOUND",
                "上传记录不存在",
                HttpStatus.NOT_FOUND
            ));
    }

    private boolean isStale(Upload record) {
        if (record.state() != UploadState.UPLOADING
            && record.state() != UploadState.SCANNING) {
            return false;
        }
        Instant updatedAt = record.updatedAt();
        return updatedAt == null
            || updatedAt.plus(STALE_UPLOAD_AGE).isBefore(clock.instant());
    }

    private void rejectAndCleanup(
        Upload upload,
        String code,
        String message
    ) {
        UploadState expectedState = upload.state() == UploadState.UPLOADING
            ? UploadState.UPLOADING
            : UploadState.SCANNING;
        boolean rejected = false;
        try {
            repository.reject(
                upload.projectId(),
                upload.userId(),
                upload.id(),
                expectedState,
                code,
                message
            );
            rejected = true;
        } catch (RuntimeException ignored) {
            Optional<Upload> current = repository.find(
                upload.projectId(),
                upload.userId(),
                upload.id()
            );
            rejected = current.isPresent()
                && current.get().state() == UploadState.REJECTED;
        }
        if (!rejected) {
            return;
        }
        cleanupArtifact(
            upload.projectId(),
            upload.userId(),
            upload.id(),
            ArtifactRole.QUARANTINE
        );
        cleanupArtifact(
            upload.projectId(),
            upload.userId(),
            upload.id(),
            ArtifactRole.PROMOTED
        );
    }

    private void cleanupArtifact(
        Long projectId,
        Long userId,
        Long uploadId,
        ArtifactRole role
    ) {
        try {
            Optional<Artifact> found = repository.findArtifact(
                projectId,
                userId,
                uploadId,
                role
            );
            if (found.isEmpty()) {
                return;
            }
            Artifact artifact = found.get();
            ArtifactState state = artifact.state();
            if (state == ArtifactState.ATTACHED
                || state == ArtifactState.CLEANED
                || state == ArtifactState.DEAD) {
                return;
            }
            if (state == ArtifactState.PLANNED
                || state == ArtifactState.HELD) {
                repository.transitionArtifact(
                    projectId,
                    userId,
                    uploadId,
                    role,
                    state,
                    ArtifactState.CLEANUP_PENDING
                );
                state = ArtifactState.CLEANUP_PENDING;
            }
            if (state != ArtifactState.CLEANUP_PENDING) {
                return;
            }
            boolean removed = storage.tryRemoveMobileUploadArtifact(
                toStorageReference(artifact)
            );
            if (removed) {
                repository.transitionArtifact(
                    projectId,
                    userId,
                    uploadId,
                    role,
                    ArtifactState.CLEANUP_PENDING,
                    ArtifactState.CLEANED
                );
            }
        } catch (RuntimeException ignored) {
            // The ledger remains in its last durable state for a later cleanup retry.
        }
    }

    private MobileUploadArtifactReference toStorageReference(
        Artifact artifact
    ) {
        return new MobileUploadArtifactReference(
            artifact.role().name(),
            artifact.provider(),
            artifact.bucket(),
            artifact.objectKey(),
            artifact.objectKeyDigest()
        );
    }

    private FieldUploadResponse toResponse(
        Upload record,
        Long eventId,
        String message
    ) {
        return new FieldUploadResponse(
            record.id(),
            record.projectId(),
            record.fileId(),
            FieldUploadDtos.UploadState.valueOf(record.state().name()),
            record.originalName(),
            record.safeName(),
            record.detectedContentType(),
            record.sizeBytes(),
            record.note(),
            FIELD_UPLOAD_INBOX_KEY,
            FIELD_UPLOAD_INBOX_NAME,
            eventId,
            record.errorCode(),
            message,
            record.createdAt(),
            record.updatedAt()
        );
    }

    private Upload withState(Upload record, UploadState state) {
        return new Upload(
            record.id(),
            record.projectId(),
            record.userId(),
            record.idempotencyKey(),
            record.batchId(),
            record.batchIndex(),
            record.clientBatchId(),
            record.kind(),
            record.expectedSize(),
            state,
            record.fileId(),
            record.originalName(),
            record.safeName(),
            record.detectedContentType(),
            record.sizeBytes(),
            record.contentSha256(),
            record.attemptCount(),
            record.note(),
            record.errorCode(),
            record.errorMessage(),
            record.createdAt(),
            clock.instant()
        );
    }

    private String retryMessage(Upload record) {
        return switch (record.state()) {
            case UPLOADING -> "文件正在接收";
            case SCANNING -> "文件正在进行安全检查";
            case AVAILABLE -> "文件已上传，本次重试未重复写入";
            case REJECTED -> record.errorMessage() == null
                ? "文件未通过上传检查"
                : record.errorMessage();
        };
    }

    private String safeErrorCode(BusinessException exception) {
        String code = exception.getCode();
        return code == null || code.isBlank() || code.length() > 64
            ? "FIELD_UPLOAD_REJECTED"
            : code;
    }

    private String safeErrorMessage(BusinessException exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return "文件未通过上传检查";
        }
        return message.length() > 512 ? message.substring(0, 512) : message;
    }
}
