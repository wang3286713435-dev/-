package com.zhuoyu.delivery.visualization.bimlw.overlay;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCode;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayStore.NewOverlay;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayStore.NewOverlayMember;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayStore.OverlayMemberRecord;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayStore.OverlayRecord;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayStore.OverlaySessionRecord;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayStore.OverlayViewpointRecord;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.AlignmentDiagnostic;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.MemberAlignmentTransform;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.OverlayDetail;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.OverlayMemberDto;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.OverlaySummary;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.PublicOverlayArtifactDto;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.PublicOverlayGeometryUnitDto;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.PublicOverlayManifestDto;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.PublicOverlayMemberDto;
import com.zhuoyu.delivery.visualization.bimlw.overlay.OverlayDtos.UpdateMemberAlignmentRequest;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwCosArtifactMirror;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewTokens;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerAccessService;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerRange;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerRangeException;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerStore;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Unified service for persisted multi-discipline overlays (both temporary & formal workspaces),
 * public COS-backed federation manifest/redirect serving, team alignment saving, and
 * link-scoped visitor/team shared viewpoints.
 */
@Service
public class BimOverlayPublicService {

    public static final String OVERLAY_TOKEN_PREFIX = "bmovt_";
    private static final String MODULE = "visualization-overlay";
    private static final Duration SESSION_TTL = Duration.ofHours(4);
    private static final Duration MAX_COS_REDIRECT_TTL = Duration.ofMinutes(5);
    private static final int MAX_VIEWPOINTS_PER_OVERLAY = 2000;
    private static final int MAX_PAYLOAD_BYTES = 16 * 1024 * 1024;
    private static final Pattern DIGEST_PATTERN = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern VIEWPOINT_ID_PATTERN = Pattern.compile("[0-9a-f]{32}");
    private static final HexFormat HEX = HexFormat.of();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<ViewerArtifactCode> PUBLIC_RESOURCE_CODES = Set.of(
        ViewerArtifactCode.FRAGMENTS_MODEL,
        ViewerArtifactCode.COMPONENT_INDEX,
        ViewerArtifactCode.RELATIONS,
        ViewerArtifactCode.PROPERTIES,
        ViewerArtifactCode.MODEL_METADATA,
        ViewerArtifactCode.THUMBNAIL_IMAGE,
        ViewerArtifactCode.PREVIEW_IMAGE
    );

    private final BimOverlayStore store;
    private final BimOverlayAutoAlignmentService alignmentSolver;
    private final BimLwV2ViewerStore viewerStore;
    private final StorageService storage;
    private final BimLwPreviewTokens tokens;
    private final AuditLogApplicationService audit;
    private final ObjectMapper objectMapper;
    private final ObjectMapper canonicalMapper;
    private final Clock clock;
    private final String publicBaseUrl;
    private BimLwCosArtifactMirror cosArtifactMirror;

    @Autowired(required = false)
    public void setCosArtifactMirror(BimLwCosArtifactMirror cosArtifactMirror) {
        this.cosArtifactMirror = cosArtifactMirror;
    }

    @Autowired
    public BimOverlayPublicService(
        BimOverlayStore store,
        BimOverlayAutoAlignmentService alignmentSolver,
        BimLwV2ViewerStore viewerStore,
        StorageService storage,
        BimLwPreviewTokens tokens,
        AuditLogApplicationService audit,
        ObjectMapper objectMapper,
        @Value("${delivery.bim-lw.public-viewer.base-url:https://viewer-preview.zhuoyusmart.top}")
        String publicBaseUrl
    ) {
        this(store, alignmentSolver, viewerStore, storage, tokens, audit, objectMapper, Clock.systemUTC(), publicBaseUrl);
    }

    BimOverlayPublicService(
        BimOverlayStore store,
        BimOverlayAutoAlignmentService alignmentSolver,
        BimLwV2ViewerStore viewerStore,
        StorageService storage,
        BimLwPreviewTokens tokens,
        AuditLogApplicationService audit,
        ObjectMapper objectMapper,
        Clock clock,
        String publicBaseUrl
    ) {
        this.store = Objects.requireNonNull(store);
        this.alignmentSolver = Objects.requireNonNull(alignmentSolver);
        this.viewerStore = Objects.requireNonNull(viewerStore);
        this.storage = Objects.requireNonNull(storage);
        this.tokens = Objects.requireNonNull(tokens);
        this.audit = Objects.requireNonNull(audit);
        this.objectMapper = Objects.requireNonNull(objectMapper);
        this.canonicalMapper = objectMapper.copy()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
        this.clock = Objects.requireNonNull(clock);
        this.publicBaseUrl = normalizeBaseUrl(publicBaseUrl);
    }

