package com.zhuoyu.delivery.datasteward.nas.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.DirectoryCreateRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.DirectoryMoveRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.DirectoryQuarantineRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.DirectoryRenameRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.FileMoveRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.FileCopyRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.FileQuarantineRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.FileRenameRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.LogicalDirectoryCreateRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.LogicalDirectoryResponse;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.LogicalDirectoryUpdateRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.NasWriteTrialConfigRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.NasWriteTrialStatusResponse;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.NasOperationRecordResponse;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.NasOperationResponse;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.NasQuarantineRecordResponse;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository.DirectoryRecord;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository.FileRecord;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository.QuarantineRecord;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository.TrialConfigRecord;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.LogicalDirectoryRecord;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.WorkspaceRecord;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectBindingService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.trace.TraceIdHolder;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

@Service
public class ControlledNasApplicationService {

    private static final String MODULE_CODE = "data-steward";
    private static final Set<String> LEGACY_NAS_WRITE_ROLES = Set.of(
        "DELIVERY_ENGINEER", "PROJECT_ADMIN"
    );
    private static final Set<String> LOGICAL_ADMIN_ROLES = Set.of("PROJECT_ADMIN", "SUPER_ADMIN");
    private static final List<String> DEFAULT_TRIAL_ROLES = List.of("DELIVERY_ENGINEER", "PROJECT_ADMIN");
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<Long>> LONG_LIST_TYPE = new TypeReference<>() {
    };
    private static final Set<String> FILE_KINDS = Set.of(
        "MODEL", "DRAWING", "DOCUMENT", "SPREADSHEET", "PRESENTATION", "ARCHIVE", "MODEL_VIEWER", "OTHER"
    );
    private static final String QUARANTINE_DIR = ".delivery-quarantine";

    private final ProjectAccessApplicationService projectAccessApplicationService;
    private final ProjectAuthorizationApplicationService projectAuthorizationApplicationService;
    private final AssetPathMappingRepository pathMappingRepository;
    private final ControlledNasRepository repository;
    private final AuditLogApplicationService auditLogApplicationService;
    private final ObjectMapper objectMapper;
    private final StorageService storageService;
    private final LogicalDirectoryRepository logicalDirectoryRepository;
    private final FileRevisionRepository fileRevisionRepository;
    private final RevisionObjectBindingService revisionObjectBindingService;
    private final ObjectFileLogicalDirectoryPathResolver objectFileDirectoryPathResolver;

    public ControlledNasApplicationService(
        ProjectAccessApplicationService projectAccessApplicationService,
        ProjectAuthorizationApplicationService projectAuthorizationApplicationService,
        AssetPathMappingRepository pathMappingRepository,
        ControlledNasRepository repository,
        AuditLogApplicationService auditLogApplicationService,
        ObjectMapper objectMapper,
        StorageService storageService,
        LogicalDirectoryRepository logicalDirectoryRepository,
        FileRevisionRepository fileRevisionRepository,
        RevisionObjectBindingService revisionObjectBindingService,
        ObjectFileLogicalDirectoryPathResolver objectFileDirectoryPathResolver
    ) {
        this.projectAccessApplicationService = projectAccessApplicationService;
        this.projectAuthorizationApplicationService = projectAuthorizationApplicationService;
        this.pathMappingRepository = pathMappingRepository;
        this.repository = repository;
        this.auditLogApplicationService = auditLogApplicationService;
        this.objectMapper = objectMapper;
        this.storageService = storageService;
        this.logicalDirectoryRepository = logicalDirectoryRepository;
        this.fileRevisionRepository = fileRevisionRepository;
        this.revisionObjectBindingService = revisionObjectBindingService;
        this.objectFileDirectoryPathResolver = objectFileDirectoryPathResolver;
    }

    public NasWriteTrialStatusResponse getWriteTrialStatus(Long userId, Long projectId, String directoryPath) {
        AccessibleProject project = projectAccessApplicationService.requireAccessibleProject(userId, projectId);
        String checkedDirectory = normalizeRelativePath(directoryPath, true);
        TrialConfig config = loadTrialConfig(projectId);
        return toTrialStatus(userId, project, config, checkedDirectory);
    }

    public List<LogicalDirectoryResponse> listLogicalDirectories(Long userId, Long projectId) {
        projectAccessApplicationService.requireAccessibleProject(userId, projectId);
        return logicalDirectoryRepository.list(projectId).stream()
            .map(this::toLogicalDirectoryResponse)
            .toList();
    }

    @Transactional
    public LogicalDirectoryResponse createLogicalDirectory(
        Long userId,
        Long projectId,
        LogicalDirectoryCreateRequest request
    ) {
        requireConfirmed(request == null ? null : request.confirmed(), "LOGICAL_DIRECTORY_CONFIRM_REQUIRED");
        requireFileAction(userId, projectId, FileAction.CREATE_DIR);
        WorkspaceRecord workspace = requireWorkspace(projectId);
        Long parentId = request.parentDirectoryId() == null
            ? workspace.rootDirectoryId() : request.parentDirectoryId();
        LogicalDirectoryRecord parent = requireActiveDirectory(projectId, parentId);
        String name = normalizeName(request.name(), "LOGICAL_DIRECTORY_NAME_REQUIRED", "文件夹名称不能为空");
        assertDirectoryNameAvailable(projectId, parent.id(), name, null);
        String relativePath = joinRelative(parent.relativePath(), name);
        Long directoryId = logicalDirectoryRepository.insertDirectory(
            projectId, parent.id(), relativePath, name, parent.relativePath(),
            request.sortOrder() == null ? 0 : request.sortOrder(),
            "LOGICAL_OBJECT", false, userId);
        auditLogApplicationService.record(projectId, MODULE_CODE, "logical.directory.create",
            "LOGICAL_DIRECTORY", String.valueOf(directoryId), userId,
            Map.of("parentDirectoryId", parent.id(), "displayPath", relativePath));
        return toLogicalDirectoryResponse(requireDirectory(projectId, directoryId));
    }

    @Transactional
    public LogicalDirectoryResponse createLogicalDirectoryIdempotent(
        Long userId,
        Long projectId,
        String idempotencyKey,
        LogicalDirectoryCreateRequest request
    ) {
        requireConfirmed(request == null ? null : request.confirmed(), "LOGICAL_DIRECTORY_CONFIRM_REQUIRED");
        requireFileAction(userId, projectId, FileAction.CREATE_DIR);
        WorkspaceRecord workspace = requireWorkspace(projectId);
        Long parentId = request.parentDirectoryId() == null
            ? workspace.rootDirectoryId() : request.parentDirectoryId();
        LogicalDirectoryRecord parent = requireActiveDirectory(projectId, parentId);
        String name = normalizeName(
            request.name(), "LOGICAL_DIRECTORY_NAME_REQUIRED", "文件夹名称不能为空"
        );
        String normalizedKey = normalizeIdempotencyKey(idempotencyKey);
        String requestHash = sha256(projectId + ":" + parent.id() + ":" + name);
        repository.lockCopyActor(userId);
        Optional<ControlledNasRepository.DirectoryCreateOrigin> existing = repository
            .findDirectoryCreateOrigin(projectId, userId, normalizedKey);
        if (existing.isPresent()) {
            if (!Objects.equals(existing.get().requestHash(), requestHash)) {
                throw new BusinessException(
                    "FILE_IDEMPOTENCY_CONFLICT",
                    "相同幂等键已用于另一项文件操作",
                    HttpStatus.CONFLICT
                );
            }
            return toLogicalDirectoryResponse(requireDirectory(
                projectId, existing.get().directoryId()
            ));
        }
        assertDirectoryNameAvailable(projectId, parent.id(), name, null);
        String relativePath = joinRelative(parent.relativePath(), name);
        Long directoryId = logicalDirectoryRepository.insertDirectory(
            projectId, parent.id(), relativePath, name, parent.relativePath(),
            request.sortOrder() == null ? 0 : request.sortOrder(),
            "LOGICAL_OBJECT", false, userId
        );
        repository.insertDirectoryCreateOrigin(
            projectId,
            userId,
            directoryId,
            normalizedKey,
            requestHash,
            relativePath,
            TraceIdHolder.getTraceId()
        );
        auditLogApplicationService.record(
            projectId,
            MODULE_CODE,
            "logical.directory.create",
            "LOGICAL_DIRECTORY",
            String.valueOf(directoryId),
            userId,
            Map.of("parentDirectoryId", parent.id(), "displayPath", relativePath)
        );
        return toLogicalDirectoryResponse(requireDirectory(projectId, directoryId));
    }

