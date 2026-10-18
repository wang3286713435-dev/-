package com.zhuoyu.delivery.datasteward.fieldupload;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.EventApplicationService;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadPolicy.UploadKind;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.ArtifactRole;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadRepository.ArtifactState;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FieldUploadCommitService {

    private static final String MODULE_CODE = "mobile";
    private static final String DIRECTORY_NAME = "移动端上传";
    private static final String DIRECTORY_KEY = "FIELD_UPLOAD_INBOX";
    private static final String VERSION = "V1";
    private static final Set<String> PHOTO_CONTENT_TYPES = Set.of(
        "image/jpeg",
        "image/png",
        "image/heic",
        "image/heif"
    );

    private final FieldUploadRepository fieldUploadRepository;
    private final FieldUploadDirectoryResolver directoryResolver;
    private final ControlledNasRepository controlledNasRepository;
    private final EventApplicationService eventApplicationService;
    private final AuditLogApplicationService auditLogApplicationService;
    private final ObjectMapper objectMapper;

    public FieldUploadCommitService(
        FieldUploadRepository fieldUploadRepository,
        FieldUploadDirectoryResolver directoryResolver,
        ControlledNasRepository controlledNasRepository,
        EventApplicationService eventApplicationService,
        AuditLogApplicationService auditLogApplicationService,
        ObjectMapper objectMapper
    ) {
        this.fieldUploadRepository = fieldUploadRepository;
        this.directoryResolver = directoryResolver;
        this.controlledNasRepository = controlledNasRepository;
        this.eventApplicationService = eventApplicationService;
        this.auditLogApplicationService = auditLogApplicationService;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public CommitResult commit(
        Long uploadId,
        Long userId,
        Long projectId,
        String safeName,
        String contentType,
        UploadKind kind,
        String note,
        StorageService.ObjectWriteResult object
    ) {
        validate(uploadId, userId, projectId, safeName, contentType, kind, object);
        try {
            FieldUploadDirectoryResolver.Directory directory =
                directoryResolver.requireOrCreateFieldUploadInbox(projectId, userId);
            if (directory == null
                || directory.id() == null
                || !DIRECTORY_NAME.equals(directory.relativePath())) {
                throw new BusinessException(
                    "FIELD_UPLOAD_DIRECTORY_INVALID",
                    "移动端上传目录状态无效，文件未发布",
                    HttpStatus.PRECONDITION_FAILED
                );
            }

            String logicalPath = DIRECTORY_NAME + "/" + safeName;
            if (controlledNasRepository.activeLogicalFileExists(projectId, logicalPath)) {
                throw new BusinessException(
                    "FIELD_UPLOAD_NAME_CONFLICT",
                    "移动端上传目录已存在同名文件，请重新上传",
                    HttpStatus.CONFLICT
                );
            }

            String assetUuid = UUID.randomUUID().toString();
            Long fileId = controlledNasRepository.insertMobileUploadedFile(
                assetUuid,
                projectId,
                directory.id(),
                safeName,
                fileKind(kind, contentType),
                contentType,
                object.sizeBytes(),
                "object://asset/" + assetUuid,
                logicalPath,
                object.checksum(),
                "FIELD",
                VERSION,
                userId
            );
            requireId(
                fileId,
                "FIELD_UPLOAD_FILE_RECORD_FAILED",
                "文件记录写入失败，文件未发布"
            );

            Long storageObjectId =
                controlledNasRepository.upsertStorageObject(object, userId);
            requireId(
                storageObjectId,
                "FIELD_UPLOAD_OBJECT_RECORD_FAILED",
                "对象存储记录写入失败，文件未发布"
            );

            Long objectVersionId = controlledNasRepository.insertActiveObjectVersion(
                fileId,
                storageObjectId,
                VERSION,
                object,
                userId
            );
            requireId(
                objectVersionId,
                "FIELD_UPLOAD_VERSION_RECORD_FAILED",
                "文件版本记录写入失败，文件未发布"
            );

            Long eventId = eventApplicationService.record(
                "FILE",
                projectId,
                "FILE_RESOURCE",
                String.valueOf(fileId),
                "field_upload.available",
                userId,
                "MOBILE",
                "移动端文件已上传",
                eventPayload(uploadId, fileId, safeName, kind, note)
            );
            requireId(
                eventId,
                "FIELD_UPLOAD_EVENT_RECORD_FAILED",
                "文件同步事件写入失败，文件未发布"
            );

            fieldUploadRepository.markAvailable(
                projectId,
                userId,
                uploadId,
                fileId,
                object.checksum()
            );
            fieldUploadRepository.transitionArtifact(
                projectId,
                userId,
                uploadId,
                ArtifactRole.PROMOTED,
                ArtifactState.HELD,
                ArtifactState.ATTACHED
            );
            fieldUploadRepository.transitionArtifact(
                projectId,
                userId,
                uploadId,
                ArtifactRole.QUARANTINE,
                ArtifactState.HELD,
                ArtifactState.CLEANUP_PENDING
            );
            auditLogApplicationService.record(
                projectId,
                MODULE_CODE,
                "mobile.file.upload",
                "FILE",
                String.valueOf(fileId),
                userId,
                auditDetails(uploadId, fileId, directory.id(), contentType, kind, object)
            );
            return new CommitResult(fileId, directory.id(), eventId);
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new BusinessException(
                "FIELD_UPLOAD_COMMIT_FAILED",
                "移动端文件正式记录写入失败，文件未发布",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
        }
    }

    private String eventPayload(
        Long uploadId,
        Long fileId,
        String safeName,
        UploadKind kind,
        String note
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("uploadId", uploadId);
        payload.put("fileId", fileId);
        payload.put("name", safeName);
        payload.put("directoryKey", DIRECTORY_KEY);
        payload.put("kind", kind.name());
        if (note != null && !note.isBlank()) {
            payload.put("note", note.trim());
        }
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new BusinessException(
                "FIELD_UPLOAD_EVENT_PAYLOAD_FAILED",
                "文件同步事件生成失败，文件未发布",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
        }
    }

    private static Map<String, Object> auditDetails(
        Long uploadId,
        Long fileId,
        Long directoryId,
        String contentType,
        UploadKind kind,
        StorageService.ObjectWriteResult object
    ) {
        return Map.of(
            "uploadId", uploadId,
            "fileId", fileId,
            "directoryId", directoryId,
            "directoryKey", DIRECTORY_KEY,
            "version", VERSION,
            "kind", kind.name(),
            "contentType", contentType,
            "sizeBytes", object.sizeBytes(),
            "checksum", object.checksum()
        );
    }

    static String fileKind(UploadKind kind, String contentType) {
        if (kind == UploadKind.PHOTO) {
            return "OTHER";
        }
        String normalized = contentType.toLowerCase(Locale.ROOT);
        if (Set.of(
            "application/ifc",
            "application/vnd.autodesk.revit",
            "application/vnd.autodesk.navisworks"
        ).contains(normalized)) {
            return "MODEL";
        }
        if (Set.of("image/vnd.dwg", "image/vnd.dxf").contains(normalized)) {
            return "DRAWING";
        }
        return "DOCUMENT";
    }

    private static void requireId(Long value, String code, String message) {
        if (value == null || value <= 0) {
            throw new BusinessException(code, message, HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private static void validate(
        Long uploadId,
        Long userId,
        Long projectId,
        String safeName,
        String contentType,
        UploadKind kind,
        StorageService.ObjectWriteResult object
    ) {
        requirePositive(uploadId);
        requirePositive(userId);
        requirePositive(projectId);
        if (safeName == null
            || safeName.isBlank()
            || safeName.length() > 255
            || safeName.contains("/")
            || safeName.contains("\\")
            || safeName.codePoints().anyMatch(Character::isISOControl)) {
            throw new BusinessException(
                "FIELD_UPLOAD_NAME_INVALID",
                "上传文件名无效",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        if (kind == null
            || contentType == null
            || contentType.isBlank()
            || object == null
            || !"MINIO".equals(object.provider())
            || !Objects.equals(contentType, object.contentType())
            || object.bucket() == null
            || object.bucket().isBlank()
            || object.objectKey() == null
            || object.objectKey().isBlank()
            || object.sizeBytes() == null
            || object.sizeBytes() <= 0
            || object.checksum() == null
            || !object.checksum().matches("[0-9a-f]{64}")
            || object.sourceUriDigest() == null
            || !object.sourceUriDigest().toLowerCase(Locale.ROOT).matches("[0-9a-f]{64}")) {
            throw new BusinessException(
                "FIELD_UPLOAD_OBJECT_INVALID",
                "待发布的 MinIO 对象元数据无效",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        boolean contentTypeMatchesKind = switch (kind) {
            case PDF -> "application/pdf".equals(contentType);
            case PHOTO -> PHOTO_CONTENT_TYPES.contains(contentType);
            case DOCUMENT -> !PHOTO_CONTENT_TYPES.contains(contentType)
                && !contentType.isBlank();
        };
        if (!contentTypeMatchesKind) {
            throw new BusinessException(
                "FIELD_UPLOAD_KIND_MISMATCH",
                "上传文件类型与分类不一致",
                HttpStatus.PRECONDITION_FAILED
            );
        }
    }

    private static void requirePositive(Long value) {
        if (value == null || value <= 0) {
            throw new BusinessException(
                "FIELD_UPLOAD_SCOPE_INVALID",
                "上传账本、员工或项目标识无效",
                HttpStatus.PRECONDITION_FAILED
            );
        }
    }

    public record CommitResult(Long fileId, Long directoryId, Long eventId) {
    }
}
