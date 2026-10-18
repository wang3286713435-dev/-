package com.zhuoyu.delivery.datasteward.fieldupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;

class FieldUploadPolicyTest {

    @Test
    void treatsGeneralFileRequestAsDocumentEvenWhenTheContentIsPdf() {
        byte[] pdf = "%PDF-1.7\n%%EOF".getBytes();

        FieldUploadPolicy.ValidatedUpload upload = new FieldUploadPolicy().validate(
            "report.pdf",
            "application/octet-stream",
            pdf.length,
            pdf,
            null,
            true
        );

        assertThat(upload.kind()).isEqualTo(FieldUploadPolicy.UploadKind.DOCUMENT);
    }

    @Test
    void enforcesDocumentSizeAndSafeBasename() {
        FieldUploadPolicy policy = new FieldUploadPolicy();
        byte[] unknown = new byte[]{1, 2, 3, 4};

        FieldUploadPolicy.ValidatedUpload upload = policy.validate(
            "../../folder/\u0000project-note.bin",
            "text/plain",
            unknown.length,
            unknown,
            null,
            true
        );

        assertThat(upload.safeFileName()).isEqualTo("project-note.bin");
        assertThatThrownBy(() -> policy.validate(
            "large.rvt",
            "application/octet-stream",
            100L * 1024 * 1024 + 1,
            unknown,
            null,
            true
        )).isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("FIELD_UPLOAD_DOCUMENT_TOO_LARGE");
    }

    @Test
    void acceptsJpegFromItsActualSignatureInsteadOfTheClaimedMimeType() {
        FieldUploadPolicy policy = new FieldUploadPolicy();

        FieldUploadPolicy.ValidatedUpload upload = policy.validate(
            "site-photo.jpg",
            "application/octet-stream",
            1_024L,
            new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0},
            "  现场外立面  "
        );

