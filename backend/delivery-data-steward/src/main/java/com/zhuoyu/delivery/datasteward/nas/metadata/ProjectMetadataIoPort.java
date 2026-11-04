package com.zhuoyu.delivery.datasteward.nas.metadata;

import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot;

/** Private, admitted-root-only boundary. Implementations must never overwrite existing bytes. */
public interface ProjectMetadataIoPort {
    enum Operation { READ, CREATE_OR_VERIFY }
    enum Status { READ, CREATED, ALREADY_PRESENT }
    record Result(Status status, byte[] content, String sha256, long sizeBytes, String fileIdentity) {
        public Result { content = content.clone(); }
        @Override public byte[] content() { return content.clone(); }
        @Override public String toString() { return "MetadataIoResult[status=" + status + ", sizeBytes=" + sizeBytes + "]"; }
    }
    Result execute(AdmittedRoot root, Operation operation, long projectId, byte[] content, String operationId)
        throws MetadataFailure;
}
