package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2FilePreviewSourceResolver;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2FilePreviewSourceResolver.ResolvedSource;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2FilePreviewSourceResolver.SourceKind;
import com.zhuoyu.delivery.integration.collaboration.UnifiedFileOpaqueCodec;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.FileModelPreviewResult;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewState;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort.ExplicitRetryCommand;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort.ExplicitRetryResult;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2FilePreviewJobReader;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2FilePreviewJobReader.JobSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2WorkerAvailabilityReader;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerAccessService;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerSurface;
import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwV2PriorityRepository;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class BimLwV2FilePreviewApplicationService {

    private static final int POLL_AFTER_MS = 2_000;
    private static final int PROGRESS_STALE_AFTER_MS = 120_000;

    private final DataHubBimLwV2FilePreviewSourceResolver sources;
    private final BimLwV2FilePreviewJobReader jobs;
    private final BimLwV2FileSubmissionService submissions;
    private final BimLwV2SubmissionProperties submissionProperties;
    private final BimLwV2ViewerAccessService viewer;
    private final ObjectProvider<BimLwV2ExplicitRetryPort> retryProvider;
    private final BimLwV2WorkerAvailabilityReader workerAvailability;
    private final UnifiedFileOpaqueCodec codec;
    private final AuditLogApplicationService audit;
    private final BimLwV2PriorityRepository priorities;
    private BimLwV2TemporaryPreviewPolicy temporaryPreview;

    @Autowired
    public void setTemporaryPreview(BimLwV2TemporaryPreviewPolicy temporaryPreview) {
        this.temporaryPreview = temporaryPreview;
    }

    @Autowired
    public BimLwV2FilePreviewApplicationService(
        DataHubBimLwV2FilePreviewSourceResolver sources,
        BimLwV2FilePreviewJobReader jobs,
        BimLwV2FileSubmissionService submissions,
        BimLwV2SubmissionProperties submissionProperties,
        BimLwV2ViewerAccessService viewer,
        ObjectProvider<BimLwV2ExplicitRetryPort> retryProvider,
        BimLwV2WorkerAvailabilityReader workerAvailability,
        UnifiedFileOpaqueCodec codec,
        AuditLogApplicationService audit,
        BimLwV2PriorityRepository priorities
    ) {
        this.sources = sources;
        this.jobs = jobs;
        this.submissions = submissions;
        this.submissionProperties = submissionProperties;
        this.viewer = viewer;
        this.retryProvider = retryProvider;
        this.workerAvailability = workerAvailability;
        this.codec = codec;
        this.audit = audit;
        this.priorities = priorities;
    }

    public BimLwV2FilePreviewApplicationService(
        DataHubBimLwV2FilePreviewSourceResolver sources,
        BimLwV2FilePreviewJobReader jobs,
        BimLwV2FileSubmissionService submissions,
        BimLwV2SubmissionProperties submissionProperties,
        BimLwV2ViewerAccessService viewer,
        ObjectProvider<BimLwV2ExplicitRetryPort> retryProvider,
        BimLwV2WorkerAvailabilityReader workerAvailability,
        UnifiedFileOpaqueCodec codec,
        AuditLogApplicationService audit
    ) {
        this(
            sources, jobs, submissions, submissionProperties, viewer,
            retryProvider, workerAvailability, codec, audit, null
        );
    }

    public FileModelPreviewResult open(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> grantedActions
    ) {
        requireAction(grantedActions, ModelPreviewAction.VIEW_MODEL);
        ResolvedSource source = sources.resolve(projectId, fileId);
        FileModelPreviewResult unavailable = unavailable(source, grantedActions);
        if (unavailable != null) return unavailable;

        if (source.internalModelId() != null
            && viewer.isReadyForSource(
                userId,
                projectId,
                source.internalModelId(),
                source.internalRevisionId(),
                source.internalObjectVersionId()
            )) {
            BimLwDtos.ViewerLaunch launch = viewer.issueLaunchForSource(
                userId,
                projectId,
                source.internalModelId(),
                source.internalRevisionId(),
                source.internalObjectVersionId(),
                BimLwV2ViewerSurface.COLLAB
            );
            record(userId, source, "bim-lw-v2.file-preview.open-ready", null);
            return result(source, ModelPreviewState.READY, grantedActions, null, launch);
        }

        Optional<JobSnapshot> existing = findJob(source);
        if (existing.isPresent()) {
            JobSnapshot current = promoteIfPending(
                userId, source, existing.get(),
                "open-" + source.internalObjectVersionId()
            ).snapshot();
            record(userId, source, "bim-lw-v2.file-preview.reuse-job", current.jobId());
            return fromJob(userId, source, current, grantedActions);
        }
        requireAction(grantedActions, ModelPreviewAction.SUBMIT_LIGHTWEIGHT);
        if (isTemporary(source)) {
            FileModelPreviewResult blocked = temporaryIntakeUnavailable(userId, source, grantedActions, null);
            if (blocked != null) return blocked;
        } else if (!submissionProperties.isEnabled()) {
            return result(source, ModelPreviewState.QUEUE_PAUSED, grantedActions, null, null);
        }
        try {
            submissions.submitExact(userId, source.expectedSubmissionSource());
        } catch (BusinessException queuePaused) {
            if ("BIM_LW_QUEUE_PAUSED".equals(queuePaused.getCode())) {
                return result(
                    source,
                    ModelPreviewState.QUEUE_PAUSED,
                    grantedActions,
                    null,
                    null
                );
            }
            throw queuePaused;
        }
        ResolvedSource refreshed = sources.resolve(projectId, fileId);
        Optional<JobSnapshot> created = findJob(refreshed);
        if (created.isEmpty()) {
            throw new IllegalStateException("BIM-LW submitted job is not visible");
        }
        record(userId, refreshed, "bim-lw-v2.file-preview.submit", created.get().jobId());
        return fromJob(userId, refreshed, created.get(), grantedActions);
    }

    public BimLwDtos.PriorityUpdateResult prioritize(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> grantedActions,
        String idempotencyKey
    ) {
        requireAction(grantedActions, ModelPreviewAction.VIEW_MODEL);
        requireAction(grantedActions, ModelPreviewAction.SUBMIT_LIGHTWEIGHT);
        ResolvedSource source = sources.resolve(projectId, fileId);
        FileModelPreviewResult unavailable = unavailable(source, grantedActions);
        if (unavailable != null) {
            return new BimLwDtos.PriorityUpdateResult(
                unavailable, BimLwDtos.PriorityClass.MANUAL_HIGH, false
            );
        }
        Optional<JobSnapshot> existing = findJob(source);
        if (existing.isEmpty()) {
            FileModelPreviewResult created = open(
                userId, projectId, fileId, grantedActions
            );
            return new BimLwDtos.PriorityUpdateResult(
                created, BimLwDtos.PriorityClass.MANUAL_HIGH,
                created.jobId() != null
            );
        }
        JobSnapshot before = existing.get();
        Promotion promotion = promoteIfPending(
            userId, source, before, idempotencyKey
        );
        return new BimLwDtos.PriorityUpdateResult(
            fromJob(userId, source, promotion.snapshot(), grantedActions),
            BimLwDtos.PriorityClass.MANUAL_HIGH,
            promotion.promoted()
        );
    }

    private Promotion promoteIfPending(
        long userId,
        ResolvedSource source,
        JobSnapshot job,
        String idempotencyKey
    ) {
        if (isTemporary(source) || priorities == null || !"PENDING".equals(job.status())) {
            return new Promotion(job, false);
        }
        BimLwV2PriorityRepository.PromotionResult result = priorities.promotePending(
            job.jobId(), userId, idempotencyKey,
            "Explicit BIM-LW preview priority request"
        );
        JobSnapshot refreshed = findJob(source).orElseThrow(() ->
            new IllegalStateException("promoted BIM-LW job is not visible"));
        return new Promotion(refreshed, result.promoted());
    }

    private record Promotion(JobSnapshot snapshot, boolean promoted) { }

    public FileModelPreviewResult status(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> grantedActions
    ) {
        requireAction(grantedActions, ModelPreviewAction.VIEW_MODEL);
        ResolvedSource source = sources.resolve(projectId, fileId);
        FileModelPreviewResult unavailable = unavailable(source, grantedActions);
        if (unavailable != null) return unavailable;
        if (source.internalModelId() != null
            && viewer.isReadyForSource(
                userId,
                projectId,
                source.internalModelId(),
                source.internalRevisionId(),
                source.internalObjectVersionId()
            )) {
            return result(source, ModelPreviewState.READY, grantedActions, null, null);
        }
        if (isTemporary(source)) {
            Optional<JobSnapshot> existing = findJob(source);
            if (existing.isPresent()) return fromJob(userId, source, existing.get(), grantedActions);
            FileModelPreviewResult blocked = temporaryIntakeUnavailable(userId, source, grantedActions, null);
            return blocked != null ? blocked : result(source, ModelPreviewState.SOURCE_NOT_READY, grantedActions, null, null);
        }
        return findJob(source)
            .map(job -> fromJob(userId, source, job, grantedActions))
            .orElseGet(() -> result(
                source,
                submissionProperties.isEnabled()
                    ? ModelPreviewState.SOURCE_NOT_READY
                    : ModelPreviewState.QUEUE_PAUSED,
                grantedActions,
                null,
                null
            ));
    }

    public FileModelPreviewResult retry(
        long userId,
        long projectId,
        String fileId,
        Set<ModelPreviewAction> grantedActions
    ) {
        requireAction(grantedActions, ModelPreviewAction.VIEW_MODEL);
        requireAction(grantedActions, ModelPreviewAction.RETRY_LIGHTWEIGHT);
        ResolvedSource source = sources.resolve(projectId, fileId);
        FileModelPreviewResult unavailable = unavailable(source, grantedActions);
        if (unavailable != null) return unavailable;
        if (source.internalModelId() != null
            && viewer.isReadyForSource(
                userId,
                projectId,
                source.internalModelId(),
                source.internalRevisionId(),
                source.internalObjectVersionId()
            )) {
            return result(source, ModelPreviewState.READY, grantedActions, null, null);
        }
        JobSnapshot failed = findJob(source).filter(JobSnapshot::retryable)
            .orElseThrow(() -> new BusinessException(
                "BIM_LW_RETRY_NOT_AVAILABLE",
                "当前轻量化任务不可重试",
                HttpStatus.CONFLICT
            ));
        if (isTemporary(source)) {
            throw new BusinessException("BIM_LW_TEMPORARY_RETRY_DISABLED", "临时项目模型重试尚未开放", HttpStatus.CONFLICT);
        }
        BimLwV2ExplicitRetryPort retry = retryProvider.getIfAvailable();
        if (retry == null) {
            return result(source, ModelPreviewState.QUEUE_PAUSED, grantedActions, null, null);
        }
        ExplicitRetryResult retryResult = retry.requeue(new ExplicitRetryCommand(
            failed.jobId(),
            source.projectId(),
            source.internalModelId(),
            source.internalFileId(),
            source.internalRevisionId(),
            source.internalRevisionObjectId(),
            source.internalObjectVersionId(),
            source.internalStorageObjectId(),
            source.checksum(),
            source.sizeBytes()
        ));
        if (retryResult == ExplicitRetryResult.NOT_ADMITTED) {
            return result(source, ModelPreviewState.QUEUE_PAUSED, grantedActions, null, null);
        }
        if (retryResult != ExplicitRetryResult.REQUEUED) {
            throw new BusinessException(
                "BIM_LW_RETRY_NOT_AVAILABLE",
                "当前轻量化任务状态已变化，请刷新后重试",
                HttpStatus.CONFLICT
            );
        }
        JobSnapshot requeued = findJob(source).orElseThrow(() ->
            new IllegalStateException("BIM-LW retried job is not visible"));
        record(userId, source, "bim-lw-v2.file-preview.retry", requeued.jobId());
        return fromJob(userId, source, requeued, grantedActions);
    }

    private Optional<JobSnapshot> findJob(ResolvedSource source) {
        if (source.internalModelId() == null) return Optional.empty();
        return jobs.find(source.exactSource());
    }

    private FileModelPreviewResult fromJob(
        long userId,
        ResolvedSource source,
        JobSnapshot job,
        Set<ModelPreviewAction> actions
    ) {
        if (isTemporary(source) && ("PENDING".equals(job.status()) || "QUEUED".equals(job.status()))) {
            FileModelPreviewResult blocked = temporaryIntakeUnavailable(userId, source, actions, job);
            if (blocked != null) return blocked;
            var scope = temporaryPreview.intakeScope().orElseThrow();
            var decision = temporaryPreview.assessJob(job.jobId(), scope.nodeHandle(), true, false);
            if (decision != BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED) {
                return temporaryDecisionResult(source, actions, job, decision);
            }
            return result(source, ModelPreviewState.QUEUED, actions, job, null);
        }
        ModelPreviewState state = switch (job.status()) {
            case "PENDING", "QUEUED" -> workerAvailability.hasHealthyIfcWorker()
                ? ModelPreviewState.QUEUED
                : ModelPreviewState.WORKER_UNAVAILABLE;
            case "RUNNING", "VALIDATING", "PUBLISHING", "OUTCOME_UNKNOWN" ->
                ModelPreviewState.RUNNING;
            case "RETRYABLE_FAILED", "FINAL_FAILED", "FAILED", "CANCELED" ->
                ModelPreviewState.FAILED;
            default -> ModelPreviewState.SOURCE_NOT_READY;
        };
        return result(source, state, actions, job, null);
    }

    private boolean isTemporary(ResolvedSource source) {
        return temporaryPreview != null && temporaryPreview.isTemporaryProject(source.projectId());
    }

    private FileModelPreviewResult temporaryIntakeUnavailable(long userId, ResolvedSource source,
        Set<ModelPreviewAction> actions, JobSnapshot job) {
        var decision = temporaryPreview.assess(userId, new BimLwV2TemporaryPreviewPolicy.Source(
            source.projectId(), source.internalFileId(), source.internalRevisionId(), source.internalRevisionObjectId(),
            source.internalObjectVersionId(), source.checksum(), source.sizeBytes()), false);
        return decision == BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED ? null
            : temporaryDecisionResult(source, actions, job, decision);
    }

    private FileModelPreviewResult temporaryDecisionResult(ResolvedSource source, Set<ModelPreviewAction> actions,
        JobSnapshot job, BimLwV2TemporaryPreviewPolicy.Decision decision) {
        if (decision == BimLwV2TemporaryPreviewPolicy.Decision.FORBIDDEN) {
            throw new BusinessException("COLLABORATION_PERMISSION_DENIED", "当前账号无权提交此临时项目模型", HttpStatus.FORBIDDEN);
        }
        ModelPreviewState state = switch (decision) {
            case SOURCE_CHANGED -> ModelPreviewState.SOURCE_NOT_READY;
            case WORKER_UNAVAILABLE -> job == null ? ModelPreviewState.QUEUE_PAUSED : ModelPreviewState.WORKER_UNAVAILABLE;
            default -> ModelPreviewState.QUEUE_PAUSED;
        };
        return result(source, state, Set.of(ModelPreviewAction.VIEW_MODEL), job, null);
    }

    private FileModelPreviewResult unavailable(
        ResolvedSource source,
        Set<ModelPreviewAction> actions
    ) {
        if (source.kind() == SourceKind.ELIGIBLE) return null;
        return result(
            source,
            source.kind() == SourceKind.UNSUPPORTED
                ? ModelPreviewState.UNSUPPORTED
                : ModelPreviewState.SOURCE_NOT_READY,
            actions,
            null,
            null
        );
    }

    private FileModelPreviewResult result(
        ResolvedSource source,
        ModelPreviewState state,
        Set<ModelPreviewAction> actions,
        JobSnapshot job,
        BimLwDtos.ViewerLaunch launch
    ) {
        boolean active = state == ModelPreviewState.QUEUED
            || state == ModelPreviewState.WORKER_UNAVAILABLE
            || state == ModelPreviewState.RUNNING;
        boolean failed = state == ModelPreviewState.FAILED;
        String modelId = source.modelId();
        String revisionId = source.revisionId();
        String jobId = null;
        if (job != null) {
            modelId = codec.modelHandle(
                source.projectId(), job.modelId(), source.internalFileId(), job.revisionId()
            );
            revisionId = codec.modelRevisionHandle(
                source.projectId(), job.modelId(), job.revisionId()
            );
            jobId = codec.modelJobHandle(
                source.projectId(), job.jobId(), source.internalFileId(), job.revisionId()
            );
        }
        BimLwDtos.ViewerLaunch boundLaunch = launch == null ? null : new BimLwDtos.ViewerLaunch(
            launch.launchCode(),
            Long.toString(source.projectId()),
            modelId,
            revisionId,
            launch.artifactSetDigest(),
            launch.expiresAt(),
            launch.allowedActions()
        );
        Set<ModelPreviewAction> safeActions = actions;
        boolean temporary = isTemporary(source);
        if (temporary && actions.contains(ModelPreviewAction.RETRY_LIGHTWEIGHT)) {
            var copy = new java.util.HashSet<>(actions); copy.remove(ModelPreviewAction.RETRY_LIGHTWEIGHT); safeActions = Set.copyOf(copy);
        }
        return new FileModelPreviewResult(
            Long.toString(source.projectId()),
            source.fileId(),
            source.sourceRevisionId(),
            state,
            Set.copyOf(safeActions),
            modelId,
            revisionId,
            jobId,
            active ? POLL_AFTER_MS : null,
            active && job != null ? job.detailPhase() : null,
            active && job != null ? job.progressBasisPoints() : null,
            active && job != null ? job.completedUnits() : null,
            active && job != null ? job.totalUnits() : null,
            active && job != null ? job.loadedBytes() : null,
            active && job != null ? job.totalBytes() : null,
            active && job != null ? job.progressUpdatedAt() : null,
            active && job != null && job.detailPhase() != null
                ? PROGRESS_STALE_AFTER_MS : null,
            failed ? safeFailureCode(job) : null,
            failed ? (temporary ? "模型轻量化失败，当前暂不支持重试" : "模型轻量化失败，可在确认来源版本后重试") : null,
            boundLaunch
        );
    }

    private static String safeFailureCode(JobSnapshot job) {
        String code = job == null ? null : job.failureCode();
        return code != null && code.matches("[A-Z0-9_]{3,64}")
            ? code
            : "BIM_LW_PROCESSING_FAILED";
    }

    private static void requireAction(
        Set<ModelPreviewAction> actions,
        ModelPreviewAction action
    ) {
        if (actions == null || !actions.contains(action)) {
            throw new BusinessException(
                "COLLABORATION_PERMISSION_DENIED",
                "当前角色不允许执行该模型操作",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private void record(
        long userId,
        ResolvedSource source,
        String action,
        Long jobId
    ) {
        audit.record(
            source.projectId(),
            "collaboration",
            action,
            jobId == null ? "BIM_MODEL_REVISION" : "BIM_LW_JOB",
            jobId == null ? source.revisionId() : codec.modelJobHandle(
                source.projectId(), jobId, source.internalFileId(), source.internalRevisionId()
            ),
            userId,
            Map.of(
                "fileId", source.fileId(),
                "sourceRevisionId", source.sourceRevisionId(),
                "modelId", source.modelId() == null ? "UNBOUND" : source.modelId()
            )
        );
    }
}
