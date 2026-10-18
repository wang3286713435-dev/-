package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;

class ResumableUploadPolicyTest {

    @Test
    void isAvailableToTheSpringApplicationServicesThatRequireIt() {
        assertThat(
            AnnotatedElementUtils.hasAnnotation(
                ResumableUploadPolicy.class,
                Component.class
            )
        ).isTrue();
    }

    @Test
    void usesThirtyTwoMiBChunksForTheTwentyGiBMaximumFile() {
        ResumableUploadPolicy policy = new ResumableUploadPolicy();

        ResumableUploadPolicy.UploadPlan plan = policy.plan(20L * 1024L * 1024L * 1024L);

        assertThat(plan.chunkSizeBytes()).isEqualTo(32L * 1024L * 1024L);
        assertThat(plan.partCount()).isEqualTo(640);
    }

    @Test
    void rejectsFilesAndBatchesBeyondTheConfirmedLimits() {
        ResumableUploadPolicy policy = new ResumableUploadPolicy();

        assertThatThrownBy(() -> policy.plan(20L * 1024L * 1024L * 1024L + 1L))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("UPLOAD_FILE_SIZE_LIMIT_EXCEEDED");
        assertThatThrownBy(() -> policy.validateBatch(5_001, 50L * 1024L * 1024L * 1024L))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("UPLOAD_BATCH_LIMIT_EXCEEDED");
    }

    @Test
    void rejectsAChunkWhoseNumberOrSizeDoesNotMatchItsUploadPlan() {
        ResumableUploadPolicy policy = new ResumableUploadPolicy();
        ResumableUploadPolicy.UploadPlan plan = policy.plan(
            ResumableUploadPolicy.DEFAULT_CHUNK_SIZE_BYTES + 17L
        );

        assertThatThrownBy(() -> policy.validatePart(plan, 0,
            ResumableUploadPolicy.DEFAULT_CHUNK_SIZE_BYTES))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("UPLOAD_PART_INVALID");
        assertThatThrownBy(() -> policy.validatePart(plan, 1,
            ResumableUploadPolicy.DEFAULT_CHUNK_SIZE_BYTES - 1L))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("UPLOAD_PART_INVALID");
        assertThatThrownBy(() -> policy.validatePart(plan, 2, 18L))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("UPLOAD_PART_INVALID");
    }
}
