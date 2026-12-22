package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;

import com.qcloud.cos.COSClient;
import com.qcloud.cos.exception.CosServiceException;
import com.qcloud.cos.model.COSObject;
import com.qcloud.cos.model.CompleteMultipartUploadRequest;
import com.qcloud.cos.model.GetObjectRequest;
import com.qcloud.cos.model.HeadBucketResult;
import com.qcloud.cos.model.InitiateMultipartUploadRequest;
import com.qcloud.cos.model.InitiateMultipartUploadResult;
import com.qcloud.cos.model.ListPartsRequest;
import com.qcloud.cos.model.ObjectMetadata;
import com.qcloud.cos.model.PartListing;
import com.qcloud.cos.model.PartSummary;
import com.qcloud.cos.model.PutObjectRequest;
import com.qcloud.cos.model.UploadPartRequest;
import com.qcloud.cos.model.UploadPartResult;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.ByteArrayInputStream;
import java.net.URL;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.Test;

class TencentCosCacheGatewayTest {

    @Test
    void rejectsBucketWhoseActualRegionDiffersFromConfiguration() {
        COSClient client = mock(COSClient.class);
        HeadBucketResult result = new HeadBucketResult();
        result.setBucketRegion("ap-beijing");
        when(client.headBucket(any())).thenReturn(result);
        FileDeliveryProperties properties = enabledProperties("ap-guangzhou");
        TencentCosCacheGateway gateway = new TencentCosCacheGateway(
            client,
            properties,
            Clock.systemUTC()
        );

        assertThatThrownBy(gateway::validateConnection)
            .isInstanceOfSatisfying(BusinessException.class, error ->
                org.assertj.core.api.Assertions.assertThat(error.getCode())
                    .isEqualTo("COS_TEMPORARILY_UNAVAILABLE")
            );
    }

