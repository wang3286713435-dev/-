package com.zhuoyu.delivery.datasteward.filedelivery;

import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

public interface CloudCacheGateway {

    void validateConnection();

    MultipartUpload initiateMultipart(
        String providerObjectRef,
        String contentType,
        String sourceChecksum,
        long sourceSizeBytes
    );

    default MultipartUpload initiateMultipart(
        String providerObjectRef,
        String contentType,
        String contentEncoding,
        String sourceChecksum,
        long uploadSizeBytes
    ) {
        if (contentEncoding == null || contentEncoding.isBlank()) {
            return initiateMultipart(providerObjectRef, contentType, sourceChecksum, uploadSizeBytes);
        }
        throw new UnsupportedOperationException("Content-Encoding multipart upload is not supported by this gateway");
    }

    UploadedPart uploadPart(
        String providerObjectRef,
        String uploadId,
        int partNumber,
        InputStream inputStream,
        long sizeBytes
    );

    List<UploadedPart> listParts(String providerObjectRef, String uploadId);

    CloudObject completeMultipart(
        String providerObjectRef,
        String uploadId,
        List<UploadedPart> parts
    );

    void abortMultipart(String providerObjectRef, String uploadId);

    default CloudObject putObject(
        String providerObjectRef,
        String contentType,
        String sourceChecksum,
        InputStream inputStream,
        long sizeBytes
    ) {
        throw new UnsupportedOperationException("Single-request PUT is not supported by this gateway");
    }

    default CloudObject putObject(
        String providerObjectRef,
        String contentType,
        String contentEncoding,
        String sourceChecksum,
        InputStream inputStream,
        long sizeBytes
    ) {
        if (contentEncoding == null || contentEncoding.isBlank()) {
            return putObject(providerObjectRef, contentType, sourceChecksum, inputStream, sizeBytes);
        }
        throw new UnsupportedOperationException("Content-Encoding single-request PUT is not supported by this gateway");
    }

    CloudObject head(String providerObjectRef);

    Optional<CloudObject> find(String providerObjectRef);

    InputStream openRange(String providerObjectRef, long offset, long length);

    void delete(String providerObjectRef);

    URI signGet(String providerObjectRef, Duration timeToLive);

    record MultipartUpload(String uploadId) {
    }

    record UploadedPart(int partNumber, String etag, long sizeBytes) {
    }

    record CloudObject(
        String providerObjectRef,
        long sizeBytes,
        String contentType,
        String sourceChecksum,
        String contentEncoding
    ) {
        public CloudObject(
            String providerObjectRef,
            long sizeBytes,
            String contentType,
            String sourceChecksum
        ) {
            this(providerObjectRef, sizeBytes, contentType, sourceChecksum, null);
        }
    }
}
