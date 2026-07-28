package com.zhuoyu.delivery.visualization.share;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient;
import com.zhuoyu.delivery.visualization.share.ModelShareDtos.CreateShareRequest;
import com.zhuoyu.delivery.visualization.share.ModelShareDtos.CreateShareResponse;
import com.zhuoyu.delivery.visualization.share.ModelShareDtos.PublicViewerSessionResponse;
import com.zhuoyu.delivery.visualization.share.ModelShareDtos.ShareStatusResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ModelShareApplicationService {

    private static final String MODULE = "visualization-adapter";
    private static final String SHARE_PERMISSION = "VISUALIZATION_LIGHTWEIGHT_SHARE";
    private static final String VIEW_PERMISSION = "VISUALIZATION_WORKBENCH_VIEW";
    private static final int DEFAULT_EXPIRY_DAYS = 7;
    private static final int SESSION_MINUTES = 10;

    private final ModelShareRepository repository;
    private final ModelShareTargetResolver targetResolver;
    private final ProjectAuthorizationApplicationService authorization;
    private final AuditLogApplicationService audit;
    private final StorageService storageService;
    private final GlandarStationClient glandarStationClient;
    private final ModelShareRateLimiter rateLimiter;
    private final SecureRandom secureRandom = new SecureRandom();
    private final String publicBaseUrl;

    public ModelShareApplicationService(
        ModelShareRepository repository,
        ModelShareTargetResolver targetResolver,
        ProjectAuthorizationApplicationService authorization,
        AuditLogApplicationService audit,
        StorageService storageService,
        GlandarStationClient glandarStationClient,
        ModelShareRateLimiter rateLimiter,
        @Value("${delivery.visualization.public-share.base-url:https://datahub.zhuoyusmart.top}")
        String publicBaseUrl
    ) {
        this.repository = repository;
        this.targetResolver = targetResolver;
        this.authorization = authorization;
        this.audit = audit;
        this.storageService = storageService;
        this.glandarStationClient = glandarStationClient;
        this.rateLimiter = rateLimiter;
        this.publicBaseUrl = normalizeBaseUrl(publicBaseUrl);
    }

    public ShareStatusResponse status(Long userId, Long projectId, Long fileId) {
        authorization.requireAllowed(userId, projectId, VIEW_PERMISSION, "PROJECT");
        boolean shareAllowed = authorization.isAllowed(userId, projectId, SHARE_PERMISSION, "PROJECT");
        try {
            var target = targetResolver.requireCurrentReady(projectId, fileId);
            var share = repository.findActiveByTarget(target.targetFingerprint()).orElse(null);
            boolean active = share != null && share.expiresAt().isAfter(Instant.now());
            return new ShareStatusResponse(
                true, shareAllowed, active, active ? share.shareUuid() : null,
                target.provider(), active ? share.expiresAt() : null, null
            );
        } catch (BusinessException exception) {
            return new ShareStatusResponse(
                false, shareAllowed, false, null, null, null, exception.getCode()
            );
        }
    }

    @Transactional
    public CreateShareResponse createOrRotate(
        Long userId,
        Long projectId,
        Long fileId,
        CreateShareRequest request
    ) {
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException(
                "MODEL_SHARE_CONFIRMATION_REQUIRED",
                "请确认后再创建模型分享链接。",
                HttpStatus.BAD_REQUEST
            );
        }
        requireSharePermissions(userId, projectId);
        var creator = requireActiveCreator(userId);
        var target = targetResolver.requireCurrentReady(projectId, fileId);
        int days = request.expiresInDays() == null ? DEFAULT_EXPIRY_DAYS : request.expiresInDays();
        if (days < 1 || days > 30) {
            throw new BusinessException("MODEL_SHARE_EXPIRY_INVALID", "分享有效期必须为1至30天。",
                HttpStatus.BAD_REQUEST);
        }
        Instant expiresAt = Instant.now().plus(days, ChronoUnit.DAYS);
        String secret = randomToken();
        String secretHash = hash(secret);
        ModelShareRepository.ShareRecord share = repository
            .findActiveByTargetForUpdate(target.targetFingerprint())
            .map(existing -> repository.rotateActiveShare(
                existing, secretHash, userId, creator.authVersion(), expiresAt))
            .orElseGet(() -> insertShare(target, userId, creator.authVersion(), secretHash, expiresAt));

        audit.record(projectId, MODULE, "visualization.model_share.create", "MODEL_SHARE",
            share.shareUuid(), userId, Map.of(
                "provider", target.provider(),
                "targetType", target.targetType(),
                "expiresInDays", days
            ));
        return new CreateShareResponse(
            share.shareUuid(), publicBaseUrl + "/model-share/" + share.publicId() + "#" + secret,
            target.provider(), share.expiresAt()
        );
    }

    @Transactional
    public void revoke(Long userId, Long projectId, String shareUuid) {
        requireSharePermissions(userId, projectId);
        var share = repository.findByUuid(projectId, shareUuid)
            .orElseThrow(() -> new BusinessException("MODEL_SHARE_NOT_FOUND", "分享记录不存在。",
                HttpStatus.NOT_FOUND));
        repository.revoke(share.id(), userId, "MANUAL");
        audit.record(projectId, MODULE, "visualization.model_share.revoke", "MODEL_SHARE",
            share.shareUuid(), userId, Map.of("provider", share.provider()));
    }

    @Transactional
    public PublicViewerSessionResponse exchange(
        String publicId,
        String secret,
        String remoteAddress
    ) {
        rateLimiter.requireExchangeAllowed(publicId, remoteAddress);
        ModelShareRepository.ShareRecord share = requirePublicShare(publicId);
        if (!constantEquals(share.secretHash(), hash(secret))) {
            throw unavailable();
        }
        var target = validateShare(share);
        return issueSession(share, target);
    }

    @Transactional
    public PublicViewerSessionResponse refresh(String sessionToken, String remoteAddress) {
        rateLimiter.requireAssetAllowed(sessionToken, remoteAddress);
        var bound = requireSession(sessionToken);
        var target = validateShare(bound.share());
        repository.expireSession(bound.sessionId());
        return issueSession(bound.share(), target);
    }

    @Transactional
    public PublicAssetContent openAsset(
        String sessionToken,
        String assetPath,
        String rangeHeader,
        String remoteAddress
    ) {
        rateLimiter.requireAssetAllowed(sessionToken, remoteAddress);
        var bound = requireSession(sessionToken);
        var target = validateShare(bound.share());
        String safePath = normalizeAssetPath(assetPath);
        PublicAssetContent content;
        if ("NATIVE_ARTIFACT".equals(target.targetType())) {
            if (!"model".equals(safePath)) {
                throw unavailable();
            }
            content = openNative(target, rangeHeader);
        } else if ("GLANDAR_JOB".equals(target.targetType())) {
            content = openGlandar(target, safePath, rangeHeader);
        } else {
            throw unavailable();
        }
        repository.touchSessionAndShare(bound.sessionId(), bound.share().id());
        return content;
    }

    private ModelShareRepository.ShareRecord insertShare(
        ModelShareTargetResolver.ReadyTarget target,
        Long userId,
        long authVersion,
        String secretHash,
        Instant expiresAt
    ) {
        try {
            return repository.insertShare(
                UUID.randomUUID().toString(), randomPublicId(), secretHash,
                target, userId, authVersion, expiresAt
            );
        } catch (DuplicateKeyException exception) {
            var winner = repository.findActiveByTargetForUpdate(target.targetFingerprint())
                .orElseThrow(() -> exception);
            return repository.rotateActiveShare(winner, secretHash, userId, authVersion, expiresAt);
        }
    }

    private PublicViewerSessionResponse issueSession(
        ModelShareRepository.ShareRecord share,
        ModelShareTargetResolver.ReadyTarget target
    ) {
        String token = randomToken();
        Instant sessionExpiresAt = min(
            Instant.now().plus(SESSION_MINUTES, ChronoUnit.MINUTES), share.expiresAt());
        repository.insertSession(share.id(), hash(token), sessionExpiresAt);
        String assetBase = "/api/public/model-share-assets/" + token + "/";
        boolean glandar = "GLANDAR_JOB".equals(target.targetType());
        String assetUrl = assetBase + (glandar ? "model/root.glt" : "model");
        String engineStaticBase = glandar ? assetBase + "engine/ThreeJsEngine" : null;
        audit.record(share.projectId(), MODULE, "visualization.model_share.exchange", "MODEL_SHARE",
            share.shareUuid(), share.createdBy(), Map.of("provider", share.provider()));
        return new PublicViewerSessionResponse(
            token, glandar ? "GLANDAR" : "NATIVE_GLTF", share.provider(),
            share.displayName(), share.versionLabel(), share.expiresAt(), sessionExpiresAt,
            assetUrl, engineStaticBase, true, true, glandar, glandar
        );
    }

    private ModelShareRepository.ShareRecord requirePublicShare(String publicId) {
        if (publicId == null || publicId.isBlank()) {
            throw unavailable();
        }
        var share = repository.findByPublicId(publicId.trim()).orElseThrow(this::unavailable);
        if (!"ACTIVE".equals(share.status())) {
            throw unavailable();
        }
        if (share.expiresAt() == null || !share.expiresAt().isAfter(Instant.now())) {
            repository.expire(share.id());
            throw unavailable();
        }
        return share;
    }

    private ModelShareRepository.SessionShareRecord requireSession(String sessionToken) {
        if (sessionToken == null || sessionToken.isBlank()) {
            throw unavailable();
        }
        var bound = repository.findBySessionHash(hash(sessionToken.trim()))
            .orElseThrow(this::unavailable);
        if (!"ACTIVE".equals(bound.sessionStatus())
            || bound.sessionExpiresAt() == null
            || !bound.sessionExpiresAt().isAfter(Instant.now())) {
            repository.expireSession(bound.sessionId());
            throw unavailable();
        }
        if (!"ACTIVE".equals(bound.share().status())
            || bound.share().expiresAt() == null
            || !bound.share().expiresAt().isAfter(Instant.now())) {
            throw unavailable();
        }
        return bound;
    }

    private ModelShareTargetResolver.ReadyTarget validateShare(
        ModelShareRepository.ShareRecord share
    ) {
        var creator = requireActiveCreator(share.createdBy());
        if (creator.authVersion() != share.creatorAuthVersion()) {
            throw unavailable();
        }
        try {
            requireSharePermissions(share.createdBy(), share.projectId());
            return targetResolver.requireExactReadyTarget(share);
        } catch (BusinessException exception) {
            throw unavailable();
        }
    }

    private ModelShareRepository.CreatorState requireActiveCreator(Long userId) {
        var creator = repository.findCreatorState(userId).orElseThrow(this::unavailable);
        if (!"ACTIVE".equalsIgnoreCase(creator.status())
            || !"COMPANY".equalsIgnoreCase(creator.accountType())) {
            throw unavailable();
        }
        return creator;
    }

    private void requireSharePermissions(Long userId, Long projectId) {
        authorization.requireAllowed(userId, projectId, VIEW_PERMISSION, "PROJECT");
        authorization.requireAllowed(userId, projectId, SHARE_PERMISSION, "PROJECT");
    }

    private PublicAssetContent openNative(
        ModelShareTargetResolver.ReadyTarget target,
        String rangeHeader
    ) {
        if (target.storageObjectId() == null || target.contentLength() == null
            || target.contentLength() <= 0) {
            throw unavailable();
        }
        HttpRange range = parseRange(rangeHeader, target.contentLength());
        var stored = storageService.openStoredObjectRange(
            target.storageObjectId(), target.contentType(), target.contentLength(),
            range.offset(), range.length());
        return new PublicAssetContent(
            stored.resource(), stored.contentType(), stored.totalLength(), stored.offset(),
            stored.contentLength(), range.partial(), safeFileName(target.displayName(), "model.glb")
        );
    }

    private PublicAssetContent openGlandar(
        ModelShareTargetResolver.ReadyTarget target,
        String assetPath,
        String rangeHeader
    ) {
        GlandarStationClient.ModelOutputAssetResult asset;
        if (assetPath.startsWith("model/")) {
            asset = glandarStationClient.fetchModelOutputAsset(
                target.lightweightName(), assetPath.substring("model/".length()));
        } else if (assetPath.startsWith("engine/")) {
            var staticAsset = glandarStationClient.fetchStaticAsset(
                assetPath.substring("engine/".length()));
            byte[] body = staticAsset.body();
            HttpRange range = parseRange(rangeHeader, body.length);
            byte[] selected = Arrays.copyOfRange(body, Math.toIntExact(range.offset()),
                Math.toIntExact(range.offset() + range.length()));
            return new PublicAssetContent(
                new ByteArrayResource(selected), staticAsset.contentType(), body.length,
                range.offset(), range.length(), range.partial(), "viewer-asset"
            );
        } else {
            throw unavailable();
        }
        byte[] body = asset.body();
        HttpRange range = parseRange(rangeHeader, body.length);
        byte[] selected = Arrays.copyOfRange(body, Math.toIntExact(range.offset()),
            Math.toIntExact(range.offset() + range.length()));
        return new PublicAssetContent(
            new ByteArrayResource(selected), asset.contentType(), body.length,
            range.offset(), range.length(), range.partial(), safeFileName(asset.fileName(), "model-output.bin")
        );
    }

    static HttpRange parseRange(String header, long totalLength) {
        if (totalLength <= 0) {
            throw new BusinessException("MODEL_SHARE_ASSET_UNAVAILABLE", "模型资源不可访问。",
                HttpStatus.GONE);
        }
        if (header == null || header.isBlank()) {
            return new HttpRange(0, totalLength, false);
        }
        try {
            if (!header.startsWith("bytes=") || header.contains(",")) {
                throw new IllegalArgumentException();
            }
            String[] parts = header.substring("bytes=".length()).trim().split("-", -1);
            if (parts.length != 2) {
                throw new IllegalArgumentException();
            }
            long start;
            long end;
            if (parts[0].isBlank()) {
                long suffix = Long.parseLong(parts[1]);
                if (suffix <= 0) {
                    throw new IllegalArgumentException();
                }
                start = Math.max(0, totalLength - suffix);
                end = totalLength - 1;
            } else {
                start = Long.parseLong(parts[0]);
                end = parts[1].isBlank() ? totalLength - 1 : Long.parseLong(parts[1]);
            }
            if (start < 0 || start >= totalLength || end < start) {
                throw new IllegalArgumentException();
            }
            end = Math.min(end, totalLength - 1);
            return new HttpRange(start, end - start + 1, true);
        } catch (RuntimeException exception) {
            throw new BusinessException(
                "MODEL_SHARE_RANGE_NOT_SATISFIABLE",
                "模型资源分段范围无效。",
                HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE
            );
        }
    }

    private String normalizeAssetPath(String value) {
        String path = value == null ? "" : value.trim();
        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        if (path.isBlank() || path.contains("..") || path.contains("\\") || path.indexOf('\0') >= 0) {
            throw unavailable();
        }
        return path;
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String randomPublicId() {
        byte[] bytes = new byte[18];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String hash(String value) {
        if (value == null || value.isBlank()) {
            return ModelShareTargetResolver.sha256("");
        }
        return ModelShareTargetResolver.sha256(value);
    }

    private boolean constantEquals(String expected, String actual) {
        return MessageDigest.isEqual(
            expected.getBytes(StandardCharsets.US_ASCII), actual.getBytes(StandardCharsets.US_ASCII));
    }

    private String safeFileName(String value, String fallback) {
        String selected = value == null || value.isBlank() ? fallback : value;
        return selected.replace("\"", "").replace("\r", "").replace("\n", "");
    }

    private Instant min(Instant left, Instant right) {
        return left.isBefore(right) ? left : right;
    }

    private String normalizeBaseUrl(String value) {
        String normalized = value == null || value.isBlank()
            ? "https://datahub.zhuoyusmart.top" : value.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private BusinessException unavailable() {
        return new BusinessException(
            "MODEL_SHARE_NOT_AVAILABLE",
            "该模型分享不可用或已失效。",
            HttpStatus.NOT_FOUND
        );
    }

    public record PublicAssetContent(
        Resource resource,
        String contentType,
        long totalLength,
        long offset,
        long contentLength,
        boolean partial,
        String fileName
    ) {
    }

    record HttpRange(long offset, long length, boolean partial) {
    }
}