    public static boolean isOverlayShareToken(String token) {
        return token != null && token.trim().startsWith(OVERLAY_TOKEN_PREFIX);
    }

    @Transactional
    public OverlayDetail createOverlay(
        long userId,
        long projectId,
        String name,
        String storeyLabel,
        String workspaceMode,
        int expiryDays,
        boolean generateQr,
        List<ResolvedOverlayMemberInput> inputs,
        String referenceFileId
    ) {
        if (inputs == null || inputs.size() < 2 || inputs.size() > 12) {
            throw new BusinessException(
                "OVERLAY_SELECTION_INVALID", "请选择 2–12 个已轻量化的 IFC 模型进行叠图", HttpStatus.BAD_REQUEST
            );
        }
        int safeExpiryDays = Math.max(1, Math.min(30, expiryDays));
        int refIndex = pickReferenceIndex(inputs, referenceFileId);
        ResolvedOverlayMemberInput refInput = inputs.get(refIndex);
        JsonNode refMeta = readModelMetadataJson(refInput.artifactSetId());

        List<NewOverlayMember> memberRows = new ArrayList<>(inputs.size());
        // Always put reference member first (sortOrder = 0).
        List<ResolvedOverlayMemberInput> ordered = new ArrayList<>(inputs.size());
        ordered.add(refInput);
        for (int i = 0; i < inputs.size(); i++) {
            if (i != refIndex) {
                ordered.add(inputs.get(i));
            }
        }
        for (int i = 0; i < ordered.size(); i++) {
            ResolvedOverlayMemberInput input = ordered.get(i);
            boolean isRef = i == 0;
            String memberKey = buildMemberKey(input.disciplineCode(), i, input.fileId());
            String mode;
            MemberAlignmentTransform autoTransform;
            AlignmentDiagnostic diagnostic;
            if (isRef) {
                mode = OverlayDtos.MODE_AUTO_SHARED_COORDS;
                autoTransform = MemberAlignmentTransform.identity("REFERENCE");
                diagnostic = new AlignmentDiagnostic(
                    mode, "REFERENCE_MODEL", "基准参考模型（位置锁定）", 0d, 0d, new double[]{0d, 0d, 0d}
                );
            } else {
                JsonNode memMeta = readModelMetadataJson(input.artifactSetId());
                var decision = alignmentSolver.solve(refMeta, memMeta);
                mode = decision.alignmentMode();
                autoTransform = decision.autoTransform();
                diagnostic = decision.diagnostic();
            }
            memberRows.add(new NewOverlayMember(
                memberKey,
                input.fileId(),
                input.revisionId(),
                input.modelId(),
                input.artifactSetId(),
                input.artifactSetDigest(),
                input.displayName(),
                input.disciplineCode(),
                input.disciplineName(),
                input.fileName(),
                isRef,
                true,
                i,
                mode,
                toJson(autoTransform),
                toJson(diagnostic)
            ));
        }

        String overlayHandle = tokens.opaqueHandle("bmovl_");
        String shareHandle = tokens.opaqueHandle("bmovs_");
        String rawToken = OVERLAY_TOKEN_PREFIX + tokens.newSessionToken();
        String tokenHash = tokens.digest(rawToken);
        String viewerUrl = publicBaseUrl + "/public/model-preview#" + rawToken;
        Instant expiresAt = clock.instant().truncatedTo(ChronoUnit.SECONDS).plus(Duration.ofDays(safeExpiryDays));
        String safeName = (name == null || name.isBlank())
            ? ordered.size() + " 专业叠图"
            : name.trim().substring(0, Math.min(256, name.trim().length()));
        String safeStorey = (storeyLabel == null || storeyLabel.isBlank()) ? null : storeyLabel.trim();
        String safeMode = "FORMAL".equalsIgnoreCase(workspaceMode) ? "FORMAL" : "TEMPORARY";

        OverlayRecord created = store.insertOverlay(new NewOverlay(
            overlayHandle, projectId, safeName, safeStorey, safeMode,
            shareHandle, tokenHash, viewerUrl, safeExpiryDays, generateQr, expiresAt, userId
        ), memberRows);
        audit.record(projectId, MODULE, "bim_lw.overlay.create", "BIM_OVERLAY", overlayHandle, userId,
            Map.of("memberCount", memberRows.size(), "workspaceMode", safeMode));
        return toDetail(created, store.listMembers(created.id()));
    }

