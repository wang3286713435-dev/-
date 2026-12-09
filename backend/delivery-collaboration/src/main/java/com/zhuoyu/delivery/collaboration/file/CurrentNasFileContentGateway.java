package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.datasteward.officepreview.OfficePreviewException;
import com.zhuoyu.delivery.shared.contract.nas.CurrentNasFileReadPort;
import java.io.IOException;
import java.io.InputStream;

public interface CurrentNasFileContentGateway {

    long resolveRegisteredNasFile(Long projectId, String fileId);

    CurrentNasFileReadPort.Prepared prepare(Long projectId, long internalFileId, Runnable authorize)
        throws IOException;

    CurrentNasFileReadPort.Prepared prepareDownload(Long projectId, long internalFileId, Runnable authorize)
        throws IOException;

    String extension(String fileName);

    boolean supportsOfficePreview(String fileName);

    byte[] renderOfficeSnapshot(
        String extension,
        String sha256,
        long sizeBytes,
        InputStream content,
        Runnable periodicCheck
    ) throws IOException, OfficePreviewException;
}
