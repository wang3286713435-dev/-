package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.ScanResult;
import java.io.IOException;
import java.io.InputStream;

public interface ResumableUploadContentSafetyScanner {

    default boolean isScanBypassed() {
        return false;
    }

    ScanResult scan(InputStream input, String fileName, String contentType, long sizeBytes) throws IOException;
}
