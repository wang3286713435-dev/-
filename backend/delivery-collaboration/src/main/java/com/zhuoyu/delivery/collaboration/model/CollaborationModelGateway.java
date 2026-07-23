package com.zhuoyu.delivery.collaboration.model;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Main-owned authoritative model port. Implementations must resolve every
 * returned identity from the shared model and revision ledgers. Mutation
 * methods must recheck the complete project/file/model/revision identity in
 * their own transaction and write the matching project audit record.
 *
 * <p>Main integration must additionally make model download access sessions
 * retain both {@code BIM:DOWNLOAD} and {@code FILE:DOWNLOAD}, and recheck both
 * permissions on every open and Range request. Checking BIM only when the
 * handle is issued is insufficient after a role change. Main must also map an
 * uploader to an authorized display name before the shared response contract
 * grows an {@code uploadedByName} field; raw account data must not be exposed.</p>
 */
public interface CollaborationModelGateway {

    List<ModelRecord> findModels(Long projectId);

    Optional<ModelRecord> findModel(Long projectId, Long modelId);

    List<RevisionRecord> findRevisions(Long projectId, Long modelId);

    Optional<RevisionRecord> findRevision(Long projectId, Long modelId, Long revisionId);

    void addRevisionNote(Long userId, Long projectId, Long modelId, Long revisionId, String content);

    RevisionRecord retryProcessing(Long userId, Long projectId, Long modelId, Long revisionId);

    /** Returns the READY viewer job bound to this exact immutable revision. */
    ReadyViewerRecord requireReadyViewer(Long projectId, Long modelId, Long revisionId);

    /** Atomically validates an active same-project node and changes the binding. */
    ModelRecord moveEngineeringNode(
        Long userId,
        Long projectId,
        Long modelId,
        Long sectionNodeId,
        String reason
    );

    ModelRecord archive(Long userId, Long projectId, Long modelId);

    ModelRecord restore(Long userId, Long projectId, Long modelId);

    record RevisionIdentity(
        Long resourceProjectId,
        Long fileId,
        Long modelId,
        Long revisionId
    ) {
    }

    record ModelRecord(
        Long resourceProjectId,
        Long fileId,
        Long modelId,
        String modelName,
        Long sectionNodeId,
        RevisionIdentity currentReadyRevision,
        RevisionIdentity latestUploadedRevision,
        boolean archived
    ) {
    }

    record RevisionRecord(
        Long resourceProjectId,
        Long fileId,
        Long modelId,
        Long revisionId,
        int revisionNo,
        String versionLabel,
        String originalName,
        long sizeBytes,
        String remark,
        String status,
        String failureCode,
        String failureMessage,
        Long uploadedBy,
        String uploadedByName,
        Instant uploadedAt,
        Instant processedAt
    ) {
    }

    record ReadyViewerRecord(
        Long resourceProjectId,
        Long fileId,
        Long modelId,
        Long revisionId,
        Long viewerTaskId
    ) {
    }
}
