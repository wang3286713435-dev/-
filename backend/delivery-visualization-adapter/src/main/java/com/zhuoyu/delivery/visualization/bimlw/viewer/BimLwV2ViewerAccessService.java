package com.zhuoyu.delivery.visualization.bimlw.viewer;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifact;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCode;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCatalog;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ComponentPage;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ComponentRow;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.StandardMappingStatus;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ReadyModelPage;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ReadyModelSummary;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerLaunch;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerSession;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ReadinessLevel;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareStore;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareStore.FixedReadyTarget;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.text.Normalizer;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BimLwV2ViewerAccessService {

    private static final String VIEW_PERMISSION = "BIM:VIEW_LIGHTWEIGHT:PROJECT";
    private static final Set<ViewerAction> VIEW_ACTIONS = Set.of(
        ViewerAction.VIEW_MODEL,
        ViewerAction.VIEW_COMPONENT_LIST,
        ViewerAction.VIEW_COMPONENT_PROPERTIES
    );
    private static final Set<ViewerAction> GEOMETRY_ACTIONS = Set.of(
        ViewerAction.VIEW_MODEL
    );
    private static final Duration LAUNCH_TTL = Duration.ofSeconds(60);
    private static final Duration SESSION_TTL = Duration.ofMinutes(15);

    private final UserAccountRepository accounts;
    private final ProjectAccessApplicationService projects;
    private final AuthorizationGateway authorization;
    private final BimLwV2ViewerStore store;
    private final BimLwPreviewShareStore previewStore;
    private final StorageService storage;
    private final BimLwV2ViewerTokens tokens;
    private final Clock clock;

    @Autowired
    public BimLwV2ViewerAccessService(
        UserAccountRepository accounts,
        ProjectAccessApplicationService projects,
        AuthorizationGateway authorization,
        BimLwV2ViewerStore store,
        BimLwPreviewShareStore previewStore,
        StorageService storage,
        BimLwV2ViewerTokens tokens
    ) {
        this(
            accounts, projects, authorization, store, previewStore, storage,
            tokens, Clock.systemUTC()
        );
    }

    BimLwV2ViewerAccessService(
        UserAccountRepository accounts,
        ProjectAccessApplicationService projects,
        AuthorizationGateway authorization,
        BimLwV2ViewerStore store,
        BimLwPreviewShareStore previewStore,
        StorageService storage,
        BimLwV2ViewerTokens tokens,
        Clock clock
    ) {
        this.accounts = accounts;
        this.projects = projects;
        this.authorization = authorization;
        this.store = store;
        this.previewStore = previewStore;
        this.storage = storage;
        this.tokens = tokens;
        this.clock = clock;
    }

    @Transactional
    public ViewerLaunch issueLaunch(
        long userId,
        long projectId,
        long modelId,
        long revisionId,
        BimLwV2ViewerSurface surface
    ) {
        UserAccount account = requireViewer(userId, projectId);
        BimLwV2ViewerStore.ReadyTarget target = requireCompleteTarget(
            projectId, modelId, revisionId
        );
        return createLaunch(userId, account, target, surface, VIEW_ACTIONS);
    }

    @Transactional
    public ViewerLaunch issueLaunchForSource(
        long userId,
        long projectId,
        long modelId,
        long revisionId,
        long sourceObjectVersionId,
        BimLwV2ViewerSurface surface
    ) {
        UserAccount account = requireViewer(userId, projectId);
        BimLwV2ViewerStore.ReadyTarget target = requireCompleteTarget(
            projectId, modelId, revisionId
        );
        requireSourceObjectVersion(target, sourceObjectVersionId);
        return createLaunch(userId, account, target, surface, VIEW_ACTIONS);
    }

    @Transactional
    public ViewerLaunch issueGeometryLaunch(
        long userId,
        long projectId,
        String modelReference,
        String revisionReference,
        BimLwV2ViewerSurface surface
    ) {
        UserAccount account = requireViewer(userId, projectId);
        long modelId = previewStore.resolveModelId(projectId, modelReference);
        long revisionId = previewStore.resolveRevisionId(
            projectId, modelId, revisionReference
        );
        FixedReadyTarget fixed = previewStore.requireFixedReady(
            projectId, modelId, revisionId, ReadinessLevel.GEOMETRY_READY, true
        );
        return createLaunch(
            userId, account, readyTarget(fixed), surface,
            interactiveTarget(fixed) ? VIEW_ACTIONS : GEOMETRY_ACTIONS
        );
    }

    private ViewerLaunch createLaunch(
        long userId,
        UserAccount account,
        BimLwV2ViewerStore.ReadyTarget target,
        BimLwV2ViewerSurface surface,
        Set<ViewerAction> actions
    ) {
        String launchCode = tokens.newLaunchCode();
        Instant expiresAt = clock.instant().plus(LAUNCH_TTL);
        store.createLaunch(new BimLwV2ViewerStore.LaunchRecord(
            tokens.digest(launchCode),
            userId,
            account.authVersion(),
            surface,
            target.projectId(),
            target.modelId(),
            target.fileId(),
            target.revisionId(),
            target.sourceObjectVersionId(),
            target.artifactSetId(),
            target.artifactSetDigest(),
            target.pointerEpoch(),
            expiresAt
        ));
        return new ViewerLaunch(
            launchCode,
            Long.toString(target.projectId()),
            Long.toString(target.modelId()),
            Long.toString(target.revisionId()),
            target.artifactSetDigest(),
            expiresAt,
            actions
        );
    }

    @Transactional(readOnly = true)
    public boolean isReady(
        long userId,
        long projectId,
        long modelId,
        long revisionId
    ) {
        requireViewer(userId, projectId);
        try {
            peekCompleteTarget(projectId, modelId, revisionId);
            return true;
        } catch (BusinessException unavailable) {
            if ("BIM_LW_VIEWER_NOT_READY".equals(unavailable.getCode())
                || "BIM_LW_VIEWER_SOURCE_CHANGED".equals(unavailable.getCode())) {
                return false;
            }
            throw unavailable;
        }
    }

    @Transactional(readOnly = true)
    public boolean isReadyForSource(
        long userId,
        long projectId,
        long modelId,
        long revisionId,
        long sourceObjectVersionId
    ) {
        requireViewer(userId, projectId);
        try {
            BimLwV2ViewerStore.ReadyTarget target = peekCompleteTarget(
                projectId, modelId, revisionId
            );
            requireSourceObjectVersion(target, sourceObjectVersionId);
            return true;
        } catch (BusinessException unavailable) {
            if ("BIM_LW_VIEWER_NOT_READY".equals(unavailable.getCode())
                || "BIM_LW_VIEWER_SOURCE_CHANGED".equals(unavailable.getCode())) {
                return false;
            }
            throw unavailable;
        }
    }

    @Transactional(readOnly = true)
    public ReadyModelPage readyModels(
        long userId,
        long projectId,
        int pageSize,
        String cursor
    ) {
        requireViewer(userId, projectId);
        if (pageSize < 1 || pageSize > 100) {
            throw invalidReadyModelQuery("pageSize 必须介于 1 和 100 之间");
        }
        long afterModelId;
        try {
            afterModelId = cursor == null || cursor.isBlank()
                ? 0L
                : tokens.readyModelCursorPosition(cursor, projectId);
        } catch (IllegalArgumentException exception) {
            throw invalidReadyModelQuery("READY 模型列表游标已失效，请重新加载");
        }
        var fetched = store.listReadyModels(projectId, afterModelId, pageSize + 1);
        boolean hasMore = fetched.size() > pageSize;
        var rows = fetched.subList(0, Math.min(pageSize, fetched.size()));
        var items = rows.stream().map(row -> new ReadyModelSummary(
            Long.toString(row.modelId()),
            Long.toString(row.revisionId()),
            row.modelName(),
            row.revisionLabel(),
            row.originalName(),
            row.componentCount(),
            row.artifactSetDigest(),
            row.readyAt()
        )).toList();
        String nextCursor = hasMore
            ? tokens.newReadyModelCursor(rows.getLast().modelId(), projectId)
            : null;
        return new ReadyModelPage(
            Long.toString(projectId),
            items,
            nextCursor,
            hasMore,
            store.countReadyModels(projectId)
        );
    }

    @Transactional
    public ViewerSession exchangeLaunch(
        long userId,
        long projectId,
        String launchCode,
        BimLwV2ViewerSurface surface
    ) {
        UserAccount account = requireViewer(userId, projectId);
        Instant now = clock.instant();
        String sessionHandle = tokens.newSessionHandle();
        BimLwV2ViewerStore.SessionRecord session = store.consumeLaunch(
            tokens.digest(launchCode),
            userId,
            projectId,
            surface,
            now,
            tokens.digest(sessionHandle),
            now.plus(SESSION_TTL)
        );
        requireCurrent(session, account);
        Set<ViewerAction> actions = interactive(session)
            ? VIEW_ACTIONS : GEOMETRY_ACTIONS;
        return new ViewerSession(
            sessionHandle,
            Long.toString(session.projectId()),
            Long.toString(session.modelId()),
            Long.toString(session.revisionId()),
            session.artifactSetDigest(),
            session.expiresAt(),
            actions
        );
    }

    @Transactional(readOnly = true)
    public ViewerArtifactCatalog catalog(
        long userId,
        long projectId,
        String sessionHandle,
        BimLwV2ViewerSurface surface
    ) {
        BimLwV2ViewerStore.SessionRecord session = requireViewerSession(
            userId, projectId, sessionHandle, surface
        );
        var artifacts = authorizedArtifacts(session).stream()
            .sorted(Comparator.comparing(record -> record.artifactCode().ordinal()))
            .map(record -> new ViewerArtifact(
                artifactHandle(session, record),
                record.artifactCode(),
                record.contentType(),
                record.sizeBytes(),
                record.checksum(),
                true
            ))
            .toList();
        return new ViewerArtifactCatalog(
            Long.toString(session.projectId()),
            Long.toString(session.modelId()),
            Long.toString(session.revisionId()),
            session.artifactSetDigest(),
            artifacts
        );
    }

    @Transactional(readOnly = true)
    public ViewerArtifactCatalog catalogWithViewerSession(
        long projectId,
        String sessionHandle,
        BimLwV2ViewerSurface surface
    ) {
        BimLwV2ViewerStore.SessionRecord session = requireViewerSession(
            projectId, sessionHandle, surface
        );
        var artifacts = authorizedArtifacts(session).stream()
            .sorted(Comparator.comparing(record -> record.artifactCode().ordinal()))
            .map(record -> new ViewerArtifact(
                artifactHandle(session, record),
                record.artifactCode(),
                record.contentType(),
                record.sizeBytes(),
                record.checksum(),
                true
            ))
            .toList();
        return new ViewerArtifactCatalog(
            Long.toString(session.projectId()),
            Long.toString(session.modelId()),
            Long.toString(session.revisionId()),
            session.artifactSetDigest(),
            artifacts
        );
    }

    @Transactional(readOnly = true)
    public AuthorizedArtifact openArtifact(
        long userId,
        long projectId,
        String sessionHandle,
        String artifactHandle,
        BimLwV2ViewerSurface surface,
        String rangeHeader
    ) {
        BimLwV2ViewerStore.SessionRecord session = requireViewerSession(
            userId, projectId, sessionHandle, surface
        );
        return openAuthorizedArtifact(session, artifactHandle, rangeHeader);
    }

    @Transactional(readOnly = true)
    public AuthorizedArtifact openArtifactWithViewerSession(
        long projectId,
        String sessionHandle,
        String artifactHandle,
        BimLwV2ViewerSurface surface,
        String rangeHeader
    ) {
        BimLwV2ViewerStore.SessionRecord session = requireViewerSession(
            projectId, sessionHandle, surface
        );
        return openAuthorizedArtifact(session, artifactHandle, rangeHeader);
    }

    @Transactional(readOnly = true)
    public ArtifactProbe probeArtifact(
        long userId,
        long projectId,
        String sessionHandle,
        String artifactHandle,
        BimLwV2ViewerSurface surface
    ) {
        BimLwV2ViewerStore.SessionRecord session = requireViewerSession(
            userId, projectId, sessionHandle, surface
        );
        return probeAuthorizedArtifact(session, artifactHandle);
    }

    @Transactional(readOnly = true)
    public ArtifactProbe probeArtifactWithViewerSession(
        long projectId,
        String sessionHandle,
        String artifactHandle,
        BimLwV2ViewerSurface surface
    ) {
        BimLwV2ViewerStore.SessionRecord session = requireViewerSession(
            projectId, sessionHandle, surface
        );
        return probeAuthorizedArtifact(session, artifactHandle);
    }

    @Transactional(readOnly = true)
    public ComponentPage components(
        long userId,
        long projectId,
        String sessionHandle,
        BimLwV2ViewerSurface surface,
        String search,
        int pageSize,
        String cursor
    ) {
        if (pageSize < 1 || pageSize > 200) {
            throw invalidComponentQuery("pageSize 必须介于 1 和 200 之间");
        }
        String normalizedSearch = normalizeSearch(search);
        BimLwV2ViewerStore.SessionRecord session = requireViewerSession(
            userId, projectId, sessionHandle, surface
        );
        requireInteractive(session);
        return componentPage(session, sessionHandle, normalizedSearch, pageSize, cursor);
    }

    @Transactional(readOnly = true)
    public ComponentPage componentsWithViewerSession(
        long projectId,
        String sessionHandle,
        BimLwV2ViewerSurface surface,
        String search,
        int pageSize,
        String cursor
    ) {
        if (pageSize < 1 || pageSize > 200) {
            throw invalidComponentQuery("pageSize 必须介于 1 和 200 之间");
        }
        BimLwV2ViewerStore.SessionRecord session = requireViewerSession(
            projectId, sessionHandle, surface
        );
        requireInteractive(session);
        return componentPage(
            session, sessionHandle, normalizeSearch(search), pageSize, cursor
        );
    }

    private ComponentPage componentPage(
        BimLwV2ViewerStore.SessionRecord session,
        String sessionHandle,
        String normalizedSearch,
        int pageSize,
        String cursor
    ) {
        String sessionHash = tokens.digest(sessionHandle);
        String queryFingerprint = tokens.digest(normalizedSearch + ":" + pageSize);
        long afterRowId;
        try {
            afterRowId = cursor == null || cursor.isBlank()
                ? 0L
                : tokens.componentCursorPosition(
                    cursor,
                    session.artifactSetDigest(),
                    sessionHash,
                    queryFingerprint
                );
        } catch (IllegalArgumentException exception) {
            throw invalidComponentQuery("构件列表游标已失效，请重新加载");
        }
        BimLwV2ViewerStore.ComponentProjectionPage page = store.listComponents(
            session.artifactSetId(),
            afterRowId,
            pageSize,
            normalizedSearch
        );
        var rows = page.rows().stream().map(row -> {
            StandardMappingStatus status = StandardMappingStatus.valueOf(
                row.mappingStatus()
            );
            String name = row.componentName() == null
                ? row.componentLocalId()
                : row.componentName();
            return new ComponentRow(
                status == StandardMappingStatus.MAPPED ? row.componentUuid() : null,
                null,
                row.componentLocalId(),
                name,
                row.componentCategory(),
                row.componentType(),
                row.floorName(),
                status == StandardMappingStatus.MAPPED
                    ? row.componentLocalCode()
                    : null,
                row.sourceStableId(),
                status
            );
        }).toList();
        long lastRowId = page.rows().isEmpty()
            ? afterRowId
            : page.rows().getLast().rowId();
        String nextCursor = page.hasMore()
            ? tokens.newComponentCursor(
                lastRowId,
                session.artifactSetDigest(),
                sessionHash,
                queryFingerprint
            )
            : null;
        return new ComponentPage(
            Long.toString(session.projectId()),
            Long.toString(session.modelId()),
            Long.toString(session.revisionId()),
            null,
            rows,
            nextCursor,
            page.hasMore(),
            page.total()
        );
    }

    private AuthorizedArtifact openAuthorizedArtifact(
        BimLwV2ViewerStore.SessionRecord session,
        String artifactHandle,
        String rangeHeader
    ) {
        BimLwV2ViewerStore.ArtifactRecord artifact = requireArtifact(
            session,
            artifactHandle
        );
        BimLwV2ViewerRange.Resolved range = rangeHeader == null
            || rangeHeader.isBlank()
            ? new BimLwV2ViewerRange.Resolved(0L, artifact.sizeBytes())
            : BimLwV2ViewerRange.resolve(rangeHeader, artifact.sizeBytes())
                .orElseThrow(() -> new BimLwV2ViewerRangeException(
                    artifact.sizeBytes()
                ));
        try {
            StorageService.StoredRangeResource resource = storage.openExactStoredObjectRange(
                artifact.storageObjectId(),
                artifact.contentType(),
                artifact.sizeBytes(),
                artifact.checksum(),
                range.offset(),
                range.length()
            );
            return new AuthorizedArtifact(
                resource,
                rangeHeader != null && !rangeHeader.isBlank()
            );
        } catch (BusinessException exception) {
            throw artifactUnavailable();
        }
    }

    private ArtifactProbe probeAuthorizedArtifact(
        BimLwV2ViewerStore.SessionRecord session,
        String artifactHandle
    ) {
        BimLwV2ViewerStore.ArtifactRecord artifact = requireArtifact(
            session,
            artifactHandle
        );
        try {
            StorageService.StoredRangeResource resource = storage.openExactStoredObjectRange(
                artifact.storageObjectId(), artifact.contentType(),
                artifact.sizeBytes(), artifact.checksum(), 0L, 1L
            );
            resource.resource().getInputStream().close();
            return new ArtifactProbe(resource.contentType(), resource.totalLength());
        } catch (Exception exception) {
            throw artifactUnavailable();
        }
    }

    private BimLwV2ViewerStore.SessionRecord requireViewerSession(
        long userId,
        long projectId,
        String sessionHandle,
        BimLwV2ViewerSurface surface
    ) {
        UserAccount account = requireViewer(userId, projectId);
        BimLwV2ViewerStore.SessionRecord session = store.requireSession(
            tokens.digest(sessionHandle), userId, projectId, surface, clock.instant()
        );
        requireCurrent(session, account);
        return session;
    }

    private BimLwV2ViewerStore.SessionRecord requireViewerSession(
        long projectId,
        String sessionHandle,
        BimLwV2ViewerSurface surface
    ) {
        BimLwV2ViewerStore.SessionRecord session = store.requireSessionByHandle(
            tokens.digest(sessionHandle), projectId, surface, clock.instant()
        );
        UserAccount account = requireViewer(session.userId(), projectId);
        requireCurrent(session, account);
        return session;
    }

    private BimLwV2ViewerStore.ArtifactRecord requireArtifact(
        BimLwV2ViewerStore.SessionRecord session,
        String artifactHandle
    ) {
        return authorizedArtifacts(session).stream()
            .filter(record -> artifactHandle(session, record).equals(artifactHandle))
            .findFirst()
            .orElseThrow(() -> new BusinessException(
                "BIM_LW_VIEWER_ARTIFACT_NOT_FOUND",
                "轻量化产物不存在或无权读取",
                HttpStatus.NOT_FOUND
            ));
    }

    private List<BimLwV2ViewerStore.ArtifactRecord> authorizedArtifacts(BimLwV2ViewerStore.SessionRecord session) {
        boolean full = interactive(session);
        return store.listArtifacts(session.artifactSetId()).stream()
            .filter(record -> full || record.artifactCode() == ViewerArtifactCode.FRAGMENTS_MODEL)
            .toList();
    }

    private static String normalizeSearch(String search) {
        if (search == null) {
            return "";
        }
        String normalized = Normalizer.normalize(search, Normalizer.Form.NFKC)
            .trim()
            .toLowerCase(Locale.ROOT);
        if (normalized.length() > 256) {
            throw invalidComponentQuery("构件搜索内容过长");
        }
        return normalized;
    }

    private static BusinessException invalidComponentQuery(String message) {
        return new BusinessException(
            "BIM_LW_VIEWER_COMPONENT_QUERY_INVALID",
            message,
            HttpStatus.BAD_REQUEST
        );
    }

    private static BusinessException invalidReadyModelQuery(String message) {
        return new BusinessException(
            "BIM_LW_VIEWER_READY_MODEL_QUERY_INVALID",
            message,
            HttpStatus.BAD_REQUEST
        );
    }

    private UserAccount requireViewer(long userId, long projectId) {
        UserAccount account = accounts.findById(userId)
            .filter(candidate -> "ACTIVE".equals(candidate.status()))
            .filter(candidate -> candidate.accountType() == UserAccountType.COMPANY)
            .orElseThrow(() -> new BusinessException(
                "CORE_AUTH_UNAUTHORIZED",
                "当前账号已失效，请重新登录",
                HttpStatus.UNAUTHORIZED
            ));
        projects.requireAccessibleProject(userId, projectId);
        authorization.requireAllowed(userId, projectId, VIEW_PERMISSION, "PROJECT");
        return account;
    }

    private BimLwV2ViewerStore.ReadyTarget requireCompleteTarget(
        long projectId,
        long modelId,
        long revisionId
    ) {
        return completeTarget(projectId, modelId, revisionId, true);
    }

    private BimLwV2ViewerStore.ReadyTarget peekCompleteTarget(
        long projectId,
        long modelId,
        long revisionId
    ) {
        return completeTarget(projectId, modelId, revisionId, false);
    }

    private BimLwV2ViewerStore.ReadyTarget completeTarget(
        long projectId,
        long modelId,
        long revisionId,
        boolean lock
    ) {
        BimLwV2ViewerStore.ReadyTarget target = lock
            ? store.requireReady(projectId, modelId, revisionId)
            : store.peekReady(projectId, modelId, revisionId);
        if (store.listArtifacts(target.artifactSetId()).size()
            != com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCode
                .values().length) {
            throw sourceChanged();
        }
        return target;
    }

    private static void requireSourceObjectVersion(
        BimLwV2ViewerStore.ReadyTarget target,
        long sourceObjectVersionId
    ) {
        if (target.sourceObjectVersionId() != sourceObjectVersionId) {
            throw sourceChanged();
        }
    }

    private void requireCurrent(
        BimLwV2ViewerStore.SessionRecord session,
        UserAccount account
    ) {
        if (!account.authVersion().equals(session.accountAuthVersion())) {
            throw new BusinessException(
                "CORE_AUTH_UNAUTHORIZED",
                "当前会话已失效，请重新登录",
                HttpStatus.UNAUTHORIZED
            );
        }
        FixedReadyTarget fixed = previewStore.requireFixedReady(
            session.projectId(), session.modelId(), session.revisionId(),
            ReadinessLevel.GEOMETRY_READY, false
        );
        BimLwV2ViewerStore.ReadyTarget current = readyTarget(fixed);
        if (current.fileId() != session.fileId()
            || current.sourceObjectVersionId() != session.sourceObjectVersionId()
            || current.artifactSetId() != session.artifactSetId()
            || current.pointerEpoch() != session.pointerEpoch()
            || !current.artifactSetDigest().equals(session.artifactSetDigest())) {
            throw sourceChanged();
        }
    }

    private boolean interactive(BimLwV2ViewerStore.SessionRecord session) {
        try {
            FixedReadyTarget target = previewStore.requireFixedReady(
                session.projectId(), session.modelId(), session.revisionId(),
                ReadinessLevel.INTERACTIVE_READY, false
            );
            return exact(session, readyTarget(target));
        } catch (BusinessException unavailable) {
            if ("BIM_LW_INTERACTIVE_NOT_READY".equals(unavailable.getCode())) {
                return false;
            }
            throw unavailable;
        }
    }

    private boolean interactiveTarget(FixedReadyTarget geometry) {
        try {
            FixedReadyTarget interactive = previewStore.requireFixedReady(
                geometry.projectId(), geometry.modelId(), geometry.revisionId(),
                ReadinessLevel.INTERACTIVE_READY, false
            );
            return sameTarget(geometry, interactive);
        } catch (BusinessException unavailable) {
            if ("BIM_LW_INTERACTIVE_NOT_READY".equals(unavailable.getCode())) {
                return false;
            }
            throw unavailable;
        }
    }

    private void requireInteractive(BimLwV2ViewerStore.SessionRecord session) {
        if (!interactive(session)) {
            throw new BusinessException(
                "BIM_LW_VIEWER_COMPONENTS_NOT_READY",
                "当前模型仅支持几何预览，构件树和属性仍在准备中。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
    }

    private static boolean exact(
        BimLwV2ViewerStore.SessionRecord session,
        BimLwV2ViewerStore.ReadyTarget target
    ) {
        return target.fileId() == session.fileId()
            && target.sourceObjectVersionId() == session.sourceObjectVersionId()
            && target.artifactSetId() == session.artifactSetId()
            && target.pointerEpoch() == session.pointerEpoch()
            && target.artifactSetDigest().equals(session.artifactSetDigest());
    }

    private static boolean sameTarget(FixedReadyTarget left, FixedReadyTarget right) {
        return left.fileId() == right.fileId()
            && left.sourceObjectVersionId() == right.sourceObjectVersionId()
            && left.artifactSetId() == right.artifactSetId()
            && left.pointerEpoch() == right.pointerEpoch()
            && left.artifactSetDigest().equals(right.artifactSetDigest());
    }

    private static BimLwV2ViewerStore.ReadyTarget readyTarget(FixedReadyTarget target) {
        return new BimLwV2ViewerStore.ReadyTarget(
            target.projectId(), target.modelId(), target.fileId(), target.revisionId(),
            target.sourceObjectVersionId(), target.artifactSetId(),
            target.artifactSetDigest(), target.pointerEpoch()
        );
    }

    private String artifactHandle(
        BimLwV2ViewerStore.SessionRecord session,
        BimLwV2ViewerStore.ArtifactRecord artifact
    ) {
        return "bimart_" + tokens.digest(
            session.id() + ":" + session.artifactSetId() + ":"
                + artifact.artifactCode() + ":" + artifact.checksum() + ":"
                + artifact.storageObjectVersionId()
        );
    }

    private static BusinessException sourceChanged() {
        return new BusinessException(
            "BIM_LW_VIEWER_SOURCE_CHANGED",
            "模型版本或轻量化产物已变化，请重新进入",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException artifactUnavailable() {
        return new BusinessException(
            "BIM_LW_VIEWER_ARTIFACT_UNAVAILABLE",
            "轻量化产物当前不可读取",
            HttpStatus.PRECONDITION_FAILED
        );
    }

    public record AuthorizedArtifact(
        StorageService.StoredRangeResource resource,
        boolean partial
    ) {
    }

    public record ArtifactProbe(String contentType, long totalLength) {
    }
}
