package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.file.CurrentNasFileContentGateway;
import com.zhuoyu.delivery.datasteward.officepreview.OfficePreviewException;
import com.zhuoyu.delivery.datasteward.officepreview.OfficePreviewService;
import com.zhuoyu.delivery.shared.contract.nas.CurrentNasFileReadPort;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class DataHubCurrentNasFileContentGatewayAdapter implements CurrentNasFileContentGateway {

    private final DataHubUnifiedFileAccessTargetGatewayAdapter targets;
    private final CurrentNasFileReadPort reader;
    private final ObjectProvider<OfficePreviewService> office;

    public DataHubCurrentNasFileContentGatewayAdapter(
        DataHubUnifiedFileAccessTargetGatewayAdapter targets,
        CurrentNasFileReadPort reader,
        ObjectProvider<OfficePreviewService> office
    ) {
        this.targets = targets;
        this.reader = reader;
        this.office = office;
    }

    @Override
    public long resolveRegisteredNasFile(Long projectId, String fileId) {
        return targets.resolveRegisteredNasFile(projectId, fileId);
    }

    @Override
    public CurrentNasFileReadPort.Prepared prepare(
        Long projectId,
        long internalFileId,
        Runnable authorize
    ) throws IOException {
        return reader.prepare(projectId, internalFileId, authorize);
    }

    @Override
    public CurrentNasFileReadPort.Prepared prepareDownload(
        Long projectId,
        long internalFileId,
        Runnable authorize
    ) throws IOException {
        return reader.prepareDownload(projectId, internalFileId, authorize);
    }

    @Override
    public String extension(String fileName) {
        return UnifiedFileDeliveryAvailabilityPolicy.extension(fileName);
    }

    @Override
    public boolean supportsOfficePreview(String fileName) {
        return OfficePreviewService.supports(fileName);
    }

    @Override
    public byte[] renderOfficeSnapshot(
        String extension,
        String sha256,
        long sizeBytes,
        InputStream content,
        Runnable periodicCheck
    ) throws IOException, OfficePreviewException {
        var converter = office.getIfAvailable();
        if (converter == null) {
            throw new BusinessException(
                "OFFICE_PREVIEW_UNAVAILABLE",
                "Office 预览暂不可用，可下载原文件。",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
        return converter.renderReadOnlySnapshot(extension, sha256, sizeBytes, content, periodicCheck).bytes();
    }
}
