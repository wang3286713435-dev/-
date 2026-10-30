package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.datasteward.maintenance.FileWork;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;

import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryQuotaStore.EvictionClaim;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
@FileWork(FileWorkGate.Kind.CLEANUP)
public class FileDeliveryQuotaService {

    private final FileDeliveryQuotaStore store;
    private final CloudCacheGateway cloud;
    private final FileDeliveryProperties properties;
    private final Clock clock;

    @Autowired
    public FileDeliveryQuotaService(
        FileDeliveryQuotaStore store,
        CloudCacheGateway cloud,
        FileDeliveryProperties properties
    ) {
        this(store, cloud, properties, Clock.systemUTC());
    }

    FileDeliveryQuotaService(
        FileDeliveryQuotaStore store,
        CloudCacheGateway cloud,
        FileDeliveryProperties properties,
        Clock clock
    ) {
        this.store = Objects.requireNonNull(store, "store");
        this.cloud = Objects.requireNonNull(cloud, "cloud");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public FileDeliveryDtos.CacheUsageSummary usage() {
        return store.usage(policy(), clock.instant());
    }

    public CleanupResult cleanupIfRequired() {
        FileDeliveryDtos.CacheUsageSummary usage = usage();
        if (usage.usedBytes() < usage.cleanupTriggerBytes()) {
            return new CleanupResult(usage.usedBytes(), usage.usedBytes(), 0L, 0);
        }
        long targetRelease = usage.usedBytes() - usage.cleanupTargetBytes();
        List<EvictionClaim> claims = store.claimEvictions(targetRelease, clock.instant(), 1000);
        long released = 0L;
        int count = 0;
        for (EvictionClaim claim : claims) {
            try {
                cloud.delete(claim.providerObjectRef());
                store.completeEviction(claim);
                released = Math.addExact(released, claim.sizeBytes());
                count++;
            } catch (RuntimeException exception) {
                store.releaseEviction(claim);
            }
        }
        return new CleanupResult(
            usage.usedBytes(), Math.max(0L, usage.usedBytes() - released), released, count
        );
    }

    public void recordSuccessfulGet(long cacheEntryId, long bytes) {
        store.recordSuccessfulGet(cacheEntryId, bytes, clock.instant());
    }

    private FileDeliveryQuotaPolicy policy() {
        FileDeliveryProperties.Quota quota = properties.getQuota();
        return new FileDeliveryQuotaPolicy(
            quota.getHardLimitBytes(), quota.getCleanupTriggerBytes(),
            quota.getCleanupTargetBytes()
        );
    }

    public record CleanupResult(
        long beforeBytes,
        long afterBytes,
        long releasedBytes,
        int deletedObjects
    ) {
    }
}
