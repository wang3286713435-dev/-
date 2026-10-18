package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.argThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.SourceIdentity;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.CacheSnapshot;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDownloadMode;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

class FileDeliveryDownloadDecisionServiceTest {

    @Test
    void rejectsAnInvalidClientOrIdempotencyKeyBeforeReadingTheSource() {
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        FileDeliveryCacheCoordinator caches = mock(FileDeliveryCacheCoordinator.class);
        FileDeliveryInternalDownloadService cachedDownloads =
            mock(FileDeliveryInternalDownloadService.class);
        FileDeliveryDirectDownloadIssuer directDownloads =
            mock(FileDeliveryDirectDownloadIssuer.class);
        FileDeliveryDownloadDecisionService service = new FileDeliveryDownloadDecisionService(
            store, caches, cachedDownloads, 10L * 1024 * 1024
        );

        assertThatThrownBy(() -> service.decide(
            new FileDeliveryDownloadDecisionService.Command(
                503L, 6001L, 7001L, "lfh_file", "lrv_revision", 42L,
                "UNTRUSTED", "short"
            ),
            directDownloads
        ))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("下载请求标识无效");

        verify(store, never()).resolveCurrentSource(503L, 6001L, 7001L);
        verify(directDownloads, never()).issue(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void smallFileUsesTheControlledSourceWithoutCreatingACache() {
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        FileDeliveryCacheCoordinator caches = mock(FileDeliveryCacheCoordinator.class);
        FileDeliveryInternalDownloadService cachedDownloads =
            mock(FileDeliveryInternalDownloadService.class);
        FileDeliveryDirectDownloadIssuer directDownloads =
            mock(FileDeliveryDirectDownloadIssuer.class);
        SourceIdentity source = source(2L * 1024 * 1024);
        when(store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source);
        when(directDownloads.issue(org.mockito.ArgumentMatchers.any())).thenReturn(
            new FileDeliveryDirectDownloadIssuer.Grant(
                "https://datahub.example/api/files/direct-ticket",
                Instant.parse("2026-08-22T04:05:00Z"),
                true
            )
        );
        FileDeliveryDownloadDecisionService service = new FileDeliveryDownloadDecisionService(
            store, caches, cachedDownloads, 10L * 1024 * 1024
        );

        var decision = service.decide(command(), directDownloads);

        assertThat(decision.mode()).isEqualTo(FileDeliveryDownloadMode.DIRECT);
        assertThat(decision.downloadUrl()).contains("direct-ticket");
        assertThat(decision.cachePreparationId()).isNull();
        verify(directDownloads).issue(argThat(command ->
            command.objectVersionId() == source.objectVersionId()
        ));
        verify(caches, never()).prepareCurrent(503L, 6001L, 7001L, 42L);
    }

    @Test
    void firstLargeDownloadStartsImmediatelyAndWarmsTheExactRevision() {
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        FileDeliveryCacheCoordinator caches = mock(FileDeliveryCacheCoordinator.class);
        FileDeliveryInternalDownloadService cachedDownloads =
            mock(FileDeliveryInternalDownloadService.class);
        FileDeliveryDirectDownloadIssuer directDownloads =
            mock(FileDeliveryDirectDownloadIssuer.class);
        SourceIdentity source = source(20L * 1024 * 1024);
        when(store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source);
        when(store.findReady(source)).thenReturn(Optional.empty());
        when(directDownloads.issue(org.mockito.ArgumentMatchers.any())).thenReturn(
            new FileDeliveryDirectDownloadIssuer.Grant(
                "https://datahub.example/api/files/direct-large",
                Instant.parse("2026-08-22T04:05:00Z"),
                true
            )
        );
        when(caches.prepareCurrent(503L, 6001L, 7001L, 42L)).thenReturn(
            new FileDeliveryCacheCoordinator.Preparation(
                UUID.fromString("00000000-0000-0000-0000-000000000091"),
                503L, 6001L, source.assetUuid(), 7001L, source.checksum(),
                com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryPreparationState.QUEUED,
                false, 0L, source.sizeBytes(), 0, null,
                Instant.parse("2026-08-22T04:00:00Z"),
                Instant.parse("2026-08-22T04:00:00Z")
            )
        );
        FileDeliveryDownloadDecisionService service = new FileDeliveryDownloadDecisionService(
            store, caches, cachedDownloads, 10L * 1024 * 1024
        );

        var decision = service.decide(command(), directDownloads);

        assertThat(decision.mode()).isEqualTo(FileDeliveryDownloadMode.DIRECT_AND_WARMING);
        assertThat(decision.downloadUrl()).contains("direct-large");
        assertThat(decision.cachePreparationId())
            .isEqualTo("00000000-0000-0000-0000-000000000091");
        verify(caches).prepareCurrent(503L, 6001L, 7001L, 42L);
    }

    @Test
    void laterLargeDownloadUsesOnlyTheValidatedReadyCache() {
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        FileDeliveryCacheCoordinator caches = mock(FileDeliveryCacheCoordinator.class);
        FileDeliveryInternalDownloadService cachedDownloads =
            mock(FileDeliveryInternalDownloadService.class);
        FileDeliveryDirectDownloadIssuer directDownloads =
            mock(FileDeliveryDirectDownloadIssuer.class);
        SourceIdentity source = source(20L * 1024 * 1024);
        when(store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source);
        when(store.findReady(source)).thenReturn(Optional.of(new CacheSnapshot(
            91L, UUID.fromString("00000000-0000-0000-0000-000000000091"),
            source, "cache/v1/exact", "READY", source.sizeBytes(), null, true,
            Instant.parse("2026-08-22T04:00:00Z"),
            Instant.parse("2026-08-22T04:00:00Z")
        )));
        when(cachedDownloads.issue(org.mockito.ArgumentMatchers.any())).thenReturn(
            new FileDeliveryDtos.AuthenticatedDownloadSession(
                "download-session", "503", "lfh_file", "lrv_revision",
                source.checksum(), "https://cache.example/exact", "2026-08-22T04:05:00Z",
                true, true, "COLLAB", true
            )
        );
        FileDeliveryDownloadDecisionService service = new FileDeliveryDownloadDecisionService(
            store, caches, cachedDownloads, 10L * 1024 * 1024
        );

        var decision = service.decide(command(), directDownloads);

        assertThat(decision.mode()).isEqualTo(FileDeliveryDownloadMode.CACHE_READY);
        assertThat(decision.downloadUrl()).isEqualTo("https://cache.example/exact");
        assertThat(decision.cacheState())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryCacheState.READY);
        verify(directDownloads, never()).issue(org.mockito.ArgumentMatchers.any());
        verify(caches, never()).prepareCurrent(503L, 6001L, 7001L, 42L);
    }

    @Test
    void cacheOutageDoesNotBlockTheFirstLargeDirectDownload() {
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        FileDeliveryCacheCoordinator caches = mock(FileDeliveryCacheCoordinator.class);
        FileDeliveryInternalDownloadService cachedDownloads =
            mock(FileDeliveryInternalDownloadService.class);
        FileDeliveryDirectDownloadIssuer directDownloads =
            mock(FileDeliveryDirectDownloadIssuer.class);
        SourceIdentity source = source(20L * 1024 * 1024);
        when(store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source);
        when(store.findReady(source)).thenReturn(Optional.empty());
        when(directDownloads.issue(org.mockito.ArgumentMatchers.any())).thenReturn(
            new FileDeliveryDirectDownloadIssuer.Grant(
                "https://datahub.example/api/files/direct-large",
                Instant.parse("2026-08-22T04:05:00Z"), true
            )
        );
        when(caches.prepareCurrent(503L, 6001L, 7001L, 42L)).thenThrow(
            new BusinessException(
                "COS_TEMPORARILY_UNAVAILABLE", "高速缓存尚未启用。",
                HttpStatus.SERVICE_UNAVAILABLE
            )
        );
        FileDeliveryDownloadDecisionService service = new FileDeliveryDownloadDecisionService(
            store, caches, cachedDownloads, 10L * 1024 * 1024
        );

        var decision = service.decide(command(), directDownloads);

        assertThat(decision.mode()).isEqualTo(FileDeliveryDownloadMode.DIRECT_AND_WARMING);
        assertThat(decision.downloadUrl()).contains("direct-large");
        assertThat(decision.cachePreparationId()).isNull();
        assertThat(decision.message()).contains("本次直接下载");
    }

    @Test
    void historicalRevisionUsesTheSameThresholdWithoutFollowingCurrentVersion() {
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        FileDeliveryCacheCoordinator caches = mock(FileDeliveryCacheCoordinator.class);
        FileDeliveryInternalDownloadService cachedDownloads =
            mock(FileDeliveryInternalDownloadService.class);
        FileDeliveryDirectDownloadIssuer directDownloads =
            mock(FileDeliveryDirectDownloadIssuer.class);
        SourceIdentity historical = source(20L * 1024 * 1024);
        when(store.resolveRevisionSource(503L, 6001L, 7001L))
            .thenReturn(historical);
        when(store.findReady(historical)).thenReturn(Optional.empty());
        when(directDownloads.issue(org.mockito.ArgumentMatchers.any())).thenReturn(
            new FileDeliveryDirectDownloadIssuer.Grant(
                "https://datahub.example/api/files/revision-ticket",
                Instant.parse("2026-08-22T04:05:00Z"), true
            )
        );
        when(caches.prepareRevision(503L, 6001L, 7001L, 42L)).thenReturn(
            new FileDeliveryCacheCoordinator.Preparation(
                UUID.fromString("00000000-0000-0000-0000-000000000092"),
                503L, 6001L, historical.assetUuid(), 7001L,
                historical.checksum(),
                com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryPreparationState.QUEUED,
                false, 0L, historical.sizeBytes(), 0, null,
                Instant.parse("2026-08-22T04:00:00Z"),
                Instant.parse("2026-08-22T04:00:00Z")
            )
        );
        FileDeliveryDownloadDecisionService service = new FileDeliveryDownloadDecisionService(
            store, caches, cachedDownloads, 10L * 1024 * 1024
        );

        var decision = service.decideRevision(command(), directDownloads);

        assertThat(decision.mode())
            .isEqualTo(FileDeliveryDownloadMode.DIRECT_AND_WARMING);
        assertThat(decision.revisionId()).isEqualTo("lrv_revision");
        verify(store, never()).resolveCurrentSource(503L, 6001L, 7001L);
        verify(caches).prepareRevision(503L, 6001L, 7001L, 42L);
    }

    @Test
    void invalidReadyCacheFallsBackToDirectAndReopensPreparation() {
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        FileDeliveryCacheCoordinator caches = mock(FileDeliveryCacheCoordinator.class);
        FileDeliveryInternalDownloadService cachedDownloads =
            mock(FileDeliveryInternalDownloadService.class);
        FileDeliveryDirectDownloadIssuer directDownloads =
            mock(FileDeliveryDirectDownloadIssuer.class);
        SourceIdentity source = source(20L * 1024 * 1024);
        CacheSnapshot ready = new CacheSnapshot(
            91L, UUID.fromString("00000000-0000-0000-0000-000000000091"),
            source, "cache/v1/exact", "READY", source.sizeBytes(), null, true,
            Instant.parse("2026-08-22T04:00:00Z"),
            Instant.parse("2026-08-22T04:00:00Z")
        );
        when(store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source);
        when(store.findReady(source)).thenReturn(Optional.of(ready));
        when(cachedDownloads.issue(org.mockito.ArgumentMatchers.any())).thenThrow(
            new BusinessException(
                "FILE_DELIVERY_DOWNLOAD_SESSION_INVALID", "高速缓存校验失败。",
                HttpStatus.PRECONDITION_FAILED
            )
        );
        when(directDownloads.issue(org.mockito.ArgumentMatchers.any())).thenReturn(
            new FileDeliveryDirectDownloadIssuer.Grant(
                "https://datahub.example/api/files/direct-fallback",
                Instant.parse("2026-08-22T04:05:00Z"), true
            )
        );
        when(caches.prepareCurrent(503L, 6001L, 7001L, 42L)).thenReturn(
            new FileDeliveryCacheCoordinator.Preparation(
                ready.cacheUuid(), 503L, 6001L, source.assetUuid(), 7001L,
                source.checksum(),
                com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryPreparationState.QUEUED,
                false, 0L, source.sizeBytes(), 0, null,
                Instant.parse("2026-08-22T04:00:00Z"),
                Instant.parse("2026-08-22T04:00:01Z")
            )
        );
        FileDeliveryDownloadDecisionService service = new FileDeliveryDownloadDecisionService(
            store, caches, cachedDownloads, 10L * 1024 * 1024
        );

        var decision = service.decide(command(), directDownloads);

        assertThat(decision.mode())
            .isEqualTo(FileDeliveryDownloadMode.DIRECT_AND_WARMING);
        assertThat(decision.downloadUrl()).contains("direct-fallback");
        verify(caches).prepareCurrent(503L, 6001L, 7001L, 42L);
    }

    private static FileDeliveryDownloadDecisionService.Command command() {
        return new FileDeliveryDownloadDecisionService.Command(
            503L, 6001L, 7001L, "lfh_file", "lrv_revision", 42L,
            "COLLAB", "download-request-0001"
        );
    }

    private static SourceIdentity source(long sizeBytes) {
        return new SourceIdentity(
            503L, 6001L, "12345678-1234-4234-9234-1234567890ab",
            7001L, 7101L, 7201L, "a".repeat(64), sizeBytes,
            "application/pdf", "handover.pdf"
        );
    }
}