    @Transactional(readOnly = true)
    public List<OverlaySummary> listOverlays(long projectId) {
        Instant now = clock.instant();
        return store.listOverlaysByProject(projectId, 100).stream().map(record -> {
            List<OverlayMemberRecord> members = store.listMembers(record.id());
            boolean expired = record.expiresAt() != null && !record.expiresAt().isAfter(now);
            return new OverlaySummary(
                record.overlayHandle(),
                String.valueOf(record.projectId()),
                record.name(),
                record.storeyLabel(),
                record.workspaceMode(),
                expired ? "EXPIRED" : record.status(),
                overallAlignmentMode(members),
                members.size(),
                members.stream().map(OverlayMemberRecord::disciplineName).distinct().toList(),
                record.viewerUrl(),
                record.expiryDays(),
                record.generateQr(),
                record.expiresAt(),
                expired,
                record.createdAt(),
                record.updatedAt()
            );
        }).toList();
    }

    @Transactional(readOnly = true)
    public OverlayDetail getOverlay(long projectId, String overlayHandle) {
        OverlayRecord record = store.findOverlayByHandle(projectId, overlayHandle)
            .orElseThrow(BimOverlayPublicService::notFound);
        return toDetail(record, store.listMembers(record.id()));
    }

    @Transactional
    public OverlayDetail extendOverlay(
        long userId,
        long projectId,
        String overlayHandle,
        int expiryDays,
        Boolean generateQr
    ) {
        OverlayRecord record = store.findOverlayByHandle(projectId, overlayHandle)
            .orElseThrow(BimOverlayPublicService::notFound);
        int safeDays = Math.max(1, Math.min(30, expiryDays));
        boolean qr = generateQr != null ? generateQr : record.generateQr();
        Instant expiresAt = clock.instant().truncatedTo(ChronoUnit.SECONDS).plus(Duration.ofDays(safeDays));
        if (!store.extendOverlay(record.id(), record.rowVersion(), safeDays, qr, expiresAt, userId)) {
            throw new BusinessException("OVERLAY_CONFLICT", "叠图状态已更新，请刷新重试", HttpStatus.CONFLICT);
        }
        OverlayRecord updated = store.findOverlayByHandle(projectId, overlayHandle).orElseThrow();
        return toDetail(updated, store.listMembers(updated.id()));
    }

    @Transactional
    public void archiveOverlay(long userId, long projectId, String overlayHandle) {
        OverlayRecord record = store.findOverlayByHandle(projectId, overlayHandle)
            .orElseThrow(BimOverlayPublicService::notFound);
        store.archiveOverlay(record.id(), projectId, userId);
        audit.record(projectId, MODULE, "bim_lw.overlay.archive", "BIM_OVERLAY", overlayHandle, userId, Map.of());
    }

    @Transactional
    public OverlayMemberDto saveAlignmentFromCollab(
        long userId,
        String userLabel,
        long projectId,
        String overlayHandle,
        String memberKey,
        UpdateMemberAlignmentRequest request
    ) {
        OverlayRecord overlay = store.findOverlayByHandle(projectId, overlayHandle)
            .orElseThrow(BimOverlayPublicService::notFound);
        return applyAlignmentSave(overlay, memberKey, request, userLabel, userId);
    }

    @Transactional
    public OverlayMemberDto saveAlignmentFromPublicSession(
        String previewSessionToken,
        String memberKey,
        String authenticatedUserLabel,
        String accountSource,
        UpdateMemberAlignmentRequest request
    ) {
        OverlaySessionAccess access = requireOverlaySession(previewSessionToken)
            .orElseThrow(BimOverlayPublicService::notFound);
        OverlayMemberDto saved = applyAlignmentSave(
            access.overlay(), memberKey, request, authenticatedUserLabel, null
        );
        audit.record(
            access.overlay().projectId(), MODULE, "bim_lw.overlay.public.alignment.save",
            "BIM_OVERLAY", access.overlay().overlayHandle(), null,
            Map.of("memberKey", memberKey, "user", authenticatedUserLabel, "source", accountSource)
        );
        return saved;
    }

