package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.Decision;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.ScanResult;
import com.zhuoyu.delivery.datasteward.fieldupload.IfcStepHeader;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.SequenceInputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.http.HttpStatus;

final class PinnedResumableIfcScan {
    private PinnedResumableIfcScan() {}

    static ScanResult scan(StorageService storage, ResumableUploadContentSafetyScanner scanner,
        StorageService.ObjectWriteResult object, String name) throws IOException {
        try (var source = storage.openPinnedResumableUploadObject(object)) {
            byte[] prefix = source.readNBytes(IfcStepHeader.LIMIT_BYTES);
            if (!IfcStepHeader.matches(prefix)) {
                throw new BusinessException("UPLOAD_MODEL_CONTENT_MISMATCH", "模型扩展名与实际内容不符",
                    HttpStatus.UNPROCESSABLE_ENTITY);
            }
            // ClamAV and the SHA-256 witness consume the same original stream, including the prefix.
            MessageDigest digest = sha256();
            try (var input = new DigestInputStream(new SequenceInputStream(new ByteArrayInputStream(prefix), source), digest)) {
                ScanResult result = scanner.scan(input, name, "application/ifc", object.sizeBytes());
                if (result.decision() == Decision.SAFE && (input.read() != -1
                    || !HexFormat.of().formatHex(digest.digest()).equalsIgnoreCase(object.checksum()))) {
                    throw new BusinessException("UPLOAD_FINAL_CHECKSUM_MISMATCH", "已扫描对象与上传校验值不一致",
                        HttpStatus.PRECONDITION_FAILED);
                }
                return result;
            }
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
