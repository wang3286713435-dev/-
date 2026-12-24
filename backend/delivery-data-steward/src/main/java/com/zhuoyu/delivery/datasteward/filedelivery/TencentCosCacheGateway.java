package com.zhuoyu.delivery.datasteward.filedelivery;

import com.qcloud.cos.COSClient;
import com.qcloud.cos.ClientConfig;
import com.qcloud.cos.auth.BasicCOSCredentials;
import com.qcloud.cos.http.HttpMethodName;
import com.qcloud.cos.exception.CosServiceException;
import com.qcloud.cos.model.AbortMultipartUploadRequest;
import com.qcloud.cos.model.COSObject;
import com.qcloud.cos.model.CompleteMultipartUploadRequest;
import com.qcloud.cos.model.GetObjectRequest;
import com.qcloud.cos.model.HeadBucketRequest;
import com.qcloud.cos.model.HeadBucketResult;
import com.qcloud.cos.model.InitiateMultipartUploadRequest;
import com.qcloud.cos.model.InitiateMultipartUploadResult;
import com.qcloud.cos.model.ListPartsRequest;
import com.qcloud.cos.model.ObjectMetadata;
import com.qcloud.cos.model.PartETag;
import com.qcloud.cos.model.PartListing;
import com.qcloud.cos.model.PartSummary;
import com.qcloud.cos.model.PutObjectRequest;
import com.qcloud.cos.model.UploadPartRequest;
import com.qcloud.cos.model.UploadPartResult;
import com.qcloud.cos.region.Region;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.InputStream;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

final class TencentCosCacheGateway implements CloudCacheGateway, AutoCloseable {

    private static final Pattern REGION = Pattern.compile("[a-z]{2,3}-[a-z0-9-]{2,40}");
    private static final Pattern BUCKET = Pattern.compile("[a-z0-9][a-z0-9-]{1,57}-[0-9]{5,}");
    private static final long MAX_RANGE_BYTES = 64L * 1024 * 1024;
    private static final String CHECKSUM_METADATA = "source-sha256";

    private final COSClient client;
    private final String bucket;
    private final String region;
    private final String prefix;
    private final CloudCacheSignedUrlPolicy signedUrlPolicy;

    TencentCosCacheGateway(
        COSClient client,
        FileDeliveryProperties properties,
        Clock clock
    ) {
        FileDeliveryProperties safe = Objects.requireNonNull(properties, "properties");
        this.client = Objects.requireNonNull(client, "client");
        this.signedUrlPolicy = new CloudCacheSignedUrlPolicy(clock);
        this.region = normalizeRegion(safe.getCos().getRegion());
        this.bucket = normalizeBucket(safe.getCos().getBucket());
        this.prefix = CloudCacheObjectKey.normalizePrefix(safe.getCos().getPrefix());
    }

    static TencentCosCacheGateway create(FileDeliveryProperties properties) {
        FileDeliveryProperties.Cos cos = properties.getCos();
        BasicCOSCredentials credentials = new BasicCOSCredentials(
            cos.getSecretId(),
            cos.getSecretKey()
        );
        ClientConfig config = new ClientConfig(new Region(normalizeRegion(cos.getRegion())));
        config.setHttpProtocol(com.qcloud.cos.http.HttpProtocol.https);
        return new TencentCosCacheGateway(
            new COSClient(credentials, config),
            properties,
            Clock.systemUTC()
        );
    }

    @Override
    public void validateConnection() {
        try {
            HeadBucketResult result = client.headBucket(new HeadBucketRequest(bucket));
            String actual = normalizeRegion(result.getBucketRegion());
            if (!region.equals(actual)) {
                throw unavailable();
            }
        } catch (BusinessException exception) {
            throw exception;
        } catch (CosServiceException exception) {
            if (exception.getStatusCode() == 403) {
                // Prefix-scoped CAM credentials may not hold bucket-level HeadBucket;
                // verify connectivity and prefix permission via a read-only object probe.
                find(prefix + "/v1/.connection-probe");
                return;
            }
            throw unavailable();
        } catch (RuntimeException exception) {
            throw unavailable();
        }
    }

    @Override
    public MultipartUpload initiateMultipart(
        String providerObjectRef,
        String contentType,
        String sourceChecksum,
        long sourceSizeBytes
    ) {
        return initiateMultipart(providerObjectRef, contentType, null, sourceChecksum, sourceSizeBytes);
    }

