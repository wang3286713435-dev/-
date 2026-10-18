package com.zhuoyu.delivery.collaboration.modelupload.application;

import com.zhuoyu.delivery.collaboration.modelupload.domain.ModelUploadSession;
import java.util.Optional;

public interface ModelUploadFinalizationGateway {

    /**
     * Atomically creates a new logical model, file and V1 from the staged object. The adapter must
     * lock and revalidate the workspace, membership/auth version, required BIM permission, upload
     * session, project/node and staged object in the same transaction that creates the version.
     * It must remain idempotent by {@link ModelUploadSession#id()}, persist FINALIZED and the full
     * result binding, and return that original binding on retry. A model with the same name must
     * never be reused.
     */
    FinalizedUpload finalizeNewModel(ModelUploadSession session);

    /**
     * Atomically appends a revision to the exact frozen project/model/file/node target. The
     * adapter must use the same transactional authorization and locking rules as new-model
     * finalization, remain idempotent by {@link ModelUploadSession#id()}, and atomically persist
     * the revision, object binding, audit event, FINALIZED status and the full result binding.
     */
    FinalizedUpload finalizeVersion(
        ModelUploadSession session,
        ModelUploadTargetGateway.ExistingModelTarget target
    );

    /**
     * Resolves the frozen result strictly by source upload session and revalidates its
     * project/file/revision/object binding. Implementations must not trust caller-supplied bare
     * model or revision identifiers.
     */
    Optional<FinalizedUpload> findFinalized(ModelUploadSession session);

    record FinalizedUpload(
        Long resourceProjectId,
        Long fileId,
        Long modelId,
        Long revisionId,
        Integer revisionNumber,
        String sourceUploadSessionId
    ) {
    }
}
