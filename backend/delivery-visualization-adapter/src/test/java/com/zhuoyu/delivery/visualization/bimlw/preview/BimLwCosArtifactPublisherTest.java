package com.zhuoyu.delivery.visualization.bimlw.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.filedelivery.CloudCacheGateway;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryProperties;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCode;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerStore;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;

class BimLwCosArtifactPublisherTest {

    private static final long PROJECT = 505L;
    private static final long ARTIFACT_SET = 91L;
    private static final String DIGEST = "a".repeat(64);

    private final CloudCacheGateway cloud = mock(CloudCacheGateway.class);
    private final BimLwV2ViewerStore viewerStore = mock(BimLwV2ViewerStore.class);
    private final StorageService storage = mock(StorageService.class);
    private final TemporaryModelPublicationStore publications = mock(TemporaryModelPublicationStore.class);
    private FileDeliveryProperties properties;
    private BimLwCosArtifactPublisher publisher;

    @BeforeEach
    void setUp() {
        properties = new FileDeliveryProperties();
        properties.getCos().setPrefix("collab-prod");
        publisher = new BimLwCosArtifactPublisher(
            cloud, properties, viewerStore, storage, publications, new ObjectMapper()
        );
    }

    @Test
    void fallsBackToSharedGatewayWhenDedicatedCredentialsFileIsMissing() {
        TemporaryModelPublicationProperties pubProps = new TemporaryModelPublicationProperties();
        pubProps.setCosCredentialsFile("/nonexistent/path/standard-cos-cache.properties");
        pubProps.setCosPrefix("viewer-preview");
        try (BimLwCosArtifactPublisher fallback = new BimLwCosArtifactPublisher(
            cloud, properties, viewerStore, storage, publications, new ObjectMapper(), pubProps
        )) {
            assertThat(fallback.objectPrefix(PROJECT, DIGEST))
                .isEqualTo("collab-prod/v1/temp-bim/505/" + DIGEST);
        }
    }