        assertThat(upload.kind()).isEqualTo(FieldUploadPolicy.UploadKind.PHOTO);
        assertThat(upload.contentType()).isEqualTo("image/jpeg");
        assertThat(upload.safeFileName()).isEqualTo("site-photo.jpg");
        assertThat(upload.note()).isEqualTo("现场外立面");
    }

    @Test
    void acceptsPngFromItsCompleteSignature() {
        FieldUploadPolicy.ValidatedUpload upload = new FieldUploadPolicy().validate(
            "floor.png",
            "application/octet-stream",
            2_048L,
            new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a},
            null
        );

        assertThat(upload.kind()).isEqualTo(FieldUploadPolicy.UploadKind.PHOTO);
        assertThat(upload.contentType()).isEqualTo("image/png");
    }

    @Test
    void acceptsHeicAndHeifBrandsFromTheIsoBaseMediaHeader() {
        FieldUploadPolicy policy = new FieldUploadPolicy();

        FieldUploadPolicy.ValidatedUpload heic = policy.validate(
            "iphone.heic", "", 4_096L,
            new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p', 'h', 'e', 'i', 'c'}, null);
        FieldUploadPolicy.ValidatedUpload heif = policy.validate(
            "camera.heif", "", 4_096L,
            new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p', 'm', 'i', 'f', '1'}, null);

        assertThat(heic.contentType()).isEqualTo("image/heic");
        assertThat(heif.contentType()).isEqualTo("image/heif");
    }

    @Test
    void acceptsPdfFromItsActualHeader() {
        FieldUploadPolicy.ValidatedUpload upload = new FieldUploadPolicy().validate(
            "inspection.pdf",
            "image/jpeg",
            8_192L,
            new byte[]{'%', 'P', 'D', 'F', '-', '1', '.', '7'},
            null
        );

        assertThat(upload.kind()).isEqualTo(FieldUploadPolicy.UploadKind.PDF);
        assertThat(upload.contentType()).isEqualTo("application/pdf");
    }

    @Test
    void rejectsAnExtensionThatContradictsTheDetectedContent() {
        assertThatThrownBy(() -> new FieldUploadPolicy().validate(
            "disguised.pdf",
            "application/pdf",
            1_024L,
            new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0},
            null
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("FIELD_UPLOAD_EXTENSION_MISMATCH");
    }

    @Test
    void rejectsANoteLongerThanFiveHundredUnicodeCharacters() {
        String note = "🙂".repeat(501);

        assertThatThrownBy(() -> new FieldUploadPolicy().validate(
            "photo.jpg",
            "image/jpeg",
            1_024L,
            new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff},
            note
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("FIELD_UPLOAD_NOTE_TOO_LONG");
    }

    @Test
    void acceptsOnlyBoundedAsciiIdempotencyKeys() {
        FieldUploadPolicy policy = new FieldUploadPolicy();
        String valid = "upload:550e8400-e29b-41d4-a716-446655440000";

        assertThat(policy.validateIdempotencyKey("  " + valid + "  ")).isEqualTo(valid);
        assertThatThrownBy(() -> policy.validateIdempotencyKey("bad key with spaces"))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("FIELD_UPLOAD_IDEMPOTENCY_KEY_INVALID");
    }

    @Test
    void createsAStableDisplayNameWithoutExposingTheIdempotencyKey() {
        FieldUploadPolicy policy = new FieldUploadPolicy();
        String key = "upload:550e8400-e29b-41d4-a716-446655440000";

        String result = policy.collisionSafeName("../现场照片.JPG", key);

        assertThat(result).matches("现场照片_[0-9a-f]{10}\\.JPG");
        assertThat(result).doesNotContain(key);
        assertThat(result).hasSizeLessThanOrEqualTo(255);
    }

    @Test
    void truncatesLongOriginalNamesBeforeTheyReachTheDatabase() {
        String originalName = "现场照片".repeat(80) + ".jpg";

        FieldUploadPolicy.ValidatedUpload upload = new FieldUploadPolicy().validate(
            originalName,
            "image/jpeg",
            1_024L,
            new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff},
            null
        );

        assertThat(upload.safeFileName().codePointCount(0, upload.safeFileName().length()))
            .isLessThanOrEqualTo(255);
        assertThat(upload.safeFileName()).endsWith(".jpg");
    }

    @Test
    void enforcesTheThirtyMegabytePhotoBoundary() {
        FieldUploadPolicy policy = new FieldUploadPolicy();
        byte[] header = new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff};

        assertThat(policy.validate(
            "boundary.jpg", "image/jpeg", 30L * 1024 * 1024, header, null).sizeBytes())
            .isEqualTo(30L * 1024 * 1024);
        assertThatThrownBy(() -> policy.validate(
            "too-large.jpg", "image/jpeg", 30L * 1024 * 1024 + 1, header, null))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("FIELD_UPLOAD_PHOTO_TOO_LARGE");
    }

    @Test
    void enforcesTheHundredMegabytePdfBoundary() {
        FieldUploadPolicy policy = new FieldUploadPolicy();
        byte[] header = new byte[]{'%', 'P', 'D', 'F', '-', '1', '.', '7'};

        assertThat(policy.validate(
            "boundary.pdf", "application/pdf", 100L * 1024 * 1024, header, null).sizeBytes())
            .isEqualTo(100L * 1024 * 1024);
        assertThatThrownBy(() -> policy.validate(
            "too-large.pdf", "application/pdf", 100L * 1024 * 1024 + 1, header, null))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("FIELD_UPLOAD_PDF_TOO_LARGE");
    }

    @Test
    void rejectsOrdinaryDocumentsAndUnknownContent() {
        assertThatThrownBy(() -> new FieldUploadPolicy().validate(
            "report.docx",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            1_024L,
            new byte[]{'P', 'K', 3, 4},
            null
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("FIELD_UPLOAD_TYPE_NOT_ALLOWED");
    }
}