    @Transactional
    public Optional<OverlayExchangeResult> tryExchangeOverlayToken(String shareToken) {
        if (!isOverlayShareToken(shareToken)) {
            return Optional.empty();
        }
        OverlayRecord overlay = store.findOverlayByTokenHash(tokens.digest(shareToken.trim()))
            .orElseThrow(BimOverlayPublicService::publicUnavailable);
        Instant now = clock.instant();
        if (!"ACTIVE".equals(overlay.status()) || overlay.expiresAt() == null || !overlay.expiresAt().isAfter(now)) {
            throw publicUnavailable();
        }
        store.deleteExpiredSessions(now);
        String sessionToken = tokens.newSessionToken();
        Instant expiresAt = now.plus(SESSION_TTL).isBefore(overlay.expiresAt())
            ? now.plus(SESSION_TTL) : overlay.expiresAt();
        store.insertSession(overlay.id(), tokens.digest(sessionToken), expiresAt);
        return Optional.of(new OverlayExchangeResult(sessionToken, expiresAt, overlay));
    }

    @Transactional(readOnly = true)
    public Optional<OverlaySessionAccess> findActiveOverlaySession(String sessionToken) {
        if (sessionToken == null || sessionToken.isBlank()) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        Optional<OverlaySessionRecord> sessionOpt = store.findActiveSession(tokens.digest(sessionToken.trim()), now);
        if (sessionOpt.isEmpty()) {
            return Optional.empty();
        }
        OverlaySessionRecord session = sessionOpt.get();
        // Resolve overlay by scanning session's overlay_id through members + direct query.
        Optional<OverlayRecord> overlayOpt = findOverlayById(session.overlayId());
        if (overlayOpt.isEmpty()) {
            return Optional.empty();
        }
        OverlayRecord overlay = overlayOpt.get();
        if (!"ACTIVE".equals(overlay.status()) || overlay.expiresAt() == null || !overlay.expiresAt().isAfter(now)) {
            return Optional.empty();
        }
        return Optional.of(new OverlaySessionAccess(session, overlay, store.listMembers(overlay.id())));
    }

    @Transactional(readOnly = true)
    public Optional<OverlaySessionAccess> requireOverlaySession(String sessionToken) {
        return findActiveOverlaySession(sessionToken);
    }

    @Transactional(readOnly = true)
    public PublicOverlayManifestDto buildPublicManifest(OverlaySessionAccess access) {
        List<PublicOverlayMemberDto> members = new ArrayList<>();
        for (OverlayMemberRecord member : access.members()) {
            List<PublicOverlayArtifactDto> artifacts = viewerStore.listArtifacts(member.artifactSetId()).stream()
                .filter(a -> PUBLIC_RESOURCE_CODES.contains(a.artifactCode()))
                .map(a -> new PublicOverlayArtifactDto(
                    tokens.resourceHandle(member.artifactSetDigest(), a.artifactCode().name()),
                    a.artifactCode().name(),
                    a.contentType(),
                    a.sizeBytes(),
                    a.checksum(),
                    resolveOverlayArtifactDirectUrl(access, member, a.artifactCode()).map(URI::toString).orElse(null)
                )).toList();
            String fragmentChecksum = artifacts.stream()
                .filter(a -> ViewerArtifactCode.FRAGMENTS_MODEL.name().equals(a.artifactCode()))
                .map(PublicOverlayArtifactDto::checksum)
                .filter(c -> c != null && DIGEST_PATTERN.matcher(c).matches())
                .findFirst()
                .orElse(null);
            PublicOverlayGeometryUnitDto unit = fragmentChecksum == null
                ? null
                : new PublicOverlayGeometryUnitDto("CONVERTER_GEOMETRY_FRAME", "m", 1.0d, fragmentChecksum);
            MemberAlignmentTransform autoT = parseTransform(member.autoTransformJson());
            MemberAlignmentTransform manualT = parseTransform(member.manualTransformJson());
            MemberAlignmentTransform effectiveT = manualT != null ? manualT
                : (autoT != null ? autoT : MemberAlignmentTransform.identity(member.alignmentMode()));
            members.add(new PublicOverlayMemberDto(
                member.memberKey(),
                member.displayName(),
                member.disciplineName(),
                member.disciplineCode(),
                member.fileName(),
                String.valueOf(member.modelId()),
                String.valueOf(member.revisionId()),
                member.artifactSetDigest(),
                member.isReference(),
                member.visibleDefault(),
                member.alignmentMode(),
                effectiveT,
                autoT,
                parseDiagnostic(member.diagnosticJson()),
                unit,
                artifacts
            ));
        }
        return new PublicOverlayManifestDto(
            "FEDERATION",
            String.valueOf(access.overlay().projectId()),
            access.overlay().overlayHandle(),
            access.overlay().shareHandle(),
            access.overlay().name(),
            access.overlay().storeyLabel() != null ? access.overlay().storeyLabel() : (members.size() + "专业叠图"),
            access.overlay().expiresAt(),
            clock.instant(),
            "EPSG:4547|IFC4|platform-overlay",
            members
        );
    }

