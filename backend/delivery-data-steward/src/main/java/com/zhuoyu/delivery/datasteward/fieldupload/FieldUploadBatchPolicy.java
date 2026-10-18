package com.zhuoyu.delivery.datasteward.fieldupload;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public final class FieldUploadBatchPolicy {

    private static final Pattern BATCH_ID = Pattern.compile("[A-Za-z0-9._:-]{16,128}");

    public ValidatedBatch validate(
        String batchId,
        int batchSize,
        int batchIndex,
        FieldUploadPolicy.UploadKind kind
    ) {
        String normalizedBatchId = batchId == null ? "" : batchId.trim();
        if (!BATCH_ID.matcher(normalizedBatchId).matches()) {
            throw badRequest("FIELD_UPLOAD_BATCH_ID_INVALID", "上传批次标识无效");
        }
        if (kind == FieldUploadPolicy.UploadKind.PHOTO && (batchSize < 1 || batchSize > 9)) {
            throw badRequest("FIELD_UPLOAD_PHOTO_BATCH_INVALID", "照片批次必须包含 1 至 9 个文件");
        }
        if (kind == FieldUploadPolicy.UploadKind.PDF && batchSize != 1) {
            throw badRequest("FIELD_UPLOAD_PDF_BATCH_INVALID", "PDF 批次只能包含 1 个文件");
        }
        if (kind == FieldUploadPolicy.UploadKind.DOCUMENT
            && (batchSize < 1 || batchSize > 9)) {
            throw badRequest(
                "FIELD_UPLOAD_DOCUMENT_BATCH_INVALID",
                "微信文件批次必须包含 1 至 9 个文件"
            );
        }
        if (kind == null) {
            throw badRequest("FIELD_UPLOAD_BATCH_KIND_NOT_ALLOWED", "上传批次文件类型不受支持");
        }
        if (batchIndex < 0 || batchIndex >= batchSize) {
            throw badRequest("FIELD_UPLOAD_BATCH_INDEX_INVALID", "上传文件在批次中的位置无效");
        }
        return new ValidatedBatch(normalizedBatchId, batchSize, batchIndex, kind);
    }

    public ValidatedBatch validate(String batchId, int batchSize, int batchIndex, String kind) {
        FieldUploadPolicy.UploadKind parsed;
        try {
            parsed = FieldUploadPolicy.UploadKind.valueOf(
                kind == null ? "" : kind.trim().toUpperCase(Locale.ROOT)
            );
        } catch (IllegalArgumentException exception) {
            throw badRequest("FIELD_UPLOAD_BATCH_KIND_NOT_ALLOWED", "仅支持照片、PDF 和微信文件批次");
        }
        return validate(batchId, batchSize, batchIndex, parsed);
    }

    private BusinessException badRequest(String code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }

    public record ValidatedBatch(
        String batchId,
        int batchSize,
        int batchIndex,
        FieldUploadPolicy.UploadKind kind
    ) {
    }
}
