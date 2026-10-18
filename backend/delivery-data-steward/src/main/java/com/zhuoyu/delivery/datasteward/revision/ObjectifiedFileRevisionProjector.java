package com.zhuoyu.delivery.datasteward.revision;

import java.time.Instant;
import org.springframework.stereotype.Service;

@Service
public class ObjectifiedFileRevisionProjector {

    private final FileRevisionApplicationService revisions;

    public ObjectifiedFileRevisionProjector(FileRevisionApplicationService revisions) {
        this.revisions = revisions;
    }

    public FileRevisionRepository.RevisionRecord project(ObjectifiedFile file) {
        return revisions.finalizeObjectifiedRevision(toFinalizeCommand(file));
    }

    static FileRevisionApplicationService.FinalizeRevisionCommand toFinalizeCommand(
        ObjectifiedFile file
    ) {
        return new FileRevisionApplicationService.FinalizeRevisionCommand(
            file.projectId(),
            file.fileId(),
            file.objectVersionId(),
            "OBJECTIFIED:PROVEN-V1:" + file.fileId() + ":" + file.objectVersionId(),
            file.originalName(),
            file.contentType(),
            file.sizeBytes(),
            file.checksum(),
            "对象化唯一可证明版本接入",
            "READY",
            file.operatorId(),
            file.verifiedAt()
        );
    }

    public record ObjectifiedFile(
        Long projectId,
        Long fileId,
        Long objectVersionId,
        String originalName,
        String contentType,
        long sizeBytes,
        String checksum,
        Long operatorId,
        Instant verifiedAt
    ) {
    }
}