    private Optional<URI> resolveOverlayArtifactDirectUrl(
        OverlaySessionAccess access,
        OverlayMemberRecord member,
        ViewerArtifactCode artifactCode
    ) {
        if (cosArtifactMirror == null || access.overlay().expiresAt() == null) {
            return Optional.empty();
        }
        Duration remaining = Duration.between(clock.instant(), access.overlay().expiresAt());
        if (remaining.isZero() || remaining.isNegative()) {
            return Optional.empty();
        }
        Duration ttl = remaining.compareTo(MAX_COS_REDIRECT_TTL) > 0 ? MAX_COS_REDIRECT_TTL : remaining;
        return cosArtifactMirror.resolveCosObjectRef(
            access.overlay().projectId(),
            member.artifactSetDigest(),
            artifactCode
        ).flatMap(ref -> cosArtifactMirror.signGet(ref, ttl));
    }

    @Transactional(readOnly = true)
    public Optional<URI> resolveOverlayCosRedirect(OverlaySessionAccess access, String resourceHandle) {
        OverlayArtifactMatch match = findArtifactMatch(access, resourceHandle);
        if (match == null) {
            return Optional.empty();
        }
        return resolveOverlayArtifactDirectUrl(access, match.member(), match.artifact().artifactCode());
    }

    @Transactional(readOnly = true)
    public BimLwV2ViewerAccessService.AuthorizedArtifact openOverlayResource(
        OverlaySessionAccess access,
        String resourceHandle,
        String rangeHeader,
        boolean preferCos
    ) {
        OverlayArtifactMatch match = findArtifactMatch(access, resourceHandle);
        if (match == null) {
            throw notFound();
        }
        var artifact = match.artifact();
        long total = artifact.sizeBytes();
        boolean partial = rangeHeader != null && !rangeHeader.isBlank();
        BimLwV2ViewerRange.Resolved range = !partial
            ? new BimLwV2ViewerRange.Resolved(0L, total)
            : BimLwV2ViewerRange.resolve(rangeHeader, total)
                .orElseThrow(() -> new BimLwV2ViewerRangeException(total));
        if (preferCos && cosArtifactMirror != null) {
            Optional<StorageService.StoredRangeResource> fromCos = cosArtifactMirror
                .resolveCosObjectRef(access.overlay().projectId(), match.member().artifactSetDigest(), artifact.artifactCode())
                .flatMap(ref -> cosArtifactMirror.openRange(ref, artifact.contentType(), total, range.offset(), range.length()));
            if (fromCos.isPresent()) {
                return new BimLwV2ViewerAccessService.AuthorizedArtifact(fromCos.get(), partial);
            }
        }
        var stored = storage.openExactStoredObjectRange(
            artifact.storageObjectId(), artifact.contentType(), total, artifact.checksum(), range.offset(), range.length()
        );
        return new BimLwV2ViewerAccessService.AuthorizedArtifact(stored, partial);
    }

    @Transactional(readOnly = true)
    public BimLwV2ViewerAccessService.ArtifactProbe probeOverlayResource(
        OverlaySessionAccess access,
        String resourceHandle
    ) {
        OverlayArtifactMatch match = findArtifactMatch(access, resourceHandle);
        if (match == null) {
            throw notFound();
        }
        var artifact = match.artifact();
        return new BimLwV2ViewerAccessService.ArtifactProbe(
            artifact.contentType(), artifact.sizeBytes()
        );
    }

    // ---- Overlay Viewpoint persistence (shared across visitors & logged-in members on the link) ----

    public List<OverlayViewpointRecord> listOverlayViewpoints(
        long overlayId, String bindingDigest, boolean includeDeleted, int offset, int limit
    ) {
        return store.listViewpoints(overlayId, bindingDigest, includeDeleted, offset, limit);
    }

