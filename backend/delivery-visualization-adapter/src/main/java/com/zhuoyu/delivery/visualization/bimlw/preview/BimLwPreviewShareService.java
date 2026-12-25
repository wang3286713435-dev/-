package com.zhuoyu.delivery.visualization.bimlw.preview;

import com.zhuoyu.delivery.datasteward.storage.ResourceHandoff;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCode;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ComponentBounds;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PreviewComponentPage;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PreviewComponentProperties;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PreviewComponentSummary;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ModelTimeline;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ModelVersion;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PreviewShare;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PropertyGroup;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PropertyItem;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PublicViewerContext;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PublicViewerResource;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PublicViewerResourceCatalog;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ReadinessLevel;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.Vector3;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ViewerCapability;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareStore.FixedReadyTarget;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareStore.ShareRecord;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerAccessService;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerRange;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerRangeException;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerStore;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BimLwPreviewShareService {

    public static final String COOKIE_NAME = "__Host-zhuoyu-bim-preview";
    public static final String SESSION_HEADER_NAME = "X-Bim-Preview-Session";
    private static final String MODULE = "visualization-adapter";
    private static final String VIEW_PERMISSION = "BIM:VIEW_LIGHTWEIGHT:PROJECT";
    private static final String PROJECT_MANAGE_PERMISSION = "TEAM:MANAGE:PROJECT";
    private static final Duration SESSION_TTL = Duration.ofMinutes(15);
    private static final Duration MAX_SHARE_TTL = Duration.ofDays(30);
    private static final Duration MAX_COS_REDIRECT_TTL = Duration.ofMinutes(5);
    private static final int MAX_PROPERTY_ITEMS = 5_000;
    private static final Set<ViewerCapability> INTERACTIVE_CAPABILITIES = Set.of(
        ViewerCapability.ROTATE,
        ViewerCapability.PAN,
        ViewerCapability.ZOOM,
        ViewerCapability.PICK,
        ViewerCapability.COMPONENT_TREE,
        ViewerCapability.COMPONENT_SEARCH,
        ViewerCapability.COMPONENT_PROPERTIES
    );
    private static final Set<ViewerArtifactCode> PUBLIC_RESOURCE_CODES = Set.of(
        ViewerArtifactCode.FRAGMENTS_MODEL,
        ViewerArtifactCode.COMPONENT_INDEX,
        ViewerArtifactCode.RELATIONS,
        ViewerArtifactCode.PROPERTIES,
        ViewerArtifactCode.MODEL_METADATA,
        ViewerArtifactCode.THUMBNAIL_IMAGE,
        ViewerArtifactCode.PREVIEW_IMAGE
    );

    private final UserAccountRepository accounts;
    private final ProjectAccessApplicationService projects;
    private final AuthorizationGateway authorization;
    private final BimLwPreviewShareStore shares;
    private final BimLwV2ViewerStore viewerStore;
    private final StorageService storage;
    private final AuditLogApplicationService audit;
    private final BimLwPreviewTokens tokens;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final String publicBaseUrl;
    private BimLwCosArtifactMirror cosArtifactMirror;

    @Autowired(required = false)
    public void setCosArtifactMirror(BimLwCosArtifactMirror cosArtifactMirror) {
        this.cosArtifactMirror = cosArtifactMirror;
    }

    @Autowired
    public BimLwPreviewShareService(
        UserAccountRepository accounts,
        ProjectAccessApplicationService projects,
        AuthorizationGateway authorization,
        BimLwPreviewShareStore shares,
        BimLwV2ViewerStore viewerStore,
        StorageService storage,
        AuditLogApplicationService audit,
        BimLwPreviewTokens tokens,
        ObjectMapper objectMapper,
        @Value("${delivery.bim-lw.public-viewer.base-url:https://viewer.zhuoyusmart.top}")
        String publicBaseUrl
    ) {
        this(
            accounts, projects, authorization, shares, viewerStore, storage, audit,
            tokens, objectMapper, Clock.systemUTC(), publicBaseUrl
        );
    }

    BimLwPreviewShareService(
        UserAccountRepository accounts,
        ProjectAccessApplicationService projects,
        AuthorizationGateway authorization,
        BimLwPreviewShareStore shares,
        BimLwV2ViewerStore viewerStore,
        StorageService storage,
        AuditLogApplicationService audit,
        BimLwPreviewTokens tokens,
        ObjectMapper objectMapper,
        Clock clock,
        String publicBaseUrl
    ) {
        this.accounts = accounts;
        this.projects = projects;
        this.authorization = authorization;
        this.shares = shares;
        this.viewerStore = viewerStore;
        this.storage = storage;
        this.audit = audit;
        this.tokens = tokens;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.publicBaseUrl = normalizeBaseUrl(publicBaseUrl);
    }

    @Transactional
    public ModelTimeline timeline(
        long userId,
        long projectId,
        String modelReference
    ) {
        requireViewer(userId, projectId);
        return timeline(userId, projectId, shares.resolveModelId(projectId, modelReference));
    }

    @Transactional
    public ModelTimeline timeline(long userId, long projectId, long modelId) {
        requireViewer(userId, projectId);
        List<BimLwPreviewShareStore.VersionRecord> versions = shares.listVersions(
            projectId, modelId
        );
        if (versions.isEmpty()) {
            throw notFound();
        }
        Long newestReadyRevision = versions.stream()
            .filter(version -> version.readyAt() != null)
            .max(Comparator.comparing(BimLwPreviewShareStore.VersionRecord::readyAt))
            .map(BimLwPreviewShareStore.VersionRecord::revisionId)
            .orElse(null);
        List<ModelVersion> timeline = versions.stream().map(version -> {
            PreviewShare share = null;
            if (version.readiness() == ReadinessLevel.INTERACTIVE_READY) {
                FixedReadyTarget target = shares.requireFixedReady(
                    projectId, modelId, version.revisionId(),
                    ReadinessLevel.INTERACTIVE_READY, false
                );
                share = shares.findActive(target)
                    .filter(candidate -> active(candidate, false))
                    .filter(candidate -> sameTarget(candidate.target(), target))
                    .map(candidate -> previewShare(candidate, userId))
                    .orElse(null);
            }
            return new ModelVersion(
                revisionHandle(version.revisionId()), version.versionLabel(),
                version.currentModelVersion(),
                Objects.equals(newestReadyRevision, version.revisionId()),
                version.readiness(), version.readyAt(), share
            );
        }).toList();
        audit.record(projectId, MODULE, "bim_lw.preview.timeline.read", "BIM_MODEL",
            modelHandle(modelId), userId, Map.of("versionCount", timeline.size()));
        var first = versions.getFirst();
        return new ModelTimeline(
            modelHandle(modelId), first.modelName(), first.sourceFormat(), timeline
        );
    }

    @Transactional
    public PreviewShare createOrReuse(
        long userId,
        long projectId,
        String modelReference,
        String revisionReference,
        Instant expiresAt
    ) {
        requireViewer(userId, projectId);
        long modelId = shares.resolveModelId(projectId, modelReference);
        long revisionId = shares.resolveRevisionId(
            projectId, modelId, revisionReference
        );
        return createOrReuse(
            userId, projectId, modelId, revisionId, expiresAt
        );
    }

    @Transactional
    public PreviewShare createOrReuse(
        long userId,
        long projectId,
        long modelId,
        long revisionId,
        Instant expiresAt
    ) {
        requireViewer(userId, projectId);
        validateExpiry(expiresAt);
        tokens.requireReady();
        FixedReadyTarget target = shares.requireFixedReady(
            projectId, modelId, revisionId, ReadinessLevel.INTERACTIVE_READY, true
        );
        if (!"IFC".equals(target.sourceFormat())) {
            throw new BusinessException(
                "BIM_LW_PUBLIC_SHARE_UNSUPPORTED",
                "首批公开预览仅支持 IFC 模型。",
                HttpStatus.UNPROCESSABLE_ENTITY
            );
        }
        ShareRecord existing = shares.findActiveForUpdate(target).orElse(null);
        if (existing != null && active(existing, true) && sameTarget(existing.target(), target)) {
            audit.record(projectId, MODULE, "bim_lw.preview.share.reuse", "BIM_PREVIEW_SHARE",
                existing.shareHandle(), userId, Map.of("revision", target.versionLabel()));
            return previewShare(existing, userId);
        }
        if (existing != null) {
            shares.expire(existing.id());
        }
        String shareHandle = tokens.opaqueHandle("bmshare_");
        String token = tokens.shareToken(shareHandle, target);
        ShareRecord created;
        try {
            created = shares.insertShare(
                target, shareHandle, tokens.digest(token),
                userId, expiresAt
            );
        } catch (DuplicateKeyException exception) {
            created = shares.findActiveForUpdate(target).orElseThrow(() -> exception);
        }
        audit.record(projectId, MODULE, "bim_lw.preview.share.create", "BIM_PREVIEW_SHARE",
            created.shareHandle(), userId, Map.of("revision", target.versionLabel()));
        return previewShare(created, userId);
    }

    @Transactional
    public PreviewShare extend(
        long userId,
        long projectId,
        String shareHandle,
        Instant expiresAt
    ) {
        requireViewer(userId, projectId);
        validateExpiry(expiresAt);
        ShareRecord share = requireManageable(userId, projectId, shareHandle);
        requireExactTarget(share);
        ShareRecord updated = shares.extend(share.id(), share.rowVersion(), expiresAt);
        audit.record(projectId, MODULE, "bim_lw.preview.share.extend", "BIM_PREVIEW_SHARE",
            shareHandle, userId, Map.of("expiresAt", expiresAt.toString()));
        return previewShare(updated, userId);
    }

    @Transactional
    public void revoke(long userId, long projectId, String shareHandle) {
        requireViewer(userId, projectId);
        ShareRecord share = requireManageable(userId, projectId, shareHandle);
        if (!shares.revoke(share.id(), share.rowVersion(), userId, "MANUAL")) {
            throw conflict();
        }
        audit.record(projectId, MODULE, "bim_lw.preview.share.revoke", "BIM_PREVIEW_SHARE",
            shareHandle, userId, Map.of());
    }

    @Transactional
    public PublicExchange exchange(String shareToken) {
        tokens.requireReady();
        ShareRecord share = shares.findByTokenHash(tokens.digest(shareToken))
            .orElseThrow(BimLwPreviewShareService::publicUnavailable);
        String expected = tokens.shareToken(share.shareHandle(), share.target());
        if (!constantEquals(expected, shareToken) || !active(share, true)) {
            throw publicUnavailable();
        }
        FixedReadyTarget target = requireExactTarget(share);
        String sessionToken = tokens.newSessionToken();
        Instant expiresAt = min(clock.instant().plus(SESSION_TTL), share.expiresAt());
        shares.insertSession(share.id(), tokens.digest(sessionToken), expiresAt);
        audit.record(target.projectId(), MODULE, "bim_lw.preview.public.exchange",
            "BIM_PREVIEW_SHARE", share.shareHandle(), null, Map.of());
        return new PublicExchange(sessionToken, expiresAt, publicContext(share));
    }

    @Transactional
    public PublicViewerContext context(String sessionToken) {
        SessionAccess access = requireSession(sessionToken);
        auditRead(access, "bim_lw.preview.public.context", Map.of());
        return publicContext(access.share());
    }

    @Transactional
    public PublicViewerManifest manifest(String sessionToken) {
        SessionAccess access = requireSession(sessionToken);
        List<PublicViewerManifestArtifact> artifacts = viewerStore
            .listArtifacts(access.target().artifactSetId())
            .stream()
            .filter(artifact -> PUBLIC_RESOURCE_CODES.contains(artifact.artifactCode()))
            .map(artifact -> new PublicViewerManifestArtifact(
                tokens.resourceHandle(
                    access.target().artifactSetDigest(), artifact.artifactCode().name()
                ),
                artifact.artifactCode().name(),
                artifact.contentType(),
                artifact.sizeBytes(),
                artifact.checksum(),
                resolveCosDirectUrl(access, artifact).map(URI::toString).orElse(null)
            ))
            .toList();
        String fragmentChecksum = artifacts.stream()
            .filter(item -> ViewerArtifactCode.FRAGMENTS_MODEL.name().equals(item.artifactCode()))
            .map(PublicViewerManifestArtifact::checksum)
            .filter(value -> value != null && value.matches("[a-f0-9]{64}"))
            .findFirst()
            .orElse(null);
        PublicViewerGeometryUnit geometryUnit = fragmentChecksum == null
            ? null
            : new PublicViewerGeometryUnit(
                "CONVERTER_GEOMETRY_FRAME", "m", 1.0d, fragmentChecksum
            );
        auditRead(access, "bim_lw.preview.public.manifest", Map.of("count", artifacts.size()));
        return new PublicViewerManifest(
            String.valueOf(access.target().projectId()),
            access.share().shareHandle(),
            access.target().modelName(),
            access.target().versionLabel(),
            access.share().expiresAt(),
            clock.instant(),
            geometryUnit,
            artifacts
        );
    }

    @Transactional
    SessionAccess requireActiveSession(String sessionToken) {
        return requireSession(sessionToken);
    }

    @Transactional
    String requireFragmentChecksum(SessionAccess access) {
        return viewerStore.listArtifacts(access.target().artifactSetId()).stream()
            .filter(artifact -> artifact.artifactCode() == ViewerArtifactCode.FRAGMENTS_MODEL)
            .map(BimLwV2ViewerStore.ArtifactRecord::checksum)
            .filter(value -> value != null && value.matches("[a-f0-9]{64}"))
            .findFirst()
            .orElseThrow(BimLwPreviewShareService::resourceNotFound);
    }

    @Transactional
    public PublicViewerResourceCatalog resources(String sessionToken) {
        SessionAccess access = requireSession(sessionToken);
        List<PublicViewerResource> resources = viewerStore
            .listArtifacts(access.target().artifactSetId())
            .stream()
            .filter(artifact -> PUBLIC_RESOURCE_CODES.contains(artifact.artifactCode()))
            .map(artifact -> new PublicViewerResource(
                tokens.resourceHandle(
                    access.target().artifactSetDigest(), artifact.artifactCode().name()
                ),
                artifact.artifactCode(), artifact.contentType(), artifact.sizeBytes()
            ))
            .toList();
        auditRead(access, "bim_lw.preview.public.resources", Map.of("count", resources.size()));
        return new PublicViewerResourceCatalog(resources);
    }

    @Transactional
    public PreviewComponentPage components(
        String sessionToken,
        String parentComponentRef,
        String search,
        int pageSize,
        String cursor
    ) {
        if (pageSize < 1 || pageSize > 200) {
            throw invalidQuery("pageSize 必须介于 1 和 200 之间");
        }
        SessionAccess access = requireSession(sessionToken);
        String parentLocalId = null;
        if (parentComponentRef != null && !parentComponentRef.isBlank()) {
            parentLocalId = shares.findComponent(
                access.target().artifactSetId(), parentComponentRef
            ).orElseThrow(BimLwPreviewShareService::componentNotFound).componentLocalId();
        }
        String normalizedSearch = normalizeSearch(search);
        long after = tokens.readComponentCursor(
            cursor, access.target().artifactSetId(), parentLocalId, normalizedSearch
        );
        var page = shares.pageComponents(
            access.target().artifactSetId(), parentLocalId, normalizedSearch, after, pageSize
        );
        List<PreviewComponentSummary> items = page.items().stream()
            .map(item -> component(access.target(), item))
            .toList();
        long last = page.items().isEmpty()
            ? after : page.items().getLast().rowId();
        String next = page.hasMore()
            ? tokens.componentCursor(
                last, access.target().artifactSetId(), parentLocalId, normalizedSearch
            ) : null;
        auditRead(access, normalizedSearch.isEmpty()
            ? "bim_lw.preview.public.component_tree"
            : "bim_lw.preview.public.component_search", Map.of("resultCount", items.size()));
        return new PreviewComponentPage(items, next, page.hasMore(), page.total());
    }

    @Transactional
    public PreviewComponentProperties properties(String sessionToken, String componentRef) {
        SessionAccess access = requireSession(sessionToken);
        var component = shares.findComponent(access.target().artifactSetId(), componentRef)
            .orElseThrow(BimLwPreviewShareService::componentNotFound);
        BimLwV2ViewerStore.ArtifactRecord artifact = artifact(
            access.target(), ViewerArtifactCode.PROPERTIES
        );
        List<PropertyGroup> groups = readProperties(artifact, component.componentLocalId());
        auditRead(access, "bim_lw.preview.public.component_properties", Map.of());
        return new PreviewComponentProperties(component.componentRef(), component.name(), groups);
    }

    private Optional<URI> resolveCosDirectUrl(
        SessionAccess access,
        BimLwV2ViewerStore.ArtifactRecord artifact
    ) {
        if (cosArtifactMirror == null || access.share().expiresAt() == null) {
            return Optional.empty();
        }
        Duration remaining = Duration.between(clock.instant(), access.share().expiresAt());
        if (remaining.isZero() || remaining.isNegative()) {
            return Optional.empty();
        }
        Duration ttl = remaining.compareTo(MAX_COS_REDIRECT_TTL) > 0
            ? MAX_COS_REDIRECT_TTL
            : remaining;
        return cosArtifactMirror.resolveCosObjectRef(
            access.target().projectId(), access.target().artifactSetDigest(), artifact.artifactCode()
        ).flatMap(ref -> cosArtifactMirror.signGet(ref, ttl));
    }

    @Transactional
    public Optional<URI> resolveCosRedirect(String sessionToken, String resourceHandle) {
        SessionAccess access = requireSession(sessionToken);
        BimLwV2ViewerStore.ArtifactRecord artifact = requirePublicResourceArtifact(access, resourceHandle);
        Optional<URI> signed = resolveCosDirectUrl(access, artifact);
        signed.ifPresent(uri -> auditRead(access, "bim_lw.preview.public.resource.redirect", Map.of(
            "artifactCode", artifact.artifactCode().name(),
            "source", "cos"
        )));
        return signed;
    }

    @Transactional
    public BimLwV2ViewerAccessService.AuthorizedArtifact openResource(
        String sessionToken,
        String resourceHandle,
        String rangeHeader
    ) {
        return openResource(sessionToken, resourceHandle, rangeHeader, true);
    }

    @Transactional
    public BimLwV2ViewerAccessService.AuthorizedArtifact openResource(
        String sessionToken,
        String resourceHandle,
        String rangeHeader,
        boolean allowCosMirror
    ) {
        SessionAccess access = requireSession(sessionToken);
        BimLwV2ViewerStore.ArtifactRecord artifact = requirePublicResourceArtifact(access, resourceHandle);
        BimLwV2ViewerRange.Resolved range = rangeHeader == null || rangeHeader.isBlank()
            ? new BimLwV2ViewerRange.Resolved(0, artifact.sizeBytes())
            : BimLwV2ViewerRange.resolve(rangeHeader, artifact.sizeBytes())
                .orElseThrow(() -> new BimLwV2ViewerRangeException(artifact.sizeBytes()));
        boolean partial = rangeHeader != null && !rangeHeader.isBlank();
        if (allowCosMirror) {
            StorageService.StoredRangeResource cosResource = openCosResource(
                access.target(), artifact, range
            );
            if (cosResource != null) {
                return ResourceHandoff.complete(cosResource.resource(), () -> {
                    auditRead(access, "bim_lw.preview.public.resource.read", Map.of(
                        "artifactCode", artifact.artifactCode().name(),
                        "partial", partial,
                        "source", "cos"
                    ));
                    return new BimLwV2ViewerAccessService.AuthorizedArtifact(cosResource, partial);
                });
            }
        }
        StorageService.StoredRangeResource resource = storage.openExactStoredObjectRange(
            artifact.storageObjectId(), artifact.contentType(), artifact.sizeBytes(),
            artifact.checksum(), range.offset(), range.length()
        );
        return ResourceHandoff.complete(resource.resource(), () -> {
            auditRead(access, "bim_lw.preview.public.resource.read", Map.of(
                "artifactCode", artifact.artifactCode().name(),
                "partial", partial
            ));
            return new BimLwV2ViewerAccessService.AuthorizedArtifact(
                resource, partial
            );
        });
    }

    @Transactional
    public BimLwV2ViewerAccessService.ArtifactProbe probeResource(
        String sessionToken,
        String resourceHandle
    ) {
        SessionAccess access = requireSession(sessionToken);
        BimLwV2ViewerStore.ArtifactRecord artifact = requirePublicResourceArtifact(access, resourceHandle);
        BimLwV2ViewerAccessService.ArtifactProbe cosProbe = probeCosResource(access.target(), artifact);
        if (cosProbe != null) {
            auditRead(access, "bim_lw.preview.public.resource.probe", Map.of(
                "artifactCode", artifact.artifactCode().name(),
                "source", "cos"
            ));
            return cosProbe;
        }
        try {
            StorageService.StoredRangeResource resource = storage.openExactStoredObjectRange(
                artifact.storageObjectId(), artifact.contentType(), artifact.sizeBytes(),
                artifact.checksum(), 0L, 1L
            );
            resource.resource().getInputStream().close();
            auditRead(access, "bim_lw.preview.public.resource.probe", Map.of(
                "artifactCode", artifact.artifactCode().name()
            ));
            return new BimLwV2ViewerAccessService.ArtifactProbe(
                resource.contentType(), resource.totalLength()
            );
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw resourceNotFound();
        }
    }

    private BimLwV2ViewerStore.ArtifactRecord requirePublicResourceArtifact(
        SessionAccess access,
        String resourceHandle
    ) {
        return viewerStore.listArtifacts(access.target().artifactSetId()).stream()
            .filter(candidate -> PUBLIC_RESOURCE_CODES.contains(candidate.artifactCode()))
            .filter(candidate -> tokens.resourceHandle(
                access.target().artifactSetDigest(), candidate.artifactCode().name()
            ).equals(resourceHandle))
            .findFirst().orElseThrow(BimLwPreviewShareService::resourceNotFound);
    }

    private StorageService.StoredRangeResource openCosResource(
        FixedReadyTarget target,
        BimLwV2ViewerStore.ArtifactRecord artifact,
        BimLwV2ViewerRange.Resolved range
    ) {
        if (cosArtifactMirror == null) {
            return null;
        }
        try {
            return cosArtifactMirror.resolveCosObjectRef(
                target.projectId(), target.artifactSetDigest(), artifact.artifactCode()
            ).flatMap(ref -> cosArtifactMirror.openRange(
                ref, artifact.contentType(), artifact.sizeBytes(), range.offset(), range.length()
            )).orElse(null);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private BimLwV2ViewerAccessService.ArtifactProbe probeCosResource(
        FixedReadyTarget target,
        BimLwV2ViewerStore.ArtifactRecord artifact
    ) {
        if (cosArtifactMirror == null) {
            return null;
        }
        try {
            return cosArtifactMirror.resolveCosObjectRef(
                target.projectId(), target.artifactSetDigest(), artifact.artifactCode()
            ).flatMap(ref -> cosArtifactMirror.probe(
                ref, artifact.contentType(), artifact.sizeBytes()
            )).orElse(null);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private SessionAccess requireSession(String token) {
        if (token == null || token.isBlank()) {
            throw publicUnavailable();
        }
        var session = shares.findSession(tokens.digest(token.trim()))
            .orElseThrow(BimLwPreviewShareService::publicUnavailable);
        if (!"ACTIVE".equals(session.sessionStatus())
            || session.sessionExpiresAt() == null
            || !session.sessionExpiresAt().isAfter(clock.instant())) {
            throw sessionExpired();
        }
        ShareRecord share = session.share();
        if (!active(share, true)) {
            throw publicUnavailable();
        }
        FixedReadyTarget target = requireExactTarget(share);
        shares.touchSession(session.sessionId());
        return new SessionAccess(session.sessionId(), share, target);
    }

    private FixedReadyTarget requireExactTarget(ShareRecord share) {
        FixedReadyTarget current = shares.requireFixedReady(
            share.target().projectId(), share.target().modelId(),
            share.target().revisionId(), ReadinessLevel.INTERACTIVE_READY, false
        );
        if (current.artifactSetId() != share.target().artifactSetId()
            || current.sourceObjectVersionId() != share.target().sourceObjectVersionId()
            || !current.artifactSetDigest().equals(share.target().artifactSetDigest())) {
            throw new BusinessException(
                "BIM_LW_PREVIEW_SHARE_SOURCE_INVALID",
                "该分享绑定的模型版本已不可用。",
                HttpStatus.GONE
            );
        }
        return current;
    }

    private void requireViewer(long userId, long projectId) {
        accounts.findById(userId)
            .filter(account -> "ACTIVE".equals(account.status()))
            .filter(account -> account.accountType() == UserAccountType.COMPANY)
            .orElseThrow(() -> new BusinessException(
                "CORE_AUTH_UNAUTHORIZED", "当前账号已失效，请重新登录", HttpStatus.UNAUTHORIZED
            ));
        projects.requireAccessibleProject(userId, projectId);
        authorization.requireAllowed(userId, projectId, VIEW_PERMISSION, "PROJECT");
    }

    private ShareRecord requireManageable(long userId, long projectId, String shareHandle) {
        ShareRecord share = shares.findByHandle(projectId, shareHandle).orElseThrow(
            BimLwPreviewShareService::notFound
        );
        boolean projectLeader = authorization.isAllowed(
            userId, projectId, PROJECT_MANAGE_PERMISSION, "PROJECT"
        );
        if (share.createdBy() != userId && !projectLeader) {
            throw new BusinessException(
                "BIM_LW_PREVIEW_SHARE_FORBIDDEN",
                "只能管理自己创建的分享；项目负责人可管理本项目分享。",
                HttpStatus.FORBIDDEN
            );
        }
        if (!active(share, true)) {
            throw new BusinessException(
                "BIM_LW_PREVIEW_SHARE_INACTIVE", "分享已失效。", HttpStatus.GONE
            );
        }
        return share;
    }

    private PreviewShare previewShare(ShareRecord share, long userId) {
        String token = tokens.shareToken(share.shareHandle(), share.target());
        if (!tokens.digest(token).equals(share.tokenHash())) {
            throw new IllegalStateException("BIM-LW preview share token binding drifted");
        }
        return new PreviewShare(
            share.shareHandle(), publicBaseUrl + "/public/model-preview#" + token,
            share.target().versionLabel(), share.expiresAt(), share.createdAt(),
            share.createdBy() == userId
        );
    }

    private boolean active(ShareRecord share, boolean expire) {
        boolean active = "ACTIVE".equals(share.status())
            && share.expiresAt() != null
            && share.expiresAt().isAfter(clock.instant());
        if (!active && expire && "ACTIVE".equals(share.status())) {
            shares.expire(share.id());
            audit.record(
                share.target().projectId(), MODULE, "bim_lw.preview.share.expire",
                "BIM_PREVIEW_SHARE", share.shareHandle(), null,
                Map.of("expiredAt", share.expiresAt().toString())
            );
        }
        return active;
    }

    private static boolean sameTarget(FixedReadyTarget left, FixedReadyTarget right) {
        return left.projectId() == right.projectId()
            && left.modelId() == right.modelId()
            && left.revisionId() == right.revisionId()
            && left.sourceObjectVersionId() == right.sourceObjectVersionId()
            && left.artifactSetId() == right.artifactSetId()
            && left.artifactSetDigest().equals(right.artifactSetDigest());
    }

    private PublicViewerContext publicContext(ShareRecord share) {
        return new PublicViewerContext(
            share.target().modelName(), share.target().versionLabel(), share.expiresAt(),
            ReadinessLevel.INTERACTIVE_READY, INTERACTIVE_CAPABILITIES
        );
    }

    private PreviewComponentSummary component(
        FixedReadyTarget target,
        BimLwPreviewShareStore.ComponentRecord component
    ) {
        String parent = component.parentLocalId() == null ? null
            : "bimcmp_" + tokens.digest(
                target.artifactSetId() + ":" + component.parentLocalId()
            );
        ComponentBounds bounds = component.minX() == null ? null : new ComponentBounds(
            new Vector3(component.minX(), component.minY(), component.minZ()),
            new Vector3(component.maxX(), component.maxY(), component.maxZ())
        );
        return new PreviewComponentSummary(
            component.componentRef(), parent, component.name(), component.category(),
            component.discipline(), component.floor(), component.externalId(), bounds,
            component.hasChildren()
        );
    }

    private List<PropertyGroup> readProperties(
        BimLwV2ViewerStore.ArtifactRecord artifact,
        String componentLocalId
    ) {
        try {
            StorageService.StoredRangeResource stored = storage.openExactStoredObjectRange(
                artifact.storageObjectId(), artifact.contentType(), artifact.sizeBytes(),
                artifact.checksum(), 0L, artifact.sizeBytes()
            );
            try (InputStream stream = stored.resource().getInputStream()) {
                JsonNode record = findPropertyRecord(stream, componentLocalId);
                if (record != null) {
                    return propertyGroups(record);
                }
            }
            throw componentNotFound();
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BusinessException(
                "BIM_LW_COMPONENT_PROPERTIES_UNAVAILABLE",
                "构件属性暂时不可读取。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
    }

    private JsonNode findPropertyRecord(InputStream stream, String componentLocalId)
        throws IOException {
        try (JsonParser parser = objectMapper.getFactory().createParser(stream)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new IOException("properties root must be an object");
            }
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                if (parser.currentToken() != JsonToken.FIELD_NAME) {
                    throw new IOException("properties root contains an invalid field");
                }
                String fieldName = parser.currentName();
                JsonToken valueToken = parser.nextToken();
                if (!"records".equals(fieldName)) {
                    parser.skipChildren();
                    continue;
                }
                if (valueToken != JsonToken.START_ARRAY) {
                    throw new IOException("properties records must be an array");
                }
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    if (parser.currentToken() != JsonToken.START_OBJECT) {
                        throw new IOException("property record must be an object");
                    }
                    JsonNode record = objectMapper.readTree(parser);
                    if (componentLocalId.equals(record.path("localId").asText())) {
                        return record;
                    }
                }
            }
            return null;
        }
    }

    private static List<PropertyGroup> propertyGroups(JsonNode record) {
        List<PropertyGroup> groups = new ArrayList<>();
        int count = 0;
        List<PropertyItem> attributes = new ArrayList<>();
        record.path("attributes").fields().forEachRemaining(entry ->
            attributes.add(new PropertyItem(entry.getKey(), displayValue(entry.getValue())))
        );
        if (!attributes.isEmpty()) {
            groups.add(new PropertyGroup("属性", attributes));
            count += attributes.size();
        }
        for (JsonNode set : record.path("propertySets")) {
            List<PropertyItem> items = new ArrayList<>();
            for (JsonNode property : set.path("properties")) {
                if (++count > MAX_PROPERTY_ITEMS) {
                    throw new BusinessException(
                        "BIM_LW_COMPONENT_PROPERTIES_TOO_LARGE",
                        "构件属性数量超过安全上限。",
                        HttpStatus.PRECONDITION_FAILED
                    );
                }
                String name = property.path("name").asText("属性");
                items.add(new PropertyItem(name, displayValue(property.get("value"))));
            }
            if (!items.isEmpty()) {
                groups.add(new PropertyGroup(set.path("name").asText("属性组"), items));
            }
        }
        return List.copyOf(groups);
    }

    private BimLwV2ViewerStore.ArtifactRecord artifact(
        FixedReadyTarget target,
        ViewerArtifactCode code
    ) {
        return viewerStore.listArtifacts(target.artifactSetId()).stream()
            .filter(candidate -> candidate.artifactCode() == code)
            .findFirst().orElseThrow(BimLwPreviewShareService::resourceNotFound);
    }

    private void auditRead(SessionAccess access, String action, Map<String, Object> details) {
        audit.record(
            access.target().projectId(), MODULE, action, "BIM_PREVIEW_SHARE",
            access.share().shareHandle(), null, details
        );
    }

    private void validateExpiry(Instant expiresAt) {
        Instant now = clock.instant();
        if (expiresAt == null || !expiresAt.isAfter(now)
            || expiresAt.isAfter(now.plus(MAX_SHARE_TTL))) {
            throw new BusinessException(
                "BIM_LW_PREVIEW_SHARE_EXPIRY_INVALID",
                "分享到期时间必须在未来 30 天内。",
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private static String normalizeSearch(String value) {
        if (value == null) return "";
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > 256) throw invalidQuery("构件搜索内容过长");
        return normalized;
    }

    private static String displayValue(JsonNode value) {
        if (value == null || value.isNull()) return "-";
        String display = value.isValueNode() ? value.asText() : value.toString();
        return display.isBlank() ? "-" : display;
    }

    private static boolean constantEquals(String left, String right) {
        return left != null && right != null && java.security.MessageDigest.isEqual(
            left.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
            right.getBytes(java.nio.charset.StandardCharsets.US_ASCII)
        );
    }

    private static Instant min(Instant left, Instant right) {
        return left.isBefore(right) ? left : right;
    }

    private static String normalizeBaseUrl(String value) {
        String normalized = value == null ? "" : value.trim();
        if (!normalized.startsWith("https://") || normalized.contains("#")
            || normalized.contains("?")) {
            throw new IllegalArgumentException("public Viewer base URL must be HTTPS");
        }
        return normalized.endsWith("/")
            ? normalized.substring(0, normalized.length() - 1) : normalized;
    }

    private static String modelHandle(long id) {
        return "bmm_" + sha("model:" + id);
    }

    private static String revisionHandle(long id) {
        return "bmr_" + sha("revision:" + id);
    }

    private static String sha(String value) {
        try {
            return java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))
            );
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static BusinessException notFound() {
        return new BusinessException(
            "BIM_LW_PREVIEW_MODEL_NOT_FOUND", "模型不存在或无权访问。", HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException publicUnavailable() {
        return new BusinessException(
            "BIM_LW_PREVIEW_SHARE_NOT_FOUND", "分享不存在或已经失效。", HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException sessionExpired() {
        return new BusinessException(
            "BIM_LW_PUBLIC_VIEWER_SESSION_EXPIRED",
            "预览会话已过期，请重新打开分享链接。",
            HttpStatus.UNAUTHORIZED
        );
    }

    private static BusinessException componentNotFound() {
        return new BusinessException(
            "BIM_LW_COMPONENT_NOT_FOUND", "固定版本中不存在该构件。", HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "BIM_LW_VIEWER_RESOURCE_NOT_FOUND", "模型资源不存在或已经失效。", HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException invalidQuery(String message) {
        return new BusinessException(
            "BIM_LW_COMPONENT_QUERY_INVALID", message, HttpStatus.BAD_REQUEST
        );
    }

    private static BusinessException conflict() {
        return new BusinessException(
            "BIM_LW_PREVIEW_SHARE_CONFLICT", "分享状态已变化，请刷新后重试。",
            HttpStatus.CONFLICT
        );
    }

    public record PublicExchange(
        String sessionToken,
        Instant sessionExpiresAt,
        PublicViewerContext context
    ) {
    }

    public record PublicViewerManifestArtifact(
        String resourceHandle,
        String artifactCode,
        String contentType,
        long sizeBytes,
        String checksum,
        String directUrl
    ) {
        public PublicViewerManifestArtifact(
            String resourceHandle,
            String artifactCode,
            String contentType,
            long sizeBytes,
            String checksum
        ) {
            this(resourceHandle, artifactCode, contentType, sizeBytes, checksum, null);
        }
    }

    public record PublicViewerGeometryUnit(
        String evidence,
        String symbol,
        double metersPerUnit,
        String fragmentSha256
    ) {
    }

    public record PublicViewerManifest(
        String projectId,
        String shareHandle,
        String modelName,
        String versionLabel,
        Instant expiresAt,
        Instant serverNow,
        PublicViewerGeometryUnit geometryUnit,
        List<PublicViewerManifestArtifact> artifacts
    ) {
    }

    record SessionAccess(
        long sessionId,
        ShareRecord share,
        FixedReadyTarget target
    ) {
    }
}
