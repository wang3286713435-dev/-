package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;

final class DisabledCloudCacheGateway implements CloudCacheGateway {

    @Override
    public void validateConnection() {
        throw unavailable();
    }

    @Override
    public MultipartUpload initiateMultipart(
        String providerObjectRef,
        String contentType,
        String sourceChecksum,
        long sourceSizeBytes
    ) {
        throw unavailable();
    }

    @Override
    public UploadedPart uploadPart(
        String providerObjectRef,
        String uploadId,
        int partNumber,
        InputStream inputStream,
        long sizeBytes
    ) {
        throw unavailable();
    }

    @Override
    public List<UploadedPart> listParts(String providerObjectRef, String uploadId) {
        throw unavailable();
    }

    @Override
    public CloudObject completeMultipart(
        String providerObjectRef,
        String uploadId,
        List<UploadedPart> parts
    ) {
        throw unavailable();
    }

    @Override
    public void abortMultipart(String providerObjectRef, String uploadId) {
        throw unavailable();
    }

    @Override
    public CloudObject head(String providerObjectRef) {
        throw unavailable();
    }

    @Override
    public Optional<CloudObject> find(String providerObjectRef) {
        throw unavailable();
    }

    @Override
    public InputStream openRange(String providerObjectRef, long offset, long length) {
        throw unavailable();
    }

    @Override
    public void delete(String providerObjectRef) {
        throw unavailable();
    }

    @Override
    public URI signGet(String providerObjectRef, Duration timeToLive) {
        throw unavailable();
    }

    private static BusinessException unavailable() {
        return new BusinessException(
            "COS_TEMPORARILY_UNAVAILABLE",
            "高速缓存暂不可用，请使用原始下载链路。",
            HttpStatus.SERVICE_UNAVAILABLE
        );
    }
}