    public Optional<OverlayViewpointRecord> findOverlayViewpoint(long overlayId, String id) {
        return VIEWPOINT_ID_PATTERN.matcher(id).matches() ? store.findViewpoint(overlayId, id) : Optional.empty();
    }

    @Transactional
    public OverlayViewpointRecord createOverlayViewpoint(
        OverlaySessionAccess access,
        String username,
        String displayName,
        String name,
        String bindingDigest,
        String bindingCanonicalJson,
        JsonNode payload,
        String idempotencyKey
    ) {
        if (idempotencyKey != null) {
            Optional<OverlayViewpointRecord> prior = store.findViewpointByIdempotencyKey(
                access.overlay().id(), username, idempotencyKey
            );
            if (prior.isPresent()) {
                return prior.get();
            }
        }
        if (store.countActiveViewpoints(access.overlay().id()) >= MAX_VIEWPOINTS_PER_OVERLAY) {
            throw new BusinessException("BIM_LW_REVIEW_LIMIT", "当前叠图视点数量已达上限。", HttpStatus.TOO_MANY_REQUESTS);
        }
        String payloadJson = toCompactJson(payload);
        if (payloadJson.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) {
            throw new BusinessException("BIM_LW_REVIEW_SIZE_LIMIT", "视点数据超出大小限制。", HttpStatus.PAYLOAD_TOO_LARGE);
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        String id = randomHex(16);
        OverlayViewpointRecord record = new OverlayViewpointRecord(
            id, access.overlay().id(), access.overlay().projectId(), bindingDigest,
            "viewpoint", name, 1L, username, displayName, username,
            bindingCanonicalJson, payloadJson, idempotencyKey, now, now, null
        );
        store.insertViewpoint(record);
        return record;
    }

    @Transactional
    public boolean deleteOverlayViewpoint(
        long overlayId, String id, long expectedVersion, String actorUsername
    ) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        return store.softDeleteViewpoint(overlayId, id, expectedVersion, actorUsername, now);
    }

    // ---- Helpers ----

    private OverlayMemberDto applyAlignmentSave(
        OverlayRecord overlay,
        String memberKey,
        UpdateMemberAlignmentRequest request,
        String updatedByLabel,
        Long userId
    ) {
        List<OverlayMemberRecord> members = store.listMembers(overlay.id());
        OverlayMemberRecord member = members.stream()
            .filter(m -> m.memberKey().equals(memberKey))
            .findFirst()
            .orElseThrow(() -> new BusinessException("OVERLAY_MEMBER_NOT_FOUND", "未找到该专业成员", HttpStatus.NOT_FOUND));
        if (member.isReference()) {
            throw new BusinessException("OVERLAY_REFERENCE_LOCKED", "基准参考模型位置已锁定，请调整其他专业模型", HttpStatus.BAD_REQUEST);
        }
        if (request == null) {
            throw new BusinessException("OVERLAY_ALIGNMENT_INVALID", "对齐参数不能为空", HttpStatus.BAD_REQUEST);
        }
        boolean resetToAuto = Boolean.TRUE.equals(request.resetToAuto());
        String nextMode;
        String manualJson;
        if (resetToAuto) {
            nextMode = OverlayDtos.MODE_AUTO_SHARED_COORDS;
            if (member.autoTransformJson() != null) {
                AlignmentDiagnostic diag = parseDiagnostic(member.diagnosticJson());
                if (diag != null && OverlayDtos.MODE_NEEDS_MANUAL_ALIGNMENT.equals(diag.strategy())) {
                    nextMode = OverlayDtos.MODE_NEEDS_MANUAL_ALIGNMENT;
                } else if (diag != null && OverlayDtos.MODE_AUTO_BUILDING_FRAME.equals(diag.strategy())) {
                    nextMode = OverlayDtos.MODE_AUTO_BUILDING_FRAME;
                }
            }
            manualJson = null;
        } else {
            validateFinite("dx", request.dx(), 1e6d);
            validateFinite("dy", request.dy(), 1e6d);
            validateFinite("dz", request.dz(), 1e6d);
            validateFinite("yawDeg", request.yawDeg(), 360d);
            double[] pivot = (request.pivot() != null && request.pivot().length == 3)
                ? new double[]{request.pivot()[0], request.pivot()[1], request.pivot()[2]}
                : new double[]{0d, 0d, 0d};
            for (double p : pivot) {
                validateFinite("pivot", p, 1e6d);
            }
            String method = (request.method() == null || request.method().isBlank()) ? "MANUAL" : request.method().trim();
            MemberAlignmentTransform saved = new MemberAlignmentTransform(
                request.dx(), request.dy(), request.dz(), request.yawDeg(),
                pivot, method, updatedByLabel, clock.instant().truncatedTo(ChronoUnit.SECONDS)
            );
            nextMode = OverlayDtos.MODE_MANUAL_ALIGNED;
            manualJson = toJson(saved);
        }
        store.updateMemberAlignment(overlay.id(), memberKey, nextMode, manualJson, updatedByLabel);
        if (userId != null) {
            audit.record(overlay.projectId(), MODULE, "bim_lw.overlay.alignment.save", "BIM_OVERLAY",
                overlay.overlayHandle(), userId, Map.of("memberKey", memberKey, "mode", nextMode));
        }
        OverlayMemberRecord refreshed = store.listMembers(overlay.id()).stream()
            .filter(m -> m.memberKey().equals(memberKey))
            .findFirst().orElseThrow();
        return toMemberDto(refreshed);
    }

