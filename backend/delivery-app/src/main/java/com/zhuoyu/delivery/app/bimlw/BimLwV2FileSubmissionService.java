package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.EventApplicationService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimLwV2IfcOnDemandNormalizationRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwV2PriorityRepository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BimLwV2FileSubmissionService {

    private final BimLwV2ExistingModelAdoptionService adoption;
    private final BimLwV2PublicationRepository jobs;
    private final EventApplicationService events;
    private final AuditLogApplicationService audit;
    private final BimLwV2SubmissionProperties properties;
    private final BimLwV2IfcOnDemandNormalizationRepository normalizer;
    private final BimLwV2PriorityRepository priorities;
    private BimLwV2TemporaryPreviewPolicy temporaryPreview;
    private BimLwMacManualRoute macRoute;

    @Autowired(required = false)
    public void setMacRoute(BimLwMacManualRoute macRoute) {
        this.macRoute = macRoute;
    }

    @Autowired
    public void setTemporaryPreview(BimLwV2TemporaryPreviewPolicy temporaryPreview) {
        this.temporaryPreview = temporaryPreview;
    }

    @Autowired
    public BimLwV2FileSubmissionService(
        BimLwV2ExistingModelAdoptionService adoption,
        BimLwV2PublicationRepository jobs,
        EventApplicationService events,
        AuditLogApplicationService audit,
        BimLwV2SubmissionProperties properties,
        BimLwV2IfcOnDemandNormalizationRepository normalizer,
        BimLwV2PriorityRepository priorities
    ) {
        this.adoption = adoption;
        this.jobs = jobs;
        this.events = events;
        this.audit = audit;
        this.properties = properties;
        this.normalizer = normalizer;
        this.priorities = priorities;
    }

    public BimLwV2FileSubmissionService(
        BimLwV2ExistingModelAdoptionService adoption,
        BimLwV2PublicationRepository jobs,
        EventApplicationService events,
        AuditLogApplicationService audit,
        BimLwV2SubmissionProperties properties,
        BimLwV2IfcOnDemandNormalizationRepository normalizer
    ) {
        this(adoption, jobs, events, audit, properties, normalizer, null);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SubmissionResult submit(Long userId, Long projectId, Long fileId) {
        requireOrdinaryProject(projectId);
        BimLwV2SubmissionProperties.SubmissionTarget target = properties.target();
        BimLwV2ExistingModelAdoptionService.AdoptedModel source =
            adoption.adopt(userId, projectId, fileId);
        return submitAdopted(
            userId, source, target, false, "MANUAL_HIGH", "MANUAL", "WEB"
        );
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SubmissionResult submitExact(
        Long userId,
        ExpectedSubmissionSource expected
    ) {
        return submitSelected(userId, expected, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public SubmissionResult submitQualifiedMacLegacy(Long userId, ExpectedSubmissionSource expected) {
        if (macRoute == null || !macRoute.assignedTo(expected.projectId())) {
            throw new IllegalStateException("A qualified legacy IFC requires its audited Mac route");
        }
        return submitExact(userId, expected, null, true);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SubmissionResult submitMacSuccessor(Long userId, ExpectedSubmissionSource expected, long previousJobId, Runnable lockPrevious) {
        return submitSelected(userId, expected, new MacPredecessor(previousJobId, lockPrevious));
    }

    private record MacPredecessor(long jobId, Runnable lockAndVerify) {
        MacPredecessor {
            if (jobId <= 0) throw new IllegalArgumentException("A previous Mac job is required");
            Objects.requireNonNull(lockAndVerify);
        }
    }

    private SubmissionResult submitSelected(Long userId, ExpectedSubmissionSource expected, MacPredecessor retryGuard) {
        if (macRoute != null && macRoute.assignedTo(expected.projectId())) {
            return jobs.inMacAdmissionTransaction(() -> submitExact(userId, expected, retryGuard, false));
        }
        return submitExact(userId, expected, retryGuard, false);
    }

    private SubmissionResult submitExact(Long userId, ExpectedSubmissionSource expected, MacPredecessor retryGuard, boolean qualifiedLegacy) {
        BimLwV2SubmissionProperties.SubmissionTarget target;
        BimLwV2ExistingModelAdoptionService.AdoptedModel source;
        boolean assignedMac = macRoute != null && macRoute.assignedTo(expected.projectId());
        if (assignedMac) {
            var route = BimLwV2ExistingModelAdoptionService.requireMacTarget(
                macRoute.assess(userId, expected.policySource(), false));
            source = adoption.adoptForMacPreview(userId, expected, route);
            target = new BimLwV2SubmissionProperties.SubmissionTarget(
                route.workerBuildId(), route.converterVersion(), route.configDigest());
        } else if (temporaryPreview != null && temporaryPreview.isTemporaryProject(expected.projectId())) {
            var pinned = expected.policySource();
            if (temporaryPreview.assess(userId, pinned, false) != BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED) {
                throw new com.zhuoyu.delivery.shared.exception.BusinessException(
                    "BIM_LW_QUEUE_PAUSED", "临时项目的模型预览准入尚未开放", HttpStatus.CONFLICT);
            }
            var scope = temporaryPreview.intakeScope().orElseThrow();
            target = new BimLwV2SubmissionProperties.SubmissionTarget(scope.workerBuildId(), scope.converterVersion(), scope.configDigest());
            source = adoption.adoptForTemporaryPreview(userId, pinned);
        } else {
            target = properties.target();
            source = adoption.adoptForPreview(userId, expected.projectId(), expected.fileId());
        }
        if (!expected.matches(source)) {
            throw new com.zhuoyu.delivery.shared.exception.BusinessException(
                "BIM_LW_SOURCE_CHANGED",
                "当前模型版本已变化，请刷新后重试",
                org.springframework.http.HttpStatus.CONFLICT
            );
        }
        return submitAdopted(
            userId, source, target, true, "MANUAL_HIGH", "MANUAL", "WEB", retryGuard, qualifiedLegacy
        );
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SubmissionResult submitAutomatic(
        Long serviceUserId,
        Long projectId,
        Long fileId
    ) {
        requireOrdinaryProject(projectId);
        BimLwV2SubmissionProperties.SubmissionTarget target = properties.target();
        BimLwV2ExistingModelAdoptionService.AdoptedModel source =
            adoption.adoptForAutomation(serviceUserId, projectId, fileId);
        return submitAdopted(
            serviceUserId, source, target, true,
            "AUTO_NORMAL", "AUTO", "SYSTEM"
        );
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SubmissionResult submitAutomaticExact(
        Long serviceUserId,
        ExpectedSubmissionSource expected
    ) {
        requireOrdinaryProject(expected.projectId());
        BimLwV2SubmissionProperties.SubmissionTarget target = properties.target();
        BimLwV2ExistingModelAdoptionService.AdoptedModel source =
            adoption.adoptForAutomation(
                serviceUserId, expected.projectId(), expected.fileId()
            );
        if (!expected.matches(source)) {
            throw new com.zhuoyu.delivery.shared.exception.BusinessException(
                "BIM_LW_SOURCE_CHANGED",
                "当前模型版本已变化，请刷新后重试",
                org.springframework.http.HttpStatus.CONFLICT
            );
        }
        return submitAdopted(
            serviceUserId, source, target, true,
            "AUTO_NORMAL", "AUTO", "SYSTEM"
        );
    }

    private SubmissionResult submitAdopted(
        Long userId,
        BimLwV2ExistingModelAdoptionService.AdoptedModel source,
        BimLwV2SubmissionProperties.SubmissionTarget target,
        boolean requireApprovedRollout,
        String priorityClass,
        String requestOrigin,
        String eventSource
    ) {
        return submitAdopted(userId, source, target, requireApprovedRollout, priorityClass, requestOrigin, eventSource, null, false);
    }

    private SubmissionResult submitAdopted(
        Long userId,
        BimLwV2ExistingModelAdoptionService.AdoptedModel source,
        BimLwV2SubmissionProperties.SubmissionTarget target,
        boolean requireApprovedRollout,
        String priorityClass,
        String requestOrigin,
        String eventSource, MacPredecessor retryGuard, boolean qualifiedLegacy
    ) {
        Runnable prepare = sourcePreparation(source);
        Runnable sourcePreparation = retryGuard == null ? prepare : () -> {
            prepare.run();
            retryGuard.lockAndVerify().run();
        };
        String schema = BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION;
        var command = new BimLwV2PublicationRepository.CreateJobCommand(
            jobKey(source, target, schema),
            source.projectId(),
            source.modelId(),
            source.fileId(),
            source.revisionId(),
            source.sourceRevisionObjectId(),
            source.sourceObjectVersionId(),
            "BIM_VIEW",
            schema,
            target.workerBuildId(),
            target.converterVersion(),
            target.configDigest(),
            source.sourceChecksum(),
            source.sourceSizeBytes(),
            source.sourceMimeType(),
            priorityClass,
            requestOrigin,
            "MANUAL".equals(requestOrigin) ? userId : null
        );
        long jobId;
        if (requireApprovedRollout) {
            boolean mac = macRoute != null && macRoute.assignedTo(source.projectId());
            String reason = retryGuard == null ? "Collaboration IFC preview requested under approved rollout"
                : "Selected file retry after Mac configuration change; previous job " + retryGuard.jobId();
            OptionalLong admitted = qualifiedLegacy
                ? jobs.createOrFindQualifiedLegacyMacJob(command, "user:" + userId, "Employee-selected verified legacy IFC")
                : mac ? jobs.createOrFindMacJob(command, sourcePreparation, "user:" + userId, reason)
                : jobs.createOrFindAdmittedJob(
                command,
                sourcePreparation,
                "user:" + userId,
                reason
            );
            if (admitted.isEmpty()) {
                throw new com.zhuoyu.delivery.shared.exception.BusinessException(
                    "BIM_LW_QUEUE_PAUSED",
                    "当前项目的轻量化队列尚未开放",
                    HttpStatus.CONFLICT
                );
            }
            jobId = admitted.getAsLong();
        } else {
            jobId = jobs.createOrFindJob(command, sourcePreparation);
        }
        if (priorities != null && "MANUAL".equals(requestOrigin)
            && (macRoute == null || !macRoute.assignedTo(source.projectId()))) {
            priorities.promotePending(
                jobId,
                userId,
                "submit-exact-" + source.sourceObjectVersionId(),
                "Explicit BIM-LW file submission"
            );
        }
        events.record(
            "MODEL",
            source.projectId(),
            "BIM_LW_JOB",
            String.valueOf(jobId),
            "model.lightweight.v2.requested",
            userId,
            eventSource,
            "模型已进入 BIM-LW V2 轻量化队列",
            "{\"fileId\":%d,\"modelId\":%d,\"revisionId\":%d}".formatted(
                source.fileId(), source.modelId(), source.revisionId())
        );
        audit.record(
            source.projectId(),
            "visualization-adapter",
            "AUTO".equals(requestOrigin)
                ? "bim-lw-v2.file.auto-submit"
                : "bim-lw-v2.file.submit",
            "BIM_LW_JOB",
            String.valueOf(jobId),
            userId,
            Map.of(
                "fileId", source.fileId(),
                "modelId", source.modelId(),
                "revisionId", source.revisionId(),
                "format", source.format(),
                "requestOrigin", requestOrigin
            )
        );
        return new SubmissionResult(
            jobId,
            source.projectId(),
            source.modelId(),
            source.fileId(),
            source.revisionId(),
            source.sourceObjectVersionId(),
            source.format(),
            source.versionLabel(),
            "PENDING"
        );
    }

    private void requireOrdinaryProject(Long projectId) {
        if (projectId != null && ((macRoute != null && macRoute.assignedTo(projectId))
            || (temporaryPreview != null && temporaryPreview.isTemporaryProject(projectId)))) {
            throw new com.zhuoyu.delivery.shared.exception.BusinessException(
                "BIM_LW_QUEUE_PAUSED", "临时项目模型仅允许通过固定版本预览准入", HttpStatus.CONFLICT);
        }
    }

    private Runnable sourcePreparation(
        BimLwV2ExistingModelAdoptionService.AdoptedModel source
    ) {
        if (!"IFC".equals(source.format())) {
            return () -> { };
        }
        var command = new BimLwV2IfcOnDemandNormalizationRepository.Command(
            source.projectId(), source.modelId(), source.fileId(),
            source.revisionId(), source.sourceRevisionObjectId(),
            source.sourceObjectVersionId(), source.sourceChecksum(),
            source.sourceSizeBytes()
        );
        return () -> normalizer.normalize(command);
    }

    private static String jobKey(
        BimLwV2ExistingModelAdoptionService.AdoptedModel source,
        BimLwV2SubmissionProperties.SubmissionTarget target,
        String schema
    ) {
        String canonical = String.join("|",
            "bim-lw-v2-submit-v1",
            String.valueOf(source.projectId()),
            String.valueOf(source.modelId()),
            String.valueOf(source.fileId()),
            String.valueOf(source.revisionId()),
            String.valueOf(source.sourceRevisionObjectId()),
            String.valueOf(source.sourceObjectVersionId()),
            source.sourceChecksum(),
            schema,
            target.workerBuildId(),
            target.converterVersion(),
            target.configDigest()
        );
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    public record SubmissionResult(
        long jobId,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceObjectVersionId,
        String format,
        String versionLabel,
        String status
    ) {
    }

    public record ExpectedSubmissionSource(
        long projectId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        String sourceChecksum,
        long sourceSizeBytes
    ) {
        public ExpectedSubmissionSource {
            if (projectId <= 0L || fileId <= 0L || revisionId <= 0L
                || sourceRevisionObjectId <= 0L || sourceObjectVersionId <= 0L
                || sourceSizeBytes <= 0L) {
                throw new IllegalArgumentException(
                    "BIM-LW expected source identity is invalid"
                );
            }
            sourceChecksum = Objects.requireNonNull(
                sourceChecksum, "sourceChecksum"
            ).toLowerCase(java.util.Locale.ROOT);
            if (!sourceChecksum.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException(
                    "BIM-LW expected source checksum is invalid"
                );
            }
        }

        BimLwV2TemporaryPreviewPolicy.Source policySource() {
            return new BimLwV2TemporaryPreviewPolicy.Source(projectId, fileId, revisionId,
                sourceRevisionObjectId, sourceObjectVersionId, sourceChecksum, sourceSizeBytes);
        }

        boolean matches(BimLwV2ExistingModelAdoptionService.AdoptedModel actual) {
            return actual.projectId() == projectId
                && actual.fileId() == fileId
                && actual.revisionId() == revisionId
                && actual.sourceRevisionObjectId() == sourceRevisionObjectId
                && actual.sourceObjectVersionId() == sourceObjectVersionId
                && actual.sourceSizeBytes() == sourceSizeBytes
                && actual.sourceChecksum().equals(sourceChecksum);
        }
    }
}
