package com.zhuoyu.delivery.integration.collaboration;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.app.bimlw.BimLwV2FilePreviewApplicationService;
import com.zhuoyu.delivery.app.bimlw.TemporaryModelPublicationOrchestrator;
import com.zhuoyu.delivery.app.bimlw.TemporaryModelPublicationScheduler;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelOverlayGateway;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.CreateTemporaryPublicationRequest;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetDisciplineRepository;
import com.zhuoyu.delivery.datasteward.stagedupload.TemporaryModelUploadPolicy;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.FileModelPreviewResult;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewState;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCode;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayPublicService;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayPublicService.ResolvedOverlayMemberInput;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.AlignmentDiagnostic;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.MemberAlignmentTransform;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.OverlayDetail;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.UpdateMemberAlignmentRequest;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwCosArtifactPublisher;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwLiveProgressTracker;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerStore;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class CollaborationModelOverlayGatewayAdapter implements CollaborationModelOverlayGateway {

    private static final Logger LOG = LoggerFactory.getLogger(CollaborationModelOverlayGatewayAdapter.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {
    };
    private static final Set<ModelPreviewAction> SUBMIT_ACTIONS = Set.of(
        ModelPreviewAction.VIEW_MODEL,
        ModelPreviewAction.SUBMIT_LIGHTWEIGHT,
        ModelPreviewAction.RETRY_LIGHTWEIGHT
    );
    private static final Set<String> TEMP_IN_PROGRESS_STAGES = Set.of(
        "QUEUED", "CONVERTING", "UPLOADING_COS", "VERIFYING_VIEWER"
    );
    private static final Set<String> BIM_JOB_IN_PROGRESS_STATUSES = Set.of(
        "PENDING", "QUEUED", "CLAIMED", "RUNNING"
    );

    private final NamedParameterJdbcTemplate jdbc;
    private final DataHubBimLwV2FilePreviewSourceResolver sourceResolver;
    private final AssetDisciplineRepository disciplines;
    private final TemporaryModelUploadPolicy temporaryProjects;
    private final BimLwV2ViewerStore viewerStore;
    private final BimOverlayPublicService overlayService;
    private final ObjectProvider<BimLwCosArtifactPublisher> cosPublisherProvider;
    private final ObjectProvider<PublicBimLwPreviewReviewService> reviewServiceProvider;
    private final UnifiedFileOpaqueCodec fileCodec;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<TemporaryModelPublicationOrchestrator> tempPublicationOrchestratorProvider;
    private final ObjectProvider<TemporaryModelPublicationScheduler> tempPublicationSchedulerProvider;
    private final ObjectProvider<BimLwV2FilePreviewApplicationService> filePreviewServiceProvider;
    private final ObjectProvider<BimLwLiveProgressTracker> progressTrackerProvider;

    @Autowired
    public CollaborationModelOverlayGatewayAdapter(
        NamedParameterJdbcTemplate jdbc,
        DataHubBimLwV2FilePreviewSourceResolver sourceResolver,
        AssetDisciplineRepository disciplines,
        TemporaryModelUploadPolicy temporaryProjects,
        BimLwV2ViewerStore viewerStore,
        BimOverlayPublicService overlayService,
        ObjectProvider<BimLwCosArtifactPublisher> cosPublisherProvider,
        ObjectProvider<PublicBimLwPreviewReviewService> reviewServiceProvider,
        UnifiedFileOpaqueCodec fileCodec,
        ObjectMapper objectMapper,
        ObjectProvider<TemporaryModelPublicationOrchestrator> tempPublicationOrchestratorProvider,
        ObjectProvider<TemporaryModelPublicationScheduler> tempPublicationSchedulerProvider,
        ObjectProvider<BimLwV2FilePreviewApplicationService> filePreviewServiceProvider,
        ObjectProvider<BimLwLiveProgressTracker> progressTrackerProvider
    ) {
        this.jdbc = jdbc;
        this.sourceResolver = sourceResolver;
        this.disciplines = disciplines;
        this.temporaryProjects = temporaryProjects;
        this.viewerStore = viewerStore;
        this.overlayService = overlayService;
        this.cosPublisherProvider = cosPublisherProvider;
        this.reviewServiceProvider = reviewServiceProvider;
        this.fileCodec = fileCodec;
        this.objectMapper = objectMapper;
        this.tempPublicationOrchestratorProvider = tempPublicationOrchestratorProvider;
        this.tempPublicationSchedulerProvider = tempPublicationSchedulerProvider;
        this.filePreviewServiceProvider = filePreviewServiceProvider;
        this.progressTrackerProvider = progressTrackerProvider;
    }

    @Override
    public List<OverlaySummaryDto> listOverlays(long projectId) {
        return overlayService.listOverlays(projectId).stream()
            .map(s -> new OverlaySummaryDto(
                s.overlayHandle(), s.projectId(), s.name(), s.storeyLabel(),
                s.workspaceMode(), s.status(), s.overallAlignmentMode(),
                s.memberCount(), s.disciplineNames(), s.viewerUrl(),
                s.expiryDays(), s.generateQr(), s.expiresAt(), s.expired(),
                s.createdAt(), s.updatedAt()
            )).toList();
    }

    @Override
    public List<OverlayCandidateDto> listCandidates(long projectId) {
        FileDirectoryIdentityMode identityMode = resolveIdentityMode(projectId);
        Map<String, String> disciplineNames = disciplineNameMap(projectId);
        boolean tempProject = isTemporaryProject(projectId);

        List<Map<String, Object>> fileRows = jdbc.queryForList("""
            SELECT f.id AS file_id,
                   f.asset_uuid,
                   f.original_name,
                   f.logical_path,
                   f.version_no,
                   f.size_bytes,
                   f.discipline,
                   f.storey_label,
                   f.current_revision_id,
                   f.updated_at,
                   r.version_label AS rev_version_label,
                   r.revision_no AS rev_no,
                   r.size_bytes AS rev_size_bytes
            FROM data_file_resources f
            LEFT JOIN data_file_revisions r
              ON r.project_id = f.project_id
             AND r.file_id = f.id
             AND r.id = f.current_revision_id
            WHERE f.project_id = :projectId
              AND f.deleted = 0
              AND f.delete_token = 0
              AND f.logical_quarantine_record_id IS NULL
              AND f.current_revision_id IS NOT NULL
              AND LOWER(f.original_name) LIKE '%.ifc'
              AND UPPER(COALESCE(f.process_status, 'ACTIVE')) NOT IN (
                  'ARCHIVED', 'QUARANTINED', 'DELETED',
                  'DELETE_REQUESTED', 'PENDING_DELETE'
              )
            ORDER BY f.updated_at DESC, f.id DESC
            LIMIT 200
            """, new MapSqlParameterSource("projectId", projectId));
        if (fileRows.isEmpty()) {
            return List.of();
        }

        List<Long> fileIds = fileRows.stream()
            .map(r -> ((Number) r.get("file_id")).longValue())
            .toList();
        Map<String, TempPubSnapshot> latestTempPubs = loadLatestTempPubsByFileRevision(projectId, fileIds);
        Map<String, FormalArtifactSnapshot> readyFormalArtifacts = loadReadyFormalArtifactsByFileRevision(projectId, fileIds);
        Map<String, BimJobSnapshot> latestBimJobs = loadLatestBimJobsByFileRevision(projectId, fileIds);
        BimLwLiveProgressTracker tracker = progressTrackerProvider == null ? null : progressTrackerProvider.getIfAvailable();

        List<OverlayCandidateDto> result = new ArrayList<>(fileRows.size());
        for (Map<String, Object> row : fileRows) {
            long fileId = ((Number) row.get("file_id")).longValue();
            long revisionId = ((Number) row.get("current_revision_id")).longValue();
            String assetUuid = stringValue(row.get("asset_uuid"));
            String fileHandle = fileCodec.fileHandle(assetUuid, identityMode);
            String name = stringValue(row.get("original_name"));
            String directoryPath = extractDirectoryLabel(stringValue(row.get("logical_path")));
            String versionLabel = resolveVersionLabel(row.get("rev_version_label"), row.get("rev_no"), row.get("version_no"));
            long sizeBytes = row.get("rev_size_bytes") instanceof Number n
                ? n.longValue()
                : (row.get("size_bytes") instanceof Number n2 ? n2.longValue() : 0L);
            String discCode = normalizeDiscipline(row.get("discipline"));
            String discName = discCode == null ? null : disciplineNames.getOrDefault(discCode, discCode);
            String storey = trimToNull(row.get("storey_label"));
            Instant updatedAt = toInstant(row.get("updated_at"));

            String key = fileId + ":" + revisionId;
            LightweightEvaluation eval = evaluateLightweightState(
                tempProject,
                latestTempPubs.get(key),
                readyFormalArtifacts.get(key),
                latestBimJobs.get(key),
                tracker
            );
            result.add(new OverlayCandidateDto(
                fileHandle,
                name,
                directoryPath,
                versionLabel,
                sizeBytes,
                discCode,
                discName,
                storey,
                eval.state(),
                eval.cosReady(),
                eval.progressPercent(),
                eval.stageMessage(),
                updatedAt
            ));
        }

        result.sort(Comparator
            .comparingInt((OverlayCandidateDto c) -> candidateSortWeight(c.lightweightState()))
            .thenComparing(OverlayCandidateDto::updatedAt, Comparator.nullsLast(Comparator.reverseOrder())));
        return List.copyOf(result);
    }

    @Override
    public List<OverlayJobDto> listOverlayJobs(long projectId) {
        try {
            advanceProjectOverlayJobs(projectId);
        } catch (Exception ex) {
            LOG.debug("OVERLAY_JOB_INLINE_ADVANCE_SKIPPED projectId={}: {}", projectId, ex.getMessage());
        }
        List<OverlayJobRow> rows = queryProjectActiveAndFailedJobs(projectId);
        if (rows.isEmpty()) {
            return List.of();
        }
        boolean tempProject = isTemporaryProject(projectId);
        Map<String, String> disciplineNames = disciplineNameMap(projectId);
        BimLwLiveProgressTracker tracker = progressTrackerProvider == null ? null : progressTrackerProvider.getIfAvailable();
        return rows.stream()
            .map(row -> toJobDto(row, tempProject, disciplineNames, tracker))
            .toList();
    }

    @Override
    public OverlayJobSubmissionDto submitOverlayJob(long userId, long projectId, CreateOverlayInput request) {
        List<String> uniqueIds = validateOverlaySelection(request);
        boolean tempProject = isTemporaryProject(projectId);
        int expiryDays = request.expiryDays() == null ? 14 : Math.max(1, Math.min(30, request.expiryDays()));
        boolean generateQr = request.generateQr() == null || request.generateQr();

        List<MemberCheck> checks = new ArrayList<>(uniqueIds.size());
        Set<Long> seenInternalIds = new LinkedHashSet<>();
        List<String> canonicalHandles = new ArrayList<>(uniqueIds.size());
        for (String handle : uniqueIds) {
            var resolved = sourceResolver.resolve(projectId, handle, true);
            if (!seenInternalIds.add(resolved.internalFileId())) {
                continue;
            }
            if (resolved.internalRevisionId() == null) {
                FileMeta meta = readFileMeta(projectId, resolved.internalFileId());
                String fileName = meta.originalName() != null ? meta.originalName() : ("model-" + resolved.internalFileId() + ".ifc");
                throw new BusinessException(
                    "OVERLAY_MODEL_NOT_READY",
                    "所选模型尚未完成上传或对象化：" + fileName,
                    HttpStatus.CONFLICT
                );
            }
            canonicalHandles.add(handle);
            boolean ready = isMemberReadyForOverlay(tempProject, projectId, resolved.internalFileId(), resolved.internalRevisionId());
            checks.add(new MemberCheck(handle, resolved.internalFileId(), resolved.internalRevisionId(), resolved.sourceRevisionId(), ready));
        }
        if (canonicalHandles.size() < 2) {
            throw new BusinessException(
                "OVERLAY_SELECTION_INVALID", "请至少选择 2 个不同的模型文件进行叠图", HttpStatus.BAD_REQUEST
            );
        }

        boolean allReady = checks.stream().allMatch(MemberCheck::ready);
        if (allReady) {
            OverlayDetailDto created = createOverlay(userId, projectId, new CreateOverlayInput(
                request.name(), request.storeyLabel(), canonicalHandles,
                request.referenceFileId(), expiryDays, generateQr
            ));
            return new OverlayJobSubmissionDto("IMMEDIATE", created, null);
        }

        int submittedCount = triggerLightweightForMissingMembers(userId, projectId, tempProject, expiryDays, generateQr, checks);
        int readyCount = (int) checks.stream().filter(MemberCheck::ready).count();
        int initialProgress = computeAggregateProgress(checks.size(), readyCount, 0);
        String safeName = (request.name() == null || request.name().isBlank())
            ? canonicalHandles.size() + " 专业叠图"
            : request.name().trim().substring(0, Math.min(256, request.name().trim().length()));
        String safeStorey = trimToNull(request.storeyLabel());
        String workspaceMode = tempProject ? "TEMPORARY" : "FORMAL";
        String jobHandle = newJobHandle();
        String stageMessage = submittedCount > 0
            ? String.format("已自动为 %d 个待轻量化模型排队（%d/%d 就绪），完成后将自动生成叠图链接…",
                submittedCount, readyCount, checks.size())
            : String.format("等待轻量化完成（%d/%d 就绪），完成后将自动生成叠图链接…",
                readyCount, checks.size());

        jdbc.update("""
            INSERT INTO visualization_model_overlay_jobs (
                job_handle, project_id, name, storey_label, workspace_mode, status,
                file_handles_json, reference_file_handle, expiry_days, generate_qr,
                total_member_count, ready_member_count, progress_percent, stage_message,
                created_by, updated_by
            ) VALUES (
                :jobHandle, :projectId, :name, :storeyLabel, :workspaceMode, 'PREPARING',
                :fileHandlesJson, :referenceFileHandle, :expiryDays, :generateQr,
                :totalCount, :readyCount, :progressPercent, :stageMessage,
                :userId, :userId
            )
            """, new MapSqlParameterSource()
            .addValue("jobHandle", jobHandle)
            .addValue("projectId", projectId)
            .addValue("name", safeName)
            .addValue("storeyLabel", safeStorey)
            .addValue("workspaceMode", workspaceMode)
            .addValue("fileHandlesJson", writeHandlesJson(canonicalHandles))
            .addValue("referenceFileHandle", trimToNull(request.referenceFileId()))
            .addValue("expiryDays", expiryDays)
            .addValue("generateQr", generateQr ? 1 : 0)
            .addValue("totalCount", canonicalHandles.size())
            .addValue("readyCount", readyCount)
            .addValue("progressPercent", initialProgress)
            .addValue("stageMessage", stageMessage)
            .addValue("userId", userId));

        OverlayJobRow row = findJobByHandle(projectId, jobHandle)
            .orElseThrow(() -> new BusinessException("OVERLAY_JOB_NOT_FOUND", "叠图编排任务创建失败", HttpStatus.INTERNAL_SERVER_ERROR));
        BimLwLiveProgressTracker tracker = progressTrackerProvider == null ? null : progressTrackerProvider.getIfAvailable();
        return new OverlayJobSubmissionDto(
            "QUEUED",
            null,
            toJobDto(row, tempProject, disciplineNameMap(projectId), tracker)
        );
    }

    @Override
    public OverlayJobDto retryOverlayJob(long userId, long projectId, String jobHandle) {
        OverlayJobRow row = findJobByHandle(projectId, jobHandle)
            .orElseThrow(() -> new BusinessException("OVERLAY_JOB_NOT_FOUND", "未找到对应的叠图编排任务", HttpStatus.NOT_FOUND));
        if ("COMPLETED".equals(row.status()) || "CANCELLED".equals(row.status())) {
            throw new BusinessException("OVERLAY_JOB_STATE_INVALID", "当前编排任务已完成或已取消，无需重试", HttpStatus.CONFLICT);
        }
        List<String> handles = readHandlesJson(row.fileHandlesJson());
        boolean tempProject = isTemporaryProject(projectId);
        List<MemberCheck> checks = new ArrayList<>(handles.size());
        for (String handle : handles) {
            var resolved = sourceResolver.resolve(projectId, handle, true);
            if (resolved.internalRevisionId() == null) {
                throw new BusinessException("OVERLAY_MODEL_NOT_READY", "存在尚未就绪的源模型文件，无法重试", HttpStatus.CONFLICT);
            }
            boolean ready = isMemberReadyForOverlay(tempProject, projectId, resolved.internalFileId(), resolved.internalRevisionId());
            checks.add(new MemberCheck(handle, resolved.internalFileId(), resolved.internalRevisionId(), resolved.sourceRevisionId(), ready));
        }
        triggerLightweightForMissingMembers(userId, projectId, tempProject, row.expiryDays(), row.generateQr(), checks);
        int readyCount = (int) checks.stream().filter(MemberCheck::ready).count();
        jdbc.update("""
            UPDATE visualization_model_overlay_jobs
            SET status = 'PREPARING',
                ready_member_count = :readyCount,
                progress_percent = :progress,
                stage_message = :stageMessage,
                failure_code = NULL,
                failure_message = NULL,
                updated_by = :userId
            WHERE id = :id AND project_id = :projectId
            """, new MapSqlParameterSource()
            .addValue("readyCount", readyCount)
            .addValue("progress", computeAggregateProgress(checks.size(), readyCount, 0))
            .addValue("stageMessage", String.format("已重新触发缺失模型轻量化（%d/%d 就绪）…", readyCount, checks.size()))
            .addValue("userId", userId)
            .addValue("id", row.id())
            .addValue("projectId", projectId));
        advanceProjectOverlayJobs(projectId);
        OverlayJobRow updated = findJobByHandle(projectId, jobHandle).orElse(row);
        BimLwLiveProgressTracker tracker = progressTrackerProvider == null ? null : progressTrackerProvider.getIfAvailable();
        return toJobDto(updated, tempProject, disciplineNameMap(projectId), tracker);
    }

    @Override
    public void cancelOverlayJob(long userId, long projectId, String jobHandle) {
        int updated = jdbc.update("""
            UPDATE visualization_model_overlay_jobs
            SET status = 'CANCELLED',
                updated_by = :userId
            WHERE project_id = :projectId
              AND job_handle = :jobHandle
              AND status IN ('PREPARING', 'FAILED')
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("projectId", projectId)
            .addValue("jobHandle", jobHandle));
        if (updated == 0) {
            throw new BusinessException("OVERLAY_JOB_NOT_FOUND", "未找到可取消的叠图编排任务", HttpStatus.NOT_FOUND);
        }
    }

    public void advancePendingOverlayJobs() {
        List<OverlayJobRow> pending = queryAllPreparingJobs(20);
        for (OverlayJobRow job : pending) {
            advanceJobRowSafely(job);
        }
    }

    public void advanceProjectOverlayJobs(long projectId) {
        List<OverlayJobRow> pending = queryProjectPreparingJobs(projectId);
        for (OverlayJobRow job : pending) {
            advanceJobRowSafely(job);
        }
    }

    private void advanceJobRowSafely(OverlayJobRow job) {
        try {
            advanceJobRow(job);
        } catch (Exception ex) {
            LOG.warn("OVERLAY_JOB_ADVANCE_ERROR jobHandle={} projectId={}: {}",
                job.jobHandle(), job.projectId(), ex.getMessage());
        }
    }

    private void advanceJobRow(OverlayJobRow job) {
        List<String> handles = readHandlesJson(job.fileHandlesJson());
        if (handles.size() < 2) {
            markJobFailed(job.id(), "OVERLAY_SELECTION_INVALID", "编排任务成员模型数量不足 2 个");
            return;
        }
        boolean tempProject = "TEMPORARY".equalsIgnoreCase(job.workspaceMode()) || isTemporaryProject(job.projectId());
        BimLwLiveProgressTracker tracker = progressTrackerProvider == null ? null : progressTrackerProvider.getIfAvailable();
        Map<String, String> disciplineNames = disciplineNameMap(job.projectId());

        int readyCount = 0;
        int totalProgressSum = 0;
        String failedMemberName = null;
        String failedReason = null;
        int notStartedCount = 0;

        for (String handle : handles) {
            MemberProgressSnapshot snap = inspectMemberProgress(job.projectId(), handle, tempProject, disciplineNames, tracker);
            if ("MISSING".equals(snap.state())) {
                markJobFailed(job.id(), "OVERLAY_MEMBER_MISSING", "源模型文件已删除或不可访问，无法完成叠图");
                return;
            }
            if ("READY".equals(snap.state())) {
                readyCount += 1;
                totalProgressSum += 100;
            } else if ("FAILED".equals(snap.state())) {
                if (failedMemberName == null) {
                    failedMemberName = snap.name();
                    failedReason = snap.stageMessage();
                }
            } else {
                totalProgressSum += Math.max(0, Math.min(95, snap.progressPercent()));
                if ("NOT_LIGHTWEIGHTED".equals(snap.state())) {
                    notStartedCount += 1;
                }
            }
        }

        if (failedMemberName != null) {
            String msg = "模型「" + failedMemberName + "」轻量化失败"
                + (failedReason != null && !failedReason.isBlank() ? "：" + failedReason : "，请点击重试");
            markJobFailed(job.id(), "OVERLAY_MEMBER_LIGHTWEIGHT_FAILED", truncate(msg, 500));
            return;
        }

        if (readyCount == handles.size()) {
            // Atomically claim FINALIZING so concurrent scheduler & HTTP polling never create duplicate overlays.
            int claimed = jdbc.update("""
                UPDATE visualization_model_overlay_jobs
                SET status = 'FINALIZING',
                    ready_member_count = :total,
                    progress_percent = 98,
                    stage_message = '所有模型轻量化已就绪，正在计算对齐并生成叠图链接…'
                WHERE id = :id AND status = 'PREPARING'
                """, new MapSqlParameterSource()
                .addValue("total", handles.size())
                .addValue("id", job.id()));
            if (claimed == 0) {
                return;
            }
            try {
                OverlayDetailDto created = createOverlay(
                    job.createdBy(),
                    job.projectId(),
                    new CreateOverlayInput(
                        job.name(),
                        job.storeyLabel(),
                        handles,
                        job.referenceFileHandle(),
                        job.expiryDays(),
                        job.generateQr()
                    )
                );
                jdbc.update("""
                    UPDATE visualization_model_overlay_jobs
                    SET status = 'COMPLETED',
                        overlay_handle = :overlayHandle,
                        ready_member_count = :total,
                        progress_percent = 100,
                        stage_message = '多专业叠图已自动生成，可直接打开预览'
                    WHERE id = :id
                    """, new MapSqlParameterSource()
                    .addValue("overlayHandle", created.overlayHandle())
                    .addValue("total", handles.size())
                    .addValue("id", job.id()));
            } catch (Exception ex) {
                String reason = ex.getMessage() == null || ex.getMessage().isBlank()
                    ? "自动生成叠图链接失败，请点击重试"
                    : ex.getMessage();
                markJobFailed(job.id(), "OVERLAY_FINALIZE_FAILED", truncate(reason, 500));
            }
            return;
        }

        int pct = Math.min(95, Math.max(2, Math.round(totalProgressSum / (float) handles.size())));
        String stageMsg = notStartedCount > 0
            ? String.format("正在等待轻量化队列处理（%d/%d 个模型已就绪）…", readyCount, handles.size())
            : String.format("正在自动轻量化缺失模型（%d/%d 个已就绪，总进度 %d%%）…", readyCount, handles.size(), pct);
        jdbc.update("""
            UPDATE visualization_model_overlay_jobs
            SET ready_member_count = :readyCount,
                progress_percent = :progress,
                stage_message = :stageMessage
            WHERE id = :id AND status = 'PREPARING'
            """, new MapSqlParameterSource()
            .addValue("readyCount", readyCount)
            .addValue("progress", pct)
            .addValue("stageMessage", stageMsg)
            .addValue("id", job.id()));
    }

    @Override
    public OverlayDetailDto getOverlay(long projectId, String overlayHandle) {
        return toDetailDto(overlayService.getOverlay(projectId, overlayHandle));
    }

    @Override
    public OverlayDetailDto createOverlay(long userId, long projectId, CreateOverlayInput request) {
        List<String> uniqueIds = validateOverlaySelection(request);
        Map<String, String> disciplineNames = disciplineNameMap(projectId);
        List<ResolvedOverlayMemberInput> resolvedMembers = new ArrayList<>();
        Set<Long> seenFiles = new LinkedHashSet<>();
        BimLwCosArtifactPublisher cosPublisher = cosPublisherProvider.getIfAvailable();

        for (String fileHandle : uniqueIds) {
            var resolved = sourceResolver.resolve(projectId, fileHandle, true);
            long internalFileId = resolved.internalFileId();
            if (!seenFiles.add(internalFileId)) {
                continue;
            }
            Long revisionId = resolved.internalRevisionId();
            FileMeta meta = readFileMeta(projectId, internalFileId);
            String fileName = meta.originalName() != null ? meta.originalName() : ("model-" + internalFileId + ".ifc");
            if (revisionId == null) {
                throw new BusinessException(
                    "OVERLAY_MODEL_NOT_READY",
                    "所选模型尚未完成上传或对象化：" + fileName,
                    HttpStatus.CONFLICT
                );
            }
            ReadyArtifactBinding binding = findReadyArtifactBinding(projectId, internalFileId, revisionId)
                .orElseThrow(() -> new BusinessException(
                    "OVERLAY_MODEL_NOT_READY",
                    "所选 IFC 模型尚未完成轻量化，请先完成轻量化后再叠图：" + fileName,
                    HttpStatus.CONFLICT
                ));
            // Ensure COS artifacts exist for BOTH temporary & formal models (zero duplicate conversion).
            ensureArtifactsOnCos(cosPublisher, projectId, binding.artifactSetId(), binding.artifactSetDigest());

            String discCode = meta.disciplineCode();
            String discName = discCode == null ? "项目模型" : disciplineNames.getOrDefault(discCode, discCode);
            String displayName = stripExtension(fileName);
            resolvedMembers.add(new ResolvedOverlayMemberInput(
                fileHandle,
                internalFileId,
                binding.revisionId(),
                binding.modelId(),
                binding.artifactSetId(),
                binding.artifactSetDigest(),
                displayName,
                discCode,
                discName,
                fileName
            ));
        }
        String workspaceMode = isTemporaryProject(projectId) ? "TEMPORARY" : "FORMAL";
        int expiryDays = request.expiryDays() == null ? 14 : request.expiryDays();
        boolean generateQr = request.generateQr() == null || request.generateQr();
        OverlayDetail created = overlayService.createOverlay(
            userId,
            projectId,
            request.name(),
            request.storeyLabel(),
            workspaceMode,
            expiryDays,
            generateQr,
            resolvedMembers,
            request.referenceFileId()
        );
        return toDetailDto(created);
    }

    @Override
    public OverlayDetailDto extendOverlay(
        long userId,
        long projectId,
        String overlayHandle,
        ExtendOverlayInput request
    ) {
        int days = (request == null || request.expiryDays() == null) ? 14 : request.expiryDays();
        Boolean qr = request == null ? null : request.generateQr();
        return toDetailDto(overlayService.extendOverlay(userId, projectId, overlayHandle, days, qr));
    }

    @Override
    public void archiveOverlay(long userId, long projectId, String overlayHandle) {
        overlayService.archiveOverlay(userId, projectId, overlayHandle);
    }

    @Override
    public OverlayMemberDto saveMemberAlignment(
        long userId,
        long projectId,
        String overlayHandle,
        String memberKey,
        UpdateMemberAlignmentInput request
    ) {
        String userLabel = lookupUserLabel(userId);
        return toMemberDto(overlayService.saveAlignmentFromCollab(
            userId,
            userLabel,
            projectId,
            overlayHandle,
            memberKey,
            new UpdateMemberAlignmentRequest(
                request.dx(), request.dy(), request.dz(), request.yawDeg(),
                request.pivot(), request.method(), request.resetToAuto()
            )
        ));
    }

    @Override
    public ReviewHandoffDto issueReviewHandoff(long userId, long projectId) {
        PublicBimLwPreviewReviewService reviewService = reviewServiceProvider.getIfAvailable();
        if (reviewService == null) {
            throw new BusinessException(
                "PUBLIC_PREVIEW_DISABLED", "公开预览评审服务未启用", HttpStatus.SERVICE_UNAVAILABLE
            );
        }
        var issued = reviewService.issueCollabHandoff(userId, projectId);
        return new ReviewHandoffDto(issued.handoffToken(), issued.expiresInSeconds());
    }

    private int triggerLightweightForMissingMembers(
        long userId,
        long projectId,
        boolean tempProject,
        int expiryDays,
        boolean generateQr,
        List<MemberCheck> checks
    ) {
        int submitted = 0;
        if (tempProject) {
            TemporaryModelPublicationOrchestrator orchestrator = tempPublicationOrchestratorProvider == null
                ? null : tempPublicationOrchestratorProvider.getIfAvailable();
            if (orchestrator == null) {
                throw new BusinessException(
                    "TEMP_PUBLISH_UNAVAILABLE", "临时项目轻量化服务未启用，无法自动编排叠图", HttpStatus.SERVICE_UNAVAILABLE
                );
            }
            for (MemberCheck check : checks) {
                if (check.ready()) {
                    continue;
                }
                orchestrator.submit(
                    userId,
                    projectId,
                    new CreateTemporaryPublicationRequest(
                        check.fileHandle(),
                        check.sourceRevisionId(),
                        expiryDays,
                        generateQr
                    )
                );
                submitted += 1;
            }
            TemporaryModelPublicationScheduler scheduler = tempPublicationSchedulerProvider == null
                ? null : tempPublicationSchedulerProvider.getIfAvailable();
            if (scheduler != null && submitted > 0) {
                scheduler.triggerNow();
            }
            return submitted;
        }

        BimLwV2FilePreviewApplicationService previewService = filePreviewServiceProvider == null
            ? null : filePreviewServiceProvider.getIfAvailable();
        if (previewService == null) {
            throw new BusinessException(
                "BIM_LW_SERVICE_UNAVAILABLE", "模型轻量化服务未启用，无法自动编排叠图", HttpStatus.SERVICE_UNAVAILABLE
            );
        }
        for (MemberCheck check : checks) {
            if (check.ready()) {
                continue;
            }
            FileModelPreviewResult res = previewService.open(
                userId, projectId, check.fileHandle(), SUBMIT_ACTIONS, check.sourceRevisionId()
            );
            if (res.state() == ModelPreviewState.FAILED
                && res.allowedActions().contains(ModelPreviewAction.RETRY_LIGHTWEIGHT)) {
                previewService.retry(
                    userId, projectId, check.fileHandle(), SUBMIT_ACTIONS, check.sourceRevisionId()
                );
            }
            submitted += 1;
        }
        return submitted;
    }

    private boolean isMemberReadyForOverlay(boolean tempProject, long projectId, long fileId, long revisionId) {
        if (tempProject) {
            // For temporary workspaces, wait until publication is PUBLISHED (or EXPIRED with intact artifacts)
            // so we don't race an active UPLOADING_COS / VERIFYING_VIEWER publication.
            List<Map<String, Object>> latest = jdbc.queryForList("""
                SELECT stage, artifact_set_id, artifact_set_digest
                FROM visualization_temp_model_publications
                WHERE project_id = :projectId
                  AND file_id = :fileId
                  AND revision_id = :revisionId
                ORDER BY id DESC
                LIMIT 1
                """, new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("fileId", fileId)
                .addValue("revisionId", revisionId));
            if (!latest.isEmpty()) {
                Map<String, Object> row = latest.getFirst();
                String stage = stringValue(row.get("stage")).toUpperCase(Locale.ROOT);
                if (TEMP_IN_PROGRESS_STAGES.contains(stage)) {
                    return false;
                }
                if (("PUBLISHED".equals(stage) || "EXPIRED".equals(stage))
                    && row.get("artifact_set_id") instanceof Number artId
                    && row.get("artifact_set_digest") != null
                    && !viewerStore.listArtifacts(artId.longValue()).isEmpty()) {
                    return true;
                }
            }
        }
        return findFormalReadyArtifactBinding(projectId, fileId, revisionId).isPresent();
    }

    private MemberProgressSnapshot inspectMemberProgress(
        long projectId,
        String fileHandle,
        boolean tempProject,
        Map<String, String> disciplineNames,
        BimLwLiveProgressTracker tracker
    ) {
        DataHubBimLwV2FilePreviewSourceResolver.ResolvedSource resolved;
        try {
            resolved = sourceResolver.resolve(projectId, fileHandle, true);
        } catch (BusinessException ex) {
            return new MemberProgressSnapshot(fileHandle, "已删除模型", null, null, "MISSING", 0, "源文件已删除");
        }
        long fileId = resolved.internalFileId();
        Long revisionId = resolved.internalRevisionId();
        FileMeta meta = readFileMeta(projectId, fileId);
        String name = meta.originalName() != null ? meta.originalName() : ("model-" + fileId + ".ifc");
        String discCode = meta.disciplineCode();
        String discName = discCode == null ? null : disciplineNames.getOrDefault(discCode, discCode);
        if (revisionId == null) {
            return new MemberProgressSnapshot(fileHandle, name, discCode, discName, "MISSING", 0, "源文件版本缺失");
        }
        String key = fileId + ":" + revisionId;
        List<Long> single = List.of(fileId);
        TempPubSnapshot pub = loadLatestTempPubsByFileRevision(projectId, single).get(key);
        FormalArtifactSnapshot formal = loadReadyFormalArtifactsByFileRevision(projectId, single).get(key);
        BimJobSnapshot job = loadLatestBimJobsByFileRevision(projectId, single).get(key);
        LightweightEvaluation eval = evaluateLightweightState(tempProject, pub, formal, job, tracker);
        return new MemberProgressSnapshot(
            fileHandle, name, discCode, discName, eval.state(), eval.progressPercent(), eval.stageMessage()
        );
    }

    private LightweightEvaluation evaluateLightweightState(
        boolean tempProject,
        TempPubSnapshot pub,
        FormalArtifactSnapshot formal,
        BimJobSnapshot job,
        BimLwLiveProgressTracker tracker
    ) {
        if (pub != null) {
            String stage = pub.stage().toUpperCase(Locale.ROOT);
            if (("PUBLISHED".equals(stage) || "EXPIRED".equals(stage)) && pub.artifactSetId() != null) {
                return new LightweightEvaluation("READY", pub.cosReady(), 100, pub.cosReady() ? "COS 就绪" : "轻量化已就绪");
            }
            if (TEMP_IN_PROGRESS_STAGES.contains(stage)) {
                int pct = defaultTempStagePercent(stage);
                String msg = pub.stageMessage() != null && !pub.stageMessage().isBlank()
                    ? pub.stageMessage() : defaultTempStageMessage(stage);
                if (tracker != null) {
                    var pubSnap = tracker.getPublicationProgress(pub.publicationHandle());
                    if (pubSnap.isPresent()) {
                        pct = pubSnap.get().percent();
                        msg = pubSnap.get().message();
                    } else if (pub.bimLwJobId() != null) {
                        var jobSnap = tracker.getJobProgress(pub.bimLwJobId());
                        if (jobSnap.isPresent()) {
                            pct = jobSnap.get().percent();
                            msg = jobSnap.get().message();
                        }
                    }
                }
                return new LightweightEvaluation("IN_PROGRESS", false, pct, msg);
            }
            if ("FAILED".equals(stage) && formal == null) {
                String msg = pub.stageMessage() != null && !pub.stageMessage().isBlank()
                    ? pub.stageMessage() : "上次轻量化失败（勾选后将自动重试）";
                return new LightweightEvaluation("FAILED", false, 0, msg);
            }
        }
        if (formal != null) {
            return new LightweightEvaluation("READY", !tempProject, 100, "轻量化已就绪");
        }
        if (job != null) {
            String st = job.status().toUpperCase(Locale.ROOT);
            if (BIM_JOB_IN_PROGRESS_STATUSES.contains(st)) {
                int pct = "RUNNING".equals(st) || "CLAIMED".equals(st) ? 20 : 5;
                String msg = "RUNNING".equals(st) || "CLAIMED".equals(st) ? "正在执行本机轻量化转换…" : "已加入轻量化队列…";
                if (tracker != null) {
                    var jobSnap = tracker.getJobProgress(job.jobId());
                    if (jobSnap.isPresent()) {
                        pct = jobSnap.get().percent();
                        msg = jobSnap.get().message();
                    }
                }
                return new LightweightEvaluation("IN_PROGRESS", false, pct, msg);
            }
            if ("FAILED".equals(st)) {
                return new LightweightEvaluation("FAILED", false, 0, "上次轻量化失败（勾选后将自动重试）");
            }
        }
        return new LightweightEvaluation("NOT_LIGHTWEIGHTED", false, 0, "待轻量化（勾选后将自动转换）");
    }

    private Map<String, TempPubSnapshot> loadLatestTempPubsByFileRevision(long projectId, List<Long> fileIds) {
        if (fileIds.isEmpty()) {
            return Map.of();
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT id, publication_handle, file_id, revision_id, bim_lw_job_id,
                   artifact_set_id, artifact_set_digest, stage, stage_message,
                   cos_uploaded_at, cos_cleaned_at
            FROM visualization_temp_model_publications
            WHERE project_id = :projectId
              AND file_id IN (:fileIds)
            ORDER BY id DESC
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileIds", fileIds));
        Map<String, TempPubSnapshot> map = new HashMap<>();
        for (Map<String, Object> row : rows) {
            long fid = ((Number) row.get("file_id")).longValue();
            long rid = ((Number) row.get("revision_id")).longValue();
            String key = fid + ":" + rid;
            map.putIfAbsent(key, new TempPubSnapshot(
                stringValue(row.get("publication_handle")),
                row.get("bim_lw_job_id") instanceof Number n ? n.longValue() : null,
                row.get("artifact_set_id") instanceof Number n ? n.longValue() : null,
                stringValue(row.get("stage")),
                trimToNull(row.get("stage_message")),
                row.get("cos_uploaded_at") != null && row.get("cos_cleaned_at") == null
            ));
        }
        return map;
    }

    private Map<String, FormalArtifactSnapshot> loadReadyFormalArtifactsByFileRevision(long projectId, List<Long> fileIds) {
        if (fileIds.isEmpty()) {
            return Map.of();
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT m.model_file_id AS file_id,
                   s.revision_id,
                   m.id AS model_id,
                   s.id AS artifact_set_id,
                   s.artifact_set_digest
            FROM data_model_integrations m
            JOIN visualization_bim_lw_artifact_sets s
              ON s.project_id = m.project_id
             AND s.model_id = m.id
             AND s.status = 'READY'
            WHERE m.project_id = :projectId
              AND m.model_file_id IN (:fileIds)
              AND m.deleted = 0
              AND m.delete_token = 0
            ORDER BY s.id DESC
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileIds", fileIds));
        Map<String, FormalArtifactSnapshot> map = new HashMap<>();
        for (Map<String, Object> row : rows) {
            long fid = ((Number) row.get("file_id")).longValue();
            long rid = ((Number) row.get("revision_id")).longValue();
            String key = fid + ":" + rid;
            map.putIfAbsent(key, new FormalArtifactSnapshot(
                ((Number) row.get("model_id")).longValue(),
                ((Number) row.get("artifact_set_id")).longValue(),
                stringValue(row.get("artifact_set_digest"))
            ));
        }
        return map;
    }

    private Map<String, BimJobSnapshot> loadLatestBimJobsByFileRevision(long projectId, List<Long> fileIds) {
        if (fileIds.isEmpty()) {
            return Map.of();
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT id, file_id, revision_id, status
            FROM visualization_bim_lw_jobs
            WHERE project_id = :projectId
              AND file_id IN (:fileIds)
            ORDER BY id DESC
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileIds", fileIds));
        Map<String, BimJobSnapshot> map = new HashMap<>();
        for (Map<String, Object> row : rows) {
            long fid = ((Number) row.get("file_id")).longValue();
            long rid = ((Number) row.get("revision_id")).longValue();
            String key = fid + ":" + rid;
            map.putIfAbsent(key, new BimJobSnapshot(
                ((Number) row.get("id")).longValue(),
                stringValue(row.get("status"))
            ));
        }
        return map;
    }

    private OverlayJobDto toJobDto(
        OverlayJobRow row,
        boolean tempProject,
        Map<String, String> disciplineNames,
        BimLwLiveProgressTracker tracker
    ) {
        List<String> handles = readHandlesJson(row.fileHandlesJson());
        List<OverlayJobMemberStatusDto> members = new ArrayList<>(handles.size());
        for (String handle : handles) {
            MemberProgressSnapshot snap = inspectMemberProgress(row.projectId(), handle, tempProject, disciplineNames, tracker);
            members.add(new OverlayJobMemberStatusDto(
                snap.fileId(),
                snap.name(),
                snap.disciplineCode(),
                snap.disciplineName(),
                snap.state(),
                snap.progressPercent(),
                snap.stageMessage()
            ));
        }
        return new OverlayJobDto(
            row.jobHandle(),
            String.valueOf(row.projectId()),
            row.name(),
            row.storeyLabel(),
            row.workspaceMode(),
            row.status(),
            row.totalMemberCount(),
            row.readyMemberCount(),
            row.progressPercent(),
            row.stageMessage(),
            row.failureCode(),
            row.failureMessage(),
            row.overlayHandle(),
            List.copyOf(members),
            row.createdAt(),
            row.updatedAt()
        );
    }

    private void markJobFailed(long jobId, String code, String message) {
        jdbc.update("""
            UPDATE visualization_model_overlay_jobs
            SET status = 'FAILED',
                failure_code = :code,
                failure_message = :message,
                stage_message = :message
            WHERE id = :id AND status IN ('PREPARING', 'FINALIZING')
            """, new MapSqlParameterSource()
            .addValue("code", code)
            .addValue("message", message)
            .addValue("id", jobId));
    }

    private Optional<OverlayJobRow> findJobByHandle(long projectId, String jobHandle) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT * FROM visualization_model_overlay_jobs
            WHERE project_id = :projectId AND job_handle = :jobHandle
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("jobHandle", jobHandle));
        return rows.isEmpty() ? Optional.empty() : Optional.of(mapJobRow(rows.getFirst()));
    }

    private List<OverlayJobRow> queryProjectActiveAndFailedJobs(long projectId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT * FROM visualization_model_overlay_jobs
            WHERE project_id = :projectId
              AND status IN ('PREPARING', 'FINALIZING', 'FAILED')
            ORDER BY updated_at DESC, id DESC
            LIMIT 50
            """, new MapSqlParameterSource("projectId", projectId));
        return rows.stream().map(CollaborationModelOverlayGatewayAdapter::mapJobRow).toList();
    }

    private List<OverlayJobRow> queryProjectPreparingJobs(long projectId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT * FROM visualization_model_overlay_jobs
            WHERE project_id = :projectId
              AND status = 'PREPARING'
            ORDER BY created_at ASC, id ASC
            LIMIT 20
            """, new MapSqlParameterSource("projectId", projectId));
        return rows.stream().map(CollaborationModelOverlayGatewayAdapter::mapJobRow).toList();
    }

    private List<OverlayJobRow> queryAllPreparingJobs(int limit) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT * FROM visualization_model_overlay_jobs
            WHERE status = 'PREPARING'
            ORDER BY updated_at ASC, id ASC
            LIMIT :limit
            """, new MapSqlParameterSource("limit", limit));
        return rows.stream().map(CollaborationModelOverlayGatewayAdapter::mapJobRow).toList();
    }

    private static OverlayJobRow mapJobRow(Map<String, Object> r) {
        return new OverlayJobRow(
            ((Number) r.get("id")).longValue(),
            stringValue(r.get("job_handle")),
            ((Number) r.get("project_id")).longValue(),
            stringValue(r.get("name")),
            trimToNull(r.get("storey_label")),
            stringValue(r.get("workspace_mode")),
            stringValue(r.get("status")),
            stringValue(r.get("file_handles_json")),
            trimToNull(r.get("reference_file_handle")),
            ((Number) r.get("expiry_days")).intValue(),
            r.get("generate_qr") instanceof Number n ? n.intValue() != 0 : Boolean.TRUE.equals(r.get("generate_qr")),
            ((Number) r.get("total_member_count")).intValue(),
            ((Number) r.get("ready_member_count")).intValue(),
            ((Number) r.get("progress_percent")).intValue(),
            trimToNull(r.get("stage_message")),
            trimToNull(r.get("failure_code")),
            trimToNull(r.get("failure_message")),
            trimToNull(r.get("overlay_handle")),
            ((Number) r.get("created_by")).longValue(),
            toInstant(r.get("created_at")),
            toInstant(r.get("updated_at"))
        );
    }

    private List<String> validateOverlaySelection(CreateOverlayInput request) {
        if (request == null || request.fileIds() == null || request.fileIds().size() < 2 || request.fileIds().size() > 12) {
            throw new BusinessException(
                "OVERLAY_SELECTION_INVALID", "请选择 2–12 个 IFC 模型进行叠图", HttpStatus.BAD_REQUEST
            );
        }
        Set<String> uniqueIds = new LinkedHashSet<>();
        for (String id : request.fileIds()) {
            if (id != null && !id.isBlank()) {
                uniqueIds.add(id.trim());
            }
        }
        if (uniqueIds.size() < 2) {
            throw new BusinessException(
                "OVERLAY_SELECTION_INVALID", "请至少选择 2 个不同的模型文件进行叠图", HttpStatus.BAD_REQUEST
            );
        }
        return new ArrayList<>(uniqueIds);
    }

    private FileDirectoryIdentityMode resolveIdentityMode(long projectId) {
        List<String> modes = jdbc.queryForList("""
            SELECT storage_mode
            FROM data_project_storage_workspaces
            WHERE project_id = :projectId
              AND deleted = 0
              AND delete_token = 0
            LIMIT 1
            """, new MapSqlParameterSource("projectId", projectId), String.class);
        if (!modes.isEmpty() && "OBJECT_PRIMARY".equalsIgnoreCase(modes.getFirst())) {
            return FileDirectoryIdentityMode.CANONICAL;
        }
        return FileDirectoryIdentityMode.LEGACY_HYBRID;
    }

    private void ensureArtifactsOnCos(
        BimLwCosArtifactPublisher cosPublisher,
        long projectId,
        long artifactSetId,
        String artifactSetDigest
    ) {
        if (cosPublisher == null) {
            return;
        }
        boolean alreadyMirrored = cosPublisher.resolveCosObjectRef(
            projectId, artifactSetDigest, ViewerArtifactCode.FRAGMENTS_MODEL
        ).isPresent();
        if (alreadyMirrored) {
            return;
        }
        try {
            cosPublisher.publish(projectId, artifactSetId, artifactSetDigest);
        } catch (Exception ex) {
            LOG.warn("OVERLAY_COS_AUTO_PUBLISH_SKIPPED projectId={} digest={}: {}",
                projectId, artifactSetDigest, ex.getMessage());
        }
    }

    private Optional<ReadyArtifactBinding> findReadyArtifactBinding(
        long projectId,
        long fileId,
        long sourceRevisionId
    ) {
        // 1. Check temporary model publications first (already has COS & verified viewer).
        List<Map<String, Object>> tempRows = jdbc.queryForList("""
            SELECT model_id, artifact_set_id, artifact_set_digest
            FROM visualization_temp_model_publications
            WHERE project_id = :projectId
              AND file_id = :fileId
              AND revision_id = :revisionId
              AND artifact_set_id IS NOT NULL
              AND artifact_set_digest IS NOT NULL
              AND stage IN ('PUBLISHED', 'VERIFYING_VIEWER', 'UPLOADING_COS', 'EXPIRED')
            ORDER BY id DESC
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("revisionId", sourceRevisionId));
        if (!tempRows.isEmpty()) {
            Map<String, Object> row = tempRows.getFirst();
            long artifactSetId = ((Number) row.get("artifact_set_id")).longValue();
            long modelId = row.get("model_id") == null ? fileId : ((Number) row.get("model_id")).longValue();
            String digest = String.valueOf(row.get("artifact_set_digest"));
            if (!viewerStore.listArtifacts(artifactSetId).isEmpty()) {
                return Optional.of(new ReadyArtifactBinding(modelId, sourceRevisionId, artifactSetId, digest));
            }
        }
        // 2. Fallback to formal ready BIM-LW v2 publication artifacts.
        return findFormalReadyArtifactBinding(projectId, fileId, sourceRevisionId);
    }

    private Optional<ReadyArtifactBinding> findFormalReadyArtifactBinding(
        long projectId,
        long fileId,
        long sourceRevisionId
    ) {
        List<Map<String, Object>> formalRows = jdbc.queryForList("""
            SELECT m.id AS model_id,
                   s.id AS artifact_set_id,
                   s.artifact_set_digest
            FROM data_model_integrations m
            JOIN visualization_bim_lw_artifact_sets s
              ON s.project_id = m.project_id
             AND s.model_id = m.id
             AND s.revision_id = :revisionId
             AND s.status = 'READY'
            WHERE m.project_id = :projectId
              AND m.model_file_id = :fileId
              AND m.deleted = 0
              AND m.delete_token = 0
            ORDER BY s.id DESC
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("revisionId", sourceRevisionId));
        if (!formalRows.isEmpty()) {
            Map<String, Object> row = formalRows.getFirst();
            long artifactSetId = ((Number) row.get("artifact_set_id")).longValue();
            long modelId = ((Number) row.get("model_id")).longValue();
            String digest = String.valueOf(row.get("artifact_set_digest"));
            if (!viewerStore.listArtifacts(artifactSetId).isEmpty()) {
                return Optional.of(new ReadyArtifactBinding(modelId, sourceRevisionId, artifactSetId, digest));
            }
        }
        return Optional.empty();
    }

    private FileMeta readFileMeta(long projectId, long fileId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT original_name, discipline, storey_label
            FROM data_file_resources
            WHERE project_id = :projectId AND id = :fileId AND deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId));
        if (rows.isEmpty()) {
            return new FileMeta(null, null, null);
        }
        Object orig = rows.getFirst().get("original_name");
        return new FileMeta(
            trimToNull(orig),
            normalizeDiscipline(rows.getFirst().get("discipline")),
            trimToNull(rows.getFirst().get("storey_label"))
        );
    }

    private boolean isTemporaryProject(long projectId) {
        try {
            return temporaryProjects.isTemporary(projectId);
        } catch (Exception ex) {
            return false;
        }
    }

    private Map<String, String> disciplineNameMap(long projectId) {
        Map<String, String> map = new LinkedHashMap<>();
        for (var d : disciplines.listByProject(projectId)) {
            map.put(d.code().toUpperCase(Locale.ROOT), d.name());
        }
        return map;
    }

    private String lookupUserLabel(long userId) {
        List<String> names = jdbc.queryForList("""
            SELECT COALESCE(NULLIF(TRIM(display_name), ''), username)
            FROM core_users WHERE id = :userId LIMIT 1
            """, new MapSqlParameterSource("userId", userId), String.class);
        return names.isEmpty() ? ("user:" + userId) : names.getFirst();
    }

    private String writeHandlesJson(List<String> handles) {
        try {
            return objectMapper.writeValueAsString(handles);
        } catch (Exception ex) {
            throw new BusinessException("OVERLAY_JOB_SERIALIZE_ERROR", "无法序列化叠图模型清单", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private List<String> readHandlesJson(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> list = objectMapper.readValue(json, STRING_LIST_TYPE);
            return list == null ? List.of() : list;
        } catch (Exception ex) {
            return List.of();
        }
    }

    private static String newJobHandle() {
        byte[] bytes = new byte[12];
        RANDOM.nextBytes(bytes);
        return "bmovj_" + HEX.formatHex(bytes);
    }

    private static int candidateSortWeight(String state) {
        return switch (state) {
            case "READY" -> 0;
            case "IN_PROGRESS" -> 1;
            case "NOT_LIGHTWEIGHTED" -> 2;
            default -> 3;
        };
    }

    private static int computeAggregateProgress(int total, int ready, int inProgressAvg) {
        if (total <= 0) {
            return 0;
        }
        int pending = Math.max(0, total - ready);
        return Math.min(95, Math.max(2, Math.round((ready * 100f + pending * inProgressAvg) / total)));
    }

    private static int defaultTempStagePercent(String stage) {
        return switch (stage) {
            case "QUEUED" -> 5;
            case "CONVERTING" -> 18;
            case "UPLOADING_COS" -> 75;
            case "VERIFYING_VIEWER" -> 95;
            default -> 10;
        };
    }

    private static String defaultTempStageMessage(String stage) {
        return switch (stage) {
            case "QUEUED" -> "已加入本机轻量化队列…";
            case "CONVERTING" -> "正在执行本机轻量化转换…";
            case "UPLOADING_COS" -> "正在上传轻量化产物到 COS…";
            case "VERIFYING_VIEWER" -> "正在校验 Viewer 产物…";
            default -> "正在轻量化处理…";
        };
    }

    private static String extractDirectoryLabel(String logicalPath) {
        if (logicalPath == null || logicalPath.isBlank()) {
            return "";
        }
        String normalized = logicalPath.replace('\\', '/').trim();
        int idx = normalized.lastIndexOf('/');
        if (idx <= 0) {
            return "";
        }
        return normalized.substring(0, idx);
    }

    private static String resolveVersionLabel(Object revLabel, Object revNo, Object versionNo) {
        String r = trimToNull(revLabel);
        if (r != null) {
            return r;
        }
        if (revNo instanceof Number n && n.intValue() > 0) {
            return "V" + n.intValue();
        }
        String v = trimToNull(versionNo);
        return v != null ? v : "V1";
    }

    private static String normalizeDiscipline(Object raw) {
        String text = trimToNull(raw);
        if (text == null) {
            return null;
        }
        String upper = text.toUpperCase(Locale.ROOT);
        return "RESUMABLE_UPLOAD".equals(upper) ? null : upper;
    }

    private static String trimToNull(Object raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.toString().trim();
        return text.isEmpty() ? null : text;
    }

    private static String stringValue(Object raw) {
        return raw == null ? "" : raw.toString();
    }

    private static Instant toInstant(Object raw) {
        if (raw instanceof Timestamp ts) {
            return ts.toInstant();
        }
        if (raw instanceof Instant instant) {
            return instant;
        }
        if (raw instanceof java.time.LocalDateTime ldt) {
            return ldt.toInstant(java.time.ZoneOffset.UTC);
        }
        return null;
    }

    private static String truncate(String text, int maxLen) {
        if (text == null || text.length() <= maxLen) {
            return text;
        }
        return text.substring(0, maxLen);
    }

    private static String stripExtension(String name) {
        if (name == null) {
            return "未命名模型";
        }
        return name.replaceFirst("(?i)\\.(ifc|rvt|obj|nwd|nwc)$", "");
    }

    private static OverlayDetailDto toDetailDto(OverlayDetail d) {
        return new OverlayDetailDto(
            d.overlayHandle(), d.projectId(), d.name(), d.storeyLabel(),
            d.workspaceMode(), d.status(), d.overallAlignmentMode(),
            d.shareHandle(), d.viewerUrl(), d.expiryDays(), d.generateQr(),
            d.expiresAt(), d.expired(),
            d.members().stream().map(CollaborationModelOverlayGatewayAdapter::toMemberDto).toList(),
            d.createdAt(), d.updatedAt()
        );
    }

    private static OverlayMemberDto toMemberDto(
        com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.OverlayMemberDto m
    ) {
        return new OverlayMemberDto(
            m.memberKey(), m.fileId(), m.revisionId(), m.modelId(),
            m.artifactSetDigest(), m.displayName(), m.disciplineCode(),
            m.disciplineName(), m.fileName(), m.isReference(), m.visibleDefault(),
            m.sortOrder(), m.alignmentMode(),
            toTransform(m.autoTransform()),
            toTransform(m.manualTransform()),
            toTransform(m.effectiveTransform()),
            toDiagnostic(m.diagnostic()),
            m.updatedByLabel()
        );
    }

    private static TransformDto toTransform(MemberAlignmentTransform t) {
        return t == null ? null : new TransformDto(
            t.dx(), t.dy(), t.dz(), t.yawDeg(), t.pivot(), t.method(), t.updatedBy(), t.updatedAt()
        );
    }

    private static DiagnosticDto toDiagnostic(AlignmentDiagnostic d) {
        return d == null ? null : new DiagnosticDto(
            d.strategy(), d.reasonCode(), d.message(), d.estimatedDistanceMeters(),
            d.storeyElevationDeltaMeters(), d.suggestedBringNearOffset()
        );
    }

    private record ReadyArtifactBinding(long modelId, long revisionId, long artifactSetId, String artifactSetDigest) {
    }

    private record FileMeta(String originalName, String disciplineCode, String storeyLabel) {
    }

    private record MemberCheck(
        String fileHandle,
        long internalFileId,
        long internalRevisionId,
        String sourceRevisionId,
        boolean ready
    ) {
    }

    private record TempPubSnapshot(
        String publicationHandle,
        Long bimLwJobId,
        Long artifactSetId,
        String stage,
        String stageMessage,
        boolean cosReady
    ) {
    }

    private record FormalArtifactSnapshot(long modelId, long artifactSetId, String artifactSetDigest) {
    }

    private record BimJobSnapshot(long jobId, String status) {
    }

    private record LightweightEvaluation(String state, boolean cosReady, int progressPercent, String stageMessage) {
    }

    private record MemberProgressSnapshot(
        String fileId,
        String name,
        String disciplineCode,
        String disciplineName,
        String state,
        int progressPercent,
        String stageMessage
    ) {
    }

    private record OverlayJobRow(
        long id,
        String jobHandle,
        long projectId,
        String name,
        String storeyLabel,
        String workspaceMode,
        String status,
        String fileHandlesJson,
        String referenceFileHandle,
        int expiryDays,
        boolean generateQr,
        int totalMemberCount,
        int readyMemberCount,
        int progressPercent,
        String stageMessage,
        String failureCode,
        String failureMessage,
        String overlayHandle,
        long createdBy,
        Instant createdAt,
        Instant updatedAt
    ) {
    }
}