    private OverlayArtifactMatch findArtifactMatch(OverlaySessionAccess access, String resourceHandle) {
        if (resourceHandle == null || resourceHandle.isBlank()) {
            return null;
        }
        for (OverlayMemberRecord member : access.members()) {
            for (var artifact : viewerStore.listArtifacts(member.artifactSetId())) {
                if (!PUBLIC_RESOURCE_CODES.contains(artifact.artifactCode())) {
                    continue;
                }
                String candidate = tokens.resourceHandle(member.artifactSetDigest(), artifact.artifactCode().name());
                if (candidate.equals(resourceHandle)) {
                    return new OverlayArtifactMatch(member, artifact);
                }
            }
        }
        return null;
    }

    private Optional<OverlayRecord> findOverlayById(long overlayId) {
        if (store instanceof JdbcBimOverlayStore jdbcStore) {
            return jdbcStore.findOverlayById(overlayId);
        }
        return Optional.empty();
    }

    private JsonNode readModelMetadataJson(long artifactSetId) {
        try {
            var metaOpt = viewerStore.listArtifacts(artifactSetId).stream()
                .filter(a -> a.artifactCode() == ViewerArtifactCode.MODEL_METADATA)
                .findFirst();
            if (metaOpt.isEmpty()) {
                return null;
            }
            var meta = metaOpt.get();
            try (InputStream in = storage.openExactStoredObjectRange(
                meta.storageObjectId(), meta.contentType(), meta.sizeBytes(), meta.checksum(), 0L, meta.sizeBytes()
            ).resource().getInputStream()) {
                return objectMapper.readTree(in);
            }
        } catch (Exception ex) {
            return null;
        }
    }

    private OverlayDetail toDetail(OverlayRecord record, List<OverlayMemberRecord> members) {
        boolean expired = record.expiresAt() != null && !record.expiresAt().isAfter(clock.instant());
        return new OverlayDetail(
            record.overlayHandle(),
            String.valueOf(record.projectId()),
            record.name(),
            record.storeyLabel(),
            record.workspaceMode(),
            expired ? "EXPIRED" : record.status(),
            overallAlignmentMode(members),
            record.shareHandle(),
            record.viewerUrl(),
            record.expiryDays(),
            record.generateQr(),
            record.expiresAt(),
            expired,
            members.stream().map(this::toMemberDto).toList(),
            record.createdAt(),
            record.updatedAt()
        );
    }

    private OverlayMemberDto toMemberDto(OverlayMemberRecord m) {
        MemberAlignmentTransform autoT = parseTransform(m.autoTransformJson());
        MemberAlignmentTransform manualT = parseTransform(m.manualTransformJson());
        MemberAlignmentTransform effectiveT = manualT != null ? manualT
            : (autoT != null ? autoT : MemberAlignmentTransform.identity(m.alignmentMode()));
        return new OverlayMemberDto(
            m.memberKey(),
            String.valueOf(m.fileId()),
            String.valueOf(m.revisionId()),
            String.valueOf(m.modelId()),
            m.artifactSetDigest(),
            m.displayName(),
            m.disciplineCode(),
            m.disciplineName(),
            m.fileName(),
            m.isReference(),
            m.visibleDefault(),
            m.sortOrder(),
            m.alignmentMode(),
            autoT,
            manualT,
            effectiveT,
            parseDiagnostic(m.diagnosticJson()),
            m.updatedByLabel()
        );
    }

