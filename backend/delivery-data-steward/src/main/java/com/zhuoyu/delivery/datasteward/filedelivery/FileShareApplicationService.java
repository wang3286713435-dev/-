package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.CacheSnapshot;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.SourceIdentity;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareStore.AccessSession;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareStore.CodeRisk;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareStore.CreateShareRecord;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareStore.DownloadIssue;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareStore.DownloadReservation;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareStore.ShareResolution;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareStore.ShareSnapshot;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryCacheState;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryShareState;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.datasteward.revision.FileContentEvidenceRepository;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class FileShareApplicationService {

    private static final String DOWNLOAD_PERMISSION = "DATA_STEWARD_FILE_DOWNLOAD";
    private static final String TEAM_MANAGE_PERMISSION = "TEAM:MANAGE:PROJECT";
    private static final Set<Integer> ALLOWED_EXPIRY_DAYS = Set.of(1, 3, 7, 30);
    private static final Set<Integer> ALLOWED_DOWNLOAD_COUNTS = Set.of(1, 5, 10, 30, 100);
    private static final Set<String> ALLOWED_CLIENTS = Set.of(
        "DATAHUB", "COLLABORATION", "MOBILE"
    );

    private final FileDeliveryCacheStore cacheStore;
    private final FileDeliveryCacheCoordinator cacheCoordinator;
    private final FileShareStore shares;
    private final CloudCacheGateway cloud;
    private final AuthorizationGateway authorization;
    private final FileDeliveryProperties properties;
    private final FileDeliveryQuotaService quota;
    private final FileContentEvidenceRepository contentEvidence;
    private final Clock clock;
    private final SecureRandom random;

    @Autowired
    public FileShareApplicationService(
        FileDeliveryCacheStore cacheStore,
        FileDeliveryCacheCoordinator cacheCoordinator,
        FileShareStore shares,
        CloudCacheGateway cloud,
        AuthorizationGateway authorization,
        FileDeliveryProperties properties,
        FileDeliveryQuotaService quota,
        FileContentEvidenceRepository contentEvidence
    ) {
        this(cacheStore, cacheCoordinator, shares, cloud, authorization, properties, quota,
            contentEvidence, Clock.systemUTC(), new SecureRandom());
    }

    FileShareApplicationService(
        FileDeliveryCacheStore cacheStore,
        FileDeliveryCacheCoordinator cacheCoordinator,
        FileShareStore shares,
        CloudCacheGateway cloud,
        AuthorizationGateway authorization,
        FileDeliveryProperties properties,
        FileDeliveryQuotaService quota,
        FileContentEvidenceRepository contentEvidence,
        Clock clock,
        SecureRandom random
    ) {
        this.cacheStore = Objects.requireNonNull(cacheStore, "cacheStore");
        this.cacheCoordinator = Objects.requireNonNull(cacheCoordinator, "cacheCoordinator");
        this.shares = Objects.requireNonNull(shares, "shares");
        this.cloud = Objects.requireNonNull(cloud, "cloud");
        this.authorization = Objects.requireNonNull(authorization, "authorization");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.quota = Objects.requireNonNull(quota, "quota");
        this.contentEvidence = Objects.requireNonNull(contentEvidence, "contentEvidence");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.random = Objects.requireNonNull(random, "random");
    }

    public FileDeliveryDtos.ShareCreateResult create(CreateCommand command) {
        Objects.requireNonNull(command, "command");
        PreparedShare prepared = prepare(command);
        ShareSnapshot created = shares.replaceActive(prepared.record());
        return new FileDeliveryDtos.ShareCreateResult(
            toGrant(created, clock.instant()),
            publicUrl(created.shareUuid()), prepared.extractCode()
        );
    }

    public FileDeliveryDtos.ShareResolveResult resolve(ResolveCommand command) {
        Objects.requireNonNull(command, "command");
        requireIdempotencyKey(command.idempotencyKey());
        PreparedShare prepared = prepare(new CreateCommand(
            command.userId(), command.projectId(), command.internalFileId(),
            command.internalRevisionId(), command.opaqueFileId(), command.opaqueRevisionId(),
            command.checksum(), command.expiresInDays(), command.maxDownloads(),
            command.sourceClient()
        ));
        ShareResolution resolution = shares.resolveActive(prepared.record(), clock.instant());
        ShareSnapshot resolved = resolution.share();
        String extractCode = recoverExtractCode(resolved);
        return new FileDeliveryDtos.ShareResolveResult(
            toGrant(resolved, clock.instant()), publicUrl(resolved.shareUuid()), extractCode,
            resolution.reused()
        );
    }

    private PreparedShare prepare(CreateCommand command) {
        requireEnabled();
        requireShareAccess(command.userId(), command.projectId());
        validateOptions(command.expiresInDays(), command.maxDownloads());
        FileShareExtractCodeCipher cipher = requireExtractCodeCipher();
        String sourceClient = normalizeClient(command.sourceClient());
        SourceIdentity source = cacheStore.resolveCurrentSource(
            command.projectId(), command.internalFileId(), command.internalRevisionId()
        );
        requireExactSource(command, source);
        requireShareContentSafety(source);
        FileDeliveryCacheCoordinator.Preparation preparation = cacheCoordinator.prepareCurrent(
            command.projectId(), command.internalFileId(), command.internalRevisionId(),
            command.userId()
        );
        CacheSnapshot cache = cacheStore.find(command.projectId(), preparation.preparationId())
            .orElseThrow(FileShareApplicationService::sourceInvalid);
        requireExactCache(source, cache);

        FileShareTokenCodec tokens = tokens();
        UUID shareUuid = UUID.randomUUID();
        String publicToken = publicToken(shareUuid);
        String extractCode = tokens.randomExtractCode();
        String checksum = source.checksum();
        FileShareExtractCodeCipher.Envelope envelope;
        try {
            envelope = cipher.seal(
                extractCode,
                extractCodeBinding(
                    shareUuid, command.userId(), source.projectId(), source.fileId(),
                    source.revisionId(), checksum
                )
            );
        } catch (RuntimeException exception) {
            throw configurationError();
        }
        Instant now = clock.instant();
        boolean ready = "READY".equals(cache.state());
        Instant activatedAt = ready ? now : null;
        Instant expiresAt = ready ? now.plus(command.expiresInDays(), ChronoUnit.DAYS) : null;
        Instant preparationDeadlineAt = now.plus(24L, ChronoUnit.HOURS);
        String state = ready ? "ACTIVE" : "PENDING_CACHE";
        return new PreparedShare(new CreateShareRecord(
            shareUuid, tokens.digest("public-token", publicToken),
            tokens.digest("extract-code", extractCode), envelope.ciphertext(), envelope.nonce(),
            envelope.keyVersion(), cache.cacheEntryId(), source.projectId(), source.fileId(),
            source.revisionId(), checksum, requireOpaque(command.opaqueFileId()),
            requireOpaque(command.opaqueRevisionId()), command.userId(), sourceClient,
            source.fileName(), source.sizeBytes(), source.mimeType(), expiresAt,
            command.maxDownloads(), state, command.expiresInDays(), preparationDeadlineAt,
            activatedAt
        ), extractCode);
    }

    private String recoverExtractCode(ShareSnapshot share) {
        try {
            String extractCode = extractCodeCipher().open(
                new FileShareExtractCodeCipher.Envelope(
                    share.extractCodeCiphertext(), share.extractCodeNonce(),
                    share.extractCodeKeyVersion()
                ),
                extractCodeBinding(
                    share.shareUuid(), share.createdBy(), share.projectId(), share.fileId(),
                    share.revisionId(), share.checksum()
                )
            );
            if (!tokens().matches("extract-code", extractCode, share.extractCodeDigest())) {
                throw new IllegalArgumentException("extract-code digest mismatch");
            }
            return extractCode;
        } catch (RuntimeException exception) {
            throw configurationError();
        }
    }

    private FileShareExtractCodeCipher extractCodeCipher() {
        FileDeliveryProperties.ExtractCodeEncryption encryption =
            properties.getExtractCodeEncryption();
        return new FileShareExtractCodeCipher(
            encryption.getActiveKeyVersion(), encryption.getKeys(), random
        );
    }

    private FileShareExtractCodeCipher requireExtractCodeCipher() {
        try {
            return extractCodeCipher();
        } catch (RuntimeException exception) {
            throw configurationError();
        }
    }

    private String publicUrl(UUID shareUuid) {
        return properties.getPublicBaseUrl() + "/s/" + publicToken(shareUuid);
    }

    private String publicToken(UUID shareUuid) {
        return tokens().deriveToken("public-share-token", shareUuid.toString());
    }

    private static String extractCodeBinding(
        UUID shareUuid,
        long createdBy,
        long projectId,
        long fileId,
        long revisionId,
        String checksum
    ) {
        return "share:" + shareUuid + "|creator:" + createdBy + "|project:" + projectId
            + "|file:" + fileId + "|revision:" + revisionId + "|checksum:" + checksum;
    }

    public List<FileDeliveryDtos.ShareGrant> list(
        long userId,
        long projectId,
        String opaqueFileId
    ) {
        requireEnabled();
        requireShareAccess(userId, projectId);
        Instant now = clock.instant();
        return shares.list(userId, projectId, requireOpaque(opaqueFileId)).stream()
            .filter(share -> isVisibleInOrdinaryList(share, now))
            .map(share -> toGrant(share, now))
            .limit(1)
            .toList();
    }

    private boolean isVisibleInOrdinaryList(ShareSnapshot share, Instant now) {
        FileDeliveryShareState state = effectiveState(share, now);
        if (state != FileDeliveryShareState.ACTIVE
            && state != FileDeliveryShareState.PENDING_CACHE
            && state != FileDeliveryShareState.PREPARATION_FAILED) {
            return false;
        }
        try {
            validateOwnerAndSourceIdentity(share);
            if (state == FileDeliveryShareState.ACTIVE) {
                validateReadyCache(share);
            } else if (!Set.of("QUEUED", "UPLOADING", "VERIFYING", "READY", "FAILED")
                .contains(share.cacheState())) {
                return false;
            }
            return true;
        } catch (BusinessException exception) {
            return false;
        }
    }

    public FileDeliveryDtos.ShareGrant read(long userId, long projectId, String shareId) {
        requireEnabled();
        requireShareAccess(userId, projectId);
        return toGrant(requireShare(projectId, shareId), clock.instant());
    }

    public FileDeliveryDtos.ShareGrant renew(
        long userId,
        long projectId,
        String shareId,
        FileDeliveryDtos.ShareRenewRequest request
    ) {
        requireEnabled();
        requireShareAccess(userId, projectId);
        if (request == null) {
            throw invalidOptions();
        }
        validateOptions(request.expiresInDays(), request.maxDownloads());
        ShareSnapshot share = requireShare(projectId, shareId);
        requireManageShare(userId, share);
        validateCurrentSource(share);
        return toGrant(shares.renew(
            projectId, share.shareUuid(), clock.instant(), request.expiresInDays(),
            request.maxDownloads()
        ), clock.instant());
    }

    public FileDeliveryDtos.ShareGrant revoke(long userId, long projectId, String shareId) {
        requireEnabled();
        requireShareAccess(userId, projectId);
        ShareSnapshot share = requireShare(projectId, shareId);
        requireManageShare(userId, share);
        return toGrant(shares.revoke(projectId, share.shareUuid()), clock.instant());
    }

    public FileDeliveryDtos.ShareGrant retryPreparation(
        long userId,
        long projectId,
        String shareId
    ) {
        requireEnabled();
        requireShareAccess(userId, projectId);
        ShareSnapshot share = requireShare(projectId, shareId);
        requireManageShare(userId, share);
        validateOwnerAndSourceIdentity(share);
        return toGrant(shares.retryPreparation(
            projectId, share.shareUuid(), userId, clock.instant()
        ), clock.instant());
    }

    public FileDeliveryDtos.PublicShareSummary publicSummary(
        String publicToken,
        String recipientFingerprint
    ) {
        ShareSnapshot share = requirePublicShare(publicToken);
        validateOwnerAndSourceIdentity(share);
        FileDeliveryShareState state = effectiveState(share, clock.instant());
        switch (state) {
            case ACTIVE, EXHAUSTED -> validateReadyCache(share);
            case PENDING_CACHE, PREPARATION_FAILED -> {
                // Source identity is authoritative while the immutable cache is prepared.
            }
            case EXPIRED -> throw expired();
            case SOURCE_INVALID -> throw sourceInvalid();
            case REVOKED -> throw revoked();
        }
        return new FileDeliveryDtos.PublicShareSummary(
            share.shareUuid().toString(), share.fileName(), share.sizeBytes(), share.mimeType(),
            instantText(share.expiresAt()),
            Math.max(share.maxDownloads() - share.usedDownloads(), 0),
            state, state == FileDeliveryShareState.ACTIVE,
            cacheState(share.cacheState()), share.cacheUploadedBytes(),
            share.sizeBytes(), progressPercent(share), instantText(share.cacheLastProgressAt()),
            instantText(share.activatedAt())
        );
    }

    public FileDeliveryDtos.ShareAccessSession access(
        String publicToken,
        String extractCode,
        String recipientFingerprint
    ) {
        requireEnabled();
        ShareSnapshot share = requirePublicShare(publicToken);
        validateActiveShare(share);
        String fingerprintDigest = tokens().digest(
            "recipient-fingerprint", requireFingerprint(recipientFingerprint)
        );
        Instant now = clock.instant();
        CodeRisk risk = shares.codeRisk(share.id(), fingerprintDigest).orElse(null);
        if (risk != null && risk.blockedUntil() != null && risk.blockedUntil().isAfter(now)) {
            throw rateLimited();
        }
        if (!tokens().matches("extract-code", extractCode, share.extractCodeDigest())) {
            CodeRisk after = shares.recordCodeFailure(
                share.id(), fingerprintDigest, now.plus(10, ChronoUnit.MINUTES)
            );
            if (after.blockedUntil() != null && after.blockedUntil().isAfter(now)) {
                throw rateLimited();
            }
            throw invalidCode();
        }
        shares.clearCodeFailures(share.id(), fingerprintDigest);
        String accessToken = tokens().randomToken();
        Instant expiresAt = now.plus(properties.getShareAccessSessionTtl());
        shares.createAccessSession(
            share.id(), tokens().digest("access-session", accessToken),
            fingerprintDigest, expiresAt
        );
        return new FileDeliveryDtos.ShareAccessSession(
            accessToken, share.shareUuid().toString(), share.fileName(), share.sizeBytes(),
            share.mimeType(), expiresAt.toString()
        );
    }

    public FileDeliveryDtos.ShareDownloadSession createDownload(
        String publicToken,
        String accessSessionToken,
        String recipientFingerprint,
        String idempotencyKey
    ) {
        requireEnabled();
        ShareSnapshot share = requirePublicShare(publicToken);
        validateDownloadShare(share);
        FileShareTokenCodec tokens = tokens();
        String fingerprintDigest = tokens.digest(
            "recipient-fingerprint", requireFingerprint(recipientFingerprint)
        );
        Instant now = clock.instant();
        AccessSession access = shares.findAccessSession(
            share.id(), tokens.digest("access-session", accessSessionToken),
            fingerprintDigest, now
        ).orElseThrow(FileShareApplicationService::invalidAccessSession);
        String requestKey = requireIdempotencyKey(idempotencyKey);
        validateCurrentSource(share);
        CloudCacheGateway.CloudObject object = cloud.head(share.providerObjectRef());
        if (object.sizeBytes() != share.sizeBytes()
            || !share.checksum().equals(object.sourceChecksum())) {
            throw sourceInvalid();
        }
        Duration ttl = properties.getSignedUrlTtl();
        URI signedUrl = cloud.signGet(share.providerObjectRef(), ttl);
        String requestIdentity = access.id() + ":" + requestKey;
        String downloadSessionToken = tokens.deriveToken(
            "download-session-token", requestIdentity
        );
        String countKeyDigest = tokens.digest("download-count-key", requestIdentity);
        Instant expiresAt = now.plus(ttl);
        String binding = downloadUrlBinding(share.id(), access.id(), countKeyDigest);
        String candidateEnvelope = downloadUrlCipher().seal(signedUrl, binding);
        DownloadReservation issue = shares.issueDownload(
            share.id(), access.id(), tokens.digest("download-session", downloadSessionToken),
            countKeyDigest, candidateEnvelope, expiresAt, now
        );
        URI issuedUrl = downloadUrlCipher().open(issue.signedUrlEnvelope(), binding);
        return new FileDeliveryDtos.ShareDownloadSession(
            downloadSessionToken, share.shareUuid().toString(), issuedUrl.toString(),
            issue.expiresAt().toString(), true, true, issue.remainingDownloads()
        );
    }

    public void activatePending(long cacheEntryId) {
        shares.activatePending(cacheEntryId, clock.instant());
    }

    public FileDeliveryDtos.ShareDownloadReceipt recordSuccessfulDownload(
        String downloadSessionToken,
        String recipientFingerprint,
        long successfulBytes
    ) {
        requireEnabled();
        DownloadIssue issue = shares.recordSuccessfulDownload(
            tokens().digest("download-session", requireOpaque(downloadSessionToken)),
            tokens().digest(
                "recipient-fingerprint", requireFingerprint(recipientFingerprint)
            ),
            successfulBytes,
            clock.instant()
        );
        quota.recordSuccessfulGet(issue.cacheEntryId(), successfulBytes);
        return new FileDeliveryDtos.ShareDownloadReceipt(
            issue.counted(), issue.remainingDownloads()
        );
    }

    private void validateActiveShare(ShareSnapshot share) {
        FileDeliveryShareState state = effectiveState(share, clock.instant());
        if (state != FileDeliveryShareState.ACTIVE) {
            throw switch (state) {
                case PENDING_CACHE, PREPARATION_FAILED -> cacheNotReady();
                case EXPIRED -> expired();
                case EXHAUSTED -> exhausted();
                case SOURCE_INVALID -> sourceInvalid();
                default -> revoked();
            };
        }
        validateCurrentSource(share);
    }

    private void validateDownloadShare(ShareSnapshot share) {
        FileDeliveryShareState state = effectiveState(share, clock.instant());
        if (state != FileDeliveryShareState.ACTIVE
            && state != FileDeliveryShareState.EXHAUSTED) {
            throw switch (state) {
                case PENDING_CACHE, PREPARATION_FAILED -> cacheNotReady();
                case EXPIRED -> expired();
                case SOURCE_INVALID -> sourceInvalid();
                default -> revoked();
            };
        }
        validateCurrentSource(share);
    }

    private void validateCurrentSource(ShareSnapshot share) {
        validateOwnerAndSourceIdentity(share);
        validateReadyCache(share);
    }

    private static void validateReadyCache(ShareSnapshot share) {
        if (!"READY".equals(share.cacheState())
            || share.providerObjectRef() == null || share.providerObjectRef().isBlank()) {
            throw sourceInvalid();
        }
    }

    private void validateOwnerAndSourceIdentity(ShareSnapshot share) {
        if (!authorization.isAllowed(
            share.createdBy(), share.projectId(), DOWNLOAD_PERMISSION, "PROJECT"
        )) {
            throw sourceInvalid();
        }
        SourceIdentity current = cacheStore.resolveCurrentSource(
            share.projectId(), share.fileId(), share.revisionId()
        );
        if (!share.checksum().equals(current.checksum())
            || current.sizeBytes() != share.sizeBytes()) {
            throw sourceInvalid();
        }
        requireShareContentSafety(current);
    }

    private void requireShareContentSafety(SourceIdentity source) {
        if (contentEvidence.findPublished(source.projectId(),source.fileId(),source.revisionId(),
            source.revisionObjectId(),source.objectVersionId(),source.checksum(),source.sizeBytes()).blocksSharing()) {
            throw sourceInvalid();
        }
    }

    private ShareSnapshot requirePublicShare(String publicToken) {
        requireEnabled();
        String digest = tokens().digest("public-token", requireOpaque(publicToken));
        return shares.findByPublicTokenDigest(digest)
            .orElseThrow(FileShareApplicationService::revoked);
    }

    private ShareSnapshot requireShare(long projectId, String shareId) {
        try {
            return shares.find(projectId, UUID.fromString(shareId))
                .orElseThrow(FileShareApplicationService::revoked);
        } catch (IllegalArgumentException exception) {
            throw revoked();
        }
    }

    private void requireShareAccess(long userId, long projectId) {
        authorization.requireAllowed(userId, projectId, DOWNLOAD_PERMISSION, "PROJECT");
    }

    private void requireManageShare(long userId, ShareSnapshot share) {
        if (share.createdBy() == userId) {
            return;
        }
        authorization.requireAllowed(
            userId, share.projectId(), TEAM_MANAGE_PERMISSION, "PROJECT"
        );
    }

    private void requireEnabled() {
        if (!properties.isEnabled() || !properties.getCos().isEnabled()) {
            throw cosUnavailable();
        }
        properties.requireShareSecret();
    }

    private FileShareTokenCodec tokens() {
        return new FileShareTokenCodec(properties.requireShareSecret(), random);
    }

    private static void validateOptions(int expiresInDays, int maxDownloads) {
        if (!ALLOWED_EXPIRY_DAYS.contains(expiresInDays)
            || !ALLOWED_DOWNLOAD_COUNTS.contains(maxDownloads)) {
            throw invalidOptions();
        }
    }

    private static void requireExactSource(CreateCommand command, SourceIdentity source) {
        if (!Objects.equals(command.checksum(), source.checksum())
            || source.projectId() != command.projectId()
            || source.fileId() != command.internalFileId()
            || source.revisionId() != command.internalRevisionId()) {
            throw sourceVersionChanged();
        }
    }

    private static void requireExactCache(SourceIdentity source, CacheSnapshot cache) {
        if (!source.equals(cache.source())) {
            throw sourceVersionChanged();
        }
        if (!Set.of("QUEUED", "UPLOADING", "VERIFYING", "READY")
            .contains(cache.state())) {
            throw sourceInvalid();
        }
    }

    private static String normalizeClient(String sourceClient) {
        String value = sourceClient == null ? "" : sourceClient.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_CLIENTS.contains(value)) {
            throw new IllegalArgumentException("unsupported file share source client");
        }
        return value;
    }

    private static String requireOpaque(String value) {
        if (value == null || value.isBlank() || value.length() > 255) {
            throw new BusinessException(
                "FILE_RESOURCE_NOT_FOUND", "目标资源不存在或已无权访问。", HttpStatus.NOT_FOUND
            );
        }
        return value.trim();
    }

    private static String requireFingerprint(String value) {
        if (value == null || value.isBlank() || value.length() > 1024) {
            throw invalidCode();
        }
        return value;
    }

    private static String requireIdempotencyKey(String value) {
        if (value == null || value.isBlank() || value.length() > 128
            || !value.matches("[A-Za-z0-9._:-]{8,128}")) {
            throw new BusinessException(
                "FILE_DELIVERY_IDEMPOTENCY_KEY_INVALID",
                "下载请求标识无效，请重新发起下载。",
                HttpStatus.BAD_REQUEST
            );
        }
        return value;
    }

    private static String downloadUrlBinding(long shareId, long accessId, String requestDigest) {
        return "share:" + shareId + "|access:" + accessId + "|request:" + requestDigest;
    }

    private FileShareDownloadUrlCipher downloadUrlCipher() {
        return new FileShareDownloadUrlCipher(properties.requireShareSecret(), random);
    }

    private static FileDeliveryDtos.ShareGrant toGrant(ShareSnapshot share, Instant now) {
        return new FileDeliveryDtos.ShareGrant(
            share.shareUuid().toString(), Long.toString(share.projectId()),
            share.opaqueFileId(), share.opaqueRevisionId(), share.checksum(),
            share.fileName(), share.sizeBytes(), share.mimeType(), instantText(share.expiresAt()),
            share.maxDownloads(), share.usedDownloads(),
            effectiveState(share, now), cacheState(share.cacheState()),
            share.createdAt().toString()
        );
    }

    private static FileDeliveryShareState effectiveState(ShareSnapshot share, Instant now) {
        FileDeliveryShareState stored;
        try {
            stored = FileDeliveryShareState.valueOf(share.state());
        } catch (RuntimeException exception) {
            return FileDeliveryShareState.SOURCE_INVALID;
        }
        if (stored == FileDeliveryShareState.REVOKED
            || stored == FileDeliveryShareState.SOURCE_INVALID) {
            return stored;
        }
        if (stored == FileDeliveryShareState.PENDING_CACHE) {
            if ("FAILED".equals(share.cacheState())
                || share.preparationDeadlineAt() == null
                || !share.preparationDeadlineAt().isAfter(now)) {
                return FileDeliveryShareState.PREPARATION_FAILED;
            }
            return stored;
        }
        if (stored == FileDeliveryShareState.PREPARATION_FAILED) {
            return stored;
        }
        if (share.expiresAt() == null) {
            return FileDeliveryShareState.SOURCE_INVALID;
        }
        if (!share.expiresAt().isAfter(now)) {
            return FileDeliveryShareState.EXPIRED;
        }
        if (share.usedDownloads() >= share.maxDownloads()) {
            return FileDeliveryShareState.EXHAUSTED;
        }
        return stored;
    }

    private static FileDeliveryCacheState cacheState(String value) {
        try {
            return FileDeliveryCacheState.valueOf(value);
        } catch (RuntimeException exception) {
            return FileDeliveryCacheState.FAILED;
        }
    }

    private static Integer progressPercent(ShareSnapshot share) {
        if ("QUEUED".equals(share.cacheState()) || "NOT_CACHED".equals(share.cacheState())) {
            return null;
        }
        if (share.sizeBytes() <= 0L) {
            return null;
        }
        return (int) Math.min(
            100L,
            Math.max(0L, (share.cacheUploadedBytes() * 100L) / share.sizeBytes())
        );
    }

    private static String instantText(Instant value) {
        return value == null ? null : value.toString();
    }

    private static BusinessException invalidOptions() {
        return new BusinessException(
            "FILE_SHARE_OPTIONS_INVALID", "请选择允许的有效期和下载次数。", HttpStatus.BAD_REQUEST
        );
    }

    private static BusinessException invalidCode() {
        return new BusinessException(
            "SHARE_CODE_INVALID", "提取码不正确。", HttpStatus.UNAUTHORIZED
        );
    }

    private static BusinessException rateLimited() {
        return new BusinessException(
            "SHARE_RATE_LIMITED", "提取码错误次数过多，请稍后再试。", HttpStatus.TOO_MANY_REQUESTS
        );
    }

    private static BusinessException invalidAccessSession() {
        return new BusinessException(
            "SHARE_ACCESS_SESSION_INVALID", "分享访问会话已失效。", HttpStatus.UNAUTHORIZED
        );
    }

    private static BusinessException expired() {
        return new BusinessException("SHARE_EXPIRED", "分享已过期。", HttpStatus.GONE);
    }

    private static BusinessException exhausted() {
        return new BusinessException(
            "SHARE_DOWNLOADS_EXHAUSTED", "分享下载次数已用完。", HttpStatus.GONE
        );
    }

    private static BusinessException revoked() {
        return new BusinessException("SHARE_REVOKED", "分享已撤销。", HttpStatus.GONE);
    }

    private static BusinessException sourceInvalid() {
        return new BusinessException(
            "SHARE_SOURCE_INVALID", "分享源版本已失效。", HttpStatus.CONFLICT
        );
    }

    private static BusinessException sourceVersionChanged() {
        return new BusinessException(
            "SOURCE_VERSION_CHANGED", "源版本已变化，请重新创建分享。", HttpStatus.CONFLICT
        );
    }

    private static BusinessException cosUnavailable() {
        return new BusinessException(
            "COS_TEMPORARILY_UNAVAILABLE", "高速下载服务暂不可用。",
            HttpStatus.SERVICE_UNAVAILABLE
        );
    }

    private static BusinessException cacheNotReady() {
        return new BusinessException(
            "FILE_DELIVERY_CACHE_NOT_READY",
            "文件仍在后台准备，完成后即可验证并下载。",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException configurationError() {
        return new BusinessException(
            "FILE_SHARE_CONFIGURATION_ERROR",
            "下载服务配置异常，请联系管理员。",
            HttpStatus.SERVICE_UNAVAILABLE
        );
    }

    private record PreparedShare(CreateShareRecord record, String extractCode) {
    }

    public record CreateCommand(
        long userId,
        long projectId,
        long internalFileId,
        long internalRevisionId,
        String opaqueFileId,
        String opaqueRevisionId,
        String checksum,
        int expiresInDays,
        int maxDownloads,
        String sourceClient
    ) {
    }

    public record ResolveCommand(
        long userId,
        long projectId,
        long internalFileId,
        long internalRevisionId,
        String opaqueFileId,
        String opaqueRevisionId,
        String checksum,
        int expiresInDays,
        int maxDownloads,
        String sourceClient,
        String idempotencyKey
    ) {
    }

}