    @Transactional
    public LogicalDirectoryResponse updateLogicalDirectory(
        Long userId,
        Long projectId,
        Long directoryId,
        LogicalDirectoryUpdateRequest request
    ) {
        requireConfirmed(request == null ? null : request.confirmed(), "LOGICAL_DIRECTORY_CONFIRM_REQUIRED");
        LogicalDirectoryRecord directory = requireActiveDirectory(projectId, directoryId);
        if (directory.root()) {
            throw new BusinessException("LOGICAL_DIRECTORY_ROOT_IMMUTABLE",
                "项目逻辑根目录不能移动或重命名", HttpStatus.BAD_REQUEST);
        }
        if (!directory.logicalObjectDirectory()) {
            throw new BusinessException("LOGICAL_DIRECTORY_LEGACY_UNSUPPORTED",
                "历史 NAS 目录仍按原有兼容链路管理", HttpStatus.PRECONDITION_FAILED);
        }
        Long targetParentId = request.parentDirectoryId() == null
            ? directory.parentId() : request.parentDirectoryId();
        LogicalDirectoryRecord parent = requireActiveDirectory(projectId, targetParentId);
        if (!Objects.equals(directory.parentId(), targetParentId)) {
            requireFileAction(userId, projectId, FileAction.MOVE);
        }
        String requestedName = request.name() == null || request.name().isBlank()
            ? directory.displayName()
            : normalizeName(request.name(), "LOGICAL_DIRECTORY_NAME_REQUIRED", "文件夹名称不能为空");
        if (!Objects.equals(directory.displayName(), requestedName)) {
            requireFileAction(userId, projectId, FileAction.RENAME);
        }
        if (Objects.equals(directory.parentId(), targetParentId)
            && Objects.equals(directory.displayName(), requestedName)) {
            requireFileAction(userId, projectId, FileAction.MOVE);
        }
        if (sameOrChild(parent.relativePath(), directory.relativePath())) {
            throw new BusinessException("LOGICAL_DIRECTORY_MOVE_INTO_SELF",
                "不能把文件夹移动到自身或子文件夹内", HttpStatus.BAD_REQUEST);
        }
        String name = requestedName;
        assertDirectoryNameAvailable(projectId, parent.id(), name, directory.id());
        String targetPath = joinRelative(parent.relativePath(), name);
        logicalDirectoryRepository.updateDirectoryTree(
            projectId, directory.id(), parent.id(), directory.relativePath(), targetPath,
            name, parent.relativePath(), request.sortOrder() == null ? directory.sortOrder() : request.sortOrder(), userId);
        auditLogApplicationService.record(projectId, MODULE_CODE, "logical.directory.update",
            "LOGICAL_DIRECTORY", String.valueOf(directory.id()), userId,
            Map.of("parentDirectoryId", parent.id(), "displayPath", targetPath));
        return toLogicalDirectoryResponse(requireDirectory(projectId, directory.id()));
    }

    @Transactional
    public NasWriteTrialStatusResponse updateWriteTrialConfig(
        Long userId,
        Long projectId,
        NasWriteTrialConfigRequest request
    ) {
        requireAdminRoleWithoutTrial(userId, projectId);
        TrialConfig config = normalizeTrialConfig(projectId, request, userId);
        repository.upsertTrialConfig(
            projectId,
            config.enabled(),
            toJson(config.allowedRelativeRoots()),
            toJson(config.allowedRoleCodes()),
            toJson(config.allowedUserIds()),
            config.trialModeNotice(),
            userId
        );
        auditLogApplicationService.record(projectId, MODULE_CODE, "nas.write.trial.update", "NAS_WRITE_TRIAL",
            String.valueOf(projectId), userId, Map.of(
                "enabled", config.enabled(),
                "allowedRelativeRoots", config.allowedRelativeRoots(),
                "allowedRoleCodes", config.allowedRoleCodes(),
                "allowedUserIds", config.allowedUserIds()
            ));
        AccessibleProject project = projectAccessApplicationService.requireAccessibleProject(userId, projectId);
        return toTrialStatus(userId, project, loadTrialConfig(projectId), "");
    }

    @Transactional
    public NasOperationResponse createDirectory(Long userId, Long projectId, DirectoryCreateRequest request) {
        requireConfirmed(request == null ? null : request.confirmed(), "DIRECTORY_CREATE_CONFIRM_REQUIRED");
        String parentPath = normalizeRelativePath(request == null ? null : request.parentPath(), true);
        String name = normalizeName(request == null ? null : request.name(), "NAS_DIRECTORY_NAME_REQUIRED", "文件夹名称不能为空");
        String targetRelativePath = joinRelative(parentPath, name);
        Optional<LogicalDirectoryRecord> logicalParent = logicalDirectoryRepository.findActiveByPath(projectId, parentPath);
        if (logicalParent.isPresent()) {
            requireFileAction(userId, projectId, FileAction.CREATE_DIR);
            assertDirectoryNameAvailable(projectId, logicalParent.get().id(), name, null);
            Long directoryId = logicalDirectoryRepository.insertDirectory(
                projectId, logicalParent.get().id(), targetRelativePath, name, parentPath,
                0, "LOGICAL_OBJECT", false, userId);
            return recordSuccess(userId, projectId, "DIRECTORY_CREATE", "DIRECTORY", directoryId, null,
                directoryId, null, null, null, name, targetRelativePath,
                "逻辑文件夹已创建，未在 NAS 或 MinIO 生成空目录对象");
        }
        throw new BusinessException(
            "LOGICAL_DIRECTORY_NOT_FOUND",
            "目标目录尚未进入统一目录台账，请刷新目录后重试",
            HttpStatus.NOT_FOUND
        );
    }