    @Test
    void publishUploadsAllPublicViewerArtifactsUsingMultipartAndSkipsInternalArtifacts() {
        byte[] fragBytes = "frag-payload".getBytes();
        byte[] propsBytes = "{\"records\":[]}".getBytes();
        byte[] thumbBytes = new byte[] {1, 2, 3, 4};
        when(viewerStore.listArtifacts(ARTIFACT_SET)).thenReturn(List.of(
            new BimLwV2ViewerStore.ArtifactRecord(11L, "v1", ViewerArtifactCode.FRAGMENTS_MODEL,
                "application/octet-stream", fragBytes.length, "1".repeat(64)),
            new BimLwV2ViewerStore.ArtifactRecord(12L, "v2", ViewerArtifactCode.PROPERTIES,
                "application/json", propsBytes.length, "2".repeat(64)),
            new BimLwV2ViewerStore.ArtifactRecord(13L, "v3", ViewerArtifactCode.THUMBNAIL_IMAGE,
                "image/png", thumbBytes.length, "3".repeat(64)),
            new BimLwV2ViewerStore.ArtifactRecord(14L, "v4", ViewerArtifactCode.QUALITY_REPORT,
                "application/json", 500L, "4".repeat(64))
        ));
        String fragRef = "collab-prod/v1/temp-bim/505/" + DIGEST + "/FRAGMENTS_MODEL";
        String propsRef = "collab-prod/v1/temp-bim/505/" + DIGEST + "/PROPERTIES";
        String thumbRef = "collab-prod/v1/temp-bim/505/" + DIGEST + "/THUMBNAIL_IMAGE";
        when(cloud.find(anyString())).thenReturn(Optional.empty());
        when(cloud.initiateMultipart(fragRef, "application/octet-stream", "1".repeat(64), fragBytes.length))
            .thenReturn(new CloudCacheGateway.MultipartUpload("up-frag"));
        when(cloud.initiateMultipart(propsRef, "application/json", "2".repeat(64), propsBytes.length))
            .thenReturn(new CloudCacheGateway.MultipartUpload("up-props"));
        when(cloud.initiateMultipart(thumbRef, "image/png", "3".repeat(64), thumbBytes.length))
            .thenReturn(new CloudCacheGateway.MultipartUpload("up-thumb"));
        var fragPart = new CloudCacheGateway.UploadedPart(1, "etag-1", fragBytes.length);
        var propsPart = new CloudCacheGateway.UploadedPart(1, "etag-2", propsBytes.length);
        var thumbPart = new CloudCacheGateway.UploadedPart(1, "etag-3", thumbBytes.length);
        when(cloud.uploadPart(eq(fragRef), eq("up-frag"), eq(1), any(), eq((long) fragBytes.length)))
            .thenReturn(fragPart);
        when(cloud.uploadPart(eq(propsRef), eq("up-props"), eq(1), any(), eq((long) propsBytes.length)))
            .thenReturn(propsPart);
        when(cloud.uploadPart(eq(thumbRef), eq("up-thumb"), eq(1), any(), eq((long) thumbBytes.length)))
            .thenReturn(thumbPart);
        when(cloud.completeMultipart(fragRef, "up-frag", List.of(fragPart)))
            .thenReturn(new CloudCacheGateway.CloudObject(fragRef, fragBytes.length, "application/octet-stream", "1".repeat(64)));
        when(cloud.completeMultipart(propsRef, "up-props", List.of(propsPart)))
            .thenReturn(new CloudCacheGateway.CloudObject(propsRef, propsBytes.length, "application/json", "2".repeat(64)));
        when(cloud.completeMultipart(thumbRef, "up-thumb", List.of(thumbPart)))
            .thenReturn(new CloudCacheGateway.CloudObject(thumbRef, thumbBytes.length, "image/png", "3".repeat(64)));
        when(storage.openExactStoredObjectRange(eq(11L), anyString(), eq((long) fragBytes.length), anyString(), eq(0L), eq((long) fragBytes.length)))
            .thenReturn(new StorageService.StoredRangeResource(new ByteArrayResource(fragBytes), "application/octet-stream", fragBytes.length, 0L, fragBytes.length));
        when(storage.openExactStoredObjectRange(eq(12L), anyString(), eq((long) propsBytes.length), anyString(), eq(0L), eq((long) propsBytes.length)))
            .thenReturn(new StorageService.StoredRangeResource(new ByteArrayResource(propsBytes), "application/json", propsBytes.length, 0L, propsBytes.length));
        when(storage.openExactStoredObjectRange(eq(13L), anyString(), eq((long) thumbBytes.length), anyString(), eq(0L), eq((long) thumbBytes.length)))
            .thenReturn(new StorageService.StoredRangeResource(new ByteArrayResource(thumbBytes), "image/png", thumbBytes.length, 0L, thumbBytes.length));

        BimLwCosArtifactPublisher.PublishResult result = publisher.publish(PROJECT, ARTIFACT_SET, DIGEST);

        assertThat(result.cosObjectPrefix()).isEqualTo("collab-prod/v1/temp-bim/505/" + DIGEST);
        assertThat(result.items()).extracting(BimLwCosArtifactPublisher.CosManifestItem::artifactCode)
            .containsExactly("FRAGMENTS_MODEL", "PROPERTIES", "THUMBNAIL_IMAGE");
        verify(cloud).completeMultipart(fragRef, "up-frag", List.of(fragPart));
        verify(cloud).completeMultipart(propsRef, "up-props", List.of(propsPart));
        verify(cloud).completeMultipart(thumbRef, "up-thumb", List.of(thumbPart));
        verify(cloud, never()).initiateMultipart(eq("collab-prod/v1/temp-bim/505/" + DIGEST + "/QUALITY_REPORT"), anyString(), anyString(), anyLong());
    }

