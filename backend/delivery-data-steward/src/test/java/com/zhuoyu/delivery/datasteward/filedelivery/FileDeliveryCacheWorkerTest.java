package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.filedelivery.CloudCacheGateway.CloudObject;
import com.zhuoyu.delivery.datasteward.filedelivery.CloudCacheGateway.MultipartUpload;
import com.zhuoyu.delivery.datasteward.filedelivery.CloudCacheGateway.UploadedPart;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.AttemptClaim;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class FileDeliveryCacheWorkerTest {

    @Test
    void uploadsPartsInParallelWithoutExceedingTheConfiguredGlobalBound() throws Exception {
        byte[] bytes = new byte[10 * 1024 * 1024];
        java.util.Arrays.fill(bytes, (byte) 13);
        String checksum = sha256(bytes);
        AttemptClaim claim = withChecksum(FileDeliveryWorkerFixtures.claim("upload-1"), checksum);
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        FileDeliverySourceGrantService grants = mock(FileDeliverySourceGrantService.class);
        FileDeliveryCompletionService completion = mock(FileDeliveryCompletionService.class);
        ObjectificationReadPort sourcePort = mock(ObjectificationReadPort.class);
        ExactSourceGrant grant = mock(ExactSourceGrant.class);
        ObjectificationReadPort.ObjectifiedSource source =
            new ObjectificationReadPort.ObjectifiedSource(
                503L, 6001L, 7001L, 7101L, 7201L, 7301L, "physical-v1",
                checksum, bytes.length, "application/pdf", "PDF",
                Instant.parse("2026-08-11T00:00:00Z")
            );
        when(store.claimNext(any(), any(), any(), any())).thenReturn(Optional.of(claim));
        when(store.parts(claim.attemptId())).thenReturn(List.of());
        when(grants.issue(claim)).thenReturn(grant);
        when(sourcePort.describe(grant)).thenReturn(source);
        when(sourcePort.openRange(eq(grant), anyLong(), anyLong()))
            .thenAnswer(invocation -> range(
                bytes, invocation.getArgument(1), invocation.getArgument(2)
            ));
        when(cloud.listParts(any(), eq("upload-1"))).thenReturn(List.of());
        CountDownLatch twoStarted = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        when(cloud.uploadPart(any(), eq("upload-1"), any(Integer.class), any(), anyLong()))
            .thenAnswer(invocation -> {
                int current = active.incrementAndGet();
                maximum.accumulateAndGet(current, Math::max);
                twoStarted.countDown();
                try {
                    release.await(2, TimeUnit.SECONDS);
                    return new UploadedPart(
                        invocation.getArgument(2),
                        "etag-" + invocation.getArgument(2),
                        invocation.getArgument(4)
                    );
                } finally {
                    active.decrementAndGet();
                }
            });
        when(cloud.completeMultipart(any(), eq("upload-1"), any()))
            .thenReturn(new CloudObject(
                claim.cache().providerObjectRef(), bytes.length, "application/pdf", checksum
            ));
        when(cloud.openRange(any(), anyLong(), anyLong())).thenAnswer(invocation -> {
            long offset = invocation.getArgument(1);
            long length = invocation.getArgument(2);
            return new ByteArrayInputStream(bytes, (int) offset, (int) length);
        });
        FileDeliveryProperties properties = properties();
        properties.setMaxConcurrentParts(2);
        FileDeliveryCacheWorker worker = new FileDeliveryCacheWorker(
            store, cloud, grants, sourcePort, properties, completion,
            Clock.fixed(Instant.parse("2026-08-11T00:00:00Z"), ZoneOffset.UTC)
        );
        var executor = Executors.newSingleThreadExecutor();
        var result = executor.submit(() -> worker.runOne("worker-1"));
        boolean overlapped;
        try {
            overlapped = twoStarted.await(2, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            executor.shutdown();
        }

        assertThat(result.get(3, TimeUnit.SECONDS)).isTrue();
        verify(grants, times(2)).issue(claim);
        verify(sourcePort, times(2)).describe(grant);
        verify(sourcePort).openRange(grant, 0L, 5L * 1024 * 1024);
        verify(sourcePort).openRange(grant, 5L * 1024 * 1024, 5L * 1024 * 1024);
        assertThat(maximum).hasValue(2);
        assertThat(overlapped).isTrue();
        verify(completion).ready(claim);
        verify(store, never()).markReady(any());
    }

    @Test
    void consumesTheExactSourceSequentiallyWhenResumingAfterAnExistingPart() {
        byte[] bytes = new byte[10 * 1024 * 1024];
        java.util.Arrays.fill(bytes, (byte) 17);
        String checksum = sha256(bytes);
        AttemptClaim claim = withChecksum(FileDeliveryWorkerFixtures.claim("upload-1"), checksum);
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        FileDeliverySourceGrantService grants = mock(FileDeliverySourceGrantService.class);
        FileDeliveryCompletionService completion = mock(FileDeliveryCompletionService.class);
        ObjectificationReadPort sourcePort = mock(ObjectificationReadPort.class);
        ExactSourceGrant grant = mock(ExactSourceGrant.class);
        ObjectificationReadPort.ObjectifiedSource source =
            new ObjectificationReadPort.ObjectifiedSource(
                503L, 6001L, 7001L, 7101L, 7201L, 7301L, "physical-v1",
                checksum, bytes.length, "application/pdf", "PDF",
                Instant.parse("2026-08-11T00:00:00Z")
            );
        UploadedPart first = new UploadedPart(1, "etag-1", 5L * 1024 * 1024);
        when(store.claimNext(any(), any(), any(), any())).thenReturn(Optional.of(claim));
        when(store.parts(claim.attemptId())).thenReturn(List.of(
            new FileDeliveryCacheStore.PartSnapshot(
                1, 0L, 5L * 1024 * 1024, "etag-1"
            )
        ));
        when(grants.issue(claim)).thenReturn(grant);
        when(sourcePort.describe(grant)).thenReturn(source);
        when(sourcePort.openRange(eq(grant), anyLong(), anyLong()))
            .thenAnswer(invocation -> range(
                bytes, invocation.getArgument(1), invocation.getArgument(2)
            ));
        when(cloud.listParts(any(), eq("upload-1"))).thenReturn(List.of(first));
        when(cloud.uploadPart(any(), eq("upload-1"), eq(2), any(), anyLong()))
            .thenReturn(new UploadedPart(2, "etag-2", 5L * 1024 * 1024));
        when(cloud.completeMultipart(any(), eq("upload-1"), any()))
            .thenReturn(new CloudObject(
                claim.cache().providerObjectRef(), bytes.length, "application/pdf", checksum
            ));
        when(cloud.openRange(any(), anyLong(), anyLong())).thenAnswer(invocation -> {
            long offset = invocation.getArgument(1);
            long length = invocation.getArgument(2);
            return new ByteArrayInputStream(bytes, (int) offset, (int) length);
        });
        FileDeliveryProperties properties = properties();
        properties.setMaxConcurrentParts(2);
        FileDeliveryCacheWorker worker = new FileDeliveryCacheWorker(
            store, cloud, grants, sourcePort, properties, completion,
            Clock.fixed(Instant.parse("2026-08-11T00:00:00Z"), ZoneOffset.UTC)
        );

        assertThat(worker.runOne("worker-1")).isTrue();

        verify(grants, times(2)).issue(claim);
        verify(sourcePort).openRange(grant, 0L, 5L * 1024 * 1024);
        verify(sourcePort).openRange(grant, 5L * 1024 * 1024, 5L * 1024 * 1024);
        verify(cloud, never()).uploadPart(any(), any(), eq(1), any(), anyLong());
        verify(cloud).uploadPart(any(), eq("upload-1"), eq(2), any(), anyLong());
        verify(completion).ready(claim);
        verify(store, never()).markReady(any());
    }

    @Test
    void uploadsFixedRangesVerifiesCloudChecksumAndPublishesReady() {
        byte[] bytes = new byte[10 * 1024 * 1024];
        java.util.Arrays.fill(bytes, (byte) 7);
        String checksum = sha256(bytes);
        AttemptClaim original = withChecksum(FileDeliveryWorkerFixtures.claim(null), checksum);
        AttemptClaim claimed = withChecksum(FileDeliveryWorkerFixtures.claim("upload-1"), checksum);
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        FileDeliverySourceGrantService grants = mock(FileDeliverySourceGrantService.class);
        FileDeliveryCompletionService completion = mock(FileDeliveryCompletionService.class);
        ObjectificationReadPort sourcePort = mock(ObjectificationReadPort.class);
        ExactSourceGrant grant = mock(ExactSourceGrant.class);
        ExactSourceGrant verificationGrant = mock(ExactSourceGrant.class);
        ObjectificationReadPort.ObjectifiedSource source =
            new ObjectificationReadPort.ObjectifiedSource(
                503L, 6001L, 7001L, 7101L, 7201L, 7301L, "physical-v1",
                checksum, bytes.length, "application/pdf", "PDF",
                Instant.parse("2026-08-11T00:00:00Z")
            );
        when(store.claimNext(any(), any(), any(), any())).thenReturn(Optional.of(original));
        when(store.saveProviderUploadId(original, "upload-1")).thenReturn(claimed);
        when(store.parts(claimed.attemptId())).thenReturn(List.of());
        when(grants.issue(original)).thenReturn(grant);
        when(grants.issue(claimed)).thenReturn(verificationGrant);
        when(sourcePort.describe(grant)).thenReturn(source);
        when(sourcePort.describe(verificationGrant)).thenReturn(source);
        when(cloud.initiateMultipart(any(), any(), eq(checksum), anyLong()))
            .thenReturn(new MultipartUpload("upload-1"));
        when(cloud.listParts(any(), eq("upload-1"))).thenReturn(List.of());
        when(sourcePort.openRange(eq(grant), anyLong(), anyLong()))
            .thenAnswer(invocation -> range(bytes, invocation.getArgument(1), invocation.getArgument(2)));
        when(cloud.uploadPart(any(), eq("upload-1"), any(Integer.class), any(), anyLong()))
            .thenAnswer(invocation -> new UploadedPart(
                invocation.getArgument(2),
                "etag-" + invocation.getArgument(2),
                invocation.getArgument(4)
            ));
        when(cloud.completeMultipart(any(), eq("upload-1"), any()))
            .thenReturn(new CloudObject(claimed.cache().providerObjectRef(), bytes.length,
                "application/pdf", checksum));
        when(cloud.openRange(any(), anyLong(), anyLong()))
            .thenAnswer(invocation -> {
                long offset = invocation.getArgument(1);
                long length = invocation.getArgument(2);
                return new ByteArrayInputStream(bytes, (int) offset, (int) length);
            });
        FileDeliveryProperties properties = properties();
        FileDeliveryCacheWorker worker = new FileDeliveryCacheWorker(
            store,
            cloud,
            grants,
            sourcePort,
            properties,
            completion,
            Clock.fixed(Instant.parse("2026-08-11T00:00:00Z"), ZoneOffset.UTC)
        );

        assertThat(worker.runOne("worker-1")).isTrue();

        verify(store, atLeastOnce()).renewLease(eq(claimed), any());
        verify(store).markVerifying(claimed);
        verify(completion).ready(claimed);
        verify(store, never()).markReady(any());
        verify(grants).issue(original);
        verify(grants).issue(claimed);
        verify(store, never()).fail(any(), any());
    }

    @Test
    void retriesTransientCloudFailureWithoutPublishingReady() {
        AttemptClaim claim = FileDeliveryWorkerFixtures.claim(null);
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        FileDeliverySourceGrantService grants = mock(FileDeliverySourceGrantService.class);
        FileDeliveryCompletionService completion = mock(FileDeliveryCompletionService.class);
        ObjectificationReadPort sourcePort = mock(ObjectificationReadPort.class);
        ExactSourceGrant grant = mock(ExactSourceGrant.class);
        when(store.claimNext(any(), any(), any(), any())).thenReturn(Optional.of(claim));
        when(grants.issue(claim)).thenReturn(grant);
        when(sourcePort.describe(grant)).thenReturn(new ObjectificationReadPort.ObjectifiedSource(
            503L, 6001L, 7001L, 7101L, 7201L, 7301L, "physical-v1",
            "a".repeat(64), 10L * 1024 * 1024, "application/pdf", "PDF",
            Instant.parse("2026-08-11T00:00:00Z")
        ));
        when(cloud.initiateMultipart(any(), any(), any(), anyLong()))
            .thenThrow(new com.zhuoyu.delivery.shared.exception.BusinessException(
                "CACHE_UPLOAD_FAILED", "retry", org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE));
        FileDeliveryCacheWorker worker = new FileDeliveryCacheWorker(
            store, cloud, grants, sourcePort, properties(), completion, Clock.systemUTC());

        assertThat(worker.runOne("worker-1")).isTrue();

        verify(store).retry(eq(claim), eq("CACHE_UPLOAD_FAILED"), any());
        verify(store, never()).markReady(any());
        verify(completion, never()).failed(any(), any());
    }

    @Test
    void abortsThePersistedMultipartUploadWhenAClaimFailsAfterInitialization() {
        byte[] bytes = new byte[10 * 1024 * 1024];
        String checksum = sha256(bytes);
        AttemptClaim original = withChecksum(FileDeliveryWorkerFixtures.claim(null), checksum);
        AttemptClaim claimed = withChecksum(FileDeliveryWorkerFixtures.claim("upload-1"), checksum);
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        FileDeliverySourceGrantService grants = mock(FileDeliverySourceGrantService.class);
        FileDeliveryCompletionService completion = mock(FileDeliveryCompletionService.class);
        ObjectificationReadPort sourcePort = mock(ObjectificationReadPort.class);
        ExactSourceGrant originalGrant = mock(ExactSourceGrant.class);
        ExactSourceGrant partGrant = mock(ExactSourceGrant.class);
        ObjectificationReadPort.ObjectifiedSource source =
            new ObjectificationReadPort.ObjectifiedSource(
                503L, 6001L, 7001L, 7101L, 7201L, 7301L, "physical-v1",
                checksum, bytes.length, "application/pdf", "PDF",
                Instant.parse("2026-08-11T00:00:00Z")
            );
        when(store.claimNext(any(), any(), any(), any())).thenReturn(Optional.of(original));
        when(store.saveProviderUploadId(original, "upload-1")).thenReturn(claimed);
        when(store.parts(claimed.attemptId())).thenReturn(List.of());
        when(grants.issue(original)).thenReturn(originalGrant);
        when(grants.issue(claimed)).thenReturn(partGrant);
        when(sourcePort.describe(originalGrant)).thenReturn(source);
        when(sourcePort.describe(partGrant)).thenReturn(source);
        when(sourcePort.openRange(eq(originalGrant), anyLong(), anyLong()))
            .thenAnswer(invocation -> range(
                bytes, invocation.getArgument(1), invocation.getArgument(2)
            ));
        when(cloud.initiateMultipart(any(), any(), eq(checksum), anyLong()))
            .thenReturn(new MultipartUpload("upload-1"));
        when(cloud.listParts(any(), eq("upload-1"))).thenReturn(List.of());
        when(cloud.uploadPart(any(), eq("upload-1"), any(Integer.class), any(), anyLong()))
            .thenThrow(new com.zhuoyu.delivery.shared.exception.BusinessException(
                "SOURCE_VERSION_CHANGED", "changed", org.springframework.http.HttpStatus.CONFLICT
            ));
        FileDeliveryCacheWorker worker = new FileDeliveryCacheWorker(
            store, cloud, grants, sourcePort, properties(), completion, Clock.systemUTC()
        );

        assertThat(worker.runOne("worker-1")).isTrue();

        verify(cloud).abortMultipart(claimed.cache().providerObjectRef(), "upload-1");
        verify(completion).failed(claimed, "SOURCE_VERSION_CHANGED");
        verify(store, never()).fail(any(), any());
        verify(store, never()).fail(original, "SOURCE_VERSION_CHANGED");
    }

    @Test
    void recoversCompletedObjectAfterLeaseExpiryWithoutRepeatingMultipartUpload() {
        byte[] bytes = new byte[10 * 1024 * 1024];
        java.util.Arrays.fill(bytes, (byte) 11);
        String checksum = sha256(bytes);
        AttemptClaim claim = withChecksum(FileDeliveryWorkerFixtures.claim("upload-1"), checksum);
        FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        FileDeliverySourceGrantService grants = mock(FileDeliverySourceGrantService.class);
        FileDeliveryCompletionService completion = mock(FileDeliveryCompletionService.class);
        ObjectificationReadPort sourcePort = mock(ObjectificationReadPort.class);
        ExactSourceGrant grant = mock(ExactSourceGrant.class);
        ExactSourceGrant verificationGrant = mock(ExactSourceGrant.class);
        ObjectificationReadPort.ObjectifiedSource source =
            new ObjectificationReadPort.ObjectifiedSource(
                503L, 6001L, 7001L, 7101L, 7201L, 7301L, "physical-v1",
                checksum, bytes.length, "application/pdf", "PDF",
                Instant.parse("2026-08-11T00:00:00Z")
            );
        when(store.claimNext(any(), any(), any(), any())).thenReturn(Optional.of(claim));
        when(grants.issue(claim)).thenReturn(grant, verificationGrant);
        when(sourcePort.describe(grant)).thenReturn(source);
        when(sourcePort.describe(verificationGrant)).thenReturn(source);
        when(cloud.find(claim.cache().providerObjectRef())).thenReturn(Optional.of(
            new CloudObject(claim.cache().providerObjectRef(), bytes.length,
                "application/pdf", checksum)
        ));
        when(cloud.openRange(any(), anyLong(), anyLong())).thenAnswer(invocation -> {
            long offset = invocation.getArgument(1);
            long length = invocation.getArgument(2);
            return new ByteArrayInputStream(bytes, (int) offset, (int) length);
        });
        FileDeliveryCacheWorker worker = new FileDeliveryCacheWorker(
            store, cloud, grants, sourcePort, properties(), completion,
            Clock.fixed(Instant.parse("2026-08-11T00:00:00Z"), ZoneOffset.UTC)
        );

        assertThat(worker.runOne("worker-1")).isTrue();

        verify(store).markVerifying(claim);
        verify(completion).ready(claim);
        verify(store, never()).markReady(any());
        verify(grants, times(2)).issue(claim);
        verify(cloud, never()).listParts(any(), any());
        verify(cloud, never()).completeMultipart(any(), any(), any());
        verify(store, never()).retry(any(), any(), any());
    }

    private static FileDeliveryProperties properties() {
        FileDeliveryProperties properties = new FileDeliveryProperties();
        properties.setEnabled(true);
        properties.setWorkerEnabled(true);
        properties.setPartSizeBytes(5L * 1024 * 1024);
        properties.setLeaseDuration(java.time.Duration.ofMinutes(2));
        return properties;
    }

    private static ObjectificationReadPort.ObjectRange range(
        byte[] bytes,
        long offset,
        long length
    ) {
        return new ObjectificationReadPort.ObjectRange(
            new ByteArrayInputStream(bytes, (int) offset, (int) length),
            503L, 6001L, 7001L, 7101L, 7201L, 7301L, "physical-v1",
            bytes.length, offset, length, "application/pdf", "PDF", sha256(bytes)
        );
    }

    private static AttemptClaim withChecksum(AttemptClaim claim, String checksum) {
        var source = claim.cache().source();
        var corrected = new FileDeliveryCacheStore.SourceIdentity(
            source.projectId(), source.fileId(), source.assetUuid(), source.revisionId(),
            source.revisionObjectId(), source.objectVersionId(), checksum,
            source.sizeBytes(), source.mimeType(), source.fileName());
        var cache = new FileDeliveryCacheStore.CacheSnapshot(
            claim.cacheEntryId(), claim.cache().cacheUuid(), corrected,
            claim.cache().providerObjectRef(), claim.cache().state(),
            claim.cache().uploadedBytes(), claim.cache().failureCode(), false,
            claim.cache().createdAt(), claim.cache().updatedAt());
        return new AttemptClaim(
            claim.attemptId(), claim.cacheEntryId(), claim.attemptNo(), claim.leaseEpoch(),
            claim.fencingToken(), claim.leaseOwner(), claim.providerUploadId(),
            claim.retryCount(), cache);
    }

    private static String sha256(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
