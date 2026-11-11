package com.zhuoyu.delivery.visualization.bimlw.transfer.persistence;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerAttemptContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerAttemptAccessPort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerOpaqueTokenDeriver;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/**
 * Revalidates every remote request against the current V67+ attempt, model,
 * file and exact MinIO object ledgers. Raw storage coordinates never leave
 * this adapter.
 */
public final class JdbcBimWorkerAttemptAccessAdapter
    implements BimWorkerAttemptAccessPort {

    private final NamedParameterJdbcTemplate jdbc;
    private final BimWorkerOpaqueTokenDeriver tokens;
    private final BimLwV2TemporaryPreviewPolicy temporaryPreview;

    public JdbcBimWorkerAttemptAccessAdapter(
        NamedParameterJdbcTemplate jdbc,
        BimWorkerOpaqueTokenDeriver tokens
    ) {
        this(jdbc, tokens, null);
    }

    public JdbcBimWorkerAttemptAccessAdapter(NamedParameterJdbcTemplate jdbc,
        BimWorkerOpaqueTokenDeriver tokens, BimLwV2TemporaryPreviewPolicy temporaryPreview) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.tokens = Objects.requireNonNull(tokens, "tokens");
        this.temporaryPreview = temporaryPreview;
    }

    @Override
    public boolean requiresAuthenticatedClaimContext(long projectId) {
        return isTemporaryProject(projectId);
    }

    private boolean isTemporaryProject(long projectId) {
        return temporaryPreview != null ? temporaryPreview.isTemporaryProject(projectId)
            : !jdbc.queryForList("SELECT id FROM core_projects WHERE id=:projectId AND asset_source='TEMPORARY'",
                Map.of("projectId", projectId), Long.class).isEmpty();
    }

    @Override
    public void lockTemporaryClaimScope(String authenticatedNodeHandle) {
        if (temporaryPreview != null) temporaryPreview.lockClaimScope(authenticatedNodeHandle);
    }

    @Override
    public void lockTemporaryWriteScope(String authenticatedNodeHandle, String attemptHandle) {
        var parameters = new org.springframework.jdbc.core.namedparam.MapSqlParameterSource("nodeHandle", authenticatedNodeHandle)
            .addValue("attemptHandle", attemptHandle);
        String sql = """
            SELECT job.id AS job_id,binding.id AS binding_id,binding.row_version,
                   binding.attempt_id,binding.attempt_lease_epoch,binding.fencing_token_digest,
                   attempt.lease_epoch,attempt.fencing_token,attempt.lease_owner,attempt.lease_expires_at
            FROM visualization_bim_worker_attempt_bindings binding
            JOIN visualization_bim_lw_jobs job ON job.id=binding.job_id
            JOIN visualization_bim_lw_attempts attempt ON attempt.id=binding.attempt_id AND attempt.job_id=job.id
            JOIN visualization_bim_worker_nodes node ON node.id=binding.node_id
            JOIN core_projects project ON project.id=job.project_id
            WHERE binding.attempt_handle=:attemptHandle AND node.node_handle=:nodeHandle
              AND project.asset_source='TEMPORARY' AND job.status='RUNNING'
              AND binding.state='ACTIVE' AND binding.revoked_at IS NULL
            """;
        var before = jdbc.queryForList(sql, parameters);
        if (before.isEmpty()) return;
        if (before.size()!=1 || temporaryPreview == null
            || temporaryPreview.assessJob(((Number)before.getFirst().get("job_id")).longValue(), authenticatedNodeHandle, false, true)
                != BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED
            || !before.equals(jdbc.queryForList(sql + " FOR SHARE OF binding, job, attempt, node", parameters))) throw denied();
    }

    @Override
    public AuthorizedAttempt authorize(AuthorizationRequest request) {
        AuthorizationRequest safe = Objects.requireNonNull(
            request,
            "request"
        );
        List<AttemptRow> matches = jdbc.query(
            AUTHORIZATION_SQL,
            Map.of(
                "nodeHandle",
                safe.authenticatedNodeId(),
                "attemptHandle",
                safe.binding().attemptHandle(),
                "leaseEpoch",
                safe.binding().leaseEpoch(),
                "fencingTokenDigest",
                safe.binding().fencingTokenDigest()
            ),
            JdbcBimWorkerAttemptAccessAdapter::mapRow
        );
        if (matches.size() != 1) {
            throw denied();
        }
        AttemptRow row = matches.getFirst();
        if (!constantTimeEquals(
            row.credentialHash(),
            sha256(safe.attemptCredential())
        )) {
            throw denied();
        }
        BimWorkerProtocolV1.WorkerBinding binding =
            new BimWorkerProtocolV1.WorkerBinding(
                row.nodeHandle(),
                row.attemptHandle(),
                row.leaseEpoch(),
                row.fencingTokenDigest()
            );
        if (!binding.equals(safe.binding())) {
            throw denied();
        }
        if (isTemporaryProject(row.projectId()) && (temporaryPreview == null
            || temporaryPreview.assessRemoteJob(row.jobId(), safe.authenticatedNodeId())
                != BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED)) throw denied();
        String sourceBindingDigest = sha256(
            "BIM_WORKER_EXACT_SOURCE_V1\u0000"
                + row.jobKey()
                + "\u0000"
                + row.projectId()
                + "\u0000"
                + row.modelId()
                + "\u0000"
                + row.fileId()
                + "\u0000"
                + row.revisionId()
                + "\u0000"
                + row.sourceRevisionObjectId()
                + "\u0000"
                + row.sourceObjectVersionId()
                + "\u0000"
                + row.sourceStorageObjectId()
                + "\u0000"
                + row.sourcePhysicalObjectVersionId()
                + "\u0000"
                + row.sourceSizeBytes()
                + "\u0000"
                + row.sourceChecksum()
                + "\u0000"
                + row.sourceMimeType()
        );
        BimWorkerAttemptContracts.SourceFormat format = sourceFormat(
            row.sourceMimeType()
        );
        BimWorkerAttemptContracts.SourceDescriptor source =
            new BimWorkerAttemptContracts.SourceDescriptor(
                opaque("bimsource_", row.jobKey(), sourceBindingDigest),
                opaque("bimproject_", row.jobKey(), row.projectId()),
                tokens.derive(
                    "bimmodel_",
                    "logical-model-v1",
                    row.projectId() + "\u0000" + row.modelId()
                ),
                opaque("bimfile_", row.jobKey(), row.fileId()),
                opaque("bimrevision_", row.jobKey(), row.revisionId()),
                sourceBindingDigest,
                format,
                row.sourceSizeBytes(),
                row.sourceChecksum(),
                row.sourceMimeType()
            );
        return new AuthorizedAttempt(
            row.attemptId(),
            row.jobId(),
            row.projectId(),
            row.fencingToken(),
            row.leaseOwner(),
            binding,
            source,
            row.leaseExpiresAt()
        );
    }

    private static AttemptRow mapRow(ResultSet row, int ignored)
        throws SQLException {
        return new AttemptRow(
            row.getLong("attempt_id"),
            row.getLong("job_id"),
            row.getLong("project_id"),
            row.getLong("model_id"),
            row.getLong("file_id"),
            row.getLong("revision_id"),
            row.getLong("source_revision_object_id"),
            row.getLong("source_object_version_id"),
            row.getLong("source_storage_object_id"),
            row.getString("source_physical_object_version_id"),
            row.getString("job_key"),
            row.getString("node_handle"),
            row.getString("attempt_handle"),
            row.getString("credential_hash"),
            row.getLong("attempt_lease_epoch"),
            row.getString("fencing_token"),
            row.getString("fencing_token_digest"),
            row.getString("lease_owner"),
            row.getTimestamp("lease_expires_at").toInstant(),
            row.getLong("source_size_bytes"),
            row.getString("source_checksum"),
            row.getString("source_mime_type")
        );
    }

    private static BimWorkerAttemptContracts.SourceFormat sourceFormat(
        String contentType
    ) {
        return switch (contentType) {
            case "application/ifc", "application/x-step", "model/ifc" ->
                BimWorkerAttemptContracts.SourceFormat.IFC;
            case "application/vnd.autodesk.revit" ->
                BimWorkerAttemptContracts.SourceFormat.RVT;
            default -> throw denied();
        };
    }

    private static String opaque(String prefix, String seed, long identity) {
        return prefix + sha256(prefix + "\u0000" + seed + "\u0000" + identity);
    }

    private static String opaque(
        String prefix,
        String seed,
        String identity
    ) {
        return prefix + sha256(prefix + "\u0000" + seed + "\u0000" + identity);
    }

    private static boolean constantTimeEquals(String left, String right) {
        return left != null
            && right != null
            && MessageDigest.isEqual(
                left.getBytes(StandardCharsets.US_ASCII),
                right.getBytes(StandardCharsets.US_ASCII)
            );
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    value.getBytes(StandardCharsets.UTF_8)
                )
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static SecurityException denied() {
        return new SecurityException("attempt ownership is unavailable");
    }

    private record AttemptRow(
        long attemptId,
        long jobId,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        long sourceStorageObjectId,
        String sourcePhysicalObjectVersionId,
        String jobKey,
        String nodeHandle,
        String attemptHandle,
        String credentialHash,
        long leaseEpoch,
        String fencingToken,
        String fencingTokenDigest,
        String leaseOwner,
        Instant leaseExpiresAt,
        long sourceSizeBytes,
        String sourceChecksum,
        String sourceMimeType
    ) { }

    private static final String AUTHORIZATION_SQL = """
        SELECT attempt.id AS attempt_id,
               job.id AS job_id,
               job.project_id,
               job.model_id,
               job.file_id,
               job.revision_id,
               job.source_revision_object_id,
               job.source_object_version_id,
               job.source_storage_object_id,
               job.source_physical_object_version_id,
               job.job_key,
               node.node_handle,
               binding.attempt_handle,
               binding.credential_hash,
               binding.attempt_lease_epoch,
               attempt.fencing_token,
               binding.fencing_token_digest,
               binding.lease_owner,
               binding.lease_expires_at,
               job.source_size_bytes,
               LOWER(TRIM(job.source_checksum)) AS source_checksum,
               LOWER(TRIM(SUBSTRING_INDEX(COALESCE(
                   job.source_mime_type,
                   revision.mime_type,
                   source_version.content_type,
                   source_object.content_type,
                   ''
               ), ';', 1))) AS source_mime_type
        FROM visualization_bim_worker_attempt_bindings binding
        JOIN visualization_bim_worker_nodes node
          ON node.id = binding.node_id
        JOIN visualization_bim_lw_attempts attempt
          ON attempt.id = binding.attempt_id
         AND attempt.job_id = binding.job_id
        JOIN visualization_bim_lw_jobs job
          ON job.id = attempt.job_id
         AND job.project_id = binding.project_id
        JOIN core_projects project
          ON project.id = job.project_id
        JOIN data_model_integrations model
          ON model.project_id = job.project_id
         AND model.id = job.model_id
         AND model.model_file_id = job.file_id
        JOIN data_file_resources file
          ON file.project_id = job.project_id
         AND file.id = job.file_id
        JOIN data_file_revisions revision
          ON revision.project_id = job.project_id
         AND revision.file_id = job.file_id
         AND revision.id = job.revision_id
        JOIN data_file_revision_objects source_binding
          ON source_binding.project_id = job.project_id
         AND source_binding.file_id = job.file_id
         AND source_binding.revision_id = job.revision_id
         AND source_binding.id = job.source_revision_object_id
         AND source_binding.object_version_id = job.source_object_version_id
        JOIN data_file_object_versions source_version
          ON source_version.file_id = job.file_id
         AND source_version.id = job.source_object_version_id
        JOIN data_storage_objects source_object
          ON source_object.id = source_version.storage_object_id
         AND source_object.id = job.source_storage_object_id
         AND source_object.exact_source_pin =
             job.source_physical_object_version_id
        WHERE node.node_handle = :nodeHandle
          AND node.status IN ('ACTIVE', 'PAUSED')
          AND node.revoked_at IS NULL
          AND binding.attempt_handle = :attemptHandle
          AND binding.state = 'ACTIVE'
          AND binding.revoked_at IS NULL
          AND binding.attempt_lease_epoch = :leaseEpoch
          AND binding.fencing_token_digest = :fencingTokenDigest
          AND binding.lease_expires_at > UTC_TIMESTAMP(6)
          AND attempt.status IN ('RUNNING', 'VALIDATING', 'PUBLISHING')
          AND attempt.lease_epoch = binding.attempt_lease_epoch
          AND attempt.lease_owner = binding.lease_owner
          AND attempt.lease_expires_at = binding.lease_expires_at
          AND SHA2(attempt.fencing_token, 256) =
              binding.fencing_token_digest
          AND attempt.lease_expires_at > UTC_TIMESTAMP(6)
          AND job.status = 'RUNNING'
          AND project.deleted = 0
          AND project.status = 'ACTIVE'
          AND project.asset_status = 'ACTIVE'
          AND model.deleted = 0
          AND model.delete_token = 0
          AND model.archived_at IS NULL
          AND model.published_revision_id = job.revision_id
          AND file.deleted = 0
          AND file.delete_token = 0
          AND file.logical_quarantine_record_id IS NULL
          AND file.source_state = 'SOURCE_ACTIVE'
          AND file.current_revision_id = job.revision_id
          AND revision.status = 'READY'
          AND source_binding.current_read = 1
          AND source_binding.retired_at IS NULL
          AND source_version.active = 1
          AND source_version.deleted = 0
          AND source_version.delete_token = 0
          AND source_version.storage_state = 'OBJECT_STORED'
          AND source_version.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
          AND source_object.deleted = 0
          AND source_object.delete_token = 0
          AND source_object.provider = 'MINIO'
          AND source_object.storage_state = 'OBJECT_STORED'
          AND source_object.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
          AND LOWER(TRIM(revision.checksum)) = job.source_checksum
          AND LOWER(TRIM(source_version.checksum)) = job.source_checksum
          AND LOWER(TRIM(source_object.checksum)) = job.source_checksum
          AND revision.size_bytes = job.source_size_bytes
          AND source_version.size_bytes = job.source_size_bytes
          AND source_object.size_bytes = job.source_size_bytes
        """;
}
