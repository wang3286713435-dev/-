package com.zhuoyu.delivery.datasteward.fieldupload;

import java.io.IOException;
import java.io.InputStream;

public interface FieldContentSafetyScanner {

    ScanResult scan(InputStream input, String fileName, String contentType, Long sizeBytes) throws IOException;

    enum Decision {
        SAFE,
        REJECTED,
        UNAVAILABLE
    }

    record ScanResult(Decision decision, String code, String message) {

        public static ScanResult safe() {
            return new ScanResult(Decision.SAFE, null, "文件内容检查通过");
        }

        public static ScanResult rejected(String code, String message) {
            return new ScanResult(Decision.REJECTED, code, message);
        }

        public static ScanResult unavailable(String message) {
            return new ScanResult(
                Decision.UNAVAILABLE,
                "FIELD_UPLOAD_SCANNER_UNAVAILABLE",
                message
            );
        }
    }
}
