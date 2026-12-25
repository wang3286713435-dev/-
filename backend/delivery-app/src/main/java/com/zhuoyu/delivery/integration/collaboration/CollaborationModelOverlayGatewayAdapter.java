package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.model.CollaborationModelOverlayGateway;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetDisciplineRepository;
import com.zhuoyu.delivery.datasteward.stagedupload.TemporaryModelUploadPolicy;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCode;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayPublicService;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayPublicService.ResolvedOverlayMemberInput;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.AlignmentDiagnostic;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.MemberAlignmentTransform;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.OverlayDetail;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.UpdateMemberAlignmentRequest;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwCosArtifactPublisher;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerStore;
import java.util.ArrayList;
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
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class CollaborationModelOverlayGatewayAdapter implements CollaborationModelOverlayGateway {

    private static final Logger LOG = LoggerFactory.getLogger(CollaborationModelOverlayGatewayAdapter.class);

    private final NamedParameterJdbcTemplate jdbc;
    private final DataHubBimLwV2FilePreviewSourceResolver sourceResolver;
    private final AssetDisciplineRepository disciplines;
    private final TemporaryModelUploadPolicy temporaryProjects;
    private final BimLwV2ViewerStore viewerStore;
    private final BimOverlayPublicService overlayService;
    private final ObjectProvider<BimLwCosArtifactPublisher> cosPublisherProvider;
    private final ObjectProvider<PublicBimLwPreviewReviewService> reviewServiceProvider;

    public CollaborationModelOverlayGatewayAdapter(
        NamedParameterJdbcTemplate jdbc,
        DataHubBimLwV2FilePreviewSourceResolver sourceResolver,
        AssetDisciplineRepository disciplines,
        TemporaryModelUploadPolicy temporaryProjects,
        BimLwV2ViewerStore viewerStore,
        BimOverlayPublicService overlayService,
        ObjectProvider<BimLwCosArtifactPublisher> cosPublisherProvider,
        ObjectProvider<PublicBimLwPreviewReviewService> reviewServiceProvider
    ) {
        this.jdbc = jdbc;
        this.sourceResolver = sourceResolver;
        this.disciplines = disciplines;
        this.temporaryProjects = temporaryProjects;
        this.viewerStore = viewerStore;
        this.overlayService = overlayService;
        this.cosPublisherProvider = cosPublisherProvider;
        this.reviewServiceProvider = reviewServiceProvider;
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
    public OverlayDetailDto getOverlay(long projectId, String overlayHandle) {
        return toDetailDto(overlayService.getOverlay(projectId, overlayHandle));
    }

    @Override
    public OverlayDetailDto createOverlay(long userId, long projectId, CreateOverlayInput request) {
        if (request == null || request.fileIds() == null || request.fileIds().size() < 2 || request.fileIds().size() > 12) {
            throw new BusinessException(
                "OVERLAY_SELECTION_INVALID", "请选择 2–12 个已轻量化的 IFC 模型进行叠图", HttpStatus.BAD_REQUEST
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
        Object disc = rows.getFirst().get("discipline");
        Object storey = rows.getFirst().get("storey_label");
        String normalizedDisc = disc == null || disc.toString().isBlank()
            ? null
            : disc.toString().trim().toUpperCase(Locale.ROOT);
        if ("RESUMABLE_UPLOAD".equals(normalizedDisc)) {
            normalizedDisc = null;
        }
        return new FileMeta(
            orig == null || orig.toString().isBlank() ? null : orig.toString().trim(),
            normalizedDisc,
            storey == null || storey.toString().isBlank() ? null : storey.toString().trim()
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
}
