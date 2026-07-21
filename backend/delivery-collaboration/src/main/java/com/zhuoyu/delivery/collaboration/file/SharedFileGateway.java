package com.zhuoyu.delivery.collaboration.file;

import java.util.List;

public interface SharedFileGateway {

    List<FileResource> findByProjectId(Long projectId);

    record FileResource(
        Long resourceProjectId,
        Long fileId,
        String originalName,
        String fileKind,
        String mimeType,
        long sizeBytes,
        Long currentRevisionId
    ) {
    }
}
