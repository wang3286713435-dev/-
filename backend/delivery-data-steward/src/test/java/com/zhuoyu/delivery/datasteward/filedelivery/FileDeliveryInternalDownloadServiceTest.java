package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.CacheSnapshot;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.SourceIdentity;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FileDeliveryInternalDownloadServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-12T00:00:00Z");
    private static final String CHECKSUM = "a".repeat(64);

    @Test
    void issuesAnOpaqueExactSourceSessionWithoutProviderLocation() {
        FileDeliveryCacheStore caches = mock(FileDeliveryCacheStore.class);
        InternalDownloadSessionStore sessions = mock(InternalDownloadSessionStore.class);
        CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        FileDeliveryProperties properties = properties();
        SourceIdentity source = source();
        CacheSnapshot cache = cache(source);
        when(caches.resolveCurrentSource(7L, 11L, 13L)).thenReturn(source);
        when(caches.findReady(source)).thenReturn(Optional.of(cache));
        when(cloud.head("provider-private-ref")).thenReturn(
            new CloudCacheGateway.CloudObject(
                "provider-private-ref", 4096L, "application/pdf", CHECKSUM
            )
        );
        when(cloud.signGet("provider-private-ref", properties.getSignedUrlTtl()))
            .thenReturn(URI.create("https://cos.example.test/private?signature=hidden"));
        when(sessions.issue(any())).thenAnswer(invocation -> {
            InternalDownloadSessionStore.IssueCommand command = invocation.getArgument(0);
            return new InternalDownloadSessionStore.Reservation(
                command.cacheEntryId(), command.sessionDigest(), command.signedUrlEnvelope(),
                command.expiresAt(), true
            );
        });
        FileDeliveryInternalDownloadService service = new FileDeliveryInternalDownloadService(
            caches, sessions, cloud, properties, Clock.fixed(NOW, ZoneOffset.UTC)
        );

        FileDeliveryDtos.AuthenticatedDownloadSession session = service.issue(
            new FileDeliveryInternalDownloadService.IssueCommand(
                7L, 11L, 13L, "file_opaque", "revision_opaque", 23L,
                "DATAHUB", "download-request-0001"
            )
        );

        assertThat(session.projectId()).isEqualTo("7");
        assertThat(session.fileId()).isEqualTo("file_opaque");
        assertThat(session.revisionId()).isEqualTo("revision_opaque");
        assertThat(session.checksum()).isEqualTo(CHECKSUM);
        assertThat(session.downloadUrl()).startsWith("https://cos.example.test/");
        assertThat(session.downloadUrl()).doesNotContain("provider-private-ref");
        assertThat(session.sourceClient()).isEqualTo("DATAHUB");
        assertThat(session.newlyIssued()).isTrue();
    }

    @Test
    void refusesAReadyRowWhenCosHeadNoLongerMatchesThePinnedSource() {
        FileDeliveryCacheStore caches = mock(FileDeliveryCacheStore.class);
        InternalDownloadSessionStore sessions = mock(InternalDownloadSessionStore.class);
        CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        SourceIdentity source = source();
        when(caches.resolveCurrentSource(7L, 11L, 13L)).thenReturn(source);
        when(caches.findReady(source)).thenReturn(Optional.of(cache(source)));
        when(cloud.head("provider-private-ref")).thenReturn(
            new CloudCacheGateway.CloudObject(
                "provider-private-ref", 4095L, "application/pdf", "b".repeat(64)
            )
        );
        FileDeliveryInternalDownloadService service = new FileDeliveryInternalDownloadService(
            caches, sessions, cloud, properties(), Clock.fixed(NOW, ZoneOffset.UTC)
        );

        assertThatThrownBy(() -> service.issue(
            new FileDeliveryInternalDownloadService.IssueCommand(
                7L, 11L, 13L, "file_opaque", "revision_opaque", 23L,
                "MOBILE", "download-request-0002"
            )
        )).isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
            .hasMessageContaining("缓存");
        verify(sessions, never()).issue(any());
    }

    @Test
    void sameIdempotencyKeyCanBeIssuedAfterCacheTransitionsFromNotReadyToReady() {
        FileDeliveryCacheStore caches = mock(FileDeliveryCacheStore.class);
        InternalDownloadSessionStore sessions = mock(InternalDownloadSessionStore.class);
        CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        FileDeliveryProperties properties = properties();
        SourceIdentity source = source();
        CacheSnapshot cache = cache(source);
        when(caches.resolveCurrentSource(7L, 11L, 13L)).thenReturn(source);
        when(caches.findReady(source)).thenReturn(Optional.empty(), Optional.of(cache));
        when(cloud.head("provider-private-ref")).thenReturn(
            new CloudCacheGateway.CloudObject(
                "provider-private-ref", 4096L, "application/pdf", CHECKSUM
            )
        );
        when(cloud.signGet("provider-private-ref", properties.getSignedUrlTtl()))
            .thenReturn(URI.create("https://cos.example.test/private?signature=hidden"));
        when(sessions.issue(any())).thenAnswer(invocation -> {
            InternalDownloadSessionStore.IssueCommand command = invocation.getArgument(0);
            return new InternalDownloadSessionStore.Reservation(
                command.cacheEntryId(), command.sessionDigest(), command.signedUrlEnvelope(),
                command.expiresAt(), true
            );
        });
        FileDeliveryInternalDownloadService service = new FileDeliveryInternalDownloadService(
            caches, sessions, cloud, properties, Clock.fixed(NOW, ZoneOffset.UTC)
        );
        var command = new FileDeliveryInternalDownloadService.IssueCommand(
            7L, 11L, 13L, "file_opaque", "revision_opaque", 23L,
            "MOBILE", "same-download-request"
        );

        assertThatThrownBy(() -> service.issue(command))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
            .extracting(error -> ((com.zhuoyu.delivery.shared.exception.BusinessException) error)
                .getCode())
            .isEqualTo("FILE_DELIVERY_CACHE_NOT_READY");
        verify(sessions, never()).issue(any());

        FileDeliveryDtos.AuthenticatedDownloadSession issued = service.issue(command);

        assertThat(issued.newlyIssued()).isTrue();
        verify(sessions, times(1)).issue(any());
    }

    private static FileDeliveryProperties properties() {
        FileDeliveryProperties properties = new FileDeliveryProperties();
        properties.setEnabled(true);
        properties.getCos().setEnabled(true);
        properties.setShareSecret("test-only-secret-material-that-is-long-enough");
        return properties;
    }

    private static SourceIdentity source() {
        return new SourceIdentity(
            7L, 11L, UUID.randomUUID().toString(), 13L, 15L, 17L,
            CHECKSUM, 4096L, "application/pdf", "example.pdf"
        );
    }

    private static CacheSnapshot cache(SourceIdentity source) {
        return new CacheSnapshot(
            19L, UUID.randomUUID(), source, "provider-private-ref", "READY",
            4096L, null, true, NOW.minusSeconds(60), NOW
        );
    }
}
