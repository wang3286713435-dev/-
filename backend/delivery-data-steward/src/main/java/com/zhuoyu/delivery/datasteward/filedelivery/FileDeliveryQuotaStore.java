package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import java.time.Instant;
import java.util.List;

interface FileDeliveryQuotaStore {

    FileDeliveryDtos.CacheUsageSummary usage(FileDeliveryQuotaPolicy policy, Instant now);

    List<EvictionClaim> claimEvictions(long bytesToRelease, Instant now, int limit);

    void completeEviction(EvictionClaim claim);

    void releaseEviction(EvictionClaim claim);

    void recordSuccessfulGet(long cacheEntryId, long bytes, Instant occurredAt);

    record EvictionClaim(
        long cacheEntryId,
        long rowVersion,
        String providerObjectRef,
        long sizeBytes
    ) {
    }
}
