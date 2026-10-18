package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.AttemptClaim;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.CacheSnapshot;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.SourceIdentity;
import java.time.Instant;
import java.util.UUID;

final class FileDeliveryWorkerFixtures {

    private FileDeliveryWorkerFixtures() {
    }

    static AttemptClaim claim(String providerUploadId) {
        SourceIdentity source = new SourceIdentity(
            503L,
            6001L,
            "12345678-1234-4234-9234-1234567890ab",
            7001L,
            7101L,
            7201L,
            "a".repeat(64),
            10L * 1024 * 1024,
            "application/pdf",
            "handover.pdf"
        );
        Instant now = Instant.parse("2026-08-11T00:00:00Z");
        CacheSnapshot cache = new CacheSnapshot(
            41L,
            UUID.fromString("00000000-0000-0000-0000-000000000091"),
            source,
            "test-prefix/v1/aa/00000000-0000-0000-0000-000000000091",
            "UPLOADING",
            0L,
            null,
            false,
            now,
            now
        );
        return new AttemptClaim(
            51L,
            41L,
            1,
            2L,
            "f".repeat(64),
            "worker-1",
            providerUploadId,
            0,
            cache
        );
    }
}
