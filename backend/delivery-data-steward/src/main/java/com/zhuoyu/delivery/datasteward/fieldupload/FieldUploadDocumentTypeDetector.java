package com.zhuoyu.delivery.datasteward.fieldupload;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public final class FieldUploadDocumentTypeDetector {

    private static final int PREFIX_BYTES = 8 * 1024;
    private static final int ZIP_ENTRY_LIMIT = 10_000;
    private static final long ZIP_EXPANDED_LIMIT = 512L * 1024 * 1024;
    private static final byte[] COMPOUND_SIGNATURE = new byte[]{
        (byte) 0xd0, (byte) 0xcf, 0x11, (byte) 0xe0,
        (byte) 0xa1, (byte) 0xb1, 0x1a, (byte) 0xe1
    };

    public DetectedDocument detect(InputStream input, String safeName, long sizeBytes)
        throws IOException {
        if (input == null || sizeBytes <= 0) {
            throw invalid("FIELD_UPLOAD_EMPTY", "上传文件不能为空");
        }
        String extension = extension(safeName);
        BufferedInputStream buffered = new BufferedInputStream(input);
        buffered.mark(PREFIX_BYTES + 1);
        byte[] prefix = buffered.readNBytes(PREFIX_BYTES);
        buffered.reset();

        String contentType;
        if (startsWith(prefix, new byte[]{'P', 'K', 3, 4})) {
            contentType = detectZip(buffered);
        } else if (startsWith(prefix, "%PDF-".getBytes(StandardCharsets.US_ASCII))) {
            contentType = "application/pdf";
        } else if (startsWith(prefix, "ISO-10303-21;".getBytes(StandardCharsets.US_ASCII))) {
            contentType = "application/ifc";
        } else if (startsWith(prefix, COMPOUND_SIGNATURE)) {
            contentType = compoundContentType(extension);
        } else if (startsWith(prefix, new byte[]{'M', 'Z'})) {
            contentType = "application/vnd.microsoft.portable-executable";
        } else if (startsWith(prefix, new byte[]{'7', 'z', (byte) 0xbc, (byte) 0xaf, 0x27, 0x1c})) {
            contentType = "application/x-7z-compressed";
        } else if (startsWith(prefix, new byte[]{'R', 'a', 'r', '!', 0x1a, 0x07})) {
            contentType = "application/vnd.rar";
        } else if (startsWith(prefix, "AC10".getBytes(StandardCharsets.US_ASCII))) {
            contentType = "image/vnd.dwg";
        } else if (looksLikeText(prefix)) {
            contentType = "text/plain";
        } else {
            contentType = "application/octet-stream";
        }
        requireCompatibleExtension(extension, contentType);
        return new DetectedDocument(contentType);
    }

    private String detectZip(InputStream input) throws IOException {
        Set<String> entries = new HashSet<>();
        int entryCount = 0;
        long expandedBytes = 0;
        byte[] buffer = new byte[8 * 1024];
        try (ZipInputStream zip = new ZipInputStream(input)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > ZIP_ENTRY_LIMIT || unsafeZipName(entry.getName())) {
                    throw invalid(
                        "FIELD_UPLOAD_ARCHIVE_UNSAFE",
                        "压缩包结构不安全，上传已拒绝"
                    );
                }
                entries.add(entry.getName().replace('\\', '/').toLowerCase(Locale.ROOT));
                int read;
                while ((read = zip.read(buffer)) != -1) {
                    expandedBytes += read;
                    if (expandedBytes > ZIP_EXPANDED_LIMIT) {
                        throw invalid(
                            "FIELD_UPLOAD_ARCHIVE_LIMIT_EXCEEDED",
                            "压缩包展开内容超过安全限制"
                        );
                    }
                }
                zip.closeEntry();
            }
        }
        boolean contentTypes = entries.contains("[content_types].xml");
        if (contentTypes && entries.contains("word/document.xml")) {
            return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        }
        if (contentTypes && entries.contains("xl/workbook.xml")) {
            return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        }
        if (contentTypes && entries.contains("ppt/presentation.xml")) {
            return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        }
        if (entries.contains("androidmanifest.xml") && entries.contains("classes.dex")) {
            return "application/vnd.android.package-archive";
        }
        return "application/zip";
    }

    private String compoundContentType(String extension) {
        return switch (extension) {
            case "doc" -> "application/msword";
            case "xls" -> "application/vnd.ms-excel";
            case "ppt" -> "application/vnd.ms-powerpoint";
            case "rvt" -> "application/vnd.autodesk.revit";
            default -> "application/x-ole-storage";
        };
    }

    private void requireCompatibleExtension(String extension, String contentType) {
        Set<String> accepted = switch (contentType) {
            case "application/pdf" -> Set.of("pdf");
            case "application/ifc" -> Set.of("ifc");
            case "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> Set.of("docx");
            case "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> Set.of("xlsx");
            case "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> Set.of("pptx");
            case "application/msword" -> Set.of("doc");
            case "application/vnd.ms-excel" -> Set.of("xls");
            case "application/vnd.ms-powerpoint" -> Set.of("ppt");
            case "application/vnd.autodesk.revit" -> Set.of("rvt");
            case "application/vnd.microsoft.portable-executable" -> Set.of("exe", "dll", "msi");
            case "application/vnd.android.package-archive" -> Set.of("apk");
            case "application/zip" -> Set.of("zip");
            case "application/x-7z-compressed" -> Set.of("7z");
            case "application/vnd.rar" -> Set.of("rar");
            case "image/vnd.dwg" -> Set.of("dwg");
            case "text/plain" -> Set.of("txt", "csv", "log", "md", "bat", "cmd", "sh", "dxf");
            default -> Set.of();
        };
        if (!accepted.isEmpty() && !accepted.contains(extension)) {
            throw mismatch();
        }
        if ("application/octet-stream".equals(contentType)
            && Set.of("pdf", "ifc", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
                "zip", "rar", "7z", "apk", "exe", "dll", "msi", "rvt", "dwg")
                .contains(extension)) {
            throw mismatch();
        }
    }

    private boolean unsafeZipName(String value) {
        if (value == null || value.isBlank()) {
            return true;
        }
        String normalized = value.replace('\\', '/');
        return normalized.startsWith("/") || normalized.contains("../")
            || normalized.codePoints().anyMatch(Character::isISOControl);
    }

    private boolean looksLikeText(byte[] bytes) {
        if (bytes.length == 0) {
            return false;
        }
        int printable = 0;
        for (byte value : bytes) {
            int unsigned = Byte.toUnsignedInt(value);
            if (unsigned == 0) {
                return false;
            }
            if (unsigned == '\n' || unsigned == '\r' || unsigned == '\t'
                || unsigned >= 0x20) {
                printable++;
            }
        }
        return printable * 100 / bytes.length >= 90;
    }

    private String extension(String value) {
        String normalized = value == null ? "" : value.toLowerCase(Locale.ROOT);
        int dot = normalized.lastIndexOf('.');
        return dot >= 0 && dot + 1 < normalized.length()
            ? normalized.substring(dot + 1)
            : "";
    }

    private boolean startsWith(byte[] source, byte[] expected) {
        if (source.length < expected.length) {
            return false;
        }
        for (int index = 0; index < expected.length; index++) {
            if (source[index] != expected[index]) {
                return false;
            }
        }
        return true;
    }

    private BusinessException mismatch() {
        return invalid("FIELD_UPLOAD_EXTENSION_MISMATCH", "文件扩展名与实际内容类型不一致");
    }

    private BusinessException invalid(String code, String message) {
        return new BusinessException(code, message, HttpStatus.UNPROCESSABLE_ENTITY);
    }

    public record DetectedDocument(String contentType) {
    }
}
