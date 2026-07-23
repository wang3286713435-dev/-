package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;

public interface UnifiedFileQueryGateway {

    UnifiedFileDtos.BrowserPage root(Long projectId, int limit, String cursor);

    UnifiedFileDtos.BrowserPage entries(
        Long projectId,
        String directoryId,
        int limit,
        String cursor
    );

    UnifiedFileDtos.BrowserPage search(
        Long projectId,
        String query,
        FileSearchScope scope,
        String directoryId,
        int limit,
        String cursor
    );

    UnifiedFileDtos.FileDetail detail(Long projectId, String fileId);
}
