package com.zhuoyu.delivery.visualization.orchestration;

import com.zhuoyu.delivery.datasteward.storage.ResourceHandoff;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.file.FileResourceApplicationService;
import com.zhuoyu.delivery.datasteward.revision.RevisionContentAccessService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.trace.TraceIdHolder;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewDtos.ArtifactContent;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewDtos.ArtifactViewerTicketResponse;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewDtos.ConversionAttemptResponse;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewDtos.ConversionJobCreateRequest;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewDtos.ConversionJobRetryRequest;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewDtos.ConversionJobResponse;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewDtos.NativePreviewArtifactResponse;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewRepository.ActiveObjectVersion;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewRepository.ArtifactRecord;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewRepository.ArtifactTicketRecord;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewRepository.ConversionJobRecord;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService.RevisionPreviewSource;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NativePreviewApplicationService {

    private static final String MODULE_CODE = "visualization-adapter";
    private static final String NATIVE_PROVIDER = "NATIVE_GLTF";
    private static final String BLENDER_PROVIDER = "BLENDER";
    private static final String PROFILE = "QUICK_3D";
    private static final String PERMISSION_MODEL_MANAGE = "DATA_STEWARD_MODEL_MANAGE";
    private static final String PERMISSION_FILE_PREVIEW = "DATA_STEWARD_FILE_PREVIEW";

    private final NativePreviewRepository repository;
    private final FileResourceApplicationService fileResourceApplicationService;
    private final AssetApplicationService assetApplicationService;
    private final StorageService storageService;
    private final PermissionRepository permissionRepository;
    private com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway sharedAuthorization;

    @org.springframework.beans.factory.annotation.Autowired
    public void setSharedAuthorization(com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway authorization) {
        this.sharedAuthorization = authorization;
    }

    private final ProjectAccessApplicationService projectAccessApplicationService;
    private final AuditLogApplicationService auditLogApplicationService;
    private final ObjectMapper objectMapper;
    private final BlenderProviderService blenderProviderService;
    private final RevisionPreviewSourceService revisionSources;
    private final RevisionContentAccessService revisionContentAccessService;

    public NativePreviewApplicationService(
        NativePreviewRepository repository,
        FileResourceApplicationService fileResourceApplicationService,
        AssetApplicationService assetApplicationService,
        StorageService storageService,
        PermissionRepository permissionRepository,
        ProjectAccessApplicationService projectAccessApplicationService,
        AuditLogApplicationService auditLogApplicationService,
        ObjectMapper objectMapper,
        BlenderProviderService blenderProviderService,
        RevisionPreviewSourceService revisionSources,
        RevisionContentAccessService revisionContentAccessService
    ) {
        this.repository = repository;
        this.fileResourceApplicationService = fileResourceApplicationService;
        this.assetApplicationService = assetApplicationService;
        this.storageService = storageService;
        this.permissionRepository = permissionRepository;
        this.projectAccessApplicationService = projectAccessApplicationService;
        this.auditLogApplicationService = auditLogApplicationService;
        this.objectMapper = objectMapper;
        this.blenderProviderService = blenderProviderService;
        this.revisionSources = revisionSources;
        this.revisionContentAccessService = revisionContentAccessService;
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public ConversionJobResponse createOrReuse(
        Long userId,
        Long projectId,
        Long fileId,
        ConversionJobCreateRequest request
    ) {
        requireConfirmed(request);
        requireModelManagePermission(userId, projectId);
        var fileResource = fileResourceApplicationService.requireFile(projectId, fileId);
        FileAssetResponse file = assetApplicationService.getFileByIdForDisplay(userId, fileId);
        String extension = sourceExtension(fileResource.originalName());
        if (List.of("OBJ", "FBX", "STL").contains(extension)) {
            requireRequestedProvider(request, PreviewProviderId.BLENDER);
            return createOrReuseBlender(userId, projectId, fileId, fileResource.assetUuid(),
                fileResource.originalName(), extension, file);
        }
        requireRequestedProvider(request, PreviewProviderId.NATIVE_GLTF);
        requireNativeFormat(extension);
        PreviewSource source = resolveSource(projectId, fileId, file);

        String idempotencyKey = sha256(projectId + ":" + fileId + ":" + source.identity()
            + ":" + PROFILE + ":" + NATIVE_PROVIDER);
        ConversionJobRecord existing = repository.findJobByIdempotencyKey(idempotencyKey).orElse(null);
        if (existing != null && List.of("RUNNING", "READY").contains(existing.status())) {
            return response(existing, fileResource.originalName(), extension, true);
        }

        Long jobId;
        if (existing == null) {
            try {
                jobId = repository.insertJob(projectId, fileId, fileResource.assetUuid(), source.objectVersionId(),
                    source.revisionId(),
                    PROFILE, NATIVE_PROVIDER, idempotencyKey, userId);
            } catch (DuplicateKeyException exception) {
                ConversionJobRecord concurrentWinner = repository.findCommittedJobAfterConflict(idempotencyKey)
                    .orElseThrow(() -> new BusinessException("NATIVE_PREVIEW_CONCURRENT_CONFLICT",
                        "并发预览任务正在登记，请稍后重试。", HttpStatus.CONFLICT));
                return response(concurrentWinner, fileResource.originalName(), extension, true, true);
            }
        } else {
            jobId = existing.id();
            if (!repository.restartFailedJob(jobId, userId)) {
                ConversionJobRecord concurrentWinner = repository.findCommittedJobAfterConflict(idempotencyKey)
                    .orElseThrow(() -> new BusinessException("NATIVE_PREVIEW_CONCURRENT_CONFLICT",
                        "并发预览任务正在登记，请稍后重试。", HttpStatus.CONFLICT));
                return response(concurrentWinner, fileResource.originalName(), extension, true, true);
            }
        }
        Long attemptId = repository.insertAttempt(jobId, NATIVE_PROVIDER, repository.nextAttemptNo(jobId), userId);

        try {
            StorageService.StoredResource stored = openSource(file, source);
            if ("GLB".equals(extension)) {
                validateGlbHeader(stored);
            } else if ("GLTF".equals(extension)) {
                validateSelfContainedGltf(stored);
            }
            Long derivativeId = repository.upsertNativeDerivative(
                jobId, source.objectVersionId(), fileId, source.storageObjectId(),
                nativeContentType(extension, source.contentType()), source.checksum(),
                source.sizeBytes(), source.verifiedAt(), userId);
            Long artifactId = repository.upsertNativeArtifact(
                jobId, source.objectVersionId(), fileId, derivativeId, source.storageObjectId(),
                nativeContentType(extension, source.contentType()), source.checksum(),
                source.sizeBytes(), source.verifiedAt(), userId);
            repository.completeAttempt(attemptId, userId);
            repository.completeJob(jobId, userId);
            auditLogApplicationService.record(projectId, MODULE_CODE, "visualization.native_preview.ready",
                "PREVIEW_ARTIFACT", String.valueOf(artifactId), userId,
                Map.of("fileId", fileId, "jobId", jobId, "provider", NATIVE_PROVIDER, "profile", PROFILE));
            return response(requireJob(projectId, jobId), fileResource.originalName(), extension, false);
        } catch (BusinessException exception) {
            repository.failAttempt(attemptId, exception.getCode(), safeMessage(exception.getMessage()), userId);
            repository.failJob(jobId, exception.getCode(), safeMessage(exception.getMessage()), userId);
            auditLogApplicationService.record(projectId, MODULE_CODE, "visualization.native_preview.failed",
                "CONVERSION_JOB", String.valueOf(jobId), userId,
                Map.of("fileId", fileId, "provider", NATIVE_PROVIDER, "failureCode", exception.getCode()));
            throw exception;
        } catch (RuntimeException exception) {
            String code = "NATIVE_PREVIEW_PREPARE_FAILED";
            String message = "原生三维预览准备失败，平台未修改源对象。";
            repository.failAttempt(attemptId, code, message, userId);
            repository.failJob(jobId, code, message, userId);
            throw new BusinessException(code, message, HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private ConversionJobResponse createOrReuseBlender(
        Long userId,
        Long projectId,
        Long fileId,
        String assetUuid,
        String fileName,
        String extension,
        FileAssetResponse file
    ) {
        if (!blenderProviderService.status().available()) {
            throw new BusinessException("BLENDER_NOT_CONFIGURED",
                "Blender 快速预览服务尚未配置，平台不会创建假预览任务。",
                HttpStatus.PRECONDITION_FAILED);
        }
        PreviewSource source = resolveSource(projectId, fileId, file);
        String idempotencyKey = sha256(projectId + ":" + fileId + ":" + source.identity()
            + ":" + PROFILE + ":" + BLENDER_PROVIDER);
        ConversionJobRecord existing = repository.findJobByIdempotencyKey(idempotencyKey).orElse(null);
        if (existing != null) {
            return response(existing, fileName, extension, true);
        }
        try {
            Long jobId = repository.insertQueuedJob(projectId, fileId, assetUuid, source.objectVersionId(),
                source.revisionId(),
                extension, PROFILE, BLENDER_PROVIDER, idempotencyKey,
                blenderProviderService.properties().getMaxAttempts(), userId);
            auditLogApplicationService.record(projectId, MODULE_CODE,
                "visualization.blender_preview.queued", "CONVERSION_JOB", String.valueOf(jobId), userId,
                Map.of("fileId", fileId, "provider", BLENDER_PROVIDER, "profile", PROFILE));
            return response(requireJob(projectId, jobId), fileName, extension, false);
        } catch (DuplicateKeyException exception) {
            ConversionJobRecord concurrentWinner = repository.findCommittedJobAfterConflict(idempotencyKey)
                .orElseThrow(() -> new BusinessException("BLENDER_PREVIEW_CONCURRENT_CONFLICT",
                    "并发快速预览任务正在登记，请稍后刷新。", HttpStatus.CONFLICT));
            return response(concurrentWinner, fileName, extension, true, true);
        }
    }

    @Transactional
    public ConversionJobResponse retry(
        Long userId,
        Long projectId,
        Long jobId,
        ConversionJobRetryRequest request
    ) {
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException("BLENDER_RETRY_CONFIRMATION_REQUIRED",
                "请明确确认后再重试 Blender 快速预览。", HttpStatus.BAD_REQUEST);
        }
        requireModelManagePermission(userId, projectId);
        ConversionJobRecord job = requireJob(projectId, jobId);
        if (!BLENDER_PROVIDER.equals(job.selectedProvider())) {
            throw new BusinessException("BLENDER_RETRY_UNSUPPORTED",
                "只有 Blender 转换失败任务支持后台重试。", HttpStatus.BAD_REQUEST);
        }
        if (!blenderProviderService.status().available()) {
            throw new BusinessException("BLENDER_NOT_CONFIGURED",
                "Blender 快速预览服务尚未配置，暂时不能重试。", HttpStatus.PRECONDITION_FAILED);
        }
        requireJobSource(job);
        if (!repository.retryFailedJob(projectId, jobId, userId)) {
            throw new BusinessException("BLENDER_RETRY_NOT_AVAILABLE",
                "任务不是可重试状态，或已达到最大尝试次数。", HttpStatus.CONFLICT);
        }
        auditLogApplicationService.record(projectId, MODULE_CODE,
            "visualization.blender_preview.retry", "CONVERSION_JOB", String.valueOf(jobId), userId,
            Map.of("fileId", job.fileId(), "provider", BLENDER_PROVIDER,
                "previousAttempts", job.attemptCount()));
        ConversionJobRecord refreshed = requireJob(projectId, jobId);
        var file = fileResourceApplicationService.requireFile(projectId, refreshed.fileId());
        return response(refreshed, file.originalName(), sourceExtension(file.originalName()), true);
    }

    public ConversionJobResponse getJob(Long projectId, Long jobId) {
        ConversionJobRecord job = requireJob(projectId, jobId);
        var file = fileResourceApplicationService.requireFile(projectId, job.fileId());
        return response(job, file.originalName(), sourceExtension(file.originalName()), false);
    }

    public ArtifactViewerTicketResponse issueViewerTicket(
        Long userId,
        Long projectId,
        Long artifactId
    ) {
        projectAccessApplicationService.requireAccessibleProject(userId, projectId);
        requirePreviewPermission(userId, projectId);
        ArtifactRecord artifact = repository.findArtifact(projectId, artifactId)
            .orElseThrow(() -> new BusinessException("NATIVE_PREVIEW_ARTIFACT_NOT_FOUND",
                "预览产物不存在或不属于当前项目", HttpStatus.NOT_FOUND));
        validateReadyArtifact(artifact);
        ConversionJobRecord job = repository.findJob(projectId, artifact.conversionJobId())
            .orElseThrow(() -> new BusinessException("NATIVE_PREVIEW_JOB_NOT_FOUND",
                "预览任务不存在或不属于当前项目", HttpStatus.NOT_FOUND));
        PreviewSource source = requireArtifactSource(job, artifact);
        FileAssetResponse file = assetApplicationService.getFileByIdForDisplay(userId, artifact.fileId());

        String ticket = UUID.randomUUID().toString().replace("-", "");
        String traceId = currentTraceId();
        Instant expiresAt = Instant.now().plus(5, ChronoUnit.MINUTES);
        Long ticketId = repository.insertTicket(ticket, projectId, artifact.fileId(), artifact.id(),
            artifact.conversionJobId(), userId, traceId, expiresAt);
        String accessUrl = "/api/visualization-adapter/artifact-access/" + ticket;
        String launchUrl = "QUICK_3D".equals(artifact.artifactType())
            ? "/visualization/native-model-viewer?projectId=" + projectId
                + "&artifactId=" + artifact.id()
                + "&jobId=" + artifact.conversionJobId()
                + "&provider=" + artifact.provider()
                + "&ticket=" + ticket
                + "&fileName=" + URLEncoder.encode(file.fileName(), StandardCharsets.UTF_8)
            : null;
        auditLogApplicationService.record(projectId, MODULE_CODE, "visualization.artifact.ticket.create",
            "PREVIEW_ARTIFACT", String.valueOf(artifact.id()), userId,
            Map.of("fileId", artifact.fileId(), "jobId", artifact.conversionJobId(),
                "ticketId", ticketId, "action", "VIEW",
                "sourceObjectVersionId", source.objectVersionId()));
        return new ArtifactViewerTicketResponse(
            ticketId, projectId, artifact.fileId(), artifact.id(), artifact.conversionJobId(),
            "VIEW", ticket, traceId, expiresAt, accessUrl, launchUrl, artifact.artifactType(),
            ticketStatusLabel(artifact), "短时预览入口已创建，5分钟内有效。"
        );
    }

    public ArtifactContent openArtifact(String ticket) {
        String normalized = ticket == null ? "" : ticket.trim();
        if (normalized.isEmpty()) {
            throw new BusinessException("NATIVE_PREVIEW_TICKET_REQUIRED", "预览票据不能为空", HttpStatus.BAD_REQUEST);
        }
        ArtifactTicketRecord ticketRecord = repository.findTicket(normalized)
            .orElseThrow(() -> new BusinessException("NATIVE_PREVIEW_TICKET_NOT_FOUND",
                "预览票据不存在", HttpStatus.NOT_FOUND));
        if (!"ACTIVE".equals(ticketRecord.status())) {
            throw new BusinessException("NATIVE_PREVIEW_TICKET_INVALID", "预览票据已失效", HttpStatus.FORBIDDEN);
        }
        if (ticketRecord.expiresAt() == null || ticketRecord.expiresAt().isBefore(Instant.now())) {
            repository.markTicketExpired(ticketRecord.id());
            throw new BusinessException("NATIVE_PREVIEW_TICKET_EXPIRED", "预览票据已过期", HttpStatus.FORBIDDEN);
        }
        projectAccessApplicationService.requireAccessibleProject(ticketRecord.userId(), ticketRecord.projectId());
        requirePreviewPermission(ticketRecord.userId(), ticketRecord.projectId());
        ArtifactRecord artifact = requireTicketBoundArtifact(ticketRecord);
        FileAssetResponse file = assetApplicationService.getFileByIdForDisplay(
            ticketRecord.userId(), ticketRecord.fileId());
        StorageService.StoredResource stored = storageService.openStoredObject(
            artifact.storageObjectId(), artifact.contentType());
        return ResourceHandoff.complete(stored.resource(), () -> {
            repository.markTicketUsed(ticketRecord.id());
            auditLogApplicationService.record(ticketRecord.projectId(), MODULE_CODE,
                "visualization.artifact.open", "PREVIEW_ARTIFACT", String.valueOf(artifact.id()),
                ticketRecord.userId(), Map.of("fileId", artifact.fileId(), "ticketId", ticketRecord.id()));
            return new ArtifactContent(
                stored.resource(), artifact.contentType(), stored.contentLength(), artifactFileName(file.fileName(), artifact),
                ticketRecord.traceId());
        });
    }

    private void validateGlbHeader(StorageService.StoredResource stored) {
        if (!"OBJECT_STORAGE".equals(stored.readSource()) || !Boolean.TRUE.equals(stored.objectReadable())) {
            throw new BusinessException("OBJECT_STORAGE_REQUIRED",
                "GLB 校验只能读取当前对象副本。", HttpStatus.PRECONDITION_FAILED);
        }
        try (InputStream inputStream = stored.resource().getInputStream()) {
            byte[] header = inputStream.readNBytes(12);
            if (header.length != 12
                || header[0] != 'g' || header[1] != 'l' || header[2] != 'T' || header[3] != 'F') {
                throw invalidGlb();
            }
            ByteBuffer values = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
            long version = Integer.toUnsignedLong(values.getInt(4));
            long declaredLength = Integer.toUnsignedLong(values.getInt(8));
            Long actualLength = stored.contentLength();
            if (version != 2 || declaredLength < 12 || actualLength == null
                || actualLength < 12 || declaredLength != actualLength) {
                throw invalidGlb();
            }
        } catch (BusinessException exception) {
            throw exception;
        } catch (IOException exception) {
            throw invalidGlb();
        }
    }

    private BusinessException invalidGlb() {
        return new BusinessException("GLB_INVALID",
            "GLB 基本头结构无效，平台未登记可用预览。", HttpStatus.UNPROCESSABLE_ENTITY);
    }

    private ArtifactRecord requireTicketBoundArtifact(ArtifactTicketRecord ticket) {
        if (!"VIEW".equals(ticket.action())) {
            throw invalidTicket();
        }
        ArtifactRecord artifact = repository.findArtifact(ticket.projectId(), ticket.artifactId())
            .orElseThrow(this::invalidTicket);
        ConversionJobRecord job = repository.findJob(ticket.projectId(), ticket.conversionJobId())
            .orElseThrow(this::invalidTicket);
        PreviewSource source;
        try {
            source = requireJobSource(job);
        } catch (BusinessException exception) {
            throw invalidTicket();
        }
        boolean bindingMatches = Objects.equals(ticket.fileId(), artifact.fileId())
            && Objects.equals(ticket.conversionJobId(), artifact.conversionJobId())
            && Objects.equals(job.projectId(), ticket.projectId())
            && Objects.equals(job.fileId(), ticket.fileId())
            && Objects.equals(job.sourceObjectVersionId(), artifact.sourceObjectVersionId())
            && Objects.equals(job.sourceObjectVersionId(), source.objectVersionId())
            && Objects.equals(job.selectedProvider(), artifact.provider());
        if (NATIVE_PROVIDER.equals(job.selectedProvider())) {
            bindingMatches = bindingMatches
                && Objects.equals(artifact.storageObjectId(), source.storageObjectId());
        }
        boolean ready = "READY".equals(job.status())
            && PROFILE.equals(job.previewProfile())
            && List.of(NATIVE_PROVIDER, BLENDER_PROVIDER).contains(job.selectedProvider())
            && List.of("QUICK_3D", "THUMBNAIL").contains(artifact.artifactType())
            && "AVAILABLE".equals(artifact.previewStatus())
            && "OBJECT_STORED".equals(artifact.storageState());
        if (!bindingMatches || !ready) {
            throw invalidTicket();
        }
        return artifact;
    }

    private BusinessException invalidTicket() {
        return new BusinessException("NATIVE_PREVIEW_TICKET_INVALID",
            "预览票据与当前模型版本不一致，请重新打开预览。", HttpStatus.FORBIDDEN);
    }

    private void validateSelfContainedGltf(StorageService.StoredResource stored) {
        if (!"OBJECT_STORAGE".equals(stored.readSource())) {
            throw new BusinessException("OBJECT_STORAGE_REQUIRED",
                "自包含 GLTF 校验只能读取对象副本。", HttpStatus.PRECONDITION_FAILED);
        }
        try (InputStream inputStream = stored.resource().getInputStream()) {
            JsonNode root = objectMapper.readTree(inputStream);
            if (root == null || !root.isObject() || !root.path("asset").isObject()) {
                throw new BusinessException("GLTF_INVALID",
                    "GLTF 文件结构无效，无法准备原生预览。", HttpStatus.UNPROCESSABLE_ENTITY);
            }
            assertEmbeddedUris(root.path("buffers"));
            assertEmbeddedUris(root.path("images"));
        } catch (BusinessException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new BusinessException("GLTF_INVALID",
                "GLTF 文件无法解析，平台未登记可用预览。", HttpStatus.UNPROCESSABLE_ENTITY);
        }
    }

    private void assertEmbeddedUris(JsonNode nodes) {
        if (!nodes.isArray()) {
            return;
        }
        Iterator<JsonNode> iterator = nodes.elements();
        while (iterator.hasNext()) {
            JsonNode uri = iterator.next().get("uri");
            if (uri != null && uri.isTextual() && !uri.asText().startsWith("data:")) {
                throw new BusinessException("GLTF_EXTERNAL_DEPENDENCY_UNSUPPORTED",
                    "当前仅支持资源通过 data URI 内嵌的自包含 GLTF；外部 bin、纹理或相对 URL 暂不支持。",
                    HttpStatus.UNPROCESSABLE_ENTITY);
            }
        }
    }

    private ConversionJobResponse response(
        ConversionJobRecord job,
        String fileName,
        String extension,
        boolean reused
    ) {
        return response(job, fileName, extension, reused, false);
    }

    private ConversionJobResponse response(
        ConversionJobRecord job,
        String fileName,
        String extension,
        boolean reused,
        boolean committedRead
    ) {
        List<ArtifactRecord> artifacts = committedRead
            ? repository.listCommittedArtifactsForJob(job.id())
            : repository.listArtifactsForJob(job.id());
        ArtifactRecord artifact = artifacts.stream()
            .filter(item -> "QUICK_3D".equals(item.artifactType()))
            .findFirst().orElse(null);
        ArtifactRecord thumbnail = artifacts.stream()
            .filter(item -> "THUMBNAIL".equals(item.artifactType()))
            .findFirst().orElse(null);
        var attempts = committedRead
            ? repository.listCommittedAttempts(job.id())
            : repository.listAttempts(job.id());
        return new ConversionJobResponse(
            job.id(), job.projectId(), job.fileId(), job.assetUuid(), fileName, extension,
            job.sourceObjectVersionId(), job.previewProfile(), job.selectedProvider(), job.status(),
            job.progressPercent(), job.attemptCount(), job.maxAttempts(), reused,
            statusLabel(job), statusMessage(job), job.lastErrorCode(), job.lastErrorMessage(),
            artifactResponse(artifact), artifactResponse(thumbnail),
            artifacts.stream().map(this::artifactResponse).toList(),
            attempts.stream().map(attempt -> new ConversionAttemptResponse(
                attempt.id(), attempt.attemptNo(), attempt.provider(), attempt.status(), attempt.startedAt(),
                attempt.completedAt(), attempt.durationMs(), attempt.failureCode(), attempt.failureMessage())).toList(),
            job.createdAt(), job.updatedAt()
        );
    }

    private NativePreviewArtifactResponse artifactResponse(ArtifactRecord artifact) {
        if (artifact == null) {
            return null;
        }
        return new NativePreviewArtifactResponse(
            artifact.id(), artifact.artifactType(), artifact.provider(), artifact.artifactType(),
            artifact.previewStatus(),
            artifact.contentType(), artifact.sizeBytes(), artifact.lastVerifiedAt());
    }

    private ConversionJobRecord requireJob(Long projectId, Long jobId) {
        return repository.findJob(projectId, jobId)
            .orElseThrow(() -> new BusinessException("NATIVE_PREVIEW_JOB_NOT_FOUND",
                "预览任务不存在或不属于当前项目", HttpStatus.NOT_FOUND));
    }

    private void validateReadyArtifact(ArtifactRecord artifact) {
        if (!List.of(NATIVE_PROVIDER, BLENDER_PROVIDER).contains(artifact.provider())
            || !List.of("QUICK_3D", "THUMBNAIL").contains(artifact.artifactType())
            || !"AVAILABLE".equals(artifact.previewStatus()) || !"OBJECT_STORED".equals(artifact.storageState())) {
            throw new BusinessException("NATIVE_PREVIEW_ARTIFACT_NOT_READY",
                "预览产物尚未准备完成", HttpStatus.PRECONDITION_FAILED);
        }
    }

    private PreviewSource resolveSource(Long projectId, Long fileId, FileAssetResponse file) {
        RevisionPreviewSource revision = revisionSources.resolveCurrent(projectId, fileId).orElse(null);
        if (revision != null) {
            return revisionSource(revision);
        }
        ActiveObjectVersion object = repository.findActiveObjectVersion(fileId)
            .orElseThrow(() -> new BusinessException("OBJECT_STORAGE_REQUIRED",
                "模型预览要求文件已有可用对象副本；当前文件仍是 NAS_ONLY 或尚未完成对象化。",
                HttpStatus.PRECONDITION_FAILED));
        ensureObjectReadable(file);
        return legacySource(object);
    }

    private PreviewSource requireJobSource(ConversionJobRecord job) {
        if (job.sourceObjectVersionId() == null) {
            throw new BusinessException("NATIVE_PREVIEW_SOURCE_MISSING",
                "预览任务未绑定源对象版本", HttpStatus.CONFLICT);
        }
        if (job.sourceRevisionId() != null) {
            return revisionSource(revisionSources.requireFixed(job.projectId(), job.fileId(),
                job.sourceRevisionId(), job.sourceObjectVersionId()));
        }
        ActiveObjectVersion current = repository.findActiveObjectVersion(job.fileId())
            .orElseThrow(() -> new BusinessException("OBJECT_STORAGE_REQUIRED",
                "当前文件没有可用对象副本", HttpStatus.PRECONDITION_FAILED));
        if (!Objects.equals(current.id(), job.sourceObjectVersionId())) {
            throw new BusinessException("NATIVE_PREVIEW_ARTIFACT_STALE",
                "文件对象版本已更新，旧产物不会冒充当前版本。",
                HttpStatus.PRECONDITION_FAILED);
        }
        return legacySource(current);
    }

    private PreviewSource requireArtifactSource(ConversionJobRecord job, ArtifactRecord artifact) {
        PreviewSource source = requireJobSource(job);
        boolean matches = Objects.equals(job.fileId(), artifact.fileId())
            && Objects.equals(job.sourceObjectVersionId(), artifact.sourceObjectVersionId())
            && Objects.equals(job.sourceObjectVersionId(), source.objectVersionId());
        if (NATIVE_PROVIDER.equals(job.selectedProvider())) {
            matches = matches && Objects.equals(artifact.storageObjectId(), source.storageObjectId());
        }
        if (!matches) {
            throw new BusinessException("NATIVE_PREVIEW_ARTIFACT_STALE",
                "预览产物与任务固定的文件版本不一致。", HttpStatus.CONFLICT);
        }
        return source;
    }

    private StorageService.StoredResource openSource(FileAssetResponse file, PreviewSource source) {
        StorageService.StoredResource stored = source.revisionId() == null
            ? storageService.openReadable(file)
            : revisionContentAccessService.openRevision(source.projectId(), source.fileId(),
                source.revisionId(), source.checksum()).resource();
        if (!"OBJECT_STORAGE".equals(stored.readSource()) || !Boolean.TRUE.equals(stored.objectReadable())) {
            throw new BusinessException("OBJECT_STORAGE_REQUIRED",
                "模型预览只能读取任务固定的对象副本。", HttpStatus.PRECONDITION_FAILED);
        }
        return stored;
    }

    private PreviewSource revisionSource(RevisionPreviewSource source) {
        return new PreviewSource(source.projectId(), source.fileId(), source.objectVersionId(),
            source.revisionId(), source.storageObjectId(), source.contentType(), source.checksum(),
            source.sizeBytes(), source.lastVerifiedAt() == null ? Instant.now() : source.lastVerifiedAt());
    }

    private PreviewSource legacySource(ActiveObjectVersion source) {
        return new PreviewSource(null, source.fileId(), source.id(), null, source.storageObjectId(),
            source.contentType(), source.checksum(), source.sizeBytes(), verifiedAt(source));
    }

    private void ensureObjectReadable(FileAssetResponse file) {
        StorageService.ReadDecision decision = storageService.ensureReadable(file);
        if (!"OBJECT_STORAGE".equals(decision.readSource()) || !Boolean.TRUE.equals(decision.objectReadable())) {
            throw new BusinessException("OBJECT_STORAGE_REQUIRED",
                "原生三维预览要求当前对象副本可读取；NAS_ONLY 文件不能直接登记。",
                HttpStatus.PRECONDITION_FAILED);
        }
    }

    private void requireConfirmed(ConversionJobCreateRequest request) {
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException("NATIVE_PREVIEW_CONFIRMATION_REQUIRED",
                "请明确确认后再准备原生三维预览。", HttpStatus.BAD_REQUEST);
        }
        if (request.previewProfile() != null && request.previewProfile() != PreviewProfile.QUICK_3D) {
            throw new BusinessException("NATIVE_PREVIEW_PROFILE_UNSUPPORTED",
                "原生 GLB/GLTF 当前只支持 QUICK_3D。", HttpStatus.BAD_REQUEST);
        }
    }

    private void requireRequestedProvider(ConversionJobCreateRequest request, PreviewProviderId expected) {
        if (request.provider() != null && request.provider() != expected) {
            throw new BusinessException("PREVIEW_PROVIDER_FORMAT_MISMATCH",
                "所选预览引擎不支持当前文件格式。", HttpStatus.BAD_REQUEST);
        }
    }

    private void requireNativeFormat(String extension) {
        if (!List.of("GLB", "GLTF").contains(extension)) {
            throw new BusinessException("NATIVE_PREVIEW_FORMAT_UNSUPPORTED",
                "原生三维预览当前只支持 GLB 与自包含 GLTF。", HttpStatus.UNPROCESSABLE_ENTITY);
        }
    }

    private void requireModelManagePermission(Long userId, Long projectId) {
        boolean allowed = sharedAuthorization != null && sharedAuthorization.usesSimpleProjectMembership()
            ? sharedAuthorization.isAllowed(userId, projectId, PERMISSION_MODEL_MANAGE, "PROJECT")
            : permissionRepository.findByUserAndProject(userId, projectId).stream()
                .anyMatch(permission -> PERMISSION_MODEL_MANAGE.equals(permission.code()));
        if (!allowed) {
            throw new BusinessException("NATIVE_PREVIEW_CREATE_FORBIDDEN",
                "当前账号没有准备模型预览任务的权限。", HttpStatus.FORBIDDEN);
        }
    }

    private void requirePreviewPermission(Long userId, Long projectId) {
        boolean allowed = sharedAuthorization != null && sharedAuthorization.usesSimpleProjectMembership()
            ? sharedAuthorization.isAllowed(userId, projectId, PERMISSION_FILE_PREVIEW, "PROJECT")
            : permissionRepository.findByUserAndProject(userId, projectId).stream()
                .anyMatch(permission -> PERMISSION_FILE_PREVIEW.equals(permission.code()));
        if (!allowed) {
            throw new BusinessException("NATIVE_PREVIEW_VIEW_FORBIDDEN",
                "当前账号没有查看该模型预览的权限。", HttpStatus.FORBIDDEN);
        }
    }

    private String sourceExtension(String fileName) {
        if (fileName == null) return "UNKNOWN";
        int dot = fileName.lastIndexOf('.');
        return dot < 0 || dot == fileName.length() - 1
            ? "UNKNOWN"
            : fileName.substring(dot + 1).toUpperCase(Locale.ROOT);
    }

    private String nativeContentType(String extension, String current) {
        if ("GLB".equals(extension)) return "model/gltf-binary";
        if ("GLTF".equals(extension)) return "model/gltf+json";
        return current == null || current.isBlank() ? "application/octet-stream" : current;
    }

    private Instant verifiedAt(ActiveObjectVersion version) {
        return version.lastVerifiedAt() == null ? Instant.now() : version.lastVerifiedAt();
    }

    private String statusLabel(ConversionJobRecord job) {
        boolean blender = BLENDER_PROVIDER.equals(job.selectedProvider());
        return switch (job.status()) {
            case "READY" -> blender ? "快速预览可用" : "原生三维预览可用";
            case "QUEUED" -> "等待转换";
            case "RUNNING" -> "正在转换";
            case "FAILED" -> "预览失败";
            default -> "准备预览";
        };
    }

    private String statusMessage(ConversionJobRecord job) {
        boolean blender = BLENDER_PROVIDER.equals(job.selectedProvider());
        return switch (job.status()) {
            case "READY" -> blender
                ? "Blender 快速预览已生成；仅用于低精度几何查看，不提供构件属性或 BIM 审查能力。"
                : "QUICK_3D 已准备完成；仅用于查看几何外形，不提供构件属性或正式审查能力。";
            case "QUEUED" -> "任务已进入隔离转换队列，页面不会等待 Blender 完成。";
            case "RUNNING" -> "隔离 worker 正在生成低精度 GLB 与缩略图，可稍后手动刷新。";
            case "FAILED" -> job.lastErrorMessage() == null || job.lastErrorMessage().isBlank()
                ? "预览准备失败，平台未修改源对象。"
                : job.lastErrorMessage();
            default -> "平台正在登记预览任务。";
        };
    }

    private String ticketStatusLabel(ArtifactRecord artifact) {
        if ("THUMBNAIL".equals(artifact.artifactType())) {
            return "缩略图可用";
        }
        return BLENDER_PROVIDER.equals(artifact.provider()) ? "快速预览可用" : "原生三维预览可用";
    }

    private String artifactFileName(String sourceFileName, ArtifactRecord artifact) {
        String base = sourceFileName == null || sourceFileName.isBlank() ? "model" : sourceFileName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        return base + ("THUMBNAIL".equals(artifact.artifactType()) ? ".png" : ".glb");
    }

    private String currentTraceId() {
        String traceId = TraceIdHolder.getTraceId();
        return traceId == null || traceId.isBlank()
            ? UUID.randomUUID().toString().replace("-", "")
            : traceId;
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte item : digest) result.append(String.format("%02x", item));
            return result.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private String safeMessage(String message) {
        if (message == null || message.isBlank()) return "预览准备失败";
        return message.length() <= 500 ? message : message.substring(0, 500);
    }

    private record PreviewSource(
        Long projectId,
        Long fileId,
        Long objectVersionId,
        Long revisionId,
        Long storageObjectId,
        String contentType,
        String checksum,
        Long sizeBytes,
        Instant verifiedAt
    ) {
        private String identity() {
            return revisionId == null
                ? "legacy-object:" + objectVersionId
                : "revision:" + revisionId + ":object:" + objectVersionId;
        }
    }
}
