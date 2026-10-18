package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public final class ResumableUploadPolicy {

    public static final long DEFAULT_CHUNK_SIZE_BYTES = 32L * 1024L * 1024L;
    public static final long MAX_FILE_SIZE_BYTES = 20L * 1024L * 1024L * 1024L;
    public static final int MAX_BATCH_FILE_COUNT = 5_000;
    public static final long MAX_BATCH_SIZE_BYTES = 50L * 1024L * 1024L * 1024L;

    public UploadPlan plan(long declaredSizeBytes) {
        if (declaredSizeBytes <= 0L || declaredSizeBytes > MAX_FILE_SIZE_BYTES) {
            throw new BusinessException(
                "UPLOAD_FILE_SIZE_LIMIT_EXCEEDED",
                "单个文件大小必须在 1 字节至 20 GiB 之间",
                HttpStatus.PAYLOAD_TOO_LARGE
            );
        }
        long partCount = (declaredSizeBytes + DEFAULT_CHUNK_SIZE_BYTES - 1L)
            / DEFAULT_CHUNK_SIZE_BYTES;
        return new UploadPlan(declaredSizeBytes, DEFAULT_CHUNK_SIZE_BYTES, Math.toIntExact(partCount));
    }

    public void validateBatch(int fileCount, long totalSizeBytes) {
        if (fileCount <= 0 || fileCount > MAX_BATCH_FILE_COUNT
            || totalSizeBytes <= 0L || totalSizeBytes > MAX_BATCH_SIZE_BYTES) {
            throw new BusinessException(
                "UPLOAD_BATCH_LIMIT_EXCEEDED",
                "单批最多上传 5,000 个文件且总大小不超过 50 GiB",
                HttpStatus.PAYLOAD_TOO_LARGE
            );
        }
    }

    public void validatePart(UploadPlan plan, int partNumber, long partSizeBytes) {
        if (partNumber < 1 || partNumber > plan.partCount()
            || partSizeBytes != expectedPartSize(plan, partNumber)) {
            throw new BusinessException(
                "UPLOAD_PART_INVALID",
                "上传分片与已创建的上传计划不一致",
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private long expectedPartSize(UploadPlan plan, int partNumber) {
        if (partNumber < plan.partCount()) {
            return plan.chunkSizeBytes();
        }
        return plan.declaredSizeBytes()
            - (long) (plan.partCount() - 1) * plan.chunkSizeBytes();
    }

    public record UploadPlan(long declaredSizeBytes, long chunkSizeBytes, int partCount) {
    }
}
