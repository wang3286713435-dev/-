package com.zhuoyu.delivery.datasteward.fieldupload;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

public final class StreamingSignatureSafetyScanner implements FieldContentSafetyScanner {

    private static final int BUFFER_SIZE = 8 * 1024;
    private static final int RETAINED_TAIL_BYTES = 2 * 1024;
    private static final byte[] EICAR = (
        "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*"
    ).getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PDF_END_MARKER = "%%EOF".getBytes(StandardCharsets.US_ASCII);
    private static final List<byte[]> ACTIVE_PDF_MARKERS = List.of(
        "/JAVASCRIPT".getBytes(StandardCharsets.US_ASCII),
        "/JS".getBytes(StandardCharsets.US_ASCII),
        "/LAUNCH".getBytes(StandardCharsets.US_ASCII),
        "/EMBEDDEDFILE".getBytes(StandardCharsets.US_ASCII)
    );

    @Override
    public ScanResult scan(InputStream input, String fileName, String contentType, Long sizeBytes)
        throws IOException {
        boolean pdf = "application/pdf".equalsIgnoreCase(contentType)
            || (fileName != null && fileName.toLowerCase(Locale.ROOT).endsWith(".pdf"));
        byte[] buffer = new byte[BUFFER_SIZE];
        byte[] tail = new byte[0];
        long actualSize = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            actualSize += read;
            byte[] window = scanWindow(tail, buffer, read);
            if (contains(window, EICAR)) {
                return ScanResult.rejected(
                    "FIELD_UPLOAD_MALWARE_DETECTED",
                    "文件未通过安全检查"
                );
            }
            if (pdf) {
                byte[] uppercaseWindow = upperAscii(window);
                for (byte[] marker : ACTIVE_PDF_MARKERS) {
                    if (contains(uppercaseWindow, marker)) {
                        return ScanResult.rejected(
                            "FIELD_UPLOAD_ACTIVE_PDF_REJECTED",
                            "PDF 包含脚本、启动动作或嵌入文件，V1 不允许上传"
                        );
                    }
                }
            }
            tail = retainedTail(window);
        }
        if (sizeBytes == null || actualSize != sizeBytes) {
            return ScanResult.rejected(
                "FIELD_UPLOAD_SIZE_MISMATCH",
                "上传正文大小与声明值不一致"
            );
        }
        if (pdf && !contains(tail, PDF_END_MARKER)) {
            return ScanResult.rejected(
                "FIELD_UPLOAD_FILE_STRUCTURE_INVALID",
                "PDF 文件结构不完整，上传已拒绝"
            );
        }
        return ScanResult.safe();
    }

    private byte[] scanWindow(byte[] tail, byte[] next, int nextLength) {
        byte[] result = new byte[tail.length + nextLength];
        System.arraycopy(tail, 0, result, 0, tail.length);
        System.arraycopy(next, 0, result, tail.length, nextLength);
        return result;
    }

    private byte[] retainedTail(byte[] source) {
        int length = Math.min(RETAINED_TAIL_BYTES, source.length);
        byte[] result = new byte[length];
        System.arraycopy(source, source.length - length, result, 0, length);
        return result;
    }

    private boolean contains(byte[] source, byte[] pattern) {
        if (source.length < pattern.length) {
            return false;
        }
        outer:
        for (int index = 0; index <= source.length - pattern.length; index++) {
            for (int offset = 0; offset < pattern.length; offset++) {
                if (source[index + offset] != pattern[offset]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private byte[] upperAscii(byte[] source) {
        byte[] result = source.clone();
        for (int index = 0; index < result.length; index++) {
            if (result[index] >= 'a' && result[index] <= 'z') {
                result[index] = (byte) (result[index] - ('a' - 'A'));
            }
        }
        return result;
    }
}
