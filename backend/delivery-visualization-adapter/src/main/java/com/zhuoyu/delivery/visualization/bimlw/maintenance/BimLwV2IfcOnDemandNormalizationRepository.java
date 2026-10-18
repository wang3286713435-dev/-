package com.zhuoyu.delivery.visualization.bimlw.maintenance;

/** Atomically normalizes the exact, uniquely-bound legacy IFC source metadata. */
public interface BimLwV2IfcOnDemandNormalizationRepository {

    void normalize(Command command);

    record Command(
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long revisionObjectId,
        long objectVersionId,
        String checksum,
        long sizeBytes
    ) {
        public Command {
            if (projectId <= 0L || modelId <= 0L || fileId <= 0L || revisionId <= 0L
                || revisionObjectId <= 0L || objectVersionId <= 0L || sizeBytes <= 0L
                || checksum == null || !checksum.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("exact IFC source identity is invalid");
            }
        }
    }
}