    @Test
    void acceptsPrefixScopedCredentialsWhenHeadBucketReturns403AndPrefixProbeReturns404() {
        COSClient client = mock(COSClient.class);
        CosServiceException bucketDenied = new CosServiceException("AccessDenied");
        bucketDenied.setStatusCode(403);
        when(client.headBucket(any())).thenThrow(bucketDenied);
        CosServiceException probeNotFound = new CosServiceException("NoSuchKey");
        probeNotFound.setStatusCode(404);
        when(client.getObjectMetadata("isolated-cache-1234567890", "test-prefix/v1/.connection-probe"))
            .thenThrow(probeNotFound);
        TencentCosCacheGateway gateway = new TencentCosCacheGateway(
            client,
            enabledProperties("ap-guangzhou"),
            Clock.systemUTC()
        );

        gateway.validateConnection();

        verify(client).getObjectMetadata("isolated-cache-1234567890", "test-prefix/v1/.connection-probe");

        reset(client);
        when(client.headBucket(any())).thenThrow(bucketDenied);
        when(client.getObjectMetadata("isolated-cache-1234567890", "test-prefix/v1/.connection-probe"))
            .thenThrow(bucketDenied);
        assertThatThrownBy(gateway::validateConnection)
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getCode()).isEqualTo("COS_TEMPORARILY_UNAVAILABLE")
            );
    }

    @Test
    void writesEncryptedMultipartWithPinnedChecksumMetadata() {
        COSClient client = mock(COSClient.class);
        InitiateMultipartUploadResult initiated = new InitiateMultipartUploadResult();
        initiated.setUploadId("isolated-upload-id");
        when(client.initiateMultipartUpload(any())).thenReturn(initiated);
        UploadPartResult uploaded = new UploadPartResult();
        uploaded.setETag("isolated-etag");
        when(client.uploadPart(any())).thenReturn(uploaded);
        TencentCosCacheGateway gateway = new TencentCosCacheGateway(
            client,
            enabledProperties("ap-guangzhou"),
            Clock.systemUTC()
        );
        String objectRef = "test-prefix/v1/aa/12345678-1234-4234-9234-1234567890ab";

        CloudCacheGateway.MultipartUpload upload = gateway.initiateMultipart(
            objectRef,
            "application/pdf",
            "a".repeat(64),
            4096L
        );
        CloudCacheGateway.UploadedPart part = gateway.uploadPart(
            objectRef,
            upload.uploadId(),
            1,
            new ByteArrayInputStream(new byte[16]),
            16L
        );

        ArgumentCaptor<InitiateMultipartUploadRequest> initiateRequest =
            ArgumentCaptor.forClass(InitiateMultipartUploadRequest.class);
        verify(client).initiateMultipartUpload(initiateRequest.capture());
        ObjectMetadata metadata = initiateRequest.getValue().getObjectMetadata();
        org.assertj.core.api.Assertions.assertThat(metadata.getSSEAlgorithm()).isEqualTo("AES256");
        org.assertj.core.api.Assertions.assertThat(metadata.getUserMetaDataOf("source-sha256"))
            .isEqualTo("a".repeat(64));
        org.assertj.core.api.Assertions.assertThat(part.etag()).isEqualTo("isolated-etag");
        ArgumentCaptor<UploadPartRequest> uploadRequest =
            ArgumentCaptor.forClass(UploadPartRequest.class);
        verify(client).uploadPart(uploadRequest.capture());
        org.assertj.core.api.Assertions.assertThat(uploadRequest.getValue().getPartSize())
            .isEqualTo(16L);
    }

    @Test
    void usesBoundedHttpRangeDeletesAndSignsOnlyShortLivedGet() throws Exception {
        COSClient client = mock(COSClient.class);
        COSObject object = new COSObject();
        object.setObjectContent(new ByteArrayInputStream(new byte[20]));
        when(client.getObject(any(GetObjectRequest.class))).thenReturn(object);
        when(client.generatePresignedUrl(eq("isolated-cache-1234567890"), any(), any(), any()))
            .thenReturn(new URL("https://isolated.example.invalid/file"));
        Clock clock = Clock.fixed(Instant.parse("2026-08-11T00:00:00Z"), ZoneOffset.UTC);
        TencentCosCacheGateway gateway = new TencentCosCacheGateway(
            client,
            enabledProperties("ap-guangzhou"),
            clock
        );
        String objectRef = "test-prefix/v1/aa/12345678-1234-4234-9234-1234567890ab";

        gateway.openRange(objectRef, 10L, 20L).close();
        gateway.delete(objectRef);
        java.net.URI signed = gateway.signGet(objectRef, Duration.ofMinutes(5));

        ArgumentCaptor<GetObjectRequest> range = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(client).getObject(range.capture());
        org.assertj.core.api.Assertions.assertThat(range.getValue().getRange())
            .containsExactly(10L, 29L);
        verify(client).deleteObject("isolated-cache-1234567890", objectRef);
        org.assertj.core.api.Assertions.assertThat(signed.getHost())
            .isEqualTo("isolated.example.invalid");
        assertThatThrownBy(() -> gateway.signGet(objectRef, Duration.ofMinutes(6)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void listsCompletesHeadsAndAbortsThePinnedMultipartUpload() {
        COSClient client = mock(COSClient.class);
        PartSummary second = new PartSummary();
        second.setPartNumber(2);
        second.setETag("etag-2");
        second.setSize(7L);
        PartSummary first = new PartSummary();
        first.setPartNumber(1);
        first.setETag("etag-1");
        first.setSize(5L);
        PartListing listing = new PartListing();
        listing.setParts(List.of(second, first));
        listing.setTruncated(false);
        when(client.listParts(any(ListPartsRequest.class))).thenReturn(listing);
        ObjectMetadata metadata = new ObjectMetadata();
        metadata.setContentLength(12L);
        metadata.setContentType("application/octet-stream");
        metadata.addUserMetadata("source-sha256", "b".repeat(64));
        when(client.getObjectMetadata(any(), any())).thenReturn(metadata);
        TencentCosCacheGateway gateway = new TencentCosCacheGateway(
            client,
            enabledProperties("ap-guangzhou"),
            Clock.systemUTC()
        );
        String objectRef = "test-prefix/v1/bb/12345678-1234-4234-9234-1234567890ab";

        List<CloudCacheGateway.UploadedPart> parts = gateway.listParts(objectRef, "upload-2");
        CloudCacheGateway.CloudObject completed = gateway.completeMultipart(
            objectRef,
            "upload-2",
            parts
        );
        gateway.abortMultipart(objectRef, "upload-3");

        org.assertj.core.api.Assertions.assertThat(parts)
            .extracting(CloudCacheGateway.UploadedPart::partNumber)
            .containsExactly(1, 2);
        org.assertj.core.api.Assertions.assertThat(completed.sizeBytes()).isEqualTo(12L);
        org.assertj.core.api.Assertions.assertThat(completed.sourceChecksum())
            .isEqualTo("b".repeat(64));
        verify(client).completeMultipartUpload(any());
        verify(client).abortMultipartUpload(any());
    }

    @Test
    void suppliesAMutablePartListToTheTencentSdkWhenCompletingMultipartUpload() {
        COSClient client = mock(COSClient.class);
        doAnswer(invocation -> {
            CompleteMultipartUploadRequest request = invocation.getArgument(0);
            request.getPartETags().sort(java.util.Comparator.comparingInt(
                com.qcloud.cos.model.PartETag::getPartNumber
            ));
            return null;
        }).when(client).completeMultipartUpload(any());
        ObjectMetadata metadata = new ObjectMetadata();
        metadata.setContentLength(12L);
        metadata.setContentType("application/octet-stream");
        metadata.addUserMetadata("source-sha256", "c".repeat(64));
        when(client.getObjectMetadata(any(), any())).thenReturn(metadata);
        TencentCosCacheGateway gateway = new TencentCosCacheGateway(
            client,
            enabledProperties("ap-guangzhou"),
            Clock.systemUTC()
        );
        String objectRef = "test-prefix/v1/dd/12345678-1234-4234-9234-1234567890ab";

        CloudCacheGateway.CloudObject completed = gateway.completeMultipart(
            objectRef,
            "upload-4",
            List.of(
                new CloudCacheGateway.UploadedPart(2, "etag-2", 7L),
                new CloudCacheGateway.UploadedPart(1, "etag-1", 5L)
            )
        );

        assertThat(completed.sizeBytes()).isEqualTo(12L);
        verify(client).completeMultipartUpload(any());
    }

    @Test
    void distinguishesAnAbsentObjectFromATemporaryProviderFailure() {
        COSClient client = mock(COSClient.class);
        TencentCosCacheGateway gateway = new TencentCosCacheGateway(
            client,
            enabledProperties("ap-guangzhou"),
            Clock.systemUTC()
        );
        String objectRef = "test-prefix/v1/cc/12345678-1234-4234-9234-1234567890ab";
        CosServiceException missing = new CosServiceException("missing");
        missing.setStatusCode(404);
        when(client.getObjectMetadata(any(), any())).thenThrow(missing);

        assertThat(gateway.find(objectRef)).isEmpty();

        reset(client);
        CosServiceException denied = new CosServiceException("denied");
        denied.setStatusCode(403);
        when(client.getObjectMetadata(any(), any())).thenThrow(denied);
        assertThatThrownBy(() -> gateway.find(objectRef))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COS_TEMPORARILY_UNAVAILABLE"));
    }

    @Test
    void writesEncryptedSinglePutObjectWithPinnedChecksumMetadataAndHeadsResult() {
        COSClient client = mock(COSClient.class);
        ObjectMetadata headMeta = new ObjectMetadata();
        headMeta.setContentLength(16L);
        headMeta.setContentType("application/json");
        headMeta.addUserMetadata("source-sha256", "d".repeat(64));
        when(client.getObjectMetadata("isolated-cache-1234567890", "test-prefix/v1/ee/obj"))
            .thenReturn(headMeta);
        TencentCosCacheGateway gateway = new TencentCosCacheGateway(
            client,
            enabledProperties("ap-guangzhou"),
            Clock.systemUTC()
        );

        CloudCacheGateway.CloudObject written = gateway.putObject(
            "test-prefix/v1/ee/obj",
            "application/json",
            "d".repeat(64),
            new ByteArrayInputStream(new byte[16]),
            16L
        );

        ArgumentCaptor<PutObjectRequest> putReq = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(client).putObject(putReq.capture());
        assertThat(putReq.getValue().getMetadata().getSSEAlgorithm()).isEqualTo("AES256");
        assertThat(putReq.getValue().getMetadata().getUserMetaDataOf("source-sha256")).isEqualTo("d".repeat(64));
        assertThat(written.sizeBytes()).isEqualTo(16L);
        assertThat(written.sourceChecksum()).isEqualTo("d".repeat(64));
    }

    private static FileDeliveryProperties enabledProperties(String region) {
        FileDeliveryProperties properties = new FileDeliveryProperties();
        properties.setEnabled(true);
        properties.getCos().setEnabled(true);
        properties.getCos().setRegion(region);
        properties.getCos().setBucket("isolated-cache-1234567890");
        properties.getCos().setPrefix("test-prefix");
        properties.getCos().setSecretId("test-id");
        properties.getCos().setSecretKey("test-key");
        return properties;
    }
}