    @Test
    void publishReusesIdenticalExistingCosObjectViaHeadCheck() {
        String fragRef = "collab-prod/v1/temp-bim/505/" + DIGEST + "/FRAGMENTS_MODEL";
        when(viewerStore.listArtifacts(ARTIFACT_SET)).thenReturn(List.of(
            new BimLwV2ViewerStore.ArtifactRecord(11L, "v1", ViewerArtifactCode.FRAGMENTS_MODEL,
                "application/octet-stream", 1024L, "1".repeat(64))
        ));
        when(cloud.find(fragRef)).thenReturn(Optional.of(
            new CloudCacheGateway.CloudObject(fragRef, 1024L, "application/octet-stream", "1".repeat(64))
        ));

        BimLwCosArtifactPublisher.PublishResult result = publisher.publish(PROJECT, ARTIFACT_SET, DIGEST);

        assertThat(result.items()).hasSize(1);
        verify(cloud, never()).initiateMultipart(anyString(), anyString(), anyString(), anyLong());
        verify(storage, never()).openExactStoredObjectRange(anyLong(), anyString(), anyLong(), anyString(), anyLong(), anyLong());
    }

    @Test
    void publishAbortsMultipartWhenPartUploadFails() {
        String fragRef = "collab-prod/v1/temp-bim/505/" + DIGEST + "/FRAGMENTS_MODEL";
        when(viewerStore.listArtifacts(ARTIFACT_SET)).thenReturn(List.of(
            new BimLwV2ViewerStore.ArtifactRecord(11L, "v1", ViewerArtifactCode.FRAGMENTS_MODEL,
                "application/octet-stream", 12L, "1".repeat(64))
        ));
        when(cloud.find(fragRef)).thenReturn(Optional.empty());
        when(cloud.initiateMultipart(fragRef, "application/octet-stream", "1".repeat(64), 12L))
            .thenReturn(new CloudCacheGateway.MultipartUpload("up-fail"));
        when(storage.openExactStoredObjectRange(eq(11L), anyString(), eq(12L), anyString(), eq(0L), eq(12L)))
            .thenReturn(new StorageService.StoredRangeResource(new ByteArrayResource(new byte[12]), "application/octet-stream", 12L, 0L, 12L));
        when(cloud.uploadPart(eq(fragRef), eq("up-fail"), anyInt(), any(), anyLong()))
            .thenThrow(new IllegalStateException("cos down"));

        assertThatThrownBy(() -> publisher.publish(PROJECT, ARTIFACT_SET, DIGEST))
            .isInstanceOf(IllegalStateException.class);
        verify(cloud).abortMultipart(fragRef, "up-fail");
    }

    @Test
    void publishFallsBackToSinglePutWhenMultipartIsAccessDenied() {
        byte[] fragBytes = "frag-put-payload".getBytes();
        String fragRef = "collab-prod/v1/temp-bim/505/" + DIGEST + "/FRAGMENTS_MODEL";
        when(viewerStore.listArtifacts(ARTIFACT_SET)).thenReturn(List.of(
            new BimLwV2ViewerStore.ArtifactRecord(11L, "v1", ViewerArtifactCode.FRAGMENTS_MODEL,
                "application/octet-stream", fragBytes.length, "1".repeat(64))
        ));
        when(cloud.find(fragRef)).thenReturn(Optional.empty());
        BusinessException multipartDenied = new BusinessException(
            "CACHE_UPLOAD_FAILED", "denied", org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE
        );
        multipartDenied.initCause(new RuntimeException("Access Denied (Status Code: 403; Error Code: AccessDenied)"));
        when(cloud.initiateMultipart(fragRef, "application/octet-stream", "1".repeat(64), fragBytes.length))
            .thenThrow(multipartDenied);
        when(storage.openExactStoredObjectRange(eq(11L), anyString(), eq((long) fragBytes.length), anyString(), eq(0L), eq((long) fragBytes.length)))
            .thenReturn(new StorageService.StoredRangeResource(new ByteArrayResource(fragBytes), "application/octet-stream", fragBytes.length, 0L, fragBytes.length));
        when(cloud.putObject(eq(fragRef), eq("application/octet-stream"), eq("1".repeat(64)), any(), eq((long) fragBytes.length)))
            .thenReturn(new CloudCacheGateway.CloudObject(fragRef, fragBytes.length, "application/octet-stream", "1".repeat(64)));

        BimLwCosArtifactPublisher.PublishResult result = publisher.publish(PROJECT, ARTIFACT_SET, DIGEST);

        assertThat(result.items()).extracting(BimLwCosArtifactPublisher.CosManifestItem::artifactCode)
            .containsExactly("FRAGMENTS_MODEL");
        verify(cloud).putObject(eq(fragRef), eq("application/octet-stream"), eq("1".repeat(64)), any(), eq((long) fragBytes.length));
    }