    @Transactional
    public NasOperationResponse uploadFile(
        Long userId,
        Long projectId,
        String parentPath,
        String fileKind,
        String discipline,
        String versionNo,
        MultipartFile file
    ) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException("NAS_UPLOAD_FILE_REQUIRED", "请选择要上传的文件", HttpStatus.BAD_REQUEST);
        }
        String normalizedParentPath = normalizeRelativePath(parentPath, true);
        String fileName = normalizeUploadName(file.getOriginalFilename());
        String targetRelativePath = joinRelative(normalizedParentPath, fileName);
        requireFileAction(userId, projectId, FileAction.UPLOAD);
        LogicalDirectoryRecord directory = ensureUploadDirectory(projectId, normalizedParentPath, userId);
        logicalDirectoryRepository.lockDirectory(projectId, directory.id());
        String checksum = checksum(file);
        String contentType = uploadContentType(file, fileName);
        String version = defaultVersion(versionNo);
        Optional<FileRecord> existing = repository.findActiveFileByDirectoryAndName(
            projectId, directory.id(), fileName);
        if (existing.isPresent()) {
            FileRecord current = existing.get();
            if (current.objectStored()
                && checksum.equalsIgnoreCase(current.activeObjectChecksum())
                && Objects.equals(file.getSize(), current.activeObjectSizeBytes())) {
                return recordSuccess(userId, projectId, "FILE_UPLOAD_IDEMPOTENT", "FILE",
                    current.id(), current.id(), null, null, null, null,
                    current.originalName(), current.logicalPath(),
                    "相同文件已完成对象主存写入，本次返回原文件且未生成重复版本",
                    new UploadStorageInfo(current.assetUuid(), current.activeObjectChecksum(),
                        "OBJECT_STORED", current.objectProvider(), current.activeObjectSizeBytes()));
            }
            throw new BusinessException("OBJECT_UPLOAD_FILE_EXISTS",
                "当前逻辑目录已有同名但内容不同的文件，本批不覆盖活跃版本", HttpStatus.CONFLICT);
        }
        String assetUuid = UUID.randomUUID().toString();
        StorageService.ObjectWriteResult object = writeUploadObject(projectId, assetUuid, fileName,
            checksum, contentType, file.getSize(), file);
        registerRollbackCompensation(object);
        Long fileId = repository.insertObjectUploadedFile(
            assetUuid,
            projectId,
            directory.id(),
            fileName,
            normalizeFileKind(fileKind, fileName),
            contentType,
            object.sizeBytes(),
            objectStorageUri(assetUuid),
            targetRelativePath,
            object.checksum(),
            blankToNull(discipline),
            version,
            userId
        );
        Long objectId = repository.upsertStorageObject(object, userId);
        if (objectId == null) {
            throw new BusinessException("OBJECT_UPLOAD_RECORD_FAILED", "对象存储记录写入失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
        Long objectVersionId = repository.insertActiveObjectVersion(fileId, objectId, version, object, userId);
        if (objectVersionId == null) {
            throw new BusinessException("OBJECT_UPLOAD_VERSION_FAILED",
                "活跃对象版本写入失败，新文件未对用户可见", HttpStatus.INTERNAL_SERVER_ERROR);
        }
        return recordSuccess(userId, projectId, "FILE_UPLOAD", "FILE", fileId, fileId,
            null, null, null, null, fileName, targetRelativePath,
            "文件已写入对象存储，未在真实 NAS 目录生成文件本体",
            new UploadStorageInfo(assetUuid, object.checksum(), "OBJECT_STORED", "OBJECT_STORAGE", object.sizeBytes()));
    }

    private StorageService.ObjectWriteResult writeUploadObject(
        Long projectId,
        String assetUuid,
        String fileName,
        String checksum,
        String contentType,
        Long sizeBytes,
        MultipartFile file
    ) {
        try {
            return storageService.writeUploadToObject(projectId, assetUuid, fileName, checksum,
                contentType, sizeBytes, file.getInputStream(), null);
        } catch (IOException exception) {
            throw sanitizedIo("OBJECT_UPLOAD_READ_FAILED", "上传文件读取失败，新增文件未写入");
        }
    }

    @Transactional
    public NasOperationResponse renameFile(Long userId, Long projectId, Long fileId, FileRenameRequest request) {
        requireConfirmed(request == null ? null : request.confirmed(), "FILE_RENAME_CONFIRM_REQUIRED");
        requireFileAction(userId, projectId, FileAction.RENAME);
        FileRecord file = requireActiveObjectFile(projectId, fileId, "重命名");
        String newName = normalizeName(request == null ? null : request.newName(), "NAS_FILE_NAME_REQUIRED", "文件名称不能为空");
        LogicalDirectoryRecord directory = resolveObjectFileDirectory(projectId, file, userId);
        Optional<FileRecord> duplicate = repository.findActiveFileByDirectoryAndName(projectId, directory.id(), newName);
        if (duplicate.isPresent() && !duplicate.get().id().equals(fileId)) {
            throw new BusinessException("OBJECT_FILE_RENAME_EXISTS", "当前逻辑目录已有同名文件", HttpStatus.CONFLICT);
        }
        String targetRelativePath = logicalFilePath(directory.relativePath(), newName);
        repository.updateObjectFileLogicalPosition(
            projectId, fileId, directory.id(), newName, targetRelativePath, userId);
        return recordSuccess(userId, projectId, "FILE_RENAME", "FILE", fileId, fileId,
            null, null, null, null, newName, targetRelativePath,
            "文件已逻辑重命名，活跃对象版本和 MinIO 对象保持不变");
    }

    @Transactional
    public NasOperationResponse moveFile(Long userId, Long projectId, Long fileId, FileMoveRequest request) {
        requireConfirmed(request == null ? null : request.confirmed(), "FILE_MOVE_CONFIRM_REQUIRED");
        requireFileAction(userId, projectId, FileAction.MOVE);
        FileRecord file = requireActiveObjectFile(projectId, fileId, "移动");
        String targetDirectory = normalizeRelativePath(request == null ? null : request.targetDirectory(), true);
        LogicalDirectoryRecord directory = ensureUploadDirectory(projectId, targetDirectory, userId);
        Optional<FileRecord> duplicate = repository.findActiveFileByDirectoryAndName(
            projectId, directory.id(), file.originalName());
        if (duplicate.isPresent() && !duplicate.get().id().equals(fileId)) {
            throw new BusinessException("OBJECT_FILE_MOVE_EXISTS", "目标逻辑目录已有同名文件", HttpStatus.CONFLICT);
        }
        String targetRelativePath = logicalFilePath(directory.relativePath(), file.originalName());
        repository.updateObjectFileLogicalPosition(
            projectId, fileId, directory.id(), file.originalName(), targetRelativePath, userId);
        return recordSuccess(userId, projectId, "FILE_MOVE", "FILE", fileId, fileId,
            directory.id(), null, null, null, file.originalName(), targetRelativePath,
            "文件已移动到目标逻辑目录，未复制或改名 MinIO 对象");
    }

    @Transactional
    public NasOperationResponse copyFile(Long userId, Long projectId, Long fileId, FileCopyRequest request) {
        requireConfirmed(request == null ? null : request.confirmed(), "FILE_COPY_CONFIRM_REQUIRED");
        requireFileAction(userId, projectId, FileAction.COPY);
        FileRecord source = requireActiveObjectFile(projectId, fileId, "复制");
        String checksum = firstText(source.activeObjectChecksum(), source.checksum());
        if (checksum == null) {
            throw new BusinessException(
                "OBJECT_FILE_COPY_CHECKSUM_REQUIRED",
                "源对象缺少内容校验值，不能安全复制。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        verifyReadableCopySource(source, checksum);
        String targetDirectory = normalizeRelativePath(
            request == null ? null : request.targetDirectory(), true);
        String targetName = request == null || request.targetName() == null
            || request.targetName().isBlank()
            ? source.originalName()
            : normalizeName(request.targetName(), "FILE_COPY_NAME_REQUIRED", "复制文件名称不能为空");
        String idempotencyKey = normalizeIdempotencyKey(
            request == null ? null : request.idempotencyKey());
        LogicalDirectoryRecord directory = ensureUploadDirectory(projectId, targetDirectory, userId);
        logicalDirectoryRepository.lockDirectory(projectId, directory.id());
        repository.lockCopyActor(userId);

        Optional<ControlledNasRepository.FileCopyOrigin> existingOrigin = repository
            .findCopyOrigin(projectId, userId, idempotencyKey);
        if (existingOrigin.isPresent()) {
            ControlledNasRepository.FileCopyOrigin origin = existingOrigin.get();
            FileRecord existingTarget = requireActiveObjectFile(
                projectId, origin.targetFileId(), "复用已完成的复制结果");
            if (!Objects.equals(origin.sourceFileId(), source.id())
                || !Objects.equals(existingTarget.logicalDirectoryId(), directory.id())
                || !Objects.equals(existingTarget.originalName(), targetName)
                || "QUARANTINED".equalsIgnoreCase(existingTarget.processStatus())) {
                throw new BusinessException(
                    "OBJECT_FILE_COPY_IDEMPOTENCY_CONFLICT",
                    "复制请求标识已用于其他目标。",
                    HttpStatus.CONFLICT
                );
            }
            return recordSuccess(userId, projectId, "FILE_COPY_IDEMPOTENT", "FILE",
                existingTarget.id(), existingTarget.id(), directory.id(), null,
                null, null, existingTarget.originalName(), existingTarget.logicalPath(),
                "复制已完成，本次未创建重复文件或对象版本");
        }

        Optional<FileRecord> duplicate = repository.findActiveFileByDirectoryAndName(
            projectId, directory.id(), targetName);
        if (duplicate.isPresent()) {
            throw new BusinessException(
                "OBJECT_FILE_COPY_EXISTS",
                "目标逻辑目录已有同名文件。",
                HttpStatus.CONFLICT
            );
        }
        Long sizeBytes = source.activeObjectSizeBytes() == null
            ? source.sizeBytes() : source.activeObjectSizeBytes();
        String versionLabel = defaultVersion(source.versionNo());
        String targetPath = logicalFilePath(directory.relativePath(), targetName);
        String targetAssetUuid = UUID.randomUUID().toString();
        Long targetFileId = repository.insertObjectUploadedFile(
            targetAssetUuid,
            projectId,
            directory.id(),
            targetName,
            source.fileKind(),
            source.mimeType(),
            sizeBytes,
            objectStorageUri(targetAssetUuid),
            targetPath,
            checksum,
            source.discipline(),
            versionLabel,
            userId
        );
        Long targetObjectVersionId = repository.insertCopiedObjectVersion(
            targetFileId,
            source.storageObjectId(),
            versionLabel,
            checksum,
            source.mimeType(),
            sizeBytes,
            userId
        );
        Long targetRevisionId = fileRevisionRepository.insert(
            new FileRevisionRepository.CreateRevision(
                projectId,
                targetFileId,
                1,
                versionLabel,
                null,
                "copy:" + UUID.randomUUID().toString().replace("-", ""),
                targetName,
                source.mimeType(),
                sizeBytes,
                checksum,
                "由平台逻辑复制创建",
                "READY",
                userId,
                Instant.now()
            )
        );
        revisionObjectBindingService.bindCurrent(
            projectId,
            targetFileId,
            targetRevisionId,
            targetObjectVersionId,
            checksum,
            "COPY_REUSE",
            userId
        );
        fileRevisionRepository.updateCurrentRevision(
            projectId, targetFileId, targetRevisionId, userId);
        repository.insertCopyOrigin(
            projectId,
            source.id(),
            source.currentRevisionId(),
            source.activeObjectVersionId(),
            targetFileId,
            targetRevisionId,
            targetObjectVersionId,
            idempotencyKey,
            userId
        );
        return recordSuccess(userId, projectId, "FILE_COPY", "FILE",
            targetFileId, targetFileId, directory.id(), null,
            null, null, targetName, targetPath,
            "文件已建立独立台账，复用不可变对象且未复制 MinIO 字节");
    }

    @Transactional
    public NasOperationResponse quarantineFile(Long userId, Long projectId, Long fileId, FileQuarantineRequest request) {
        requireConfirmed(request == null ? null : request.confirmed(), "FILE_QUARANTINE_CONFIRM_REQUIRED");
        requireFileAction(userId, projectId, FileAction.TRASH);
        FileRecord file = requireActiveObjectFile(projectId, fileId, "移入回收站");
        String originalRelativePath = file.logicalPath();
        String quarantineReference = "logical-trash/" + UUID.randomUUID().toString().replace("-", "");
        Long quarantineId = repository.insertQuarantineRecord(projectId, "FILE", fileId,
            file.logicalDirectoryId(), originalRelativePath, quarantineReference, file.originalName(),
            request == null ? null : request.reason(), Instant.now().plus(30, ChronoUnit.DAYS), userId);
        repository.markObjectFileQuarantined(projectId, fileId, quarantineId, userId);
        repository.markBindingsFileQuarantined(projectId, fileId, userId);
        return recordSuccess(userId, projectId, "FILE_QUARANTINE", "FILE", fileId, fileId,
            file.logicalDirectoryId(), quarantineId, null, null, file.originalName(), originalRelativePath,
            "文件已逻辑移入回收站，MinIO 原始对象未删除");
    }

    @Transactional
    public NasOperationResponse renameDirectory(Long userId, Long projectId, DirectoryRenameRequest request) {
        requireConfirmed(request == null ? null : request.confirmed(), "DIRECTORY_RENAME_CONFIRM_REQUIRED");
        String sourceRelativePath = normalizeRelativePath(request == null ? null : request.sourcePath(), false);
        String newName = normalizeName(request == null ? null : request.newName(), "NAS_DIRECTORY_NAME_REQUIRED", "文件夹名称不能为空");
        String targetRelativePath = parentPath(sourceRelativePath).isBlank()
            ? newName
            : parentPath(sourceRelativePath) + "/" + newName;
        Optional<LogicalDirectoryRecord> logicalSource = logicalDirectoryRepository.findActiveByPath(projectId, sourceRelativePath);
        if (logicalSource.isPresent() && logicalSource.get().logicalObjectDirectory()) {
            requireFileAction(userId, projectId, FileAction.RENAME);
            LogicalDirectoryRecord sourceDirectory = logicalSource.get();
            if (sourceDirectory.root()) {
                throw new BusinessException("LOGICAL_DIRECTORY_ROOT_IMMUTABLE", "项目逻辑根目录不能重命名", HttpStatus.BAD_REQUEST);
            }
            LogicalDirectoryRecord parent = requireActiveDirectory(projectId, sourceDirectory.parentId());
            assertDirectoryNameAvailable(projectId, parent.id(), newName, sourceDirectory.id());
            logicalDirectoryRepository.updateDirectoryTree(
                projectId, sourceDirectory.id(), parent.id(), sourceRelativePath, targetRelativePath,
                newName, parent.relativePath(), sourceDirectory.sortOrder(), userId);
            return recordSuccess(userId, projectId, "DIRECTORY_RENAME", "DIRECTORY",
                sourceDirectory.id(), null, sourceDirectory.id(), null, null, null,
                newName, targetRelativePath, "逻辑文件夹已重命名，未改名 NAS 或 MinIO 对象");
        }
        throw nasSourceMutationForbidden();
    }

    @Transactional
    public NasOperationResponse moveDirectory(Long userId, Long projectId, DirectoryMoveRequest request) {
        requireConfirmed(request == null ? null : request.confirmed(), "DIRECTORY_MOVE_CONFIRM_REQUIRED");
        String sourceRelativePath = normalizeRelativePath(request == null ? null : request.sourcePath(), false);
        String targetParentRelativePath = normalizeRelativePath(request == null ? null : request.targetDirectory(), true);
        String displayName = leafName(sourceRelativePath);
        String targetRelativePath = joinRelative(targetParentRelativePath, displayName);
        Optional<LogicalDirectoryRecord> logicalSource = logicalDirectoryRepository.findActiveByPath(projectId, sourceRelativePath);
        if (logicalSource.isPresent() && logicalSource.get().logicalObjectDirectory()) {
            requireFileAction(userId, projectId, FileAction.MOVE);
            LogicalDirectoryRecord sourceDirectory = logicalSource.get();
            if (sourceDirectory.root()) {
                throw new BusinessException("LOGICAL_DIRECTORY_ROOT_IMMUTABLE", "项目逻辑根目录不能移动", HttpStatus.BAD_REQUEST);
            }
            LogicalDirectoryRecord targetParent = requireActiveDirectoryByPath(projectId, targetParentRelativePath);
            if (sameOrChild(targetParent.relativePath(), sourceDirectory.relativePath())) {
                throw new BusinessException("LOGICAL_DIRECTORY_MOVE_INTO_SELF", "不能把文件夹移动到自身或子文件夹内", HttpStatus.BAD_REQUEST);
            }
            assertDirectoryNameAvailable(projectId, targetParent.id(), displayName, sourceDirectory.id());
            logicalDirectoryRepository.updateDirectoryTree(
                projectId, sourceDirectory.id(), targetParent.id(), sourceRelativePath, targetRelativePath,
                displayName, targetParent.relativePath(), sourceDirectory.sortOrder(), userId);
            return recordSuccess(userId, projectId, "DIRECTORY_MOVE", "DIRECTORY",
                sourceDirectory.id(), null, sourceDirectory.id(), null, null, null,
                displayName, targetRelativePath, "逻辑文件夹已移动，未复制或移动 MinIO 对象");
        }
        throw nasSourceMutationForbidden();
    }

    @Transactional
    public NasOperationResponse quarantineDirectory(Long userId, Long projectId, DirectoryQuarantineRequest request) {
        requireConfirmed(request == null ? null : request.confirmed(), "DIRECTORY_QUARANTINE_CONFIRM_REQUIRED");
        String sourceRelativePath = normalizeRelativePath(request == null ? null : request.sourcePath(), false);
        Optional<LogicalDirectoryRecord> logicalSource = logicalDirectoryRepository.findActiveByPath(projectId, sourceRelativePath);
        if (logicalSource.isPresent() && logicalSource.get().logicalObjectDirectory()) {
            requireFileAction(userId, projectId, FileAction.TRASH);
            LogicalDirectoryRecord sourceDirectory = logicalSource.get();
            if (sourceDirectory.root()) {
                throw new BusinessException("LOGICAL_DIRECTORY_ROOT_IMMUTABLE", "项目逻辑根目录不能移入回收站", HttpStatus.BAD_REQUEST);
            }
            String quarantineReference = "logical-trash/" + UUID.randomUUID().toString().replace("-", "");
            Long quarantineId = repository.insertQuarantineRecord(projectId, "DIRECTORY", null,
                sourceDirectory.id(), sourceRelativePath, quarantineReference, sourceDirectory.displayName(),
                request == null ? null : request.reason(), Instant.now().plus(30, ChronoUnit.DAYS), userId);
            logicalDirectoryRepository.markSubtreeTombstone(
                projectId, sourceDirectory.id(), sourceRelativePath, quarantineId, userId);
            return recordSuccess(userId, projectId, "DIRECTORY_QUARANTINE", "DIRECTORY",
                sourceDirectory.id(), null, sourceDirectory.id(), quarantineId, null, null,
                sourceDirectory.displayName(), sourceRelativePath,
                "逻辑文件夹已移入回收站，不删除 NAS 文件或 MinIO 对象");
        }
        throw nasSourceMutationForbidden();
    }

    @Transactional
    public NasOperationResponse restoreQuarantine(
        Long userId,
        Long projectId,
        Long quarantineRecordId,
        Boolean confirmed
    ) {
        requireConfirmed(confirmed, "QUARANTINE_RESTORE_CONFIRM_REQUIRED");
        requireFileAction(userId, projectId, FileAction.RESTORE);
        QuarantineRecord record = repository.findQuarantineRecord(projectId, quarantineRecordId)
            .orElseThrow(() -> new BusinessException("NAS_QUARANTINE_NOT_FOUND", "回收站记录不存在", HttpStatus.NOT_FOUND));
        if (!"QUARANTINED".equalsIgnoreCase(record.status())) {
            throw new BusinessException("NAS_QUARANTINE_STATUS_INVALID", "当前回收站记录不能恢复", HttpStatus.BAD_REQUEST);
        }
        if ("FILE".equalsIgnoreCase(record.targetType()) && record.fileId() != null) {
            FileRecord file = requireFile(projectId, record.fileId());
            if (file.objectStored()) {
                if (file.logicalDirectoryId() != null
                    && repository.findActiveFileByDirectoryAndName(
                        projectId, file.logicalDirectoryId(), file.originalName()
                    ).isPresent()) {
                    throw new BusinessException(
                        "RESTORE_NAME_CONFLICT",
                        "原目录已存在同名文件，请先重命名或删除当前文件后再恢复",
                        HttpStatus.CONFLICT
                    );
                }
                repository.restoreObjectFile(projectId, record.fileId(), quarantineRecordId, userId);
                repository.restoreBindingsForFile(projectId, record.fileId(), userId);
                repository.markQuarantineRestored(projectId, quarantineRecordId, userId, null);
                return recordSuccess(userId, projectId, "QUARANTINE_RESTORE", "FILE",
                    record.fileId(), record.fileId(), file.logicalDirectoryId(), quarantineRecordId,
                    null, null, file.originalName(), record.originalRelativePath(),
                    "对象主存文件已逻辑恢复，MinIO 对象未重写");
            }
        }
        if ("DIRECTORY".equalsIgnoreCase(record.targetType()) && record.directoryId() != null) {
            Optional<LogicalDirectoryRecord> directory = logicalDirectoryRepository.findById(
                projectId, record.directoryId());
            if (directory.isPresent() && directory.get().logicalObjectDirectory()) {
                try {
                    logicalDirectoryRepository.restoreSubtree(projectId, quarantineRecordId, userId);
                } catch (DuplicateKeyException conflict) {
                    throw new BusinessException(
                        "RESTORE_NAME_CONFLICT",
                        "原目录已存在同名文件或文件夹，请先处理冲突后再恢复",
                        HttpStatus.CONFLICT
                    );
                }
                repository.markQuarantineRestored(projectId, quarantineRecordId, userId, null);
                return recordSuccess(userId, projectId, "QUARANTINE_RESTORE", "DIRECTORY",
                    record.directoryId(), null, record.directoryId(), quarantineRecordId,
                    null, null, record.displayName(), record.originalRelativePath(),
                    "逻辑文件夹已恢复，文件对象未复制或删除");
            }
        }
        throw nasSourceMutationForbidden();
    }

    public List<NasOperationRecordResponse> listOperations(Long userId, Long projectId, Integer limit) {
        projectAccessApplicationService.requireAccessibleProject(userId, projectId);
        return repository.listOperations(projectId, limit == null ? 50 : limit);
    }

    public List<NasQuarantineRecordResponse> listQuarantineRecords(Long userId, Long projectId, String status, Integer limit) {
        return listQuarantineRecords(userId, projectId, status, limit, 0);
    }

    public List<NasQuarantineRecordResponse> listQuarantineRecords(
        Long userId,
        Long projectId,
        String status,
        Integer limit,
        Integer offset
    ) {
        projectAccessApplicationService.requireAccessibleProject(userId, projectId);
        return repository.listQuarantineRecords(
            projectId,
            blankToNull(status),
            limit == null ? 50 : limit,
            offset == null ? 0 : offset
        );
    }

    private void updateDirectoryMetadata(
        Long projectId,
        String sourceRelativePath,
        String targetRelativePath,
        String displayName,
        Long userId
    ) {
        if (repository.findDirectory(projectId, sourceRelativePath).isPresent()) {
            repository.updateDirectoryPrefix(projectId, sourceRelativePath, targetRelativePath, displayName, userId);
        } else if (!repository.activeDirectoryExists(projectId, targetRelativePath)) {
            repository.insertDirectory(projectId, targetRelativePath, displayName, parentPath(targetRelativePath), userId);
        }
    }

    private NasOperationResponse recordSuccess(
        Long userId,
        Long projectId,
        String operationType,
        String targetType,
        Long targetId,
        Long fileId,
        Long directoryId,
        Long quarantineRecordId,
        Path source,
        Path target,
        String displayName,
        String displayPath,
        String message
    ) {
        return recordSuccess(userId, projectId, operationType, targetType, targetId, fileId,
            directoryId, quarantineRecordId, source, target, displayName, displayPath, message, null);
    }

    private NasOperationResponse recordSuccess(
        Long userId,
        Long projectId,
        String operationType,
        String targetType,
        Long targetId,
        Long fileId,
        Long directoryId,
        Long quarantineRecordId,
        Path source,
        Path target,
        String displayName,
        String displayPath,
        String message,
        UploadStorageInfo storageInfo
    ) {
        String targetHash = target == null ? null : sha256(target.toString());
        String sourceHash = source == null ? null : sha256(source.toString());
        Long operationId = repository.insertOperation(projectId, operationType, targetType, targetId, fileId,
            directoryId, quarantineRecordId, sourceHash, targetHash,
            source == null ? null : safeDisplayPath(source),
            displayPath, "SUCCEEDED", message, null, TraceIdHolder.getTraceId(), userId);
        auditLogApplicationService.record(projectId, MODULE_CODE, actionCode(operationType), "NAS_OPERATION",
            String.valueOf(operationId), userId, Map.of(
                "operationType", operationType,
                "targetType", targetType,
                "targetId", targetId == null ? "" : targetId,
                "displayPath", displayPath == null ? "" : displayPath,
                "quarantineRecordId", quarantineRecordId == null ? "" : quarantineRecordId
            ));
        return new NasOperationResponse(operationId, projectId, operationType, targetType, targetId, fileId,
            directoryId, quarantineRecordId, "SUCCEEDED", displayName, displayPath,
            pathHint(displayPath), message, TraceIdHolder.getTraceId(), Instant.now(),
            storageInfo == null ? null : storageInfo.assetUuid(),
            storageInfo == null ? null : storageInfo.checksum(),
            storageInfo == null ? null : storageInfo.storageStatus(),
            storageInfo == null ? null : storageInfo.storageProvider(),
            storageInfo == null ? null : storageInfo.sizeBytes());
    }

    private String actionCode(String operationType) {
        return "nas." + operationType.toLowerCase(Locale.ROOT).replace('_', '.');
    }

    private TrialConfig normalizeTrialConfig(Long projectId, NasWriteTrialConfigRequest request, Long operatorId) {
        boolean enabled = request != null && Boolean.TRUE.equals(request.enabled());
        List<String> roots = normalizeTrialRoots(request == null ? null : request.allowedRelativeRoots());
        List<String> roleCodes = normalizeTrialRoleCodes(request == null ? null : request.allowedRoleCodes());
        List<Long> userIds = normalizeTrialUserIds(request == null ? null : request.allowedUserIds());
        String notice = blankToNull(request == null ? null : request.trialModeNotice());
        if (notice != null && notice.length() > 512) {
            throw new BusinessException("NAS_WRITE_TRIAL_NOTICE_TOO_LONG", "灰度提示不能超过 512 个字符", HttpStatus.BAD_REQUEST);
        }
        return new TrialConfig(projectId, enabled, roots, roleCodes, userIds, notice, Instant.now(), operatorId);
    }

    private NasWriteTrialStatusResponse toTrialStatus(
        Long userId,
        AccessibleProject project,
        TrialConfig config,
        String checkedDirectory
    ) {
        Optional<WorkspaceRecord> workspace = logicalDirectoryRepository.findWorkspace(project.id());
        Optional<LogicalDirectoryRecord> directory = logicalDirectoryRepository.findActiveByPath(
            project.id(), checkedDirectory);
        boolean logicalObjectMode = directory.map(LogicalDirectoryRecord::logicalObjectDirectory).orElse(false);
        boolean workspaceAvailable = workspace.isPresent();
        boolean objectPrimaryReady = workspace
            .map(value -> "OBJECT_PRIMARY".equalsIgnoreCase(value.storageMode())
                && "READY".equalsIgnoreCase(value.workspaceStatus()))
            .orElse(false);
        boolean directoryRegistered = directory.isPresent();
        boolean canCreateDirectory = directoryRegistered
            && workspaceAvailable
            && isFileActionAllowed(userId, project.id(), FileAction.CREATE_DIR);
        boolean canUploadObject = directoryRegistered
            && workspaceAvailable
            && isFileActionAllowed(userId, project.id(), FileAction.UPLOAD);
        boolean canRenameDirectory = workspaceAvailable
            && isFileActionAllowed(userId, project.id(), FileAction.RENAME);
        boolean canMoveDirectory = workspaceAvailable
            && isFileActionAllowed(userId, project.id(), FileAction.MOVE);
        boolean canTrashDirectory = workspaceAvailable
            && isFileActionAllowed(userId, project.id(), FileAction.TRASH);
        boolean canRestore = workspaceAvailable
            && isFileActionAllowed(userId, project.id(), FileAction.RESTORE);
        boolean canManageObjectFiles = workspaceAvailable && (
            canRenameDirectory
                || canMoveDirectory
                || canTrashDirectory
                || canRestore
                || isFileActionAllowed(userId, project.id(), FileAction.COPY)
        );
        boolean roleAllowed = canCreateDirectory || canUploadObject || canManageObjectFiles;
        boolean accountAllowed = config.allowedUserIds().isEmpty() || config.allowedUserIds().contains(userId);
        boolean directoryAllowed = isAllowedByTrialRoots(checkedDirectory, config.allowedRelativeRoots());
        boolean canWrite = canCreateDirectory;
        String disabledReason;
        if (!directoryRegistered) {
            disabledReason = "当前目录尚未进入统一目录台账，请刷新后重试。";
        } else if (!workspaceAvailable) {
            disabledReason = "当前项目尚未建立统一文件工作区。";
        } else if (!canCreateDirectory && !canUploadObject && !canManageObjectFiles) {
            disabledReason = "当前账号没有文件管理权限。";
        } else {
            disabledReason = "";
        }
        return new NasWriteTrialStatusResponse(
            project.id(),
            config.enabled(),
            config.allowedRelativeRoots(),
            config.allowedRoleCodes(),
            config.allowedUserIds(),
            config.trialModeNotice(),
            project.roleCode(),
            roleAllowed,
            accountAllowed,
            directoryAllowed,
            canWrite,
            checkedDirectory,
            disabledReason,
            TraceIdHolder.getTraceId(),
            config.updatedAt(),
            logicalObjectMode ? "OBJECT_PRIMARY_LOGICAL" : "LEGACY_NAS",
            directory.map(LogicalDirectoryRecord::id).orElse(null),
            objectPrimaryReady,
            canUploadObject,
            canManageObjectFiles,
            canCreateDirectory,
            canRenameDirectory,
            canMoveDirectory,
            canTrashDirectory,
            canRestore
        );
    }

    private String trialDisabledReason(
        TrialConfig config,
        boolean baseRoleAllowed,
        boolean roleAllowed,
        boolean accountAllowed,
        boolean directoryAllowed
    ) {
        if (!config.enabled()) return "当前项目未开启真实 NAS 写入灰度。";
        if (!baseRoleAllowed) return "当前项目角色只能查看，不能操作公司 NAS 文件。";
        if (!roleAllowed) return "当前项目角色未纳入 NAS 写入灰度角色范围。";
        if (!accountAllowed) return "当前账号未纳入 NAS 写入灰度账号范围。";
        if (!directoryAllowed) return "当前目录不在本项目 NAS 写入灰度允许范围内。";
        return "";
    }

    private List<String> normalizeTrialRoots(List<String> roots) {
        if (roots == null || roots.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String root : roots) {
            normalized.add(normalizeRelativePath(root, true));
        }
        return List.copyOf(normalized);
    }

    private List<String> normalizeTrialRoleCodes(List<String> roleCodes) {
        if (roleCodes == null || roleCodes.isEmpty()) {
            return DEFAULT_TRIAL_ROLES;
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String roleCode : roleCodes) {
            String next = roleCode == null ? "" : roleCode.trim().toUpperCase(Locale.ROOT);
            if (!LEGACY_NAS_WRITE_ROLES.contains(next)) {
                throw new BusinessException("NAS_WRITE_TRIAL_ROLE_INVALID", "灰度角色只能是 DELIVERY_ENGINEER 或 PROJECT_ADMIN", HttpStatus.BAD_REQUEST);
            }
            normalized.add(next);
        }
        return List.copyOf(normalized);
    }

    private List<Long> normalizeTrialUserIds(List<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<Long> normalized = new LinkedHashSet<>();
        for (Long userId : userIds) {
            if (userId == null || userId <= 0) {
                throw new BusinessException("NAS_WRITE_TRIAL_USER_INVALID", "灰度账号 ID 不合法", HttpStatus.BAD_REQUEST);
            }
            normalized.add(userId);
        }
        return List.copyOf(normalized);
    }

    private void requireTrialWriteAllowed(Long userId, Long projectId, Set<String> baseRoles, List<String> relativePaths) {
        AccessibleProject project = requireBaseRole(userId, projectId, baseRoles);
        TrialConfig config = loadTrialConfig(projectId);
        if (!config.enabled()) {
            throw new BusinessException("NAS_WRITE_TRIAL_DISABLED", "当前项目未开启真实 NAS 写入灰度，平台未执行任何 NAS 写操作", HttpStatus.FORBIDDEN);
        }
        if (!config.allowedRoleCodes().contains(project.roleCode())) {
            throw new BusinessException("NAS_WRITE_TRIAL_ROLE_FORBIDDEN", "当前项目角色未纳入 NAS 写入灰度范围", HttpStatus.FORBIDDEN);
        }
        if (!config.allowedUserIds().isEmpty() && !config.allowedUserIds().contains(userId)) {
            throw new BusinessException("NAS_WRITE_TRIAL_ACCOUNT_FORBIDDEN", "当前账号未纳入 NAS 写入灰度范围", HttpStatus.FORBIDDEN);
        }
        for (String path : relativePaths == null ? List.<String>of() : relativePaths) {
            String normalized = normalizeRelativePath(path, true);
            if (!isAllowedByTrialRoots(normalized, config.allowedRelativeRoots())) {
                throw new BusinessException("NAS_WRITE_TRIAL_DIRECTORY_FORBIDDEN", "目标目录不在本项目 NAS 写入灰度允许范围内", HttpStatus.FORBIDDEN);
            }
        }
    }

    private boolean isAllowedByTrialRoots(String relativePath, List<String> allowedRoots) {
        if (allowedRoots == null || allowedRoots.isEmpty()) {
            return false;
        }
        String normalized = normalizeRelativePath(relativePath, true);
        for (String root : allowedRoots) {
            if (root == null) continue;
            String allowedRoot = normalizeRelativePath(root, true);
            if (allowedRoot.isBlank() || sameOrChild(normalized, allowedRoot)) {
                return true;
            }
        }
        return false;
    }

    private TrialConfig loadTrialConfig(Long projectId) {
        return repository.findTrialConfig(projectId)
            .map(this::toTrialConfig)
            .orElseGet(() -> new TrialConfig(
                projectId,
                false,
                List.of(),
                DEFAULT_TRIAL_ROLES,
                List.of(),
                "当前项目未开启真实 NAS 写入灰度。",
                null,
                null
            ));
    }

    private WorkspaceRecord requireWorkspace(Long projectId) {
        return logicalDirectoryRepository.findWorkspace(projectId)
            .orElseThrow(() -> new BusinessException("OBJECT_PRIMARY_WORKSPACE_MISSING",
                "当前项目尚未建立受控对象存储工作区", HttpStatus.PRECONDITION_FAILED));
    }

    private LogicalDirectoryRecord resolveObjectFileDirectory(Long projectId, FileRecord file, Long operatorId) {
        if (file.logicalDirectoryId() != null) {
            return requireActiveDirectory(projectId, file.logicalDirectoryId());
        }
        List<String> mappingRoots = pathMappingRepository.list(projectId, true).stream()
            .map(PathMappingResponse::nasPath)
            .filter(Objects::nonNull)
            .toList();
        String parentPath = objectFileDirectoryPathResolver.resolveParent(file.logicalPath(), mappingRoots)
            .orElseThrow(() -> new BusinessException(
                "OBJECT_FILE_LOGICAL_PATH_UNRESOLVED",
                "历史文件目录无法安全识别，请在数据质量中处理",
                HttpStatus.PRECONDITION_FAILED
            ));
        return ensureUploadDirectory(projectId, parentPath, operatorId);
    }

    private LogicalDirectoryRecord ensureUploadDirectory(Long projectId, String relativePath, Long operatorId) {
        String normalized = normalizeRelativePath(relativePath, true);
        Optional<LogicalDirectoryRecord> existing = logicalDirectoryRepository.findActiveByPath(projectId, normalized);
        if (existing.isPresent()) {
            return existing.get();
        }
        WorkspaceRecord workspace = requireWorkspace(projectId);
        if ("OBJECT_PRIMARY".equalsIgnoreCase(workspace.storageMode())) {
            throw new BusinessException("LOGICAL_DIRECTORY_NOT_FOUND",
                "目标逻辑文件夹不存在，请先创建文件夹", HttpStatus.NOT_FOUND);
        }
        LogicalDirectoryRecord parent = requireActiveDirectory(projectId, workspace.rootDirectoryId());
        String currentPath = "";
        for (String segment : normalized.isBlank() ? List.<String>of() : List.of(normalized.split("/"))) {
            validateSegment(segment);
            currentPath = joinRelative(currentPath, segment);
            Optional<LogicalDirectoryRecord> current = logicalDirectoryRepository.findActiveByPath(projectId, currentPath);
            if (current.isPresent()) {
                parent = current.get();
                continue;
            }
            try {
                Long directoryId = logicalDirectoryRepository.insertDirectory(
                    projectId, parent.id(), currentPath, segment, parent.relativePath(),
                    0, "LEGACY_NAS", false, operatorId);
                parent = requireActiveDirectory(projectId, directoryId);
            } catch (DataIntegrityViolationException exception) {
                parent = requireActiveDirectoryByPath(projectId, currentPath);
            }
        }
        return parent;
    }

    private LogicalDirectoryRecord requireDirectory(Long projectId, Long directoryId) {
        if (directoryId == null) {
            throw new BusinessException("LOGICAL_DIRECTORY_REQUIRED", "请选择项目逻辑文件夹", HttpStatus.BAD_REQUEST);
        }
        return logicalDirectoryRepository.findById(projectId, directoryId)
            .orElseThrow(() -> new BusinessException("LOGICAL_DIRECTORY_NOT_FOUND",
                "逻辑文件夹不存在或不属于当前项目", HttpStatus.NOT_FOUND));
    }

    private LogicalDirectoryRecord requireActiveDirectory(Long projectId, Long directoryId) {
        LogicalDirectoryRecord directory = requireDirectory(projectId, directoryId);
        if (!directory.active()) {
            throw new BusinessException("LOGICAL_DIRECTORY_NOT_ACTIVE",
                "逻辑文件夹已在回收站或当前不可用", HttpStatus.PRECONDITION_FAILED);
        }
        return directory;
    }

    private LogicalDirectoryRecord requireActiveDirectoryByPath(Long projectId, String relativePath) {
        return logicalDirectoryRepository.findActiveByPath(projectId, relativePath)
            .orElseThrow(() -> new BusinessException("LOGICAL_DIRECTORY_NOT_FOUND",
                "目标逻辑文件夹不存在或不属于当前项目", HttpStatus.NOT_FOUND));
    }

    private void assertDirectoryNameAvailable(Long projectId, Long parentId, String name, Long excludedId) {
        if (logicalDirectoryRepository.activeSiblingNameExists(projectId, parentId, name, excludedId)) {
            throw new BusinessException("LOGICAL_DIRECTORY_NAME_DUPLICATED",
                "同一上级目录下已有同名文件夹", HttpStatus.CONFLICT);
        }
    }

    private LogicalDirectoryResponse toLogicalDirectoryResponse(LogicalDirectoryRecord directory) {
        return new LogicalDirectoryResponse(
            directory.id(),
            directory.projectId(),
            directory.parentId(),
            directory.displayName(),
            directory.relativePath(),
            directory.root() ? "project_root" : "project_relative_path",
            directory.sortOrder(),
            directory.status(),
            directory.directoryMode(),
            directory.root()
        );
    }

    private String logicalFilePath(String directoryPath, String fileName) {
        return joinRelative(directoryPath == null ? "" : directoryPath, fileName);
    }

    private void requireConfirmed(Boolean confirmed, String code) {
        if (!Boolean.TRUE.equals(confirmed)) {
            throw new BusinessException(code, "该写操作必须由用户明确确认", HttpStatus.BAD_REQUEST);
        }
    }

    private void registerRollbackCompensation(StorageService.ObjectWriteResult object) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            storageService.removeUncommittedUploadObject(object);
            throw new BusinessException("OBJECT_UPLOAD_TRANSACTION_REQUIRED",
                "对象主存写入必须在受控事务中执行", HttpStatus.INTERNAL_SERVER_ERROR);
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != TransactionSynchronization.STATUS_COMMITTED) {
                    storageService.removeUncommittedUploadObject(object);
                }
            }
        });
    }

    private TrialConfig toTrialConfig(TrialConfigRecord record) {
        return new TrialConfig(
            record.projectId(),
            record.enabled(),
            parseStringList(record.allowedRelativeRootsJson()),
            parseStringList(record.allowedRoleCodesJson()),
            parseLongList(record.allowedUserIdsJson()),
            record.trialModeNotice(),
            record.updatedAt(),
            record.updatedBy()
        );
    }

    private List<String> parseStringList(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(raw, STRING_LIST_TYPE);
        } catch (JsonProcessingException exception) {
            throw new BusinessException("NAS_WRITE_TRIAL_CONFIG_INVALID", "NAS 写入灰度配置格式错误", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private List<Long> parseLongList(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(raw, LONG_LIST_TYPE);
        } catch (JsonProcessingException exception) {
            throw new BusinessException("NAS_WRITE_TRIAL_CONFIG_INVALID", "NAS 写入灰度配置格式错误", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new BusinessException("NAS_WRITE_TRIAL_CONFIG_SERIALIZE_FAILED", "NAS 写入灰度配置保存失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private AccessibleProject requireAdminRoleWithoutTrial(Long userId, Long projectId) {
        return requireBaseRole(userId, projectId, LOGICAL_ADMIN_ROLES);
    }

    private AccessibleProject requireFileAction(
        Long userId,
        Long projectId,
        FileAction action
    ) {
        AccessibleProject project = projectAccessApplicationService.requireAccessibleProject(userId, projectId);
        projectAuthorizationApplicationService.requireAllowed(
            userId,
            projectId,
            action.permissionCode(),
            "PROJECT"
        );
        return project;
    }

    private boolean isFileActionAllowed(Long userId, Long projectId, FileAction action) {
        return projectAuthorizationApplicationService.isAllowed(
            userId,
            projectId,
            action.permissionCode(),
            "PROJECT"
        );
    }

    private AccessibleProject requireBaseRole(Long userId, Long projectId, Set<String> allowedRoles) {
        AccessibleProject project = projectAccessApplicationService.requireAccessibleProject(userId, projectId);
        if (allowedRoles.equals(LOGICAL_ADMIN_ROLES) && !LOGICAL_ADMIN_ROLES.contains(project.roleCode())) {
            throw new BusinessException("NAS_ADMIN_WRITE_FORBIDDEN", "删除到回收站和恢复仅限项目管理员", HttpStatus.FORBIDDEN);
        }
        if (!allowedRoles.equals(LOGICAL_ADMIN_ROLES) && !allowedRoles.contains(project.roleCode())) {
            throw new BusinessException("NAS_WRITE_FORBIDDEN", "当前项目角色只能查看，不能操作公司 NAS 文件", HttpStatus.FORBIDDEN);
        }
        return project;
    }

    private ProjectRoot resolveProjectRoot(Long projectId) {
        List<PathMappingResponse> mappings = pathMappingRepository.list(projectId, true);
        if (mappings.isEmpty()) {
            throw new BusinessException("NAS_PROJECT_ROOT_MISSING", "当前项目尚未配置 NAS 根目录映射", HttpStatus.BAD_REQUEST);
        }
        String configured = stripNasScheme(mappings.getFirst().nasPath());
        try {
            Path root = Path.of(configured).toAbsolutePath().normalize();
            if (!Files.isDirectory(root)) {
                throw new BusinessException("NAS_PROJECT_ROOT_UNAVAILABLE", "当前项目 NAS 根目录不可用", HttpStatus.BAD_REQUEST);
            }
            Path realRoot = root.toRealPath();
            return new ProjectRoot(realRoot);
        } catch (IOException exception) {
            throw new BusinessException("NAS_PROJECT_ROOT_UNAVAILABLE", "当前项目 NAS 根目录不可用", HttpStatus.BAD_REQUEST);
        }
    }

    private FileRecord requireFile(Long projectId, Long fileId) {
        return repository.findFile(projectId, fileId)
            .orElseThrow(() -> new BusinessException("NAS_FILE_NOT_FOUND", "文件不存在或不属于当前项目", HttpStatus.NOT_FOUND));
    }

    private FileRecord requireActiveObjectFile(Long projectId, Long fileId, String operationName) {
        FileRecord file = requireFile(projectId, fileId);
        if ("QUARANTINED".equalsIgnoreCase(file.processStatus())) {
            throw new BusinessException(
                "OBJECT_FILE_QUARANTINED",
                "文件已在回收站，不能" + operationName + "。",
                HttpStatus.CONFLICT
            );
        }
        if (!file.objectStored() || !"MINIO".equalsIgnoreCase(file.objectProvider())) {
            throw nasSourceMutationForbidden();
        }
        return file;
    }

    private void verifyReadableCopySource(FileRecord source, String checksum) {
        StorageService.StoredResource stored = storageService.openExactObjectVersion(
            source.id(), source.activeObjectVersionId(), checksum, source.mimeType());
        try (InputStream ignored = stored.resource().getInputStream()) {
            // Opening and immediately closing the pinned stream proves that the object still exists.
        } catch (IOException exception) {
            throw sanitizedIo(
                "OBJECT_FILE_COPY_SOURCE_NOT_READABLE",
                "源对象当前不可读，请先完成对象修复。"
            );
        }
    }

    private String normalizeIdempotencyKey(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty() || normalized.length() > 128
            || !normalized.matches("[A-Za-z0-9._:-]+")) {
            throw new BusinessException(
                "FILE_COPY_IDEMPOTENCY_KEY_INVALID",
                "复制请求标识格式不合法。",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    private String firstText(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private Path resolveExistingFileFromRecord(ProjectRoot root, FileRecord file) {
        if ("QUARANTINED".equalsIgnoreCase(file.processStatus())) {
            throw new BusinessException("NAS_FILE_QUARANTINED", "文件已在回收站，请先恢复后再操作", HttpStatus.BAD_REQUEST);
        }
        Path source = root.resolveStorageUri(file.storageUri());
        if (!Files.isRegularFile(source) || Files.isSymbolicLink(source)) {
            throw new BusinessException("NAS_FILE_UNAVAILABLE", "文件当前不可用或不是普通文件", HttpStatus.BAD_REQUEST);
        }
        return source;
    }

    private Path resolveExistingDirectory(ProjectRoot root, String relativePath) {
        Path path = root.resolveRelative(relativePath);
        if (!Files.isDirectory(path) || Files.isSymbolicLink(path)) {
            throw new BusinessException("NAS_DIRECTORY_NOT_FOUND", "目标文件夹不存在或不可用", HttpStatus.NOT_FOUND);
        }
        ensureParentInsideRoot(root, path);
        return path;
    }

    private Path resolveExistingPath(ProjectRoot root, String relativePath) {
        Path path = root.resolveRelative(relativePath);
        if (!Files.exists(path)) {
            throw new BusinessException("NAS_QUARANTINE_SOURCE_MISSING", "回收站文件不存在", HttpStatus.BAD_REQUEST);
        }
        ensureParentInsideRoot(root, path);
        return path;
    }

    private Path resolveTargetPath(ProjectRoot root, String relativePath) {
        Path path = root.resolveRelative(relativePath);
        ensureParentInsideRoot(root, path);
        return path;
    }

    private Path resolveNewChild(ProjectRoot root, Path parent, String childName) {
        Path target = parent.resolve(childName).normalize();
        if (!target.startsWith(root.realRoot())) {
            throw new BusinessException("NAS_PATH_OUT_OF_SCOPE", "路径不在当前项目目录内", HttpStatus.BAD_REQUEST);
        }
        ensureParentInsideRoot(root, target);
        return target;
    }

    private void ensureParentInsideRoot(ProjectRoot root, Path target) {
        try {
            if (target.equals(root.realRoot())) {
                return;
            }
            Path parent = target.getParent();
            if (parent == null || !parent.toRealPath().startsWith(root.realRoot())) {
                throw new BusinessException("NAS_PATH_OUT_OF_SCOPE", "路径不在当前项目目录内", HttpStatus.BAD_REQUEST);
            }
        } catch (IOException exception) {
            throw new BusinessException("NAS_PARENT_DIRECTORY_UNAVAILABLE", "目标上级文件夹不可用", HttpStatus.BAD_REQUEST);
        }
    }

    private void ensureTargetAvailable(Path target, String code, String message) {
        if (Files.exists(target)) {
            throw new BusinessException(code, message, HttpStatus.CONFLICT);
        }
        if (Files.isSymbolicLink(target)) {
            throw new BusinessException("NAS_TARGET_SYMLINK_FORBIDDEN", "目标路径不允许使用符号链接", HttpStatus.BAD_REQUEST);
        }
    }

    private Path quarantineTarget(ProjectRoot root, String displayName) {
        String safeName = displayName.replace('/', '_').replace('\\', '_');
        String unique = UUID.randomUUID().toString().replace("-", "");
        return root.realRoot().resolve(QUARANTINE_DIR).resolve(unique + "-" + safeName).normalize();
    }

    private String normalizeRelativePath(String value, boolean allowRoot) {
        if (value == null || value.isBlank()) {
            if (allowRoot) return "";
            throw new BusinessException("NAS_DIRECTORY_REQUIRED", "请选择文件夹", HttpStatus.BAD_REQUEST);
        }
        String normalized = value.trim().replace('\\', '/');
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        if (normalized.isBlank()) {
            if (allowRoot) return "";
            throw new BusinessException("NAS_DIRECTORY_REQUIRED", "请选择文件夹", HttpStatus.BAD_REQUEST);
        }
        if (normalized.startsWith("/") || normalized.startsWith("~") || normalized.contains(":")
            || normalized.contains("\u0000") || normalized.contains("//")) {
            throw new BusinessException("NAS_PATH_INVALID", "路径格式不合法", HttpStatus.BAD_REQUEST);
        }
        for (String segment : normalized.split("/")) {
            validateSegment(segment);
        }
        if (sameOrChild(normalized, QUARANTINE_DIR)) {
            throw new BusinessException("NAS_QUARANTINE_DIRECTORY_FORBIDDEN", "回收站目录不能作为操作目标", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private String normalizeName(String value, String code, String message) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(code, message, HttpStatus.BAD_REQUEST);
        }
        String name = value.trim();
        if (name.contains("/") || name.contains("\\") || name.contains("\u0000") || name.contains(":")) {
            throw new BusinessException("NAS_NAME_INVALID", "名称不能包含路径分隔符或特殊符号", HttpStatus.BAD_REQUEST);
        }
        validateSegment(name);
        if (QUARANTINE_DIR.equals(name)) {
            throw new BusinessException("NAS_NAME_RESERVED", "该名称为平台回收站保留名称", HttpStatus.BAD_REQUEST);
        }
        return name;
    }

    private void validateSegment(String segment) {
        if (segment == null || segment.isBlank() || ".".equals(segment) || "..".equals(segment)) {
            throw new BusinessException("NAS_PATH_INVALID", "路径格式不合法", HttpStatus.BAD_REQUEST);
        }
    }

    private String normalizeUploadName(String originalName) {
        String normalized = originalName == null ? "" : originalName.trim().replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String name = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        return normalizeName(name, "NAS_UPLOAD_FILE_NAME_REQUIRED", "上传文件名称不能为空");
    }

    private String normalizeFileKind(String fileKind, String fileName) {
        String normalized = fileKind == null || fileKind.isBlank() ? inferFileKind(fileName) : fileKind.trim().toUpperCase(Locale.ROOT);
        if (!FILE_KINDS.contains(normalized)) {
            throw new BusinessException("NAS_FILE_KIND_INVALID", "文件类型不在允许范围内", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private String inferFileKind(String fileName) {
        String ext = extension(fileName);
        if (Set.of("rvt", "ifc", "nwd", "nwc").contains(ext)) return "MODEL";
        if (Set.of("dwg", "dxf", "pdf").contains(ext)) return "DRAWING";
        if (Set.of("doc", "docx", "wps").contains(ext)) return "DOCUMENT";
        if (Set.of("xls", "xlsx").contains(ext)) return "SPREADSHEET";
        if (Set.of("ppt", "pptx").contains(ext)) return "PRESENTATION";
        if (Set.of("zip", "rar", "7z").contains(ext)) return "ARCHIVE";
        if (Set.of("glb", "gltf").contains(ext)) return "MODEL_VIEWER";
        return "OTHER";
    }

    private String extension(String fileName) {
        int dot = fileName == null ? -1 : fileName.lastIndexOf('.');
        return dot >= 0 ? fileName.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    private String defaultVersion(String versionNo) {
        return versionNo == null || versionNo.isBlank() ? "V1" : versionNo.trim();
    }

    private String checksum(MultipartFile file) {
        try (InputStream inputStream = file.getInputStream()) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = inputStream.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException exception) {
            throw sanitizedIo("OBJECT_UPLOAD_READ_FAILED", "上传文件读取失败，新增文件未写入");
        } catch (NoSuchAlgorithmException exception) {
            throw new BusinessException("OBJECT_UPLOAD_CHECKSUM_FAILED", "上传文件校验值计算失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private String uploadContentType(MultipartFile file, String fileName) {
        String contentType = blankToNull(file.getContentType());
        if (contentType != null) {
            return contentType;
        }
        return switch (extension(fileName)) {
            case "pdf" -> "application/pdf";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "webp" -> "image/webp";
            case "gif" -> "image/gif";
            case "bmp" -> "image/bmp";
            case "svg" -> "image/svg+xml";
            case "txt" -> "text/plain";
            default -> "application/octet-stream";
        };
    }

    private String objectStorageUri(String assetUuid) {
        return "object://asset/" + assetUuid;
    }

    private String parentPath(String relativePath) {
        int slash = relativePath == null ? -1 : relativePath.lastIndexOf('/');
        return slash <= 0 ? "" : relativePath.substring(0, slash);
    }

    private String leafName(String relativePath) {
        int slash = relativePath.lastIndexOf('/');
        return slash >= 0 ? relativePath.substring(slash + 1) : relativePath;
    }

    private String joinRelative(String parent, String child) {
        String safeParent = parent == null ? "" : parent.trim();
        return safeParent.isBlank() ? child : safeParent + "/" + child;
    }

    private boolean sameOrChild(String path, String root) {
        return Objects.equals(path, root) || (path != null && root != null && path.startsWith(root + "/"));
    }

    private String stripNasScheme(String value) {
        String next = value == null ? "" : value.trim();
        if (next.startsWith("nas://")) {
            next = next.substring("nas://".length());
        }
        return next;
    }

    private String storageUri(Path path) {
        return "nas://" + path.toAbsolutePath().normalize();
    }

    private String logicalPath(Path path) {
        return path.toAbsolutePath().normalize().toString();
    }

    private String safeDisplayPath(Path path) {
        return path == null ? "" : path.getFileName().toString();
    }

    private String pathHint(String displayPath) {
        if (displayPath == null || displayPath.isBlank()) {
            return "project_root";
        }
        return "project_relative_path";
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            return null;
        }
    }

    private BusinessException sanitizedIo(String code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }

    private BusinessException nasSourceMutationForbidden() {
        return new BusinessException(
            "NAS_SOURCE_MUTATION_FORBIDDEN",
            "NAS 仅作为动态来源；平台不会移动、删除或重命名 NAS 文件。",
            HttpStatus.PRECONDITION_FAILED);
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private record TrialConfig(
        Long projectId,
        boolean enabled,
        List<String> allowedRelativeRoots,
        List<String> allowedRoleCodes,
        List<Long> allowedUserIds,
        String trialModeNotice,
        Instant updatedAt,
        Long updatedBy
    ) {
    }

    private record UploadStorageInfo(
        String assetUuid,
        String checksum,
        String storageStatus,
        String storageProvider,
        Long sizeBytes
    ) {
    }

    private record ProjectRoot(Path realRoot) {
        Path resolveRelative(String relativePath) {
            Path path = relativePath == null || relativePath.isBlank()
                ? realRoot
                : realRoot.resolve(relativePath).normalize();
            if (!path.startsWith(realRoot)) {
                throw new BusinessException("NAS_PATH_OUT_OF_SCOPE", "路径不在当前项目目录内", HttpStatus.BAD_REQUEST);
            }
            return path;
        }

        Path resolveStorageUri(String storageUri) {
            String raw = storageUri == null ? "" : storageUri.trim();
            if (raw.startsWith("object://")) {
                throw new BusinessException("NAS_OPERATION_OBJECT_STORED_UNSUPPORTED",
                    "对象存储文件不能通过 NAS 文件操作移动、重命名或移入回收站", HttpStatus.PRECONDITION_FAILED);
            }
            if (raw.startsWith("nas://")) {
                raw = raw.substring("nas://".length());
            }
            if (raw.isBlank()) {
                throw new BusinessException("NAS_FILE_STORAGE_MISSING", "文件存储位置缺失", HttpStatus.BAD_REQUEST);
            }
            Path path = Path.of(raw).toAbsolutePath().normalize();
            if (!path.startsWith(realRoot)) {
                throw new BusinessException("NAS_FILE_OUT_OF_PROJECT", "文件不在当前项目目录内", HttpStatus.FORBIDDEN);
            }
            return path;
        }

        String relativePath(Path path) {
            Path normalized = path.toAbsolutePath().normalize();
            if (!normalized.startsWith(realRoot)) {
                throw new BusinessException("NAS_PATH_OUT_OF_SCOPE", "路径不在当前项目目录内", HttpStatus.BAD_REQUEST);
            }
            String value = realRoot.relativize(normalized).toString().replace('\\', '/');
            return value.equals(".") ? "" : value;
        }
    }
}
