package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.CacheSnapshot;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.SourceIdentity;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryErrorCode;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryPreparationState;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FileDeliveryCacheCoordinatorTest {

    @Test
    void fixesTheCanonicalRevisionAndReusesTheUniqueCacheEntry() {
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        FileDeliveryProperties properties = properties();
        SourceIdentity source = source();
        when(store.resolveCurrentSource(503L, source.assetUuid())).thenReturn(source);
        CacheSnapshot snapshot = snapshot("READY", null, true);
        when(store.reserve(
            eq(source),
            eq(42L),
            any(UUID.class),
            any(String.class),
            any(FileDeliveryQuotaPolicy.class)
        )).thenReturn(snapshot);
        FileDeliveryCacheCoordinator coordinator = new FileDeliveryCacheCoordinator(
            store,
            cloud,
            properties
        );

        FileDeliveryCacheCoordinator.Preparation prepared = coordinator.prepare(
            503L,
            source.assetUuid(),
            42L
        );

        assertThat(prepared.revisionId()).isEqualTo(7001L);
        assertThat(prepared.checksum()).isEqualTo("a".repeat(64));
        assertThat(prepared.state()).isEqualTo(FileDeliveryPreparationState.READY);
        assertThat(prepared.cacheHit()).isTrue();
        verify(cloud).validateConnection();
    }

    @Test
    void exposesQuotaWaitingAsAStablePreparationState() {
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        SourceIdentity source = source();
        when(store.resolveCurrentSource(503L, source.assetUuid())).thenReturn(source);
        when(store.reserve(eq(source), eq(42L), any(), any(), any())).thenReturn(
            snapshot("NOT_CACHED", "CACHE_QUOTA_WAITING", false)
        );
        FileDeliveryCacheCoordinator coordinator = new FileDeliveryCacheCoordinator(
            store,
            cloud,
            properties()
        );

        FileDeliveryCacheCoordinator.Preparation prepared = coordinator.prepare(
            503L,
            source.assetUuid(),
            42L
        );

        assertThat(prepared.state()).isEqualTo(FileDeliveryPreparationState.QUOTA_WAITING);
        assertThat(prepared.errorCode()).isEqualTo(FileDeliveryErrorCode.CACHE_QUOTA_WAITING);
    }

    private static FileDeliveryProperties properties() {
        FileDeliveryProperties properties = new FileDeliveryProperties();
        properties.setEnabled(true);
        properties.getCos().setEnabled(true);
        properties.getCos().setPrefix("test-prefix");
        return properties;
    }

    private static SourceIdentity source() {
        return new SourceIdentity(
            503L,
            6001L,
            "12345678-1234-4234-9234-1234567890ab",
            7001L,
            7101L,
            7201L,
            "a".repeat(64),
            4096L,
            "application/pdf",
            "handover.pdf"
        );
    }

    private static CacheSnapshot snapshot(String state, String error, boolean hit) {
        Instant now = Instant.parse("2026-08-11T00:00:00Z");
        return new CacheSnapshot(
            1L,
            UUID.fromString("00000000-0000-0000-0000-000000000091"),
            source(),
            "test-prefix/v1/aa/00000000-0000-0000-0000-000000000091",
            state,
            hit ? 4096L : 0L,
            error,
            hit,
            now,
            now
        );
    }
}