    @Test
    void publishRejectsMissingFragmentsGeometry() {
        when(viewerStore.listArtifacts(ARTIFACT_SET)).thenReturn(List.of(
            new BimLwV2ViewerStore.ArtifactRecord(12L, "v2", ViewerArtifactCode.PROPERTIES,
                "application/json", 500L, "2".repeat(64))
        ));

        assertThatThrownBy(() -> publisher.publish(PROJECT, ARTIFACT_SET, DIGEST))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getCode())
            .isEqualTo("BIM_LW_ARTIFACT_INCOMPLETE");
    }

    @Test
    void openRangeReadsStreamFromCosGateway() throws Exception {
        when(cloud.openRange("collab-prod/v1/temp-bim/505/" + DIGEST + "/FRAGMENTS_MODEL", 10L, 5L))
            .thenReturn(new ByteArrayInputStream("hello".getBytes()));

        var range = publisher.openRange(
            "collab-prod/v1/temp-bim/505/" + DIGEST + "/FRAGMENTS_MODEL",
            "application/octet-stream", 100L, 10L, 5L
        ).orElseThrow();

        assertThat(range.offset()).isEqualTo(10L);
        assertThat(range.totalLength()).isEqualTo(100L);
        assertThat(range.resource().getContentAsByteArray()).isEqualTo("hello".getBytes());
    }

    @Test
    void signGetClampsTtlToFiveMinutesAndRejectsUnsafeOrFailingUrls() {
        String fragRef = "collab-prod/v1/temp-bim/505/" + DIGEST + "/FRAGMENTS_MODEL";
        URI cosUri = URI.create("https://bucket-123.cos.ap-guangzhou.myqcloud.com/" + fragRef + "?q-sign-time=1;2");
        when(cloud.signGet(fragRef, Duration.ofMinutes(5))).thenReturn(cosUri);

        assertThat(publisher.signGet(fragRef, Duration.ofMinutes(30))).contains(cosUri);
        verify(cloud).signGet(fragRef, Duration.ofMinutes(5));

        when(cloud.signGet(fragRef, Duration.ofMinutes(2))).thenReturn(URI.create("http://insecure.example/obj"));
        assertThat(publisher.signGet(fragRef, Duration.ofMinutes(2))).isEmpty();

        when(cloud.signGet(fragRef, Duration.ofMinutes(1))).thenThrow(new IllegalStateException("cos down"));
        assertThat(publisher.signGet(fragRef, Duration.ofMinutes(1))).isEmpty();
        assertThat(publisher.signGet(" ", Duration.ofMinutes(1))).isEmpty();
        assertThat(publisher.signGet(fragRef, Duration.ZERO)).isEmpty();
    }

    @Test
    void publishCompressesLargeJsonArtifactsWithGzipAndReportsProgress() {
        byte[] fragBytes = "frag-payload".getBytes();
        String repeatedJson = "{\"records\":[" + "{\"name\":\"结构柱\",\"material\":\"C30\",\"floor\":\"F1\"},".repeat(80) + "{}]}";
        byte[] propsBytes = repeatedJson.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(propsBytes.length).isGreaterThan(1024);

        when(viewerStore.listArtifacts(ARTIFACT_SET)).thenReturn(List.of(
            new BimLwV2ViewerStore.ArtifactRecord(11L, "v1", ViewerArtifactCode.FRAGMENTS_MODEL,
                "application/octet-stream", fragBytes.length, "1".repeat(64)),
            new BimLwV2ViewerStore.ArtifactRecord(12L, "v2", ViewerArtifactCode.PROPERTIES,
                "application/json", propsBytes.length, "2".repeat(64))
        ));
        String fragRef = "collab-prod/v1/temp-bim/505/" + DIGEST + "/FRAGMENTS_MODEL";
        String propsRef = "collab-prod/v1/temp-bim/505/" + DIGEST + "/PROPERTIES";
        when(cloud.find(anyString())).thenReturn(Optional.empty());
        when(cloud.initiateMultipart(fragRef, "application/octet-stream", "1".repeat(64), fragBytes.length))
            .thenReturn(new CloudCacheGateway.MultipartUpload("up-frag"));
        var fragPart = new CloudCacheGateway.UploadedPart(1, "etag-1", fragBytes.length);
        when(cloud.uploadPart(eq(fragRef), eq("up-frag"), eq(1), any(), eq((long) fragBytes.length)))
            .thenReturn(fragPart);
        when(cloud.completeMultipart(fragRef, "up-frag", List.of(fragPart)))
            .thenReturn(new CloudCacheGateway.CloudObject(fragRef, fragBytes.length, "application/octet-stream", "1".repeat(64)));
        when(storage.openExactStoredObjectRange(eq(11L), anyString(), eq((long) fragBytes.length), anyString(), eq(0L), eq((long) fragBytes.length)))
            .thenReturn(new StorageService.StoredRangeResource(new ByteArrayResource(fragBytes), "application/octet-stream", fragBytes.length, 0L, fragBytes.length));
        when(storage.openExactStoredObjectRange(eq(12L), anyString(), eq((long) propsBytes.length), anyString(), eq(0L), eq((long) propsBytes.length)))
            .thenReturn(new StorageService.StoredRangeResource(new ByteArrayResource(propsBytes), "application/json", propsBytes.length, 0L, propsBytes.length));

        java.util.concurrent.atomic.AtomicLong uploadedCompressedSize = new java.util.concurrent.atomic.AtomicLong(-1L);
        when(cloud.putObject(eq(propsRef), eq("application/json"), eq("gzip"), eq("2".repeat(64)), any(), anyLong()))
            .thenAnswer(invocation -> {
                long size = invocation.getArgument(5);
                uploadedCompressedSize.set(size);
                return new CloudCacheGateway.CloudObject(propsRef, size, "application/json", "2".repeat(64), "gzip");
            });

        java.util.concurrent.atomic.AtomicLong lastCompletedBytes = new java.util.concurrent.atomic.AtomicLong(-1L);
        java.util.concurrent.atomic.AtomicInteger lastCompletedCount = new java.util.concurrent.atomic.AtomicInteger(-1);
        BimLwCosArtifactPublisher.PublishResult result = publisher.publish(
            PROJECT, ARTIFACT_SET, DIGEST,
            (doneBytes, totalBytes, doneCount, totalCount) -> {
                lastCompletedBytes.set(doneBytes);
                lastCompletedCount.set(doneCount);
            }
        );

        assertThat(result.items()).extracting(BimLwCosArtifactPublisher.CosManifestItem::artifactCode)
            .containsExactly("FRAGMENTS_MODEL", "PROPERTIES");
        assertThat(uploadedCompressedSize.get()).isGreaterThan(0L).isLessThan(propsBytes.length / 4);
        assertThat(lastCompletedBytes.get()).isEqualTo(fragBytes.length + propsBytes.length);
        assertThat(lastCompletedCount.get()).isEqualTo(2);
    }

    @Test
    void probeAndOpenRangeFallbackForGzipEncodedJsonObjects() {
        String propsRef = "collab-prod/v1/temp-bim/505/" + DIGEST + "/PROPERTIES";
        when(cloud.find(propsRef)).thenReturn(Optional.of(
            new CloudCacheGateway.CloudObject(propsRef, 512L, "application/json", "2".repeat(64), "gzip")
        ));

        assertThat(publisher.probe(propsRef, "application/json", 4096L)).isEmpty();
        assertThat(publisher.openRange(propsRef, "application/json", 4096L, 0L, 128L)).isEmpty();
    }
}
