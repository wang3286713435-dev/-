package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.ScanResult;
import java.io.IOException;
import java.io.InputStream;

public interface ResumableUploadContentSafetyScanner {

    ScanResult scan(InputStream input, String fileName, String contentType, long sizeBytes) throws IOException;
}
