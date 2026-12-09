package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.shared.contract.file.UnifiedFileCommandDtos.UploadPart;
import java.io.InputStream;
import java.time.Instant;

public interface OfficeUploadGateway {

    Grant issue(long project, String sessionId);

    UploadPart store(
        String grant,
        long project,
        String sessionId,
        int ordinal,
        int number,
        String checksum,
        String contentType,
        long length,
        InputStream bytes
    );

    record Grant(String grant, Instant expiresAt) {
        @Override
        public String toString() {
            return "OfficeUploadGrant[expiresAt=" + expiresAt + "]";
        }
    }
}
