package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryQuotaStore.EvictionClaim;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class FileDeliveryQuotaServiceTest {

    private static final long GIB = 1024L * 1024 * 1024;
    private static final Instant NOW = Instant.parse("2026-08-11T00:00:00Z");

    @Test
    void doesNotCleanBelowThe180GibTrigger() {
        FileDeliveryQuotaStore store = mock(FileDeliveryQuotaStore.class);
        CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        FileDeliveryProperties properties = properties();
        when(store.usage(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
            .thenReturn(usage(179 * GIB));
        FileDeliveryQuotaService service = new FileDeliveryQuotaService(
            store, cloud, properties, Clock.fixed(NOW, ZoneOffset.UTC)
        );

        var result = service.cleanupIfRequired();

        assertThat(result.releasedBytes()).isZero();
        verify(store, never()).claimEvictions(
            org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyInt()
        );
    }

    @Test
    void cleansPhysicalObjectsDownTowardThe160GibTarget() {
        FileDeliveryQuotaStore store = mock(FileDeliveryQuotaStore.class);
        CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        FileDeliveryProperties properties = properties();
        when(store.usage(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
            .thenReturn(usage(181 * GIB));
        EvictionClaim first = new EvictionClaim(1L, 7L, "cache/a", 11 * GIB);
        EvictionClaim second = new EvictionClaim(2L, 4L, "cache/b", 10 * GIB);
        when(store.claimEvictions(21 * GIB, NOW, 1000)).thenReturn(List.of(first, second));
        FileDeliveryQuotaService service = new FileDeliveryQuotaService(
            store, cloud, properties, Clock.fixed(NOW, ZoneOffset.UTC)
        );

        var result = service.cleanupIfRequired();

        assertThat(result.afterBytes()).isEqualTo(160 * GIB);
        assertThat(result.deletedObjects()).isEqualTo(2);
        verify(cloud).delete("cache/a");
        verify(cloud).delete("cache/b");
        verify(store).completeEviction(first);
        verify(store).completeEviction(second);
    }

    @Test
    void releasesTheFenceWhenProviderDeleteFails() {
        FileDeliveryQuotaStore store = mock(FileDeliveryQuotaStore.class);
        CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        FileDeliveryProperties properties = properties();
        when(store.usage(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
            .thenReturn(usage(180 * GIB));
        EvictionClaim claim = new EvictionClaim(3L, 9L, "cache/c", 20 * GIB);
        when(store.claimEvictions(20 * GIB, NOW, 1000)).thenReturn(List.of(claim));
        org.mockito.Mockito.doThrow(new IllegalStateException("unavailable"))
            .when(cloud).delete("cache/c");
        FileDeliveryQuotaService service = new FileDeliveryQuotaService(
            store, cloud, properties, Clock.fixed(NOW, ZoneOffset.UTC)
        );

        var result = service.cleanupIfRequired();

        assertThat(result.releasedBytes()).isZero();
        verify(store).releaseEviction(claim);
        verify(store, never()).completeEviction(claim);
    }

    private static FileDeliveryDtos.CacheUsageSummary usage(long used) {
        return new FileDeliveryDtos.CacheUsageSummary(
            200 * GIB, 180 * GIB, 160 * GIB, used, 0L, used, 0L
        );
    }

    private static FileDeliveryProperties properties() {
        return new FileDeliveryProperties();
    }
}