    @Override
    public MultipartUpload initiateMultipart(
        String providerObjectRef,
        String contentType,
        String contentEncoding,
        String sourceChecksum,
        long sourceSizeBytes
    ) {
        String key = requireObjectRef(providerObjectRef);
        if (sourceSizeBytes <= 0L || sourceChecksum == null
            || !sourceChecksum.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("source identity is invalid");
        }
        String normalizedEncoding = normalizeContentEncoding(contentEncoding);
        try {
            ObjectMetadata metadata = new ObjectMetadata();
            metadata.setContentType(hasText(contentType) ? contentType : "application/octet-stream");
            if (normalizedEncoding != null) {
                metadata.setContentEncoding(normalizedEncoding);
            }
            metadata.setContentLength(sourceSizeBytes);
            metadata.setSSEAlgorithm("AES256");
            metadata.setUserMetadata(Map.of(CHECKSUM_METADATA, sourceChecksum));
            InitiateMultipartUploadResult result = client.initiateMultipartUpload(
                new InitiateMultipartUploadRequest(bucket, key, metadata)
            );
            return new MultipartUpload(requireText(result.getUploadId(), "uploadId"));
        } catch (RuntimeException exception) {
            throw uploadFailed(exception);
        }
    }

    @Override
    public UploadedPart uploadPart(
        String providerObjectRef,
        String uploadId,
        int partNumber,
        InputStream inputStream,
        long sizeBytes
    ) {
        if (partNumber <= 0 || sizeBytes <= 0L) {
            throw new IllegalArgumentException("part identity is invalid");
        }
        UploadPartRequest request = new UploadPartRequest()
            .withBucketName(bucket)
            .withKey(requireObjectRef(providerObjectRef))
            .withUploadId(requireText(uploadId, "uploadId"))
            .withPartNumber(partNumber)
            .withInputStream(Objects.requireNonNull(inputStream, "inputStream"))
            .withPartSize(sizeBytes);
        try {
            UploadPartResult result = client.uploadPart(request);
            return new UploadedPart(partNumber, requireText(result.getETag(), "etag"), sizeBytes);
        } catch (RuntimeException exception) {
            throw uploadFailed(exception);
        }
    }

    @Override
    public List<UploadedPart> listParts(String providerObjectRef, String uploadId) {
        String key = requireObjectRef(providerObjectRef);
        String safeUploadId = requireText(uploadId, "uploadId");
        List<UploadedPart> parts = new ArrayList<>();
        Integer marker = null;
        try {
            do {
                ListPartsRequest request = new ListPartsRequest(bucket, key, safeUploadId);
                request.setMaxParts(1_000);
                if (marker != null) {
                    request.setPartNumberMarker(marker);
                }
                PartListing listing = client.listParts(request);
                for (PartSummary part : listing.getParts()) {
                    parts.add(new UploadedPart(part.getPartNumber(), part.getETag(), part.getSize()));
                }
                marker = listing.isTruncated() ? listing.getNextPartNumberMarker() : null;
            } while (marker != null);
            parts.sort(Comparator.comparingInt(UploadedPart::partNumber));
            return List.copyOf(parts);
        } catch (RuntimeException exception) {
            throw uploadFailed(exception);
        }
    }

    @Override
    public CloudObject completeMultipart(
        String providerObjectRef,
        String uploadId,
        List<UploadedPart> parts
    ) {
        if (parts == null || parts.isEmpty()) {
            throw new IllegalArgumentException("parts must not be empty");
        }
        List<PartETag> etags = new ArrayList<>(parts.stream()
            .sorted(Comparator.comparingInt(UploadedPart::partNumber))
            .map(part -> new PartETag(part.partNumber(), requireText(part.etag(), "etag")))
            .toList());
        try {
            client.completeMultipartUpload(new CompleteMultipartUploadRequest(
                bucket,
                requireObjectRef(providerObjectRef),
                requireText(uploadId, "uploadId"),
                etags
            ));
            return head(providerObjectRef);
        } catch (RuntimeException exception) {
            throw uploadFailed(exception);
        }
    }

    @Override
    public void abortMultipart(String providerObjectRef, String uploadId) {
        try {
            client.abortMultipartUpload(new AbortMultipartUploadRequest(
                bucket,
                requireObjectRef(providerObjectRef),
                requireText(uploadId, "uploadId")
            ));
        } catch (RuntimeException exception) {
            throw uploadFailed(exception);
        }
    }

    @Override
    public CloudObject putObject(
        String providerObjectRef,
        String contentType,
        String sourceChecksum,
        InputStream inputStream,
        long sizeBytes
    ) {
        return putObject(providerObjectRef, contentType, null, sourceChecksum, inputStream, sizeBytes);
    }

