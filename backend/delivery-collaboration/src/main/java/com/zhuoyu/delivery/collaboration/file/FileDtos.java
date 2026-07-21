package com.zhuoyu.delivery.collaboration.file;

public final class FileDtos {

    private FileDtos() {
    }

    public record CollaborationFileSummary(
        Long fileId,
        String originalName,
        String fileKind,
        String mimeType,
        long sizeBytes,
        Long currentRevisionId
    ) {
    }
}
