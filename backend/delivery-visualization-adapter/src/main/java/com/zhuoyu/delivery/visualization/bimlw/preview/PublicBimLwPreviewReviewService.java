package com.zhuoyu.delivery.visualization.bimlw.preview;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayPublicService;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayPublicService.OverlaySessionAccess;
import com.zhuoyu.delivery.visualization.bimlw.overlay.BimOverlayStore.OverlayViewpointRecord;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareService.SessionAccess;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewStore.GuestAccountRecord;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewStore.ReviewSessionRecord;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewStore.ViewpointRecord;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PublicBimLwPreviewReviewService {

    public static final String REVIEW_COOKIE_NAME = "__Host-zhuoyu-bim-review";
    private static final String MODULE = "visualization-adapter";
    private static final Duration REVIEW_SESSION_TTL = Duration.ofHours(24);
    private static final Duration HANDOFF_TTL = Duration.ofSeconds(60);
    private static final Duration RATE_LIMIT_WINDOW = Duration.ofMinutes(10);
    private static final int MAX_LOGIN_ATTEMPTS = 12;
    private static final int MAX_VIEWPOINTS_PER_SHARE = 2000;
    private static final int MAX_PAYLOAD_BYTES = 16 * 1024 * 1024;
    private static final Pattern USERNAME_PATTERN = Pattern.compile("[a-zA-Z0-9._-]{1,64}");
    private static final Pattern VIEWPOINT_ID_PATTERN = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern DIGEST_PATTERN = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern IDEMPOTENCY_PATTERN = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");
    private static final HexFormat HEX = HexFormat.of();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final BimLwPreviewShareService shareService;
    private final PublicBimLwPreviewReviewStore store;
    private final UserAccountRepository coreUsers;
    private final PasswordEncoder passwordEncoder;
    private final AuditLogApplicationService audit;
    private final ObjectMapper objectMapper;
    private final ObjectMapper canonicalMapper;
    private final Clock clock;
    private final String dummyBcryptHash;
    private final ConcurrentHashMap<String, AttemptWindow> attempts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, HandoffGrant> handoffs = new ConcurrentHashMap<>();
    private BimOverlayPublicService overlayService;

    @Autowired(required = false)
    public void setOverlayService(BimOverlayPublicService overlayService) {
        this.overlayService = overlayService;
    }

    private Optional<OverlaySessionAccess> findOverlayAccess(String previewSessionToken) {
        return overlayService == null ? Optional.empty() : overlayService.findActiveOverlaySession(previewSessionToken);
    }

    public ReviewSessionRecord requireAuthenticatedSessionForOverlay(String reviewSessionToken) {
        return requireReviewSession(reviewSessionToken);
    }

    @Autowired
    public PublicBimLwPreviewReviewService(
        BimLwPreviewShareService shareService,
        PublicBimLwPreviewReviewStore store,
        UserAccountRepository coreUsers,
        PasswordEncoder passwordEncoder,
        AuditLogApplicationService audit,
        ObjectMapper objectMapper
    ) {
        this(shareService, store, coreUsers, passwordEncoder, audit, objectMapper, Clock.systemUTC());
    }

    PublicBimLwPreviewReviewService(
        BimLwPreviewShareService shareService,
        PublicBimLwPreviewReviewStore store,
        UserAccountRepository coreUsers,
        PasswordEncoder passwordEncoder,
        AuditLogApplicationService audit,
        ObjectMapper objectMapper,
        Clock clock
    ) {
        this.shareService = shareService;
        this.store = store;
        this.coreUsers = coreUsers;
        this.passwordEncoder = passwordEncoder;
        this.audit = audit;
        this.objectMapper = objectMapper;
        this.canonicalMapper = objectMapper.copy()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
        this.clock = clock;
        this.dummyBcryptHash = passwordEncoder.encode("dummy-constant-time-" + randomHex(16));
    }

    @Transactional
    public ReviewSessionState currentSession(String previewSessionToken, String reviewSessionToken) {
        Optional<OverlaySessionAccess> overlayOpt = findOverlayAccess(previewSessionToken);
        if (overlayOpt.isPresent()) {
            Optional<ReviewSessionRecord> active = findActiveReviewSession(reviewSessionToken);
            return new ReviewSessionState(
                String.valueOf(overlayOpt.get().overlay().projectId()),
                active.map(PublicBimLwPreviewReviewService::toUserDto).orElse(null)
            );
        }
        SessionAccess access = shareService.requireActiveSession(previewSessionToken);
        Optional<ReviewSessionRecord> active = findActiveReviewSession(reviewSessionToken);
        return new ReviewSessionState(
            String.valueOf(access.target().projectId()),
            active.map(PublicBimLwPreviewReviewService::toUserDto).orElse(null)
        );
    }

    @Transactional
    public IssuedReviewLogin login(
        String previewSessionToken,
        String existingReviewSessionToken,
        String rawUsername,
        String rawPassword
    ) {
        Optional<OverlaySessionAccess> overlayOpt = findOverlayAccess(previewSessionToken);
        long scopeId;
        long projectId;
        String shareHandle;
        Instant shareExpiresAt;
        if (overlayOpt.isPresent()) {
            var o = overlayOpt.get().overlay();
            scopeId = o.id();
            projectId = o.projectId();
            shareHandle = o.shareHandle();
            shareExpiresAt = o.expiresAt();
        } else {
            SessionAccess access = shareService.requireActiveSession(previewSessionToken);
            scopeId = access.share().id();
            projectId = access.target().projectId();
            shareHandle = access.share().shareHandle();
            shareExpiresAt = access.share().expiresAt();
        }
        String username = rawUsername == null ? "" : rawUsername.trim();
        if (!USERNAME_PATTERN.matcher(username).matches()
            || rawPassword == null || rawPassword.isEmpty() || rawPassword.length() > 256) {
            throw invalidCredentials();
        }
        String bucketKey = scopeId + ":" + username.toLowerCase();
        checkRateLimit(bucketKey);

        AuthenticatedPrincipal principal = authenticate(username, rawPassword)
            .orElseThrow(PublicBimLwPreviewReviewService::invalidCredentials);
        attempts.remove(bucketKey);

        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        store.deleteExpiredSessions(now);
        if (existingReviewSessionToken != null && !existingReviewSessionToken.isBlank()) {
            store.deleteSession(sha256Hex(existingReviewSessionToken.trim()));
        }

        String rawToken = randomUrlToken();
        Instant expiresAt = min(now.plus(REVIEW_SESSION_TTL), shareExpiresAt.truncatedTo(ChronoUnit.SECONDS));
        if (!expiresAt.isAfter(now)) {
            throw new BusinessException(
                "BIM_LW_PREVIEW_SHARE_EXPIRED", "分享链接已失效。", HttpStatus.GONE
            );
        }
        ReviewSessionRecord session = new ReviewSessionRecord(
            sha256Hex(rawToken),
            principal.accountSource(),
            principal.accountRef(),
            principal.username(),
            principal.displayName(),
            expiresAt
        );
        store.insertSession(session);
        audit.record(
            projectId,
            MODULE,
            "bim_lw.preview.public.review.login",
            "BIM_PREVIEW_SHARE",
            shareHandle,
            null,
            Map.of("username", principal.username(), "accountSource", principal.accountSource())
        );
        return new IssuedReviewLogin(
            rawToken,
            expiresAt,
            new ReviewSessionState(String.valueOf(projectId), toUserDto(session))
        );
    }

    public IssuedReviewHandoff issueCollabHandoff(long userId, long projectId) {
        UserAccount account = coreUsers.findById(userId)
            .filter(user -> "ACTIVE".equalsIgnoreCase(user.status()))
            .orElseThrow(() -> new BusinessException(
                "CORE_AUTH_UNAUTHORIZED", "当前账号已失效，请重新登录。", HttpStatus.UNAUTHORIZED
            ));
        Instant now = clock.instant();
        handoffs.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
        String rawHandoffToken = randomUrlToken();
        String displayName = (account.displayName() == null || account.displayName().isBlank())
            ? account.username()
            : account.displayName().trim();
        handoffs.put(
            sha256Hex(rawHandoffToken),
            new HandoffGrant(
                account.id(),
                projectId,
                account.username(),
                displayName,
                now.plus(HANDOFF_TTL)
            )
        );
        return new IssuedReviewHandoff(rawHandoffToken, HANDOFF_TTL.toSeconds());
    }

    @Transactional
    public IssuedReviewLogin consumeCollabHandoff(
        String previewSessionToken,
        String existingReviewSessionToken,
        String rawHandoffToken
    ) {
        Optional<OverlaySessionAccess> overlayOpt = findOverlayAccess(previewSessionToken);
        long projectId;
        String shareHandle;
        Instant shareExpiresAt;
        if (overlayOpt.isPresent()) {
            var o = overlayOpt.get().overlay();
            projectId = o.projectId();
            shareHandle = o.shareHandle();
            shareExpiresAt = o.expiresAt();
        } else {
            SessionAccess access = shareService.requireActiveSession(previewSessionToken);
            projectId = access.target().projectId();
            shareHandle = access.share().shareHandle();
            shareExpiresAt = access.share().expiresAt();
        }
        if (rawHandoffToken == null || rawHandoffToken.isBlank() || rawHandoffToken.length() > 256) {
            throw invalidHandoff();
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        handoffs.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
        HandoffGrant grant = handoffs.remove(sha256Hex(rawHandoffToken.trim()));
        if (grant == null
            || !grant.expiresAt().isAfter(now)
            || grant.projectId() != projectId) {
            throw invalidHandoff();
        }
        UserAccount account = coreUsers.findById(grant.userId())
            .filter(user -> "ACTIVE".equalsIgnoreCase(user.status()))
            .orElseThrow(PublicBimLwPreviewReviewService::invalidHandoff);

        store.deleteExpiredSessions(now);
        if (existingReviewSessionToken != null && !existingReviewSessionToken.isBlank()) {
            store.deleteSession(sha256Hex(existingReviewSessionToken.trim()));
        }
        String rawToken = randomUrlToken();
        Instant expiresAt = min(
            now.plus(REVIEW_SESSION_TTL),
            shareExpiresAt.truncatedTo(ChronoUnit.SECONDS)
        );
        if (!expiresAt.isAfter(now)) {
            throw new BusinessException(
                "BIM_LW_PREVIEW_SHARE_EXPIRED", "分享链接已失效。", HttpStatus.GONE
            );
        }
        String displayName = (account.displayName() == null || account.displayName().isBlank())
            ? account.username()
            : account.displayName().trim();
        ReviewSessionRecord session = new ReviewSessionRecord(
            sha256Hex(rawToken),
            "CORE_USER",
            "core:" + account.id(),
            account.username(),
            displayName,
            expiresAt
        );
        store.insertSession(session);
        audit.record(
            projectId,
            MODULE,
            "bim_lw.preview.public.review.handoff",
            "BIM_PREVIEW_SHARE",
            shareHandle,
            account.id(),
            Map.of("username", account.username())
        );
        return new IssuedReviewLogin(
            rawToken,
            expiresAt,
            new ReviewSessionState(String.valueOf(projectId), toUserDto(session))
        );
    }

    @Transactional
    public ReviewSessionState logout(String previewSessionToken, String reviewSessionToken) {
        Optional<OverlaySessionAccess> overlayOpt = findOverlayAccess(previewSessionToken);
        long projectId = overlayOpt.isPresent()
            ? overlayOpt.get().overlay().projectId()
            : shareService.requireActiveSession(previewSessionToken).target().projectId();
        if (reviewSessionToken != null && !reviewSessionToken.isBlank()) {
            store.deleteSession(sha256Hex(reviewSessionToken.trim()));
        }
        return new ReviewSessionState(String.valueOf(projectId), null);
    }

    @Transactional
    public ReviewAuthorization authorize(
        String previewSessionToken,
        String reviewSessionToken,
        JsonNode bindingNode
    ) {
        Optional<OverlaySessionAccess> overlayOpt = findOverlayAccess(previewSessionToken);
        if (overlayOpt.isPresent()) {
            OverlaySessionAccess oAccess = overlayOpt.get();
            ValidatedBinding validated = validateOverlayBinding(oAccess, bindingNode);
            Optional<ReviewSessionRecord> activeUser = findActiveReviewSession(reviewSessionToken);
            boolean loggedIn = activeUser.isPresent();
            String username = loggedIn ? activeUser.get().username() : "visitor";
            String principalKind = loggedIn && "CORE_USER".equals(activeUser.get().accountSource())
                ? "INTERNAL" : "EXTERNAL";
            Instant expiresAt = loggedIn ? activeUser.get().expiresAt() : oAccess.overlay().expiresAt();
            ReviewCapabilities capabilities = new ReviewCapabilities(
                true, true, false, loggedIn, false, false
            );
            return new ReviewAuthorization(
                validated.projectId(), username, username, principalKind,
                1, formatUtc(expiresAt), validated.digest(), capabilities
            );
        }
        SessionAccess access = shareService.requireActiveSession(previewSessionToken);
        ReviewSessionRecord user = requireReviewSession(reviewSessionToken);
        ValidatedBinding validated = validateBinding(access, bindingNode);
        String principalKind = "CORE_USER".equals(user.accountSource()) ? "INTERNAL" : "EXTERNAL";
        ReviewCapabilities capabilities = new ReviewCapabilities(
            true,
            true,
            false,
            true,
            false,
            false
        );
        return new ReviewAuthorization(
            validated.projectId(),
            user.username(),
            user.username(),
            principalKind,
            1,
            formatUtc(user.expiresAt()),
            validated.digest(),
            capabilities
        );
    }

    @Transactional
    public ViewpointListResponse listViewpoints(
        String previewSessionToken,
        String reviewSessionToken,
        String bindingDigest,
        boolean includeDeleted,
        int offset,
        int limit
    ) {
        Optional<OverlaySessionAccess> overlayOpt = findOverlayAccess(previewSessionToken);
        if (overlayOpt.isPresent()) {
            if (bindingDigest == null || !DIGEST_PATTERN.matcher(bindingDigest).matches()) {
                throw badRequest("bindingDigest 格式无效");
            }
            int safeOffset = Math.max(0, offset);
            int safeLimit = Math.min(100, Math.max(1, limit));
            List<ReviewSummary> records = overlayService.listOverlayViewpoints(
                overlayOpt.get().overlay().id(), bindingDigest, includeDeleted, safeOffset, safeLimit
            ).stream().map(PublicBimLwPreviewReviewService::toOverlaySummary).toList();
            return new ViewpointListResponse(records);
        }
        SessionAccess access = shareService.requireActiveSession(previewSessionToken);
        requireReviewSession(reviewSessionToken);
        if (bindingDigest == null || !DIGEST_PATTERN.matcher(bindingDigest).matches()) {
            throw badRequest("bindingDigest 格式无效");
        }
        int safeOffset = Math.max(0, offset);
        int safeLimit = Math.min(100, Math.max(1, limit));
        List<ReviewSummary> records = store.listViewpoints(
            access.share().id(), bindingDigest, includeDeleted, safeOffset, safeLimit
        ).stream().map(PublicBimLwPreviewReviewService::toSummary).toList();
        return new ViewpointListResponse(records);
    }

    @Transactional
    public ReviewRecordDto getViewpoint(
        String previewSessionToken,
        String reviewSessionToken,
        String id
    ) {
        Optional<OverlaySessionAccess> overlayOpt = findOverlayAccess(previewSessionToken);
        if (overlayOpt.isPresent()) {
            if (id == null || !VIEWPOINT_ID_PATTERN.matcher(id).matches()) {
                throw notFound();
            }
            OverlayViewpointRecord record = overlayService.findOverlayViewpoint(
                overlayOpt.get().overlay().id(), id
            ).orElseThrow(PublicBimLwPreviewReviewService::notFound);
            return toOverlayRecordDto(record);
        }
        SessionAccess access = shareService.requireActiveSession(previewSessionToken);
        requireReviewSession(reviewSessionToken);
        if (id == null || !VIEWPOINT_ID_PATTERN.matcher(id).matches()) {
            throw notFound();
        }
        ViewpointRecord record = store.findViewpoint(access.share().id(), id)
            .orElseThrow(PublicBimLwPreviewReviewService::notFound);
        return toRecordDto(record);
    }

    @Transactional
    public CreateViewpointOutcome createViewpoint(
        String previewSessionToken,
        String reviewSessionToken,
        CreateViewpointRequest request,
        String idempotencyKey
    ) {
        Optional<OverlaySessionAccess> overlayOpt = findOverlayAccess(previewSessionToken);
        if (overlayOpt.isPresent()) {
            OverlaySessionAccess oAccess = overlayOpt.get();
            if (request == null || !"viewpoint".equals(request.kind())) {
                throw badRequest("当前仅支持保存共享视点");
            }
            String name = normalizeName(request.name());
            ValidatedBinding validated = validateOverlayBinding(oAccess, request.binding());
            if (request.payload() == null || !request.payload().isObject()) {
                throw badRequest("视点快照数据无效");
            }
            Optional<ReviewSessionRecord> activeUser = findActiveReviewSession(reviewSessionToken);
            String username = activeUser.map(ReviewSessionRecord::username).orElse("visitor");
            String displayName = activeUser.map(ReviewSessionRecord::displayName).orElse("分享访客");
            OverlayViewpointRecord saved = overlayService.createOverlayViewpoint(
                oAccess, username, displayName, name, validated.digest(),
                validated.canonicalJson(), request.payload(), normalizeIdempotencyKey(idempotencyKey)
            );
            return new CreateViewpointOutcome(true, toOverlayRecordDto(saved));
        }
        SessionAccess access = shareService.requireActiveSession(previewSessionToken);
        ReviewSessionRecord user = requireReviewSession(reviewSessionToken);
        if (request == null || !"viewpoint".equals(request.kind())) {
            throw badRequest("当前仅支持保存共享视点");
        }
        String name = normalizeName(request.name());
        ValidatedBinding validated = validateBinding(access, request.binding());
        if (request.payload() == null || !request.payload().isObject()) {
            throw badRequest("视点快照数据无效");
        }
        JsonNode payloadBinding = request.payload().get("binding");
        if (payloadBinding == null || !validated.canonicalJson().equals(toCanonicalJson(payloadBinding))) {
            throw new BusinessException(
                "BIM_LW_REVIEW_BINDING_MISMATCH", "视点绑定与当前模型不一致。", HttpStatus.FORBIDDEN
            );
        }
        String payloadJson = toCompactJson(request.payload());
        if (payloadJson.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) {
            throw new BusinessException(
                "BIM_LW_REVIEW_SIZE_LIMIT", "视点数据超出大小限制。", HttpStatus.PAYLOAD_TOO_LARGE
            );
        }

        String normalizedKey = normalizeIdempotencyKey(idempotencyKey);
        if (normalizedKey != null) {
            Optional<ViewpointRecord> existing = store.findViewpointByIdempotencyKey(
                access.share().id(), user.username(), normalizedKey
            );
            if (existing.isPresent()) {
                ViewpointRecord prior = existing.get();
                if (prior.deletedAt() != null
                    || !prior.name().equals(name)
                    || !prior.payloadJson().equals(payloadJson)) {
                    throw new BusinessException(
                        "BIM_LW_REVIEW_CONFLICT", "视点保存请求冲突，请刷新后重试。", HttpStatus.CONFLICT
                    );
                }
                return new CreateViewpointOutcome(false, toRecordDto(prior));
            }
        }

        if (store.countActiveViewpoints(access.share().id()) >= MAX_VIEWPOINTS_PER_SHARE) {
            throw new BusinessException(
                "BIM_LW_REVIEW_LIMIT", "当前分享视点数量已达上限。", HttpStatus.TOO_MANY_REQUESTS
            );
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        String id = randomHex(16);
        ViewpointRecord entity = new ViewpointRecord(
            id,
            access.share().id(),
            access.target().projectId(),
            validated.digest(),
            "viewpoint",
            name,
            1L,
            user.username(),
            user.displayName(),
            user.username(),
            validated.canonicalJson(),
            payloadJson,
            normalizedKey,
            now,
            now,
            null
        );
        store.insertViewpoint(entity);
        audit.record(
            access.target().projectId(),
            MODULE,
            "bim_lw.preview.public.review.viewpoint.create",
            "BIM_PREVIEW_VIEWPOINT",
            id,
            null,
            Map.of("shareHandle", access.share().shareHandle(), "username", user.username())
        );
        return new CreateViewpointOutcome(true, toRecordDto(entity));
    }

    @Transactional
    public ReviewRecordDto deleteViewpoint(
        String previewSessionToken,
        String reviewSessionToken,
        String id,
        String ifMatchHeader
    ) {
        Optional<OverlaySessionAccess> overlayOpt = findOverlayAccess(previewSessionToken);
        if (overlayOpt.isPresent()) {
            ReviewSessionRecord user = requireReviewSession(reviewSessionToken);
            if (id == null || !VIEWPOINT_ID_PATTERN.matcher(id).matches()) {
                throw notFound();
            }
            OverlayViewpointRecord existing = overlayService.findOverlayViewpoint(
                overlayOpt.get().overlay().id(), id
            ).orElseThrow(PublicBimLwPreviewReviewService::notFound);
            boolean isCreator = existing.createdByUsername().equals(user.username());
            boolean isCoreUser = "CORE_USER".equals(user.accountSource());
            if (!isCreator && !isCoreUser) {
                throw new BusinessException(
                    "BIM_LW_REVIEW_FORBIDDEN", "仅创建者或项目成员可删除该视点。", HttpStatus.FORBIDDEN
                );
            }
            long expectedVersion = parseIfMatch(ifMatchHeader, existing.version());
            if (!overlayService.deleteOverlayViewpoint(overlayOpt.get().overlay().id(), id, expectedVersion, user.username())) {
                throw new BusinessException(
                    "BIM_LW_REVIEW_PRECONDITION_FAILED", "视点已被其他成员更新，请刷新后重试。",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            return toOverlayRecordDto(overlayService.findOverlayViewpoint(
                overlayOpt.get().overlay().id(), id
            ).orElseThrow());
        }
        SessionAccess access = shareService.requireActiveSession(previewSessionToken);
        ReviewSessionRecord user = requireReviewSession(reviewSessionToken);
        if (id == null || !VIEWPOINT_ID_PATTERN.matcher(id).matches()) {
            throw notFound();
        }
        ViewpointRecord existing = store.findViewpoint(access.share().id(), id)
            .orElseThrow(PublicBimLwPreviewReviewService::notFound);
        boolean isCreator = existing.createdByUsername().equals(user.username());
        boolean isCoreUser = "CORE_USER".equals(user.accountSource());
        if (!isCreator && !isCoreUser) {
            throw new BusinessException(
                "BIM_LW_REVIEW_FORBIDDEN", "仅创建者或项目成员可删除该视点。", HttpStatus.FORBIDDEN
            );
        }
        long expectedVersion = parseIfMatch(ifMatchHeader, existing.version());
        if (existing.deletedAt() != null || expectedVersion != existing.version()) {
            throw new BusinessException(
                "BIM_LW_REVIEW_PRECONDITION_FAILED", "视点已被其他成员更新，请刷新后重试。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        if (now.isBefore(existing.createdAt())) {
            now = existing.createdAt();
        }
        boolean deleted = store.softDeleteViewpoint(
            access.share().id(), id, expectedVersion, user.username(), now
        );
        if (!deleted) {
            throw new BusinessException(
                "BIM_LW_REVIEW_PRECONDITION_FAILED", "视点已被其他成员更新，请刷新后重试。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        ViewpointRecord updated = store.findViewpoint(access.share().id(), id)
            .orElseThrow(PublicBimLwPreviewReviewService::notFound);
        audit.record(
            access.target().projectId(),
            MODULE,
            "bim_lw.preview.public.review.viewpoint.delete",
            "BIM_PREVIEW_VIEWPOINT",
            id,
            null,
            Map.of("shareHandle", access.share().shareHandle(), "username", user.username())
        );
        return toRecordDto(updated);
    }

    private Optional<AuthenticatedPrincipal> authenticate(String username, String password) {
        Optional<GuestAccountRecord> guest = store.findGuestAccountByUsername(username);
        if (guest.isPresent()) {
            GuestAccountRecord record = guest.get();
            if (record.enabled() && verifyGuestPassword(record, password)) {
                return Optional.of(new AuthenticatedPrincipal(
                    "GUEST_ACCOUNT",
                    "guest:" + record.username(),
                    record.username(),
                    record.displayName()
                ));
            }
            return Optional.empty();
        }

        Optional<UserAccount> coreCandidate = coreUsers.findByUsername(username);
        if (coreCandidate.isEmpty()) {
            coreCandidate = coreUsers.findByPhoneNumber(username);
        }
        String hashToVerify = coreCandidate.map(UserAccount::passwordHash).orElse(dummyBcryptHash);
        boolean matched = matchesBcryptSafely(password, hashToVerify);
        if (!matched || coreCandidate.isEmpty()) {
            return Optional.empty();
        }
        UserAccount account = coreCandidate.get();
        if (!"ACTIVE".equalsIgnoreCase(account.status())) {
            return Optional.empty();
        }
        String displayName = (account.displayName() == null || account.displayName().isBlank())
            ? account.username()
            : account.displayName().trim();
        return Optional.of(new AuthenticatedPrincipal(
            "CORE_USER",
            "core:" + account.id(),
            account.username(),
            displayName
        ));
    }

    private boolean verifyGuestPassword(GuestAccountRecord record, String rawPassword) {
        if ("PBKDF2_SHA256".equals(record.passwordAlgorithm())) {
            if (record.passwordSalt() == null || record.passwordHash() == null) {
                return false;
            }
            int iterations = record.pbkdf2Iterations() != null && record.pbkdf2Iterations() > 0
                ? record.pbkdf2Iterations()
                : 600_000;
            try {
                byte[] salt = HEX.parseHex(record.passwordSalt());
                byte[] expected = HEX.parseHex(record.passwordHash());
                PBEKeySpec spec = new PBEKeySpec(
                    rawPassword.toCharArray(), salt, iterations, expected.length * 8
                );
                SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
                byte[] derived = skf.generateSecret(spec).getEncoded();
                return MessageDigest.isEqual(derived, expected);
            } catch (IllegalArgumentException | GeneralSecurityException ignored) {
                return false;
            }
        }
        return matchesBcryptSafely(rawPassword, record.passwordHash());
    }

    private boolean matchesBcryptSafely(String rawPassword, String encodedHash) {
        if (encodedHash == null || encodedHash.isBlank()) {
            return false;
        }
        try {
            return passwordEncoder.matches(rawPassword, encodedHash);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private void checkRateLimit(String bucketKey) {
        Instant now = clock.instant();
        AttemptWindow updated = attempts.compute(bucketKey, (key, existing) -> {
            if (existing == null || existing.windowStart().plus(RATE_LIMIT_WINDOW).isBefore(now)) {
                return new AttemptWindow(now, 1);
            }
            return new AttemptWindow(existing.windowStart(), existing.count() + 1);
        });
        if (updated.count() > MAX_LOGIN_ATTEMPTS) {
            throw new BusinessException(
                "BIM_LW_REVIEW_RATE_LIMITED", "登录尝试过于频繁，请稍后再试。",
                HttpStatus.TOO_MANY_REQUESTS
            );
        }
    }

    private Optional<ReviewSessionRecord> findActiveReviewSession(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        return store.findActiveSession(sha256Hex(rawToken.trim()), clock.instant());
    }

    private ReviewSessionRecord requireReviewSession(String rawToken) {
        return findActiveReviewSession(rawToken)
            .orElseThrow(() -> new BusinessException(
                "BIM_LW_REVIEW_LOGIN_REQUIRED", "请先登录后再使用共享视点功能。", HttpStatus.UNAUTHORIZED
            ));
    }

    private ValidatedBinding validateBinding(SessionAccess access, JsonNode bindingNode) {
        if (bindingNode == null || !bindingNode.isObject()) {
            throw badRequest("缺少模型绑定信息");
        }
        String expectedProjectId = String.valueOf(access.target().projectId());
        String actualProjectId = bindingNode.path("projectId").asText("");
        if (!expectedProjectId.equals(actualProjectId)) {
            throw new BusinessException(
                "BIM_LW_REVIEW_PROJECT_MISMATCH", "模型项目绑定不匹配。", HttpStatus.FORBIDDEN
            );
        }
        JsonNode sources = bindingNode.get("sources");
        if (sources == null || !sources.isArray() || sources.size() != 1) {
            throw new BusinessException(
                "BIM_LW_REVIEW_SOURCE_INVALID", "模型来源绑定无效。", HttpStatus.FORBIDDEN
            );
        }
        String expectedFragmentSha = shareService.requireFragmentChecksum(access);
        String actualFragmentSha = sources.get(0).path("fragmentSha256").asText("");
        if (!expectedFragmentSha.equals(actualFragmentSha)) {
            throw new BusinessException(
                "BIM_LW_REVIEW_FRAGMENT_MISMATCH", "模型几何摘要与当前分享不匹配。", HttpStatus.FORBIDDEN
            );
        }
        String canonical = toCanonicalJson(bindingNode);
        return new ValidatedBinding(expectedProjectId, canonical, sha256Hex(canonical));
    }

    private ValidatedBinding validateOverlayBinding(OverlaySessionAccess access, JsonNode bindingNode) {
        if (bindingNode == null || !bindingNode.isObject()) {
            throw badRequest("缺少模型绑定信息");
        }
        String expectedProjectId = String.valueOf(access.overlay().projectId());
        String actualProjectId = bindingNode.path("projectId").asText("");
        if (!expectedProjectId.equals(actualProjectId)) {
            throw new BusinessException(
                "BIM_LW_REVIEW_PROJECT_MISMATCH", "模型项目绑定不匹配。", HttpStatus.FORBIDDEN
            );
        }
        JsonNode sources = bindingNode.get("sources");
        if (sources == null || !sources.isArray() || sources.isEmpty() || sources.size() > 12) {
            throw new BusinessException(
                "BIM_LW_REVIEW_SOURCE_INVALID", "叠图模型来源绑定无效。", HttpStatus.FORBIDDEN
            );
        }
        String canonical = toCanonicalJson(bindingNode);
        return new ValidatedBinding(expectedProjectId, canonical, sha256Hex(canonical));
    }

    private static ReviewSummary toOverlaySummary(OverlayViewpointRecord record) {
        return new ReviewSummary(
            record.id(), record.kind(), record.name(), record.version(),
            record.createdByUsername(), record.updatedByUsername(),
            formatUtc(record.createdAt()), formatUtc(record.updatedAt()),
            record.deletedAt() == null ? null : formatUtc(record.deletedAt()),
            false, String.valueOf(record.projectId()), record.bindingDigest()
        );
    }

    private ReviewRecordDto toOverlayRecordDto(OverlayViewpointRecord record) {
        try {
            return new ReviewRecordDto(
                record.id(), record.kind(), record.name(),
                objectMapper.readTree(record.bindingJson()),
                objectMapper.readTree(record.payloadJson()),
                record.version(), record.createdByUsername(), record.updatedByUsername(),
                formatUtc(record.createdAt()), formatUtc(record.updatedAt()),
                record.deletedAt() == null ? null : formatUtc(record.deletedAt()),
                false, String.valueOf(record.projectId()), record.bindingDigest()
            );
        } catch (JsonProcessingException ex) {
            throw new BusinessException("BIM_LW_REVIEW_CORRUPT", "视点数据解析失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private ReviewRecordDto toRecordDto(ViewpointRecord record) {
        try {
            JsonNode binding = objectMapper.readTree(record.bindingJson());
            JsonNode payload = objectMapper.readTree(record.payloadJson());
            return new ReviewRecordDto(
                record.id(),
                record.kind(),
                record.name(),
                binding,
                payload,
                record.version(),
                record.createdByUsername(),
                record.updatedByUsername(),
                formatUtc(record.createdAt()),
                formatUtc(record.updatedAt()),
                record.deletedAt() == null ? null : formatUtc(record.deletedAt()),
                false,
                String.valueOf(record.projectId()),
                record.bindingDigest()
            );
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Corrupted viewpoint JSON in store", exception);
        }
    }

    private static ReviewSummary toSummary(ViewpointRecord record) {
        return new ReviewSummary(
            record.id(),
            record.kind(),
            record.name(),
            record.version(),
            record.createdByUsername(),
            record.updatedByUsername(),
            formatUtc(record.createdAt()),
            formatUtc(record.updatedAt()),
            record.deletedAt() == null ? null : formatUtc(record.deletedAt()),
            false,
            String.valueOf(record.projectId()),
            record.bindingDigest()
        );
    }

    private static ReviewUserDto toUserDto(ReviewSessionRecord record) {
        return new ReviewUserDto(record.username(), record.displayName(), record.accountSource());
    }

    private String toCanonicalJson(JsonNode node) {
        try {
            Object raw = objectMapper.treeToValue(node, Object.class);
            return canonicalMapper.writeValueAsString(raw);
        } catch (JsonProcessingException exception) {
            throw badRequest("JSON 绑定格式无效");
        }
    }

    private String toCompactJson(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (JsonProcessingException exception) {
            throw badRequest("JSON 数据格式无效");
        }
    }

    private static String normalizeName(String raw) {
        if (raw == null || raw.isBlank()) {
            throw badRequest("视点名称不能为空");
        }
        String trimmed = raw.trim();
        if (trimmed.length() > 256) {
            throw badRequest("视点名称过长");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 32 || c == 127) {
                throw badRequest("视点名称包含非法字符");
            }
        }
        return trimmed;
    }

    private static String normalizeIdempotencyKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String trimmed = key.trim();
        if (!IDEMPOTENCY_PATTERN.matcher(trimmed).matches()) {
            throw badRequest("Idempotency-Key 格式无效");
        }
        return trimmed;
    }

    private static long parseIfMatch(String header, long fallback) {
        if (header == null || header.isBlank()) {
            return fallback;
        }
        String normalized = header.trim();
        if (normalized.startsWith("W/")) {
            normalized = normalized.substring(2).trim();
        }
        if (normalized.startsWith("\"") && normalized.endsWith("\"") && normalized.length() >= 2) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        try {
            return Long.parseLong(normalized);
        } catch (NumberFormatException exception) {
            throw new BusinessException(
                "BIM_LW_REVIEW_PRECONDITION_FAILED", "If-Match 版本格式无效。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
    }

    private static String formatUtc(Instant instant) {
        return DateTimeFormatter.ISO_INSTANT.format(
            Objects.requireNonNull(instant).truncatedTo(ChronoUnit.SECONDS)
        );
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HEX.formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private static String randomHex(int bytes) {
        byte[] buffer = new byte[bytes];
        RANDOM.nextBytes(buffer);
        return HEX.formatHex(buffer);
    }

    private static String randomUrlToken() {
        byte[] buffer = new byte[32];
        RANDOM.nextBytes(buffer);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buffer);
    }

    private static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    private static BusinessException invalidCredentials() {
        return new BusinessException(
            "BIM_LW_REVIEW_INVALID_CREDENTIALS", "账号或密码错误。", HttpStatus.UNAUTHORIZED
        );
    }

    private static BusinessException invalidHandoff() {
        return new BusinessException(
            "BIM_LW_REVIEW_HANDOFF_INVALID", "协同登录凭证已失效，请重新登录。", HttpStatus.UNAUTHORIZED
        );
    }

    private static BusinessException badRequest(String message) {
        return new BusinessException("BIM_LW_REVIEW_INVALID_REQUEST", message, HttpStatus.BAD_REQUEST);
    }

    private static BusinessException notFound() {
        return new BusinessException("BIM_LW_REVIEW_NOT_FOUND", "共享视点不存在。", HttpStatus.NOT_FOUND);
    }

    private record AttemptWindow(Instant windowStart, int count) {
    }

    private record HandoffGrant(
        long userId,
        long projectId,
        String username,
        String displayName,
        Instant expiresAt
    ) {
    }

    public record IssuedReviewHandoff(String handoffToken, long expiresInSeconds) {
    }

    public record HandoffRequest(String handoffToken) {
    }

    private record AuthenticatedPrincipal(
        String accountSource,
        String accountRef,
        String username,
        String displayName
    ) {
    }

    private record ValidatedBinding(String projectId, String canonicalJson, String digest) {
    }

    public record ReviewUserDto(String username, String displayName, String accountSource) {
    }

    public record ReviewSessionState(String projectId, ReviewUserDto user) {
    }

    public record IssuedReviewLogin(
        String sessionToken,
        Instant expiresAt,
        ReviewSessionState state
    ) {
    }

    public record ReviewCapabilities(
        boolean read,
        boolean create,
        boolean edit,
        boolean delete,
        boolean restore,
        boolean attachImage
    ) {
    }

    public record ReviewAuthorization(
        String projectId,
        String userId,
        String memberId,
        String principalKind,
        int authVersion,
        String expiresAt,
        String bindingDigest,
        ReviewCapabilities capabilities
    ) {
    }

    public record ReviewSummary(
        String id,
        String kind,
        String name,
        long version,
        String createdBy,
        String updatedBy,
        String createdAt,
        String updatedAt,
        String deletedAt,
        boolean imageAvailable,
        String projectId,
        String bindingDigest
    ) {
    }

    public record ViewpointListResponse(List<ReviewSummary> records) {
    }

    public record ReviewRecordDto(
        String id,
        String kind,
        String name,
        JsonNode binding,
        JsonNode payload,
        long version,
        String createdBy,
        String updatedBy,
        String createdAt,
        String updatedAt,
        String deletedAt,
        boolean imageAvailable,
        String projectId,
        String bindingDigest
    ) {
    }

    public record LoginRequest(String username, String password) {
    }

    public record AuthorizeRequest(JsonNode binding) {
    }

    public record CreateViewpointRequest(
        String kind,
        String name,
        JsonNode binding,
        JsonNode payload
    ) {
    }

    public record CreateViewpointOutcome(boolean created, ReviewRecordDto record) {
    }
}
