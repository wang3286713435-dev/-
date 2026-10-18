package com.zhuoyu.delivery.datasteward.fieldupload;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public final class FieldUploadPolicy {

    private static final long PHOTO_MAX_BYTES = 30L * 1024 * 1024;
    private static final long PDF_MAX_BYTES = 100L * 1024 * 1024;
    private static final long DOCUMENT_MAX_BYTES = 100L * 1024 * 1024;
    private static final Set<String> HEIC_BRANDS = Set.of("heic", "heix", "hevc", "hevx");
    private static final Set<String> HEIF_BRANDS = Set.of("mif1", "msf1");
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:-]{16,128}");

    public ValidatedUpload validate(
        String originalName,
        String claimedContentType,
        long sizeBytes,
        byte[] header,
        String note
    ) {
        return validate(originalName, claimedContentType, sizeBytes, header, note, false);
    }

    public ValidatedUpload validate(
        String originalName,
        String claimedContentType,
        long sizeBytes,
        byte[] header,
        String note,
        boolean generalDocumentRequest
    ) {
        String contentType;
        UploadKind kind;
        if (isJpeg(header)) {
            contentType = "image/jpeg";
            kind = UploadKind.PHOTO;
        } else if (isPng(header)) {
            contentType = "image/png";
            kind = UploadKind.PHOTO;
        } else if (isIsoBaseMediaBrand(header, HEIC_BRANDS)) {
            contentType = "image/heic";
            kind = UploadKind.PHOTO;
        } else if (isIsoBaseMediaBrand(header, HEIF_BRANDS)) {
            contentType = "image/heif";
            kind = UploadKind.PHOTO;
        } else if (isPdf(header) && !generalDocumentRequest) {
            contentType = "application/pdf";
            kind = UploadKind.PDF;
        } else if (generalDocumentRequest) {
            contentType = "application/octet-stream";
            kind = UploadKind.DOCUMENT;
        } else {
            throw new BusinessException(
                "FIELD_UPLOAD_TYPE_NOT_ALLOWED",
                "仅支持现场照片和 PDF",
                HttpStatus.BAD_REQUEST
            );
        }
        String safeName = safeFileName(originalName);
        if (kind != UploadKind.DOCUMENT) {
            requireMatchingExtension(safeName, contentType);
        }
        if (kind == UploadKind.PHOTO) {
            requireWithinLimit(
                sizeBytes, PHOTO_MAX_BYTES, "FIELD_UPLOAD_PHOTO_TOO_LARGE", "单张照片不能超过 30MB");
        } else if (kind == UploadKind.PDF) {
            requireWithinLimit(sizeBytes, PDF_MAX_BYTES, "FIELD_UPLOAD_PDF_TOO_LARGE", "PDF 不能超过 100MB");
        } else {
            requireWithinLimit(
                sizeBytes,
                DOCUMENT_MAX_BYTES,
                "FIELD_UPLOAD_DOCUMENT_TOO_LARGE",
                "单个微信文件不能超过 100MB"
            );
        }
        return new ValidatedUpload(
            safeName,
            contentType,
            kind,
            sizeBytes,
            normalizedNote(note)
        );
    }

    public ValidatedUpload withDetectedDocumentType(
        ValidatedUpload upload,
        String detectedContentType
    ) {
        if (upload == null || upload.kind() != UploadKind.DOCUMENT
            || detectedContentType == null || detectedContentType.isBlank()) {
            throw new BusinessException(
                "FIELD_UPLOAD_DOCUMENT_TYPE_INVALID",
                "微信文件内容类型识别失败",
                HttpStatus.UNPROCESSABLE_ENTITY
            );
        }
        return new ValidatedUpload(
            upload.safeFileName(),
            detectedContentType,
            upload.kind(),
            upload.sizeBytes(),
            upload.note()
        );
    }

    public String validateIdempotencyKey(String value) {
        String normalized = value == null ? "" : value.trim();
        if (!IDEMPOTENCY_KEY.matcher(normalized).matches()) {
            throw new BusinessException(
                "FIELD_UPLOAD_IDEMPOTENCY_KEY_INVALID",
                "上传幂等键无效",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    public String collisionSafeName(String originalName, String idempotencyKey) {
        String safeName = safeFileName(originalName);
        int dot = safeName.lastIndexOf('.');
        String base = dot > 0 ? safeName.substring(0, dot) : safeName;
        String extension = dot > 0 ? safeName.substring(dot) : "";
        String suffix = shortSha256(validateIdempotencyKey(idempotencyKey));
        int extensionLength = codePointLength(extension);
        int suffixLength = codePointLength(suffix);
        int maxBaseLength = Math.max(1, 255 - extensionLength - suffixLength - 1);
        base = prefixByCodePoints(base, maxBaseLength);
        return base + "_" + suffix + extension;
    }

    private boolean isJpeg(byte[] header) {
        return header != null
            && header.length >= 3
            && (header[0] & 0xff) == 0xff
            && (header[1] & 0xff) == 0xd8
            && (header[2] & 0xff) == 0xff;
    }

    private boolean isPng(byte[] header) {
        byte[] signature = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};
        if (header == null || header.length < signature.length) {
            return false;
        }
        for (int index = 0; index < signature.length; index++) {
            if (header[index] != signature[index]) {
                return false;
            }
        }
        return true;
    }

    private boolean isIsoBaseMediaBrand(byte[] header, Set<String> acceptedBrands) {
        if (header == null || header.length < 12
            || header[4] != 'f' || header[5] != 't' || header[6] != 'y' || header[7] != 'p') {
            return false;
        }
        String brand = new String(header, 8, 4, StandardCharsets.US_ASCII).toLowerCase(Locale.ROOT);
        return acceptedBrands.contains(brand);
    }

    private boolean isPdf(byte[] header) {
        return header != null
            && header.length >= 5
            && header[0] == '%'
            && header[1] == 'P'
            && header[2] == 'D'
            && header[3] == 'F'
            && header[4] == '-';
    }

    private void requireMatchingExtension(String fileName, String contentType) {
        String normalized = fileName.toLowerCase(Locale.ROOT);
        boolean matches = switch (contentType) {
            case "image/jpeg" -> normalized.endsWith(".jpg") || normalized.endsWith(".jpeg");
            case "image/png" -> normalized.endsWith(".png");
            case "image/heic" -> normalized.endsWith(".heic");
            case "image/heif" -> normalized.endsWith(".heif");
            case "application/pdf" -> normalized.endsWith(".pdf");
            default -> false;
        };
        if (!matches) {
            throw new BusinessException(
                "FIELD_UPLOAD_EXTENSION_MISMATCH",
                "文件扩展名与实际内容类型不一致",
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private void requireWithinLimit(long sizeBytes, long limit, String code, String message) {
        if (sizeBytes <= 0) {
            throw new BusinessException("FIELD_UPLOAD_EMPTY", "上传文件不能为空", HttpStatus.BAD_REQUEST);
        }
        if (sizeBytes > limit) {
            throw new BusinessException(code, message, HttpStatus.PAYLOAD_TOO_LARGE);
        }
    }

    private String safeFileName(String value) {
        String normalized = value == null ? "" : value.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String basename = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        basename = basename.replaceAll("[\\p{Cntrl}]", "").trim();
        String nonBlank = basename.isBlank() || ".".equals(basename.toLowerCase(Locale.ROOT))
            ? "upload.jpg"
            : basename;
        return truncatePreservingExtension(nonBlank, 255);
    }

    private String normalizedNote(String note) {
        String normalized = note == null || note.isBlank() ? null : note.trim();
        if (normalized != null && normalized.codePointCount(0, normalized.length()) > 500) {
            throw new BusinessException(
                "FIELD_UPLOAD_NOTE_TOO_LONG",
                "上传说明不能超过 500 个字符",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    private String shortSha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 10);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private String truncatePreservingExtension(String fileName, int maximumCodePoints) {
        if (codePointLength(fileName) <= maximumCodePoints) {
            return fileName;
        }
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String extension = dot > 0 ? fileName.substring(dot) : "";
        int extensionLength = codePointLength(extension);
        if (extensionLength >= maximumCodePoints) {
            return prefixByCodePoints(fileName, maximumCodePoints);
        }
        return prefixByCodePoints(base, maximumCodePoints - extensionLength) + extension;
    }

    private String prefixByCodePoints(String value, int maximumCodePoints) {
        int codePoints = codePointLength(value);
        if (codePoints <= maximumCodePoints) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maximumCodePoints));
    }

    private int codePointLength(String value) {
        return value.codePointCount(0, value.length());
    }

    public enum UploadKind {
        PHOTO,
        PDF,
        DOCUMENT
    }

    public record ValidatedUpload(
        String safeFileName,
        String contentType,
        UploadKind kind,
        long sizeBytes,
        String note
    ) {
    }
}
