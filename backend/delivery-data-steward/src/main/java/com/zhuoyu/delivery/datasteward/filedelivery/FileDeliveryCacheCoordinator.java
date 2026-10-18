package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.CacheSnapshot;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.SourceIdentity;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryErrorCode;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryPreparationState;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class FileDeliveryCacheCoordinator {

    private final FileDeliveryCacheStore store;
    private final CloudCacheGateway cloud;
    private final FileDeliveryProperties properties;

    FileDeliveryCacheCoordinator(
        FileDeliveryCacheStore store,
        CloudCacheGateway cloud,
        FileDeliveryProperties properties
    ) {
        this.store = Objects.requireNonNull(store, "store");
        this.cloud = Objects.requireNonNull(cloud, "cloud");
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    public Preparation prepare(long projectId, String assetUuid, long requestedBy) {
        requireEnabled();
        cloud.validateConnection();
        SourceIdentity source = store.resolveCurrentSource(projectId, assetUuid);
        return prepare(source, requestedBy);
    }

    public Preparation prepareCurrent(
        long projectId,
        long fileId,
        long revisionId,
        long requestedBy
    ) {
        requireEnabled();
        cloud.validateConnection();
        SourceIdentity source = store.resolveCurrentSource(projectId, fileId, revisionId);
        return prepare(source, requestedBy);
    }

    public Preparation prepareRevision(
        long projectId,
        long fileId,
        long revisionId,
        long requestedBy
    ) {
        requireEnabled();
        cloud.validateConnection();
        SourceIdentity source = store.resolveRevisionSource(
            projectId, fileId, revisionId
        );
        return prepare(source, requestedBy);
    }

    private Preparation prepare(SourceIdentity source, long requestedBy) {
        if (requestedBy <= 0L) {
            throw new IllegalArgumentException("requestedBy must be positive");
        }
        UUID proposed = UUID.randomUUID();
        String objectRef = CloudCacheObjectKey.forCache(
            properties.getCos().getPrefix(),
            proposed,
            source.checksum()
        );
        FileDeliveryProperties.Quota configured = properties.getQuota();
        CacheSnapshot snapshot = store.reserve(
            source,
            requestedBy,
            proposed,
            objectRef,
            new FileDeliveryQuotaPolicy(
                configured.getHardLimitBytes(),
                configured.getCleanupTriggerBytes(),
                configured.getCleanupTargetBytes()
            )
        );
        return toPreparation(snapshot);
    }

    public Preparation read(long projectId, UUID preparationId) {
        requireEnabled();
        CacheSnapshot snapshot = store.find(projectId, preparationId)
            .orElseThrow(FileDeliveryCacheCoordinator::notFound);
        return toPreparation(snapshot);
    }

    private void requireEnabled() {
        if (!properties.isEnabled() || !properties.getCos().isEnabled()) {
            throw new BusinessException(
                "COS_TEMPORARILY_UNAVAILABLE",
                "高速缓存尚未启用，请继续使用原始下载。",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    private static Preparation toPreparation(CacheSnapshot snapshot) {
        FileDeliveryPreparationState state = preparationState(snapshot);
        FileDeliveryErrorCode errorCode = errorCode(snapshot.failureCode());
        long total = snapshot.source().sizeBytes();
        long uploaded = snapshot.uploadedBytes();
        int progress = total == 0L
            ? 0
            : (int) Math.min(100.0d, ((double) uploaded * 100.0d) / total);
        return new Preparation(
            snapshot.cacheUuid(),
            snapshot.source().projectId(),
            snapshot.source().fileId(),
            snapshot.source().assetUuid(),
            snapshot.source().revisionId(),
            snapshot.source().checksum(),
            state,
            snapshot.cacheHit(),
            uploaded,
            total,
            progress,
            errorCode,
            snapshot.createdAt(),
            snapshot.updatedAt()
        );
    }

    private static FileDeliveryPreparationState preparationState(CacheSnapshot snapshot) {
        if ("CACHE_QUOTA_WAITING".equals(snapshot.failureCode())) {
            return FileDeliveryPreparationState.QUOTA_WAITING;
        }
        if ("EVICTABLE".equals(snapshot.state())) {
            return FileDeliveryPreparationState.READY;
        }
        try {
            return FileDeliveryPreparationState.valueOf(snapshot.state().toUpperCase(Locale.ROOT));
        } catch (RuntimeException exception) {
            return FileDeliveryPreparationState.FAILED;
        }
    }

    private static FileDeliveryErrorCode errorCode(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return FileDeliveryErrorCode.valueOf(value);
        } catch (IllegalArgumentException exception) {
            return FileDeliveryErrorCode.CACHE_UPLOAD_FAILED;
        }
    }

    private static BusinessException notFound() {
        return new BusinessException(
            "FILE_DELIVERY_PREPARATION_NOT_FOUND",
            "文件交付任务不存在或已无权访问。",
            HttpStatus.NOT_FOUND
        );
    }

    public record Preparation(
        UUID preparationId,
        long projectId,
        long fileId,
        String assetUuid,
        long revisionId,
        String checksum,
        FileDeliveryPreparationState state,
        boolean cacheHit,
        long uploadedBytes,
        long totalBytes,
        int progressPercent,
        FileDeliveryErrorCode errorCode,
        Instant createdAt,
        Instant updatedAt
    ) {
    }
}