    private static String overallAlignmentMode(List<OverlayMemberRecord> members) {
        boolean anyNeeds = false;
        boolean anyManual = false;
        boolean anyBuildingFrame = false;
        for (OverlayMemberRecord m : members) {
            if (m.isReference()) {
                continue;
            }
            switch (m.alignmentMode()) {
                case OverlayDtos.MODE_NEEDS_MANUAL_ALIGNMENT -> anyNeeds = true;
                case OverlayDtos.MODE_MANUAL_ALIGNED -> anyManual = true;
                case OverlayDtos.MODE_AUTO_BUILDING_FRAME -> anyBuildingFrame = true;
                default -> { }
            }
        }
        if (anyNeeds) {
            return OverlayDtos.MODE_NEEDS_MANUAL_ALIGNMENT;
        }
        if (anyManual) {
            return OverlayDtos.MODE_MANUAL_ALIGNED;
        }
        if (anyBuildingFrame) {
            return OverlayDtos.MODE_AUTO_BUILDING_FRAME;
        }
        return OverlayDtos.MODE_AUTO_SHARED_COORDS;
    }

    private static int pickReferenceIndex(List<ResolvedOverlayMemberInput> inputs, String referenceFileId) {
        if (referenceFileId != null && !referenceFileId.isBlank()) {
            for (int i = 0; i < inputs.size(); i++) {
                if (referenceFileId.equals(inputs.get(i).fileHandle())) {
                    return i;
                }
            }
        }
        for (int i = 0; i < inputs.size(); i++) {
            if ("STRUCTURE".equalsIgnoreCase(inputs.get(i).disciplineCode())) {
                return i;
            }
        }
        for (int i = 0; i < inputs.size(); i++) {
            if ("ARCHITECTURE".equalsIgnoreCase(inputs.get(i).disciplineCode())) {
                return i;
            }
        }
        return 0;
    }

    private static String buildMemberKey(String disciplineCode, int index, long fileId) {
        String prefix = (disciplineCode == null || disciplineCode.isBlank())
            ? "model"
            : disciplineCode.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (prefix.isEmpty()) {
            prefix = "model";
        }
        if (prefix.length() > 24) {
            prefix = prefix.substring(0, 24);
        }
        return prefix + "-" + (index + 1) + "-" + Long.toUnsignedString(fileId, 36);
    }

    private static void validateFinite(String field, double value, double limit) {
        if (!Double.isFinite(value) || Math.abs(value) > limit) {
            throw new BusinessException("OVERLAY_ALIGNMENT_INVALID", "对齐参数超出有效范围：" + field, HttpStatus.BAD_REQUEST);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private String toCompactJson(JsonNode value) {
        try {
            return canonicalMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new BusinessException("BIM_LW_REVIEW_INVALID", "视点数据格式无效", HttpStatus.BAD_REQUEST);
        }
    }

    private MemberAlignmentTransform parseTransform(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, MemberAlignmentTransform.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private AlignmentDiagnostic parseDiagnostic(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, AlignmentDiagnostic.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String normalizeBaseUrl(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.isEmpty() ? "https://viewer-preview.zhuoyusmart.top" : trimmed;
    }

    private static String randomHex(int bytes) {
        byte[] buffer = new byte[bytes];
        RANDOM.nextBytes(buffer);
        return HEX.formatHex(buffer);
    }

    private static BusinessException notFound() {
        return new BusinessException("OVERLAY_NOT_FOUND", "叠图方案不存在或已删除", HttpStatus.NOT_FOUND);
    }

    private static BusinessException publicUnavailable() {
        return new BusinessException("BIM_LW_PREVIEW_SHARE_UNAVAILABLE", "叠图预览链接无效或已过期", HttpStatus.GONE);
    }

    private record OverlayArtifactMatch(OverlayMemberRecord member, BimLwV2ViewerStore.ArtifactRecord artifact) {
    }

    public record OverlayExchangeResult(String sessionToken, Instant expiresAt, OverlayRecord overlay) {
    }

    public record OverlaySessionAccess(
        OverlaySessionRecord session,
        OverlayRecord overlay,
        List<OverlayMemberRecord> members
    ) {
    }

    public record ResolvedOverlayMemberInput(
        String fileHandle,
        long fileId,
        long revisionId,
        long modelId,
        long artifactSetId,
        String artifactSetDigest,
        String displayName,
        String disciplineCode,
        String disciplineName,
        String fileName
    ) {
    }
}
