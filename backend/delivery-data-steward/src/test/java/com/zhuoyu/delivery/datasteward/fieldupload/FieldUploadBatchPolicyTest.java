package com.zhuoyu.delivery.datasteward.fieldupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;

class FieldUploadBatchPolicyTest {

    @Test
    void acceptsOneThroughNinePhotosWithZeroBasedIndexes() {
        FieldUploadBatchPolicy policy = new FieldUploadBatchPolicy();

        FieldUploadBatchPolicy.ValidatedBatch first = policy.validate(
            "batch-550e8400-e29b-41d4-a716-446655440000",
            9,
            0,
            FieldUploadPolicy.UploadKind.PHOTO
        );
        FieldUploadBatchPolicy.ValidatedBatch last = policy.validate(
            "batch-550e8400-e29b-41d4-a716-446655440000",
            9,
            8,
            FieldUploadPolicy.UploadKind.PHOTO
        );

        assertThat(first.batchIndex()).isZero();
        assertThat(last.batchIndex()).isEqualTo(8);
        assertThat(last.batchSize()).isEqualTo(9);
    }

    @Test
    void acceptsExactlyOnePdf() {
        FieldUploadBatchPolicy.ValidatedBatch batch = new FieldUploadBatchPolicy().validate(
            "batch-550e8400-e29b-41d4-a716-446655440000",
            1,
            0,
            FieldUploadPolicy.UploadKind.PDF
        );

        assertThat(batch.kind()).isEqualTo(FieldUploadPolicy.UploadKind.PDF);
    }

    @Test
    void acceptsOneToNineDocumentsAndRejectsOutsideTheBoundary() {
        FieldUploadBatchPolicy policy = new FieldUploadBatchPolicy();

        assertThat(policy.validate(
            "batch-550e8400-e29b-41d4-a716-446655440000",
            1,
            0,
            FieldUploadPolicy.UploadKind.DOCUMENT
        ).kind()).isEqualTo(FieldUploadPolicy.UploadKind.DOCUMENT);
        assertThat(policy.validate(
            "batch-550e8400-e29b-41d4-a716-446655440000",
            9,
            8,
            "DOCUMENT"
        ).batchSize()).isEqualTo(9);
        assertThatThrownBy(() -> policy.validate(
            "batch-550e8400-e29b-41d4-a716-446655440000",
            10,
            0,
            FieldUploadPolicy.UploadKind.DOCUMENT
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("FIELD_UPLOAD_DOCUMENT_BATCH_INVALID");
    }

    @Test
    void rejectsOversizedPhotoAndMultiPdfBatches() {
        FieldUploadBatchPolicy policy = new FieldUploadBatchPolicy();
        String batchId = "batch-550e8400-e29b-41d4-a716-446655440000";

        assertThatThrownBy(() -> policy.validate(
            batchId, 10, 0, FieldUploadPolicy.UploadKind.PHOTO))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("FIELD_UPLOAD_PHOTO_BATCH_INVALID");
        assertThatThrownBy(() -> policy.validate(
            batchId, 2, 0, FieldUploadPolicy.UploadKind.PDF))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("FIELD_UPLOAD_PDF_BATCH_INVALID");
    }

    @Test
    void rejectsUnsafeBatchIdsAndIndexes() {
        FieldUploadBatchPolicy policy = new FieldUploadBatchPolicy();

        assertThatThrownBy(() -> policy.validate(
            "bad batch id", 1, 0, FieldUploadPolicy.UploadKind.PHOTO))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("FIELD_UPLOAD_BATCH_ID_INVALID");
        assertThatThrownBy(() -> policy.validate(
            "batch-550e8400-e29b-41d4-a716-446655440000",
            1,
            1,
            FieldUploadPolicy.UploadKind.PHOTO
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("FIELD_UPLOAD_BATCH_INDEX_INVALID");
    }
}
