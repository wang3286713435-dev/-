package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.CacheSnapshot;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.SourceIdentity;
import com.zhuoyu.delivery.datasteward.filedelivery.InternalDownloadSessionStore.Reservation;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class FileDeliveryInternalDownloadService {

    private final FileDeliveryCacheStore caches;
    private final InternalDownloadSessionStore sessions;
    private final CloudCacheGateway cloud;
    private final FileDeliveryProperties properties;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public FileDeliveryInternalDownloadService(
        FileDeliveryCacheStore caches,
        InternalDownloadSessionStore sessions,
        CloudCacheGateway cloud,
        FileDeliveryProperties properties,
        Clock clock
    ) {
        this.caches = Objects.requireNonNull(caches, "caches");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.cloud = Objects.requireNonNull(cloud, "cloud");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public FileDeliveryDtos.AuthenticatedDownloadSession issue(IssueCommand command) {
        return issue(command, true);
    }

    public FileDeliveryDtos.AuthenticatedDownloadSession issueRevision(
        IssueCommand command
    ) {
        return issue(command, false);
    }

    private FileDeliveryDtos.AuthenticatedDownloadSession issue(
        IssueCommand command,
        boolean currentRevision
    ) {
        requireEnabled();
        IssueCommand request = requireCommand(command);
        SourceIdentity source = currentRevision
            ? caches.resolveCurrentSource(
                request.projectId(), request.fileId(), request.revisionId()
            )
            : caches.resolveRevisionSource(
                request.projectId(), request.fileId(), request.revisionId()
            );
        CacheSnapshot cache = caches.findReady(source).orElseThrow(
            FileDeliveryInternalDownloadService::cacheNotReady
        );
        CloudCacheGateway.CloudObject object = cloud.head(cache.providerObjectRef());
        if (object.sizeBytes() != source.sizeBytes()
            || !source.checksum().equals(object.sourceChecksum())) {
            throw cacheInvalid();
        }
        FileShareTokenCodec tokens = tokens();
        String requestIdentity = request.projectId() + ":" + request.fileId() + ":"
            + request.revisionId() + ":" + request.userId() + ":"
            + request.sourceClient() + ":" + request.idempotencyKey();
        String sessionToken = tokens.deriveToken("internal-download-session", requestIdentity);
        String sessionDigest = tokens.digest("internal-download-session", sessionToken);
        String idempotencyDigest = tokens.digest(
            "internal-download-idempotency", requestIdentity
        );
        Duration ttl = properties.getSignedUrlTtl();
        Instant now = clock.instant();
        Instant expiresAt = now.plus(ttl);
        URI signedUrl = cloud.signGet(cache.providerObjectRef(), ttl);
        String binding = cache.cacheEntryId() + ":" + request.userId() + ":"
            + request.sourceClient() + ":" + idempotencyDigest;
        FileShareDownloadUrlCipher cipher = cipher();
        Reservation reservation = sessions.issue(new InternalDownloadSessionStore.IssueCommand(
            cache.cacheEntryId(), source.projectId(), source.fileId(), source.revisionId(),
            source.revisionObjectId(), source.objectVersionId(), source.checksum(),
            request.userId(), request.sourceClient(), idempotencyDigest, sessionDigest,
            cipher.seal(signedUrl, binding), expiresAt, now
        ));
        URI issuedUrl = cipher.open(reservation.signedUrlEnvelope(), binding);
        return new FileDeliveryDtos.AuthenticatedDownloadSession(
            sessionToken, Long.toString(request.projectId()), request.opaqueFileId(),
            request.opaqueRevisionId(), source.checksum(), issuedUrl.toString(),
            reservation.expiresAt().toString(), true, true,
            request.sourceClient(), reservation.newlyIssued()
        );
    }

    private void requireEnabled() {
        if (!properties.isEnabled() || !properties.getCos().isEnabled()) {
            throw new BusinessException(
                "COS_TEMPORARILY_UNAVAILABLE", "高速缓存暂不可用。",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    private static IssueCommand requireCommand(IssueCommand command) {
        if (command == null || command.projectId() <= 0L || command.fileId() <= 0L
            || command.revisionId() <= 0L || command.userId() <= 0L
            || command.opaqueFileId() == null || command.opaqueFileId().isBlank()
            || command.opaqueRevisionId() == null || command.opaqueRevisionId().isBlank()
            || command.sourceClient() == null
            || !command.sourceClient().matches("DATAHUB|COLLAB|MOBILE")
            || command.idempotencyKey() == null
            || !command.idempotencyKey().matches("[A-Za-z0-9._:-]{8,128}")) {
            throw new BusinessException(
                "FILE_DELIVERY_IDEMPOTENCY_KEY_INVALID", "下载请求标识无效。",
                HttpStatus.BAD_REQUEST
            );
        }
        return new IssueCommand(
            command.projectId(), command.fileId(), command.revisionId(),
            command.opaqueFileId().trim(), command.opaqueRevisionId().trim(),
            command.userId(), command.sourceClient().toUpperCase(Locale.ROOT),
            command.idempotencyKey().trim()
        );
    }

    private FileShareTokenCodec tokens() {
        return new FileShareTokenCodec(properties.requireShareSecret(), random);
    }

    private FileShareDownloadUrlCipher cipher() {
        return new FileShareDownloadUrlCipher(properties.requireShareSecret(), random);
    }

    private static BusinessException cacheNotReady() {
        return new BusinessException(
            "FILE_DELIVERY_CACHE_NOT_READY", "高速缓存尚未准备完成。",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException cacheInvalid() {
        return new BusinessException(
            "FILE_DELIVERY_DOWNLOAD_SESSION_INVALID", "高速缓存校验失败。",
            HttpStatus.PRECONDITION_FAILED
        );
    }

    public record IssueCommand(
        long projectId,
        long fileId,
        long revisionId,
        String opaqueFileId,
        String opaqueRevisionId,
        long userId,
        String sourceClient,
        String idempotencyKey
    ) {
    }
}