    @Override
    public CloudObject putObject(
        String providerObjectRef,
        String contentType,
        String contentEncoding,
        String sourceChecksum,
        InputStream inputStream,
        long sizeBytes
    ) {
        String key = requireObjectRef(providerObjectRef);
        if (sizeBytes <= 0L || sourceChecksum == null
            || !sourceChecksum.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("source identity is invalid");
        }
        String normalizedEncoding = normalizeContentEncoding(contentEncoding);
        try {
            ObjectMetadata metadata = new ObjectMetadata();
            metadata.setContentType(hasText(contentType) ? contentType : "application/octet-stream");
            if (normalizedEncoding != null) {
                metadata.setContentEncoding(normalizedEncoding);
            }
            metadata.setContentLength(sizeBytes);
            metadata.setSSEAlgorithm("AES256");
            metadata.setUserMetadata(Map.of(CHECKSUM_METADATA, sourceChecksum));
            client.putObject(new PutObjectRequest(
                bucket,
                key,
                Objects.requireNonNull(inputStream, "inputStream"),
                metadata
            ));
            return head(providerObjectRef);
        } catch (RuntimeException exception) {
            throw uploadFailed(exception);
        }
    }

    @Override
    public CloudObject head(String providerObjectRef) {
        return find(providerObjectRef).orElseThrow(TencentCosCacheGateway::unavailable);
    }

    @Override
    public Optional<CloudObject> find(String providerObjectRef) {
        String key = requireObjectRef(providerObjectRef);
        try {
            ObjectMetadata metadata = client.getObjectMetadata(bucket, key);
            return Optional.of(new CloudObject(
                key,
                metadata.getContentLength(),
                metadata.getContentType(),
                metadata.getUserMetaDataOf(CHECKSUM_METADATA),
                metadata.getContentEncoding()
            ));
        } catch (CosServiceException exception) {
            if (exception.getStatusCode() == 404) {
                return Optional.empty();
            }
            throw unavailable();
        } catch (RuntimeException exception) {
            throw unavailable();
        }
    }

    @Override
    public InputStream openRange(String providerObjectRef, long offset, long length) {
        if (offset < 0L || length <= 0L || length > MAX_RANGE_BYTES
            || offset > Long.MAX_VALUE - length) {
            throw new IllegalArgumentException("range is invalid");
        }
        try {
            GetObjectRequest request = new GetObjectRequest(bucket, requireObjectRef(providerObjectRef));
            request.setRange(offset, offset + length - 1L);
            COSObject object = client.getObject(request);
            return object.getObjectContent();
        } catch (RuntimeException exception) {
            throw unavailable();
        }
    }

    @Override
    public void delete(String providerObjectRef) {
        try {
            client.deleteObject(bucket, requireObjectRef(providerObjectRef));
        } catch (RuntimeException exception) {
            throw unavailable();
        }
    }

    @Override
    public URI signGet(String providerObjectRef, Duration timeToLive) {
        java.time.Instant expiresAt = signedUrlPolicy.expiresAt(timeToLive);
        try {
            return client.generatePresignedUrl(
                bucket,
                requireObjectRef(providerObjectRef),
                Date.from(expiresAt),
                HttpMethodName.GET
            ).toURI();
        } catch (Exception exception) {
            throw unavailable();
        }
    }

    @Override
    public void close() {
        client.shutdown();
    }

    private String requireObjectRef(String value) {
        String safe = requireText(value, "providerObjectRef");
        String requiredPrefix = prefix + "/v1/";
        if (!safe.startsWith(requiredPrefix)
            || safe.contains("..")
            || safe.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("provider object reference is outside the cache prefix");
        }
        return safe;
    }

    private static String normalizeContentEncoding(String value) {
        if (!hasText(value)) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (!"gzip".equals(normalized)) {
            throw new IllegalArgumentException("Unsupported COS content encoding");
        }
        return normalized;
    }

    private static String normalizeRegion(String value) {
        String safe = requireText(value, "region").toLowerCase(Locale.ROOT);
        if (!REGION.matcher(safe).matches()) {
            throw new IllegalArgumentException("COS region is invalid");
        }
        return safe;
    }

    private static String normalizeBucket(String value) {
        String safe = requireText(value, "bucket").toLowerCase(Locale.ROOT);
        if (!BUCKET.matcher(safe).matches()) {
            throw new IllegalArgumentException("COS bucket name must include the app id suffix");
        }
        return safe;
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank() || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(name + " is invalid");
        }
        return value.trim();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static BusinessException uploadFailed(RuntimeException cause) {
        BusinessException error = new BusinessException(
            "CACHE_UPLOAD_FAILED",
            "高速缓存写入失败，任务可安全重试。",
            HttpStatus.SERVICE_UNAVAILABLE
        );
        error.initCause(cause);
        return error;
    }

    private static BusinessException unavailable() {
        return new BusinessException(
            "COS_TEMPORARILY_UNAVAILABLE",
            "高速缓存暂不可用，请使用原始下载链路。",
            HttpStatus.SERVICE_UNAVAILABLE
        );
    }
}
