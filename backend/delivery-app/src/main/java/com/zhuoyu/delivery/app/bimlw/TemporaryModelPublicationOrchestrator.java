package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.CreateTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.DeleteTemporaryPublicationResult;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.RenewTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationItem;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationListResponse;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.stagedupload.TemporaryModelUploadPolicy;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2FilePreviewSourceResolver;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2FilePreviewSourceResolver.ResolvedSource;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2FilePreviewSourceResolver.SourceKind;
import com.zhuoyu.delivery.integration.collaboration.UnifiedFileOpaqueCodec;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.FileModelPreviewResult;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewState;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PreviewShare;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2FilePreviewJobReader;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2FilePreviewJobReader.ExactSource;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2FilePreviewJobReader.JobSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwCosArtifactPublisher;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwCosArtifactPublisher.PublishResult;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwLiveProgressTracker;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareService;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwViewerVersionVerifier;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwViewerVersionVerifier.VerificationResult;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationProperties;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore.NewPublication;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore.PublicationRecord;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore.PublicationStage;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class TemporaryModelPublicationOrchestrator {

    private static final Logger LOG = LoggerFactory.getLogger(TemporaryModelPublicationOrchestrator.class);
    private static final String AUDIT_MODULE = "temp-model-publish";
    private static final Set<ModelPreviewAction> SUBMIT_ACTIONS = Set.of(
        ModelPreviewAction.VIEW_MODEL,
        ModelPreviewAction.SUBMIT_LIGHTWEIGHT,
        ModelPreviewAction.RETRY_LIGHTWEIGHT
    );

    private final TemporaryModelUploadPolicy temporaryProjects;
    private final DataHubBimLwV2FilePreviewSourceResolver sources;
    private final BimLwV2FilePreviewApplicationService filePreviewService;
    private final BimLwV2FilePreviewJobReader jobs;
    private final BimLwCosArtifactPublisher cosPublisher;
    private final BimLwViewerVersionVerifier viewerVerifier;
    private final BimLwPreviewShareService previewShares;
    private final TemporaryModelPublicationStore store;
    private final TemporaryModelPublicationProperties properties;
    private final UnifiedFileOpaqueCodec fileCodec;
    private final NamedParameterJdbcTemplate jdbc;
    private final AuditLogApplicationService audit;
    private final BimLwMacManualRoute macRoute;
    private final BimLwLiveProgressTracker progressTracker;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public TemporaryModelPublicationOrchestrator(
        TemporaryModelUploadPolicy temporaryProjects,
        DataHubBimLwV2FilePreviewSourceResolver sources,
        BimLwV2FilePreviewApplicationService filePreviewService,
        BimLwV2FilePreviewJobReader jobs,
        BimLwCosArtifactPublisher cosPublisher,
        BimLwViewerVersionVerifier viewerVerifier,
        BimLwPreviewShareService previewShares,
        TemporaryModelPublicationStore store,
        TemporaryModelPublicationProperties properties,
        UnifiedFileOpaqueCodec fileCodec,
        NamedParameterJdbcTemplate jdbc,
        AuditLogApplicationService audit,
        ObjectProvider<BimLwMacManualRoute> macRouteProvider,
        ObjectProvider<BimLwLiveProgressTracker> progressTrackerProvider
    ) {
        this(
            temporaryProjects, sources, filePreviewService, jobs, cosPublisher,
            viewerVerifier, previewShares, store, properties, fileCodec, jdbc, audit,
            macRouteProvider != null ? macRouteProvider.getIfAvailable() : null,
            progressTrackerProvider != null ? progressTrackerProvider.getIfAvailable() : null,
            Clock.systemUTC()
        );
    }

    TemporaryModelPublicationOrchestrator(
        TemporaryModelUploadPolicy temporaryProjects,
        DataHubBimLwV2FilePreviewSourceResolver sources,
        BimLwV2FilePreviewApplicationService filePreviewService,
        BimLwV2FilePreviewJobReader jobs,
        BimLwCosArtifactPublisher cosPublisher,
        BimLwViewerVersionVerifier viewerVerifier,
        BimLwPreviewShareService previewShares,
        TemporaryModelPublicationStore store,
        TemporaryModelPublicationProperties properties,
        UnifiedFileOpaqueCodec fileCodec,
        NamedParameterJdbcTemplate jdbc,
        AuditLogApplicationService audit,
        Clock clock
    ) {
        this(
            temporaryProjects, sources, filePreviewService, jobs, cosPublisher,
            viewerVerifier, previewShares, store, properties, fileCodec, jdbc, audit, null, null, clock
        );
    }

    TemporaryModelPublicationOrchestrator(
        TemporaryModelUploadPolicy temporaryProjects,
        DataHubBimLwV2FilePreviewSourceResolver sources,
        BimLwV2FilePreviewApplicationService filePreviewService,
        BimLwV2FilePreviewJobReader jobs,
        BimLwCosArtifactPublisher cosPublisher,
        BimLwViewerVersionVerifier viewerVerifier,
        BimLwPreviewShareService previewShares,
        TemporaryModelPublicationStore store,
        TemporaryModelPublicationProperties properties,
        UnifiedFileOpaqueCodec fileCodec,
        NamedParameterJdbcTemplate jdbc,
        AuditLogApplicationService audit,
        BimLwMacManualRoute macRoute,
        Clock clock
    ) {
        this(
            temporaryProjects, sources, filePreviewService, jobs, cosPublisher,
            viewerVerifier, previewShares, store, properties, fileCodec, jdbc, audit, macRoute, null, clock
        );
    }

    TemporaryModelPublicationOrchestrator(
        TemporaryModelUploadPolicy temporaryProjects,
        DataHubBimLwV2FilePreviewSourceResolver sources,
        BimLwV2FilePreviewApplicationService filePreviewService,
        BimLwV2FilePreviewJobReader jobs,
        BimLwCosArtifactPublisher cosPublisher,
        BimLwViewerVersionVerifier viewerVerifier,
        BimLwPreviewShareService previewShares,
        TemporaryModelPublicationStore store,
        TemporaryModelPublicationProperties properties,
        UnifiedFileOpaqueCodec fileCodec,
        NamedParameterJdbcTemplate jdbc,
        AuditLogApplicationService audit,
        BimLwMacManualRoute macRoute,
        BimLwLiveProgressTracker progressTracker,
        Clock clock
    ) {
        this.temporaryProjects = Objects.requireNonNull(temporaryProjects);
        this.sources = Objects.requireNonNull(sources);
        this.filePreviewService = Objects.requireNonNull(filePreviewService);
        this.jobs = Objects.requireNonNull(jobs);
        this.cosPublisher = Objects.requireNonNull(cosPublisher);
        this.viewerVerifier = Objects.requireNonNull(viewerVerifier);
        this.previewShares = Objects.requireNonNull(previewShares);
        this.store = Objects.requireNonNull(store);
        this.properties = Objects.requireNonNull(properties);
        this.fileCodec = Objects.requireNonNull(fileCodec);
        this.jdbc = Objects.requireNonNull(jdbc);
        this.audit = Objects.requireNonNull(audit);
        this.macRoute = macRoute;
        this.progressTracker = progressTracker;
        this.clock = Objects.requireNonNull(clock);
    }

    public TemporaryPublicationListResponse list(long projectId) {
        requireTemporaryProject(projectId);
        List<PublicationRecord> rows = store.listByProject(projectId, 200);
        Set<Long> activeFileIds = findActiveFileIds(
            projectId,
            rows.stream().map(PublicationRecord::fileId).toList()
        );
        Instant now = clock.instant();
        List<TemporaryPublicationItem> active = new ArrayList<>();
        List<TemporaryPublicationItem> inProgress = new ArrayList<>();
        List<TemporaryPublicationItem> expired = new ArrayList<>();
        for (PublicationRecord row : rows) {
            if (!activeFileIds.contains(row.fileId())) {
                continue;
            }
            boolean pastExpiry = row.stage() == PublicationStage.EXPIRED
                || (row.stage() == PublicationStage.PUBLISHED && row.expiresAt() != null && !row.expiresAt().isAfter(now));
            TemporaryPublicationItem dto = toDto(row, pastExpiry);
            if (row.stage().isInProgress() || row.stage() == PublicationStage.FAILED) {
                inProgress.add(dto);
            } else if (pastExpiry) {
                expired.add(dto);
            } else if (row.stage() == PublicationStage.PUBLISHED) {
                active.add(dto);
            }
        }
        boolean workerAvailable;
        String workerStatusMessage;
        if (macRoute == null) {
            workerAvailable = true;
            workerStatusMessage = "本机轻量化引擎运行中";
        } else if (macRoute.isLocalHostAdmitted()) {
            workerAvailable = true;
            workerStatusMessage = "本机轻量化引擎运行中（内网高速转换 → 自动上传 COS 外网访问）";
        } else if (macRoute.isLocalHostAvailable()) {
            workerAvailable = true;
            workerStatusMessage = "本机轻量化引擎预热中（任务可正常排队，稳定窗口完成后自动开始转换）";
        } else {
            workerAvailable = false;
            workerStatusMessage = "本机轻量化引擎未就绪（请确认本机 Docker Desktop 与内嵌 Worker 已启动）";
        }
        return new TemporaryPublicationListResponse(
            Long.toString(projectId),
            properties.getExpectedViewerBuildId(),
            List.copyOf(active),
            List.copyOf(inProgress),
            List.copyOf(expired),
            workerAvailable,
            workerStatusMessage
        );
    }

    public TemporaryPublicationItem submit(long userId, long projectId, CreateTemporaryPublicationRequest request) {
        requireTemporaryProject(projectId);
        int expiryDays = validateExpiryDays(request.expiryDays());
        ResolvedSource source = sources.resolve(projectId, request.fileId(), true);
        if (source.kind() != SourceKind.ELIGIBLE || source.internalRevisionId() == null) {
            throw new BusinessException(
                source.failureCode() != null ? source.failureCode() : "BIM_LW_SOURCE_NOT_READY",
                source.failureSummary() != null ? source.failureSummary() : "当前 IFC 文件尚未就绪，暂不能发起轻量化发布",
                HttpStatus.CONFLICT
            );
        }
        if (!request.expectedSourceRevisionId().equals(source.sourceRevisionId())) {
            throw new BusinessException("BIM_LW_SOURCE_CHANGED", "所选模型版本已变化，请刷新文件列表后重试", HttpStatus.CONFLICT);
        }

        Optional<PublicationRecord> latest = store.findLatestForSource(
            projectId, source.internalFileId(), source.internalRevisionId()
        );
        if (latest.isPresent()) {
            PublicationRecord existing = latest.get();
            if (existing.stage().isInProgress()) {
                return toDto(existing, false);
            }
            if (existing.stage() == PublicationStage.PUBLISHED
                && existing.expiresAt() != null && existing.expiresAt().isAfter(clock.instant())) {
                return extend(userId, projectId, existing.publicationHandle(),
                    new RenewTemporaryPublicationRequest(expiryDays, request.generateQr()));
            }
        }

        FileModelPreviewResult submitted = filePreviewService.open(
            userId, projectId, request.fileId(), SUBMIT_ACTIONS, request.expectedSourceRevisionId()
        );
        if (submitted.state() == ModelPreviewState.FAILED
            && submitted.allowedActions().contains(ModelPreviewAction.RETRY_LIGHTWEIGHT)) {
            submitted = filePreviewService.retry(
                userId, projectId, request.fileId(), SUBMIT_ACTIONS, request.expectedSourceRevisionId()
            );
        }
        if (submitted.state() == ModelPreviewState.FAILED) {
            throw new BusinessException("BIM_LW_PROCESSING_FAILED", "模型轻量化任务失败，请检查模型文件后重试", HttpStatus.CONFLICT);
        }
        if (submitted.state() == ModelPreviewState.QUEUE_PAUSED) {
            throw new BusinessException("BIM_LW_QUEUE_PAUSED", "当前轻量化队列暂停中，请检查本机轻量化服务状态", HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (submitted.state() == ModelPreviewState.UNSUPPORTED || submitted.state() == ModelPreviewState.SOURCE_NOT_READY) {
            throw new BusinessException("BIM_LW_SOURCE_NOT_READY", "当前文件版本暂不支持或未满足轻量化条件", HttpStatus.UNPROCESSABLE_ENTITY);
        }

        ResolvedSource refreshed = sources.resolve(projectId, request.fileId(), true);
        SourceMetadata metadata = readSourceMetadata(projectId, refreshed.internalFileId(), refreshed.internalRevisionId());
        Long modelId = refreshed.internalModelId();
        JobSnapshot job = modelId == null ? null : jobs.find(refreshed.exactSource()).orElse(null);
        if (modelId == null && job != null) {
            modelId = job.modelId();
        }
        ReadyArtifactInfo ready = findReadyArtifact(projectId, modelId, refreshed.internalFileId(), refreshed.internalRevisionId());
        if (modelId == null && ready != null) {
            modelId = ready.modelId();
        }

        PublicationStage initialStage;
        String stageMessage;
        if (ready != null) {
            initialStage = PublicationStage.UPLOADING_COS;
            stageMessage = "检测到同版本已有轻量化成果，准备上传产物到 COS…";
        } else if (job != null && "RUNNING".equals(job.status())) {
            initialStage = PublicationStage.CONVERTING;
            stageMessage = "正在执行本机轻量化转换…";
        } else {
            initialStage = PublicationStage.QUEUED;
            stageMessage = "已加入本机轻量化队列，等待转换…";
        }

        PublicationRecord inserted = store.insert(new NewPublication(
            newPublicationHandle(),
            projectId,
            refreshed.internalFileId(),
            refreshed.internalRevisionId(),
            refreshed.internalObjectVersionId(),
            modelId != null ? modelId : (job != null ? job.modelId() : null),
            metadata.modelName(),
            metadata.versionLabel(),
            job != null ? job.jobId() : null,
            ready != null ? ready.artifactSetId() : null,
            ready != null ? ready.artifactSetDigest() : null,
            expiryDays,
            request.generateQr(),
            initialStage,
            stageMessage,
            properties.getExpectedViewerBuildId(),
            userId
        ));
        audit.record(projectId, AUDIT_MODULE, "temp_publish.submit", "TEMP_PUBLICATION",
            inserted.publicationHandle(), userId, Map.of("expiryDays", expiryDays, "generateQr", request.generateQr()));
        return toDto(inserted, false);
    }

    public TemporaryPublicationItem extend(
        long userId,
        long projectId,
        String publicationHandle,
        RenewTemporaryPublicationRequest request
    ) {
        requireTemporaryProject(projectId);
        int expiryDays = validateExpiryDays(request.expiryDays());
        PublicationRecord current = requireRecord(projectId, publicationHandle);
        requireActiveSourceFile(projectId, current.fileId());
        boolean nextQr = request.generateQr() != null ? request.generateQr() : current.generateQr();

        if (!current.hasCosArtifacts()) {
            return republish(userId, projectId, publicationHandle, request);
        }
        if (current.modelId() == null) {
            throw new BusinessException("TEMP_PUBLICATION_STATE_INVALID", "发布记录缺少模型绑定信息", HttpStatus.CONFLICT);
        }

        VerificationResult verified = viewerVerifier.verify();
        if (!verified.verified()) {
            store.markFailed(current.id(), current.rowVersion(), verified.failureCode(), verified.message());
            throw new BusinessException(verified.failureCode(), verified.message(), HttpStatus.SERVICE_UNAVAILABLE);
        }

        Instant now = clock.instant();
        Instant expiresAt = clampShareExpiry(now, expiryDays);
        PreviewShare share = issueOrExtendShare(userId, current, expiresAt);
        Instant cosCleanupAfter = expiresAt.plus(properties.getCosGracePeriod());
        boolean updated = store.markPublished(
            current.id(),
            current.rowVersion(),
            share.shareId(),
            verified.expectedBuildId(),
            verified.observedBuildId(),
            verified.verifiedAt(),
            share.publicUrl(),
            share.expiresAt(),
            cosCleanupAfter,
            nextQr,
            expiryDays,
            "已续期并完成 Viewer 版本校验，可预览"
        );
        if (!updated) {
            throw conflict();
        }
        audit.record(projectId, AUDIT_MODULE, "temp_publish.extend", "TEMP_PUBLICATION",
            publicationHandle, userId, Map.of("expiryDays", expiryDays, "generateQr", nextQr));
        return toDto(requireRecord(projectId, publicationHandle), false);
    }

    public TemporaryPublicationItem republish(
        long userId,
        long projectId,
        String publicationHandle,
        RenewTemporaryPublicationRequest request
    ) {
        requireTemporaryProject(projectId);
        int expiryDays = validateExpiryDays(request.expiryDays());
        PublicationRecord current = requireRecord(projectId, publicationHandle);
        requireActiveSourceFile(projectId, current.fileId());
        if (current.stage().isInProgress()) {
            return toDto(current, false);
        }
        boolean nextQr = request.generateQr() != null ? request.generateQr() : current.generateQr();

        ReadyArtifactInfo ready = findReadyArtifact(
            projectId, current.modelId(), current.fileId(), current.revisionId()
        );
        if (ready != null) {
            PublicationStage nextStage = current.hasCosArtifacts()
                ? PublicationStage.VERIFYING_VIEWER
                : PublicationStage.UPLOADING_COS;
            String message = nextStage == PublicationStage.VERIFYING_VIEWER
                ? "COS 产物有效，正在重新校验 Viewer 版本…"
                : "正在重新上传轻量化产物到 COS…";
            if (!store.restartForRenewOrRepublish(
                current.id(), current.rowVersion(), nextStage, message, expiryDays, nextQr,
                current.bimLwJobId(), ready.artifactSetId(), ready.artifactSetDigest(),
                !current.hasCosArtifacts()
            )) {
                throw conflict();
            }
            audit.record(projectId, AUDIT_MODULE, "temp_publish.republish", "TEMP_PUBLICATION",
                publicationHandle, userId, Map.of("stage", nextStage.name(), "expiryDays", expiryDays));
            return toDto(requireRecord(projectId, publicationHandle), false);
        }

        String opaqueFileId = opaqueFileHandle(projectId, current.fileId());
        String opaqueRevisionId = opaqueRevisionHandle(projectId, current.revisionId());
        FileModelPreviewResult openResult = filePreviewService.open(
            userId, projectId, opaqueFileId, SUBMIT_ACTIONS, opaqueRevisionId
        );
        if (openResult.state() == ModelPreviewState.FAILED
            && openResult.allowedActions().contains(ModelPreviewAction.RETRY_LIGHTWEIGHT)) {
            openResult = filePreviewService.retry(
                userId, projectId, opaqueFileId, SUBMIT_ACTIONS, opaqueRevisionId
            );
        }
        if (openResult.state() == ModelPreviewState.FAILED) {
            throw new BusinessException("BIM_LW_REPUBLISH_FAILED", "原轻量化任务失败，请在文件管理核对后重新提交", HttpStatus.CONFLICT);
        }
        if (openResult.state() == ModelPreviewState.QUEUE_PAUSED) {
            throw new BusinessException("BIM_LW_QUEUE_PAUSED", "当前轻量化队列暂停中，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE);
        }
        Long nextJobId = current.bimLwJobId();
        ResolvedSource refreshed = sources.resolve(projectId, opaqueFileId, true);
        if (refreshed.kind() == SourceKind.ELIGIBLE && refreshed.internalRevisionId() != null) {
            nextJobId = jobs.find(refreshed.exactSource()).map(JobSnapshot::jobId).orElse(nextJobId);
        }
        if (!store.restartForRenewOrRepublish(
            current.id(), current.rowVersion(), PublicationStage.QUEUED,
            "已重新加入本机轻量化队列，等待转换…", expiryDays, nextQr,
            nextJobId, null, null, true
        )) {
            throw conflict();
        }
        return toDto(requireRecord(projectId, publicationHandle), false);
    }

    public DeleteTemporaryPublicationResult delete(long userId, long projectId, String publicationHandle) {
        requireTemporaryProject(projectId);
        PublicationRecord current = requireRecord(projectId, publicationHandle);
        if (current.stage() == PublicationStage.UPLOADING_COS
            || current.stage() == PublicationStage.VERIFYING_VIEWER) {
            throw new BusinessException(
                "TEMP_PUBLICATION_BUSY",
                "正在上传或校验 COS 产物，请等待完成后再删除",
                HttpStatus.CONFLICT
            );
        }
        boolean shareRevoked = false;
        if (current.shareHandle() != null && !current.shareHandle().isBlank()) {
            try {
                previewShares.revoke(userId, projectId, current.shareHandle());
                shareRevoked = true;
            } catch (BusinessException ignored) {
                // Share may already be revoked, expired, or removed.
            }
        }
        boolean cosCleaned = false;
        boolean cosSharedByOther = false;
        if (current.hasCosArtifacts()) {
            if (store.hasOtherActiveCosReference(projectId, current.artifactSetDigest(), current.id())) {
                cosSharedByOther = true;
            } else {
                try {
                    cosPublisher.deletePublishedArtifacts(current.cosManifestJson());
                    cosCleaned = true;
                } catch (RuntimeException failure) {
                    LOG.warn("TEMP_MODEL_DELETE_COS_CLEANUP_FAILED handle={} err={}",
                        publicationHandle, failure.getClass().getSimpleName());
                    throw new BusinessException(
                        "TEMP_PUBLICATION_COS_DELETE_FAILED",
                        "清理 COS 产物失败，链接未删除，请稍后重试",
                        HttpStatus.SERVICE_UNAVAILABLE
                    );
                }
            }
        }
        if (progressTracker != null) {
            progressTracker.clearPublication(publicationHandle);
        }
        if (!store.deleteById(current.id(), projectId, current.rowVersion())) {
            throw conflict();
        }
        audit.record(projectId, AUDIT_MODULE, "temp_publish.delete", "TEMP_PUBLICATION",
            publicationHandle, userId, Map.of("cosCleaned", cosCleaned, "shareRevoked", shareRevoked));
        String message;
        if (cosCleaned) {
            message = "已删除轻量化链接并清理 COS 产物，释放存储空间";
        } else if (cosSharedByOther) {
            message = "已删除轻量化链接（同版本 COS 产物仍被其他有效链接引用，已保留）";
        } else {
            message = "已删除轻量化记录";
        }
        return new DeleteTemporaryPublicationResult(publicationHandle, shareRevoked, cosCleaned, message);
    }

    public void advancePending() {
        if (!properties.isEnabled()) {
            return;
        }
        for (PublicationRecord record : store.listAdvanceable(20)) {
            try {
                advanceSingle(record);
            } catch (RuntimeException unexpected) {
                LOG.warn("TEMP_MODEL_PUBLISH_TICK_FAILED handle={} stage={} err={}",
                    record.publicationHandle(), record.stage(), unexpected.getClass().getSimpleName());
            }
        }
    }

    public void advanceSingle(PublicationRecord record) {
        switch (record.stage()) {
            case QUEUED, CONVERTING -> advanceConversion(record);
            case UPLOADING_COS -> advanceCosUpload(record);
            case VERIFYING_VIEWER -> advanceViewerVerification(record);
            default -> {
                // Terminal or expired states are untouched here.
            }
        }
    }

    public void expireAndCleanupCos() {
        if (!properties.isEnabled()) {
            return;
        }
        Instant now = clock.instant();
        for (PublicationRecord published : store.listPublishedPastExpiry(now, 50)) {
            store.markExpired(published.id(), published.rowVersion(), "预览链接已过期");
        }
        for (PublicationRecord expired : store.listExpiredReadyForCosCleanup(now, 20)) {
            try {
                cosPublisher.deletePublishedArtifacts(expired.cosManifestJson());
                store.markCosCleaned(expired.id(), expired.rowVersion(), now);
            } catch (RuntimeException cleanupError) {
                LOG.warn("TEMP_MODEL_COS_CLEANUP_FAILED handle={} err={}",
                    expired.publicationHandle(), cleanupError.getClass().getSimpleName());
            }
        }
    }

    private void advanceConversion(PublicationRecord record) {
        if (!isSourceFileActive(record.projectId(), record.fileId())) {
            store.markFailed(
                record.id(), record.rowVersion(),
                "TEMP_PUBLICATION_SOURCE_DELETED",
                "原模型文件已删除或已移入回收站"
            );
            return;
        }
        ConversionProbe probe = readConversionProbe(record);
        if (probe == null) {
            return;
        }
        ReadyArtifactInfo ready = findReadyArtifact(
            record.projectId(), probe.modelId(), record.fileId(), record.revisionId()
        );
        if (ready != null) {
            store.updateConversionStage(
                record.id(), record.rowVersion(), PublicationStage.UPLOADING_COS,
                "本机轻量化已完成，正在上传产物到 COS…",
                probe.modelId(), probe.jobId(), ready.artifactSetId(), ready.artifactSetDigest()
            );
            return;
        }
        if ("FINAL_FAILED".equals(probe.jobStatus())
            || "CANCELED".equals(probe.jobStatus())
            || "RETRYABLE_FAILED".equals(probe.jobStatus())) {
            String detail = probe.failureMessage() != null && !probe.failureMessage().isBlank()
                ? probe.failureMessage() : null;
            String message;
            if ("RETRYABLE_FAILED".equals(probe.jobStatus())) {
                message = detail != null
                    ? "本机轻量化未完成（可重试）：" + detail
                    : "本机轻量化未完成（可重试），请检查后重试。";
            } else {
                message = detail != null
                    ? "本机轻量化失败：" + detail
                    : "本机轻量化未完成，请检查模型文件后重试。";
            }
            store.markFailed(
                record.id(), record.rowVersion(),
                probe.failureCode() != null ? probe.failureCode() : "BIM_LW_CONVERSION_FAILED",
                message
            );
            return;
        }
        if ("RUNNING".equals(probe.jobStatus()) && record.stage() != PublicationStage.CONVERTING) {
            store.updateConversionStage(
                record.id(), record.rowVersion(), PublicationStage.CONVERTING,
                "正在执行本机轻量化转换…",
                probe.modelId(), probe.jobId(), null, null
            );
        }
    }

    private void advanceCosUpload(PublicationRecord record) {
        if (record.artifactSetId() == null || record.artifactSetDigest() == null) {
            ReadyArtifactInfo ready = findReadyArtifact(
                record.projectId(), record.modelId(), record.fileId(), record.revisionId()
            );
            if (ready == null) {
                store.markFailed(record.id(), record.rowVersion(), "BIM_LW_ARTIFACT_MISSING", "未找到已就绪的轻量化产物集。");
                return;
            }
            if (!store.updateConversionStage(
                record.id(), record.rowVersion(), PublicationStage.UPLOADING_COS,
                "正在上传轻量化产物到 COS…",
                ready.modelId(), record.bimLwJobId(), ready.artifactSetId(), ready.artifactSetDigest()
            )) {
                return;
            }
            record = store.findByHandle(record.projectId(), record.publicationHandle()).orElse(record);
        }
        if (!properties.isRequireCosUpload()) {
            store.markCosUploaded(
                record.id(), record.rowVersion(), null, null, clock.instant(),
                "已跳过 COS 镜像步骤，正在校验 Viewer 版本…"
            );
            return;
        }
        try {
            if (progressTracker != null) {
                progressTracker.recordPublicationProgress(
                    record.publicationHandle(), "UPLOADING_COS", 70, "正在压缩并上传产物到 COS…"
                );
            }
            String handle = record.publicationHandle();
            PublishResult result = progressTracker == null
                ? cosPublisher.publish(record.projectId(), record.artifactSetId(), record.artifactSetDigest())
                : cosPublisher.publish(
                    record.projectId(),
                    record.artifactSetId(),
                    record.artifactSetDigest(),
                    (completedBytes, totalBytes, completedArtifacts, totalArtifacts) -> {
                        int ratioPct = totalBytes > 0L
                            ? (int) Math.min(100L, Math.round((completedBytes * 100.0) / totalBytes))
                            : (totalArtifacts > 0 ? (completedArtifacts * 100) / totalArtifacts : 0);
                        int overallPct = Math.min(95, 70 + (int) Math.round((ratioPct * 25.0) / 100.0));
                        String detail = String.format(
                            "正在压缩并上传产物到 COS（已完成 %d / %d 项，%d%%）…",
                            completedArtifacts, totalArtifacts, ratioPct
                        );
                        progressTracker.recordPublicationProgress(handle, "UPLOADING_COS", overallPct, detail);
                    }
                );
            if (progressTracker != null) {
                progressTracker.recordPublicationProgress(
                    record.publicationHandle(), "VERIFYING_VIEWER", 96, "COS 上传完成，正在校验 Viewer 版本…"
                );
            }
            store.markCosUploaded(
                record.id(), record.rowVersion(), result.cosObjectPrefix(),
                result.manifestJson(), clock.instant(),
                "COS 上传完成，正在校验 Viewer 版本…"
            );
        } catch (BusinessException exception) {
            if (progressTracker != null) {
                progressTracker.clearPublication(record.publicationHandle());
            }
            if (properties.isFallbackToLocalOnCosFailure()) {
                LOG.warn("TEMP_MODEL_COS_FALLBACK_LOCAL handle={} code={}",
                    record.publicationHandle(), exception.getCode());
                store.markCosUploaded(
                    record.id(), record.rowVersion(), null, null, clock.instant(),
                    "COS 通道暂不可用，已切换内网高速直连通道，正在校验 Viewer 版本…"
                );
                return;
            }
            store.markFailed(
                record.id(), record.rowVersion(),
                exception.getCode() != null ? exception.getCode() : "COS_UPLOAD_FAILED",
                exception.getMessage()
            );
        } catch (RuntimeException exception) {
            if (progressTracker != null) {
                progressTracker.clearPublication(record.publicationHandle());
            }
            if (properties.isFallbackToLocalOnCosFailure()) {
                LOG.warn("TEMP_MODEL_COS_FALLBACK_LOCAL handle={} err={}",
                    record.publicationHandle(), exception.getClass().getSimpleName());
                store.markCosUploaded(
                    record.id(), record.rowVersion(), null, null, clock.instant(),
                    "COS 通道暂不可用，已切换内网高速直连通道，正在校验 Viewer 版本…"
                );
                return;
            }
            store.markFailed(
                record.id(), record.rowVersion(),
                "COS_UPLOAD_FAILED",
                "轻量化产物上传 COS 失败，请稍后重试。"
            );
        }
    }

    private void advanceViewerVerification(PublicationRecord record) {
        if (progressTracker != null) {
            progressTracker.recordPublicationProgress(
                record.publicationHandle(), "VERIFYING_VIEWER", 97, "正在校验 Viewer 版本并签发预览链接…"
            );
        }
        VerificationResult verification = viewerVerifier.verify();
        if (!verification.verified()) {
            if (progressTracker != null) {
                progressTracker.clearPublication(record.publicationHandle());
                progressTracker.clearJob(record.bimLwJobId());
            }
            store.markFailed(
                record.id(), record.rowVersion(),
                verification.failureCode(), verification.message()
            );
            return;
        }
        if (record.modelId() == null) {
            store.markFailed(
                record.id(), record.rowVersion(),
                "TEMP_PUBLICATION_MODEL_MISSING",
                "轻量化记录缺少模型绑定，无法签发预览链接。"
            );
            return;
        }
        try {
            Instant now = clock.instant();
            Instant targetExpiry = clampShareExpiry(now, record.expiryDays());
            PreviewShare share = previewShares.createOrReuse(
                record.createdBy(), record.projectId(), record.modelId(), record.revisionId(), targetExpiry
            );
            Instant cleanupAfter = share.expiresAt().plus(properties.getCosGracePeriod());
            store.markPublished(
                record.id(),
                record.rowVersion(),
                share.shareId(),
                verification.expectedBuildId(),
                verification.observedBuildId(),
                verification.verifiedAt(),
                share.publicUrl(),
                share.expiresAt(),
                cleanupAfter,
                record.generateQr(),
                record.expiryDays(),
                record.hasCosArtifacts()
                    ? "已完成轻量化、COS 上传与 Viewer 版本校验，可预览"
                    : "已完成轻量化与内网高速发布校验，可预览"
            );
            audit.record(record.projectId(), AUDIT_MODULE, "temp_publish.published", "TEMP_PUBLICATION",
                record.publicationHandle(), record.createdBy(),
                Map.of("viewerBuildId", verification.observedBuildId()));
            if (progressTracker != null) {
                progressTracker.clearPublication(record.publicationHandle());
                progressTracker.clearJob(record.bimLwJobId());
            }
        } catch (BusinessException exception) {
            if (progressTracker != null) {
                progressTracker.clearPublication(record.publicationHandle());
                progressTracker.clearJob(record.bimLwJobId());
            }
            store.markFailed(
                record.id(), record.rowVersion(),
                exception.getCode() != null ? exception.getCode() : "VIEWER_SHARE_FAILED",
                exception.getMessage()
            );
        } catch (RuntimeException exception) {
            store.markFailed(
                record.id(), record.rowVersion(),
                "VIEWER_SHARE_FAILED",
                "生成公开预览链接失败，请检查公开预览签名配置。"
            );
        }
    }

    private PreviewShare issueOrExtendShare(long userId, PublicationRecord current, Instant expiresAt) {
        if (current.shareHandle() != null && !current.shareHandle().isBlank()) {
            try {
                return previewShares.extend(userId, current.projectId(), current.shareHandle(), expiresAt);
            } catch (BusinessException inactiveOrMissing) {
                // Expired or replaced share can be re-created cleanly on the same immutable revision.
            }
        }
        return previewShares.createOrReuse(
            userId, current.projectId(), current.modelId(), current.revisionId(), expiresAt
        );
    }

    private TemporaryPublicationItem toDto(PublicationRecord row, boolean pastExpiry) {
        String effectiveStage = pastExpiry ? PublicationStage.EXPIRED.name() : row.stage().name();
        boolean active = !pastExpiry && row.stage() == PublicationStage.PUBLISHED;
        boolean expired = pastExpiry || row.stage() == PublicationStage.EXPIRED;
        String baseMessage = pastExpiry && row.stage() == PublicationStage.PUBLISHED
            ? "预览链接已过期"
            : row.stageMessage();
        ResolvedProgress live = resolveLiveProgress(row, pastExpiry, baseMessage);
        return new TemporaryPublicationItem(
            row.publicationHandle(),
            Long.toString(row.projectId()),
            opaqueFileHandle(row.projectId(), row.fileId()),
            opaqueRevisionHandle(row.projectId(), row.revisionId()),
            row.modelName(),
            row.versionLabel(),
            effectiveStage,
            live.message(),
            row.failureCode(),
            row.expiryDays(),
            row.generateQr(),
            row.hasCosArtifacts(),
            row.cosCleanedAt() != null,
            row.verifiedViewerBuildId(),
            row.viewerVerifiedAt() == null ? null : row.viewerVerifiedAt().toString(),
            active ? row.viewerUrl() : null,
            row.expiresAt() == null ? null : row.expiresAt().toString(),
            row.cosCleanupAfter() == null ? null : row.cosCleanupAfter().toString(),
            row.createdAt() == null ? null : row.createdAt().toString(),
            row.updatedAt() == null ? null : row.updatedAt().toString(),
            active,
            expired,
            active || (expired && row.hasCosArtifacts()),
            expired || row.stage() == PublicationStage.FAILED,
            live.percent(),
            live.detail()
        );
    }

    private ResolvedProgress resolveLiveProgress(
        PublicationRecord row,
        boolean pastExpiry,
        String fallbackMessage
    ) {
        if (pastExpiry || row.stage() == PublicationStage.EXPIRED || row.stage() == PublicationStage.FAILED) {
            return new ResolvedProgress(null, fallbackMessage, null);
        }
        if (row.stage() == PublicationStage.PUBLISHED) {
            return new ResolvedProgress(100, fallbackMessage, null);
        }
        if (progressTracker != null) {
            if (row.stage() == PublicationStage.UPLOADING_COS || row.stage() == PublicationStage.VERIFYING_VIEWER) {
                Optional<BimLwLiveProgressTracker.Snapshot> pubSnap =
                    progressTracker.getPublicationProgress(row.publicationHandle());
                if (pubSnap.isPresent()) {
                    return new ResolvedProgress(
                        pubSnap.get().percent(),
                        pubSnap.get().message(),
                        pubSnap.get().message()
                    );
                }
            }
            if ((row.stage() == PublicationStage.QUEUED || row.stage() == PublicationStage.CONVERTING)
                && row.bimLwJobId() != null) {
                Optional<BimLwLiveProgressTracker.Snapshot> jobSnap =
                    progressTracker.getJobProgress(row.bimLwJobId());
                if (jobSnap.isPresent()) {
                    return new ResolvedProgress(
                        jobSnap.get().percent(),
                        jobSnap.get().message(),
                        jobSnap.get().message()
                    );
                }
            }
        }
        int fallbackPercent = switch (row.stage()) {
            case QUEUED -> 5;
            case CONVERTING -> 15;
            case UPLOADING_COS -> 70;
            case VERIFYING_VIEWER -> 96;
            default -> 0;
        };
        return new ResolvedProgress(fallbackPercent, fallbackMessage, fallbackMessage);
    }

    private record ResolvedProgress(Integer percent, String message, String detail) {
    }

    private ReadyArtifactInfo findReadyArtifact(long projectId, Long modelId, long fileId, long revisionId) {
        return jdbc.query("""
            SELECT pointer.model_id, artifact.id AS artifact_set_id, artifact.artifact_set_digest
            FROM visualization_bim_lw_ready_pointers pointer
            JOIN visualization_bim_lw_artifact_sets artifact
              ON artifact.id = pointer.current_artifact_set_id
             AND artifact.status = 'READY'
             AND artifact.ready_at IS NOT NULL
            WHERE pointer.project_id = :projectId
              AND (:modelId IS NULL OR pointer.model_id = :modelId)
              AND pointer.file_id = :fileId
              AND pointer.revision_id = :revisionId
              AND pointer.desired_profile = 'BIM_VIEW'
              AND pointer.readiness_level = 'VISUAL'
            ORDER BY artifact.id DESC
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("modelId", modelId)
            .addValue("fileId", fileId)
            .addValue("revisionId", revisionId),
            (rs, rowNum) -> new ReadyArtifactInfo(
                rs.getLong("model_id"),
                rs.getLong("artifact_set_id"),
                rs.getString("artifact_set_digest")
            )).stream().findFirst().orElse(null);
    }

    private ConversionProbe readConversionProbe(PublicationRecord record) {
        return jdbc.query("""
            SELECT job.id, job.model_id, job.status, latest.failure_code, latest.failure_message
            FROM visualization_bim_lw_jobs job
            LEFT JOIN visualization_bim_lw_attempts latest
              ON latest.job_id = job.id
             AND latest.attempt_no = (
                 SELECT MAX(a.attempt_no) FROM visualization_bim_lw_attempts a WHERE a.job_id = job.id
             )
            WHERE job.project_id = :projectId
              AND job.file_id = :fileId
              AND job.revision_id = :revisionId
              AND job.source_object_version_id = :objectVersionId
              AND job.desired_profile = 'BIM_VIEW'
              AND job.status <> 'SUPERSEDED'
            ORDER BY job.id DESC
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", record.projectId())
            .addValue("fileId", record.fileId())
            .addValue("revisionId", record.revisionId())
            .addValue("objectVersionId", record.sourceObjectVersionId()),
            (rs, rowNum) -> new ConversionProbe(
                rs.getLong("id"),
                rs.getLong("model_id"),
                rs.getString("status"),
                rs.getString("failure_code"),
                rs.getString("failure_message")
            )).stream().findFirst().orElse(null);
    }

    private Set<Long> findActiveFileIds(long projectId, Collection<Long> fileIds) {
        if (fileIds == null || fileIds.isEmpty()) {
            return Set.of();
        }
        Set<Long> uniqueIds = new LinkedHashSet<>();
        for (Long fileId : fileIds) {
            if (fileId != null && fileId > 0) {
                uniqueIds.add(fileId);
            }
        }
        if (uniqueIds.isEmpty()) {
            return Set.of();
        }
        List<Long> active = jdbc.queryForList("""
            SELECT id
            FROM data_file_resources
            WHERE project_id = :projectId
              AND id IN (:fileIds)
              AND deleted = 0
              AND delete_token = 0
              AND logical_quarantine_record_id IS NULL
              AND UPPER(COALESCE(process_status, 'ACTIVE')) NOT IN (
                  'QUARANTINED', 'DELETED', 'DELETE_REQUESTED', 'PENDING_DELETE'
              )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileIds", uniqueIds), Long.class);
        return Set.copyOf(active);
    }

    private boolean isSourceFileActive(long projectId, long fileId) {
        return findActiveFileIds(projectId, List.of(fileId)).contains(fileId);
    }

    private void requireActiveSourceFile(long projectId, long fileId) {
        if (!isSourceFileActive(projectId, fileId)) {
            throw new BusinessException(
                "TEMP_PUBLICATION_SOURCE_DELETED",
                "原模型文件已删除或已移入回收站，请重新上传后再发起轻量化",
                HttpStatus.NOT_FOUND
            );
        }
    }

    private SourceMetadata readSourceMetadata(long projectId, long fileId, long revisionId) {
        return jdbc.query("""
            SELECT f.original_name, r.version_label
            FROM data_file_resources f
            JOIN data_file_revisions r ON r.project_id = f.project_id AND r.file_id = f.id AND r.id = :revisionId
            WHERE f.project_id = :projectId AND f.id = :fileId
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("revisionId", revisionId),
            (rs, rowNum) -> new SourceMetadata(
                rs.getString("original_name"),
                Optional.ofNullable(rs.getString("version_label")).filter(v -> !v.isBlank()).orElse("第 1 版")
            )).stream().findFirst().orElse(new SourceMetadata("IFC 模型", "第 1 版"));
    }

    private record WorkspaceIdentity(
        String namespaceKey,
        com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode mode
    ) {
    }

    private Optional<WorkspaceIdentity> loadWorkspaceIdentity(long projectId) {
        var workspace = jdbc.queryForList("""
            SELECT namespace_key, storage_mode
            FROM data_project_storage_workspaces
            WHERE project_id = :projectId AND deleted = 0 AND delete_token = 0
            LIMIT 1
            """, new MapSqlParameterSource("projectId", projectId));
        if (workspace.isEmpty()) {
            return Optional.empty();
        }
        String namespace = Objects.toString(workspace.getFirst().get("namespace_key"), "");
        String storageMode = Objects.toString(workspace.getFirst().get("storage_mode"), "");
        var mode = "OBJECT_PRIMARY".equalsIgnoreCase(storageMode)
            ? com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode.CANONICAL
            : com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode.LEGACY_HYBRID;
        return Optional.of(new WorkspaceIdentity(namespace, mode));
    }

    private String opaqueFileHandle(long projectId, long internalFileId) {
        var workspace = loadWorkspaceIdentity(projectId);
        if (workspace.isEmpty()) {
            return Long.toString(internalFileId);
        }
        var mode = workspace.get().mode();
        return jdbc.queryForList("SELECT asset_uuid FROM data_file_resources WHERE id = :id LIMIT 1",
            new MapSqlParameterSource("id", internalFileId), String.class)
            .stream().findFirst()
            .map(uuid -> fileCodec.fileHandle(uuid, mode))
            .orElse(Long.toString(internalFileId));
    }

    private String opaqueRevisionHandle(long projectId, long internalRevisionId) {
        var workspace = loadWorkspaceIdentity(projectId);
        if (workspace.isEmpty()) {
            return Long.toString(internalRevisionId);
        }
        return fileCodec.revisionHandle(workspace.get().namespaceKey(), internalRevisionId, workspace.get().mode());
    }

    private void requireTemporaryProject(long projectId) {
        if (!temporaryProjects.isTemporary(projectId)) {
            throw new BusinessException(
                "TEMP_PUBLICATION_PROJECT_UNSUPPORTED",
                "该自动化发布流程仅适用于临时项目工作区",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private PublicationRecord requireRecord(long projectId, String publicationHandle) {
        if (publicationHandle == null || !publicationHandle.matches("tmppub_[0-9a-f]{32,64}")) {
            throw new BusinessException("TEMP_PUBLICATION_NOT_FOUND", "发布记录不存在", HttpStatus.NOT_FOUND);
        }
        return store.findByHandle(projectId, publicationHandle)
            .orElseThrow(() -> new BusinessException("TEMP_PUBLICATION_NOT_FOUND", "发布记录不存在", HttpStatus.NOT_FOUND));
    }

    private static int validateExpiryDays(int expiryDays) {
        if (expiryDays < 1 || expiryDays > 30) {
            throw new BusinessException("BIM_LW_PREVIEW_SHARE_EXPIRY_INVALID", "链接有效期必须在 1 到 30 天之间", HttpStatus.BAD_REQUEST);
        }
        return expiryDays;
    }

    private static Instant clampShareExpiry(Instant now, int expiryDays) {
        // Subtract 2 seconds on the 30-day ceiling so clock skew between services never fails 30d check.
        return expiryDays >= 30
            ? now.plus(Duration.ofDays(30)).minusSeconds(2)
            : now.plus(Duration.ofDays(expiryDays));
    }

    private String newPublicationHandle() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return "tmppub_" + HexFormat.of().formatHex(bytes);
    }

    private static BusinessException conflict() {
        return new BusinessException("TEMP_PUBLICATION_CONFLICT", "发布状态已变化，请刷新后重试", HttpStatus.CONFLICT);
    }

    private record ReadyArtifactInfo(long modelId, long artifactSetId, String artifactSetDigest) {
    }

    private record ConversionProbe(long jobId, Long modelId, String jobStatus, String failureCode, String failureMessage) {
    }

    private record SourceMetadata(String modelName, String versionLabel) {
    }
}
