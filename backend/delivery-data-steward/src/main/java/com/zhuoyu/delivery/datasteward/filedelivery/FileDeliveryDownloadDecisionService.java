package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.SourceIdentity;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.CacheSnapshot;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDownloadMode;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryCacheState;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryPreparationState;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import java.util.Optional;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class FileDeliveryDownloadDecisionService {

    private final FileDeliveryCacheStore store;
    private final FileDeliveryCacheCoordinator caches;
    private final FileDeliveryInternalDownloadService cachedDownloads;
    private final long cacheThresholdBytes;

    @Autowired
    public FileDeliveryDownloadDecisionService(
        FileDeliveryCacheStore store,
        FileDeliveryCacheCoordinator caches,
        FileDeliveryInternalDownloadService cachedDownloads,
        FileDeliveryProperties properties
    ) {
        this(store, caches, cachedDownloads, properties.getCacheThresholdBytes());
    }

    FileDeliveryDownloadDecisionService(
        FileDeliveryCacheStore store,
        FileDeliveryCacheCoordinator caches,
        FileDeliveryInternalDownloadService cachedDownloads,
        long cacheThresholdBytes
    ) {
        this.store = Objects.requireNonNull(store, "store");
        this.caches = Objects.requireNonNull(caches, "caches");
        this.cachedDownloads = Objects.requireNonNull(cachedDownloads, "cachedDownloads");
        if (cacheThresholdBytes <= 0L) {
            throw new IllegalArgumentException("cache threshold must be positive");
        }
        this.cacheThresholdBytes = cacheThresholdBytes;
    }

    public FileDeliveryDtos.UnifiedDownloadDecision decide(
        Command command,
        FileDeliveryDirectDownloadIssuer directDownloads
    ) {
        return decide(command, directDownloads, true);
    }

    public FileDeliveryDtos.UnifiedDownloadDecision decideRevision(
        Command command,
        FileDeliveryDirectDownloadIssuer directDownloads
    ) {
        return decide(command, directDownloads, false);
    }

    private FileDeliveryDtos.UnifiedDownloadDecision decide(
        Command command,
        FileDeliveryDirectDownloadIssuer directDownloads,
        boolean currentRevision
    ) {
        Command request = requireCommand(command);
        Objects.requireNonNull(directDownloads, "directDownloads");
        SourceIdentity source = resolveSource(request, currentRevision);
        Optional<CacheSnapshot> readyCache = source.sizeBytes() > cacheThresholdBytes
            ? store.findReady(source) : Optional.empty();
        FileDeliveryDownloadMode mode = FileDeliveryDownloadMode.valueOf(
            new FileDeliveryDownloadRoutingPolicy(cacheThresholdBytes)
                .decide(source.sizeBytes(), readyCache.isPresent()).name()
        );
        if (mode == FileDeliveryDownloadMode.CACHE_READY) {
            try {
                FileDeliveryDtos.AuthenticatedDownloadSession cached = currentRevision
                    ? cachedDownloads.issue(cachedCommand(request))
                    : cachedDownloads.issueRevision(cachedCommand(request));
                requireUnchanged(source, request, currentRevision);
                if (!source.checksum().equals(cached.checksum())) {
                    throw new BusinessException(
                        "FILE_DELIVERY_DOWNLOAD_SESSION_INVALID", "高速缓存校验失败。",
                        HttpStatus.PRECONDITION_FAILED
                    );
                }
                return new FileDeliveryDtos.UnifiedDownloadDecision(
                    Long.toString(request.projectId()), request.opaqueFileId(),
                    request.opaqueRevisionId(), source.checksum(), mode,
                    cached.downloadUrl(), cached.expiresAt(), cached.rangeSupported(),
                    readyCache.orElseThrow().cacheUuid().toString(),
                    FileDeliveryCacheState.READY, "高速缓存下载"
                );
            } catch (BusinessException invalidCache) {
                mode = FileDeliveryDownloadMode.DIRECT_AND_WARMING;
            }
        }
        FileDeliveryDirectDownloadIssuer.Grant grant = directDownloads.issue(
            directCommand(request, source)
        );
        requireUnchanged(source, request, currentRevision);
        if (mode == FileDeliveryDownloadMode.DIRECT_AND_WARMING) {
            FileDeliveryCacheCoordinator.Preparation preparation;
            try {
                preparation = currentRevision
                    ? caches.prepareCurrent(
                        request.projectId(), request.fileId(), request.revisionId(),
                        request.userId()
                    )
                    : caches.prepareRevision(
                        request.projectId(), request.fileId(), request.revisionId(),
                        request.userId()
                    );
            } catch (BusinessException cacheUnavailable) {
                return new FileDeliveryDtos.UnifiedDownloadDecision(
                    Long.toString(request.projectId()), request.opaqueFileId(),
                    request.opaqueRevisionId(), source.checksum(), mode,
                    grant.downloadUrl(), grant.expiresAt().toString(), grant.rangeSupported(),
                    null, null, "高速缓存暂不可用，本次直接下载"
                );
            }
            return new FileDeliveryDtos.UnifiedDownloadDecision(
                Long.toString(request.projectId()), request.opaqueFileId(),
                request.opaqueRevisionId(), source.checksum(), mode,
                grant.downloadUrl(), grant.expiresAt().toString(), grant.rangeSupported(),
                preparation.preparationId().toString(), cacheState(preparation.state()),
                "正在为后续高速下载准备缓存"
            );
        }
        return new FileDeliveryDtos.UnifiedDownloadDecision(
            Long.toString(request.projectId()), request.opaqueFileId(),
            request.opaqueRevisionId(), source.checksum(), mode,
            grant.downloadUrl(), grant.expiresAt().toString(), grant.rangeSupported(),
            null, null, "直接下载"
        );
    }

    private static FileDeliveryCacheState cacheState(FileDeliveryPreparationState state) {
        return switch (state) {
            case NOT_CACHED, QUOTA_WAITING, CANCELLED -> FileDeliveryCacheState.NOT_CACHED;
            case QUEUED -> FileDeliveryCacheState.QUEUED;
            case UPLOADING -> FileDeliveryCacheState.UPLOADING;
            case VERIFYING -> FileDeliveryCacheState.VERIFYING;
            case READY -> FileDeliveryCacheState.READY;
            case FAILED -> FileDeliveryCacheState.FAILED;
        };
    }

    private void requireUnchanged(
        SourceIdentity frozen,
        Command request,
        boolean currentRevision
    ) {
        SourceIdentity current = resolveSource(request, currentRevision);
        if (!frozen.equals(current)) {
            throw new BusinessException(
                "SOURCE_VERSION_CHANGED", "文件版本已变化，请重新下载。",
                HttpStatus.CONFLICT
            );
        }
    }

    private SourceIdentity resolveSource(Command request, boolean currentRevision) {
        return currentRevision
            ? store.resolveCurrentSource(
                request.projectId(), request.fileId(), request.revisionId()
            )
            : store.resolveRevisionSource(
                request.projectId(), request.fileId(), request.revisionId()
            );
    }

    private static FileDeliveryDirectDownloadIssuer.Command directCommand(
        Command request,
        SourceIdentity source
    ) {
        return new FileDeliveryDirectDownloadIssuer.Command(
            request.projectId(), request.fileId(), request.revisionId(),
            source.objectVersionId(),
            request.opaqueFileId(), request.opaqueRevisionId(), request.userId(),
            request.sourceClient(), request.idempotencyKey()
        );
    }

    private static FileDeliveryInternalDownloadService.IssueCommand cachedCommand(
        Command request
    ) {
        return new FileDeliveryInternalDownloadService.IssueCommand(
            request.projectId(), request.fileId(), request.revisionId(),
            request.opaqueFileId(), request.opaqueRevisionId(), request.userId(),
            request.sourceClient(), request.idempotencyKey()
        );
    }

    private static Command requireCommand(Command command) {
        if (command == null || command.projectId() <= 0L || command.fileId() <= 0L
            || command.revisionId() <= 0L || command.userId() <= 0L
            || command.opaqueFileId() == null || command.opaqueFileId().isBlank()
            || command.opaqueRevisionId() == null || command.opaqueRevisionId().isBlank()) {
            throw new IllegalArgumentException("download decision command is incomplete");
        }
        if (command.sourceClient() == null
            || !command.sourceClient().toUpperCase(Locale.ROOT)
                .matches("DATAHUB|COLLAB|MOBILE")
            || command.idempotencyKey() == null
            || !command.idempotencyKey().matches("[A-Za-z0-9._:-]{8,128}")) {
            throw new BusinessException(
                "FILE_DELIVERY_IDEMPOTENCY_KEY_INVALID", "下载请求标识无效。",
                HttpStatus.BAD_REQUEST
            );
        }
        return new Command(
            command.projectId(), command.fileId(), command.revisionId(),
            command.opaqueFileId().trim(), command.opaqueRevisionId().trim(),
            command.userId(), command.sourceClient().toUpperCase(Locale.ROOT),
            command.idempotencyKey().trim()
        );
    }

    public record Command(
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
