package com.zhuoyu.delivery.visualization.bimlw.persistence.context;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class BimLwV2AttemptContextRepository {

    private static final Set<String> READY_MIGRATION_STATES = Set.of(
        "COMPLETED", "NOT_REQUIRED"
    );
    private static final Set<String> EXECUTING_ATTEMPT_STATES = Set.of("RUNNING");
    private static final Set<String> OWNED_ATTEMPT_STATES = Set.of(
        "RUNNING", "VALIDATING", "PUBLISHING"
    );
    private static final Set<String> BLOCKED_FILE_STATES = Set.of(
        "ARCHIVED", "QUARANTINED", "DELETED", "DELETE_REQUESTED", "PENDING_DELETE"
    );

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public BimLwV2AttemptContextRepository(
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * Verifies a lease claim against a transactionally locked ledger snapshot. The database lock
     * is released when this method returns; the returned fence must be rechecked by later writes.
     */
    public BimLwV2AttemptContext loadForExecution(BimLwV2AttemptClaim claim) {
        validateClaim(claim);
        return transactionTemplate.execute(status -> loadLocked(claim));
    }

    /**
     * Reloads the exact canonical source while resuming a fenced publication.
     * Unlike conversion execution, publication may safely resume from the
     * VALIDATING or PUBLISHING states after an outcome-unknown boundary.
     */
    public BimLwV2AttemptContext loadForPublication(
        BimLwV2AttemptClaim claim
    ) {
        validateClaim(claim);
        return transactionTemplate.execute(status ->
            loadLocked(claim, OWNED_ATTEMPT_STATES)
        );
    }

    /**
     * Rechecks lease ownership before each later external boundary such as source Range reads,
     * artifact staging, finalization, and READY publication. It intentionally returns no token
     * or physical storage location.
     */
    public void assertStillOwned(BimLwV2AttemptClaim claim) {
        validateClaim(claim);
        transactionTemplate.execute(status -> {
            List<AttemptContextRow> owned = jdbcTemplate.query(
                contextSql(),
                new MapSqlParameterSource()
                .addValue("attemptId", claim.attemptId())
                .addValue("jobId", claim.jobId()),
                (row, rowNumber) -> mapRow(
                    row,
                    claim,
                    OWNED_ATTEMPT_STATES
                )
            );
            if (owned.size() != 1) {
                throw new IllegalStateException("BIM-LW attempt context does not exist");
            }
            return null;
        });
    }

    private BimLwV2AttemptContext loadLocked(BimLwV2AttemptClaim claim) {
        return loadLocked(claim, EXECUTING_ATTEMPT_STATES);
    }

    private BimLwV2AttemptContext loadLocked(
        BimLwV2AttemptClaim claim,
        Set<String> acceptedAttemptStates
    ) {
        List<AttemptContextRow> rows = jdbcTemplate.query(
            contextSql(),
            new MapSqlParameterSource()
                .addValue("attemptId", claim.attemptId())
                .addValue("jobId", claim.jobId()),
            (resultSet, rowNum) -> mapRow(
                resultSet,
                claim,
                acceptedAttemptStates
            )
        );
        if (rows.size() != 1) {
            throw new IllegalStateException("BIM-LW attempt context does not exist");
        }
        AttemptContextRow row = rows.getFirst();
        return row.context();
    }

    private String contextSql() {
        return """
            SELECT attempt.id AS attempt_id,
                   attempt.job_id,
                   attempt.attempt_no,
                   job.project_id,
                   job.model_id,
                   job.file_id,
                   file.asset_uuid AS canonical_asset_uuid,
                   job.revision_id,
                   job.source_revision_object_id,
                   job.source_object_version_id,
                   job.source_storage_object_id,
                   job.source_physical_object_version_id,
                   job.source_checksum AS job_source_checksum,
                   job.source_size_bytes AS job_source_size_bytes,
                   COALESCE(job.source_mime_type, revision.mime_type,
                            source_version.content_type, source_object.content_type)
                       AS resolved_source_mime_type,
                   job.desired_profile,
                   job.package_schema_version,
                   attempt.provider_id,
                   %s,
                   job.status AS job_status,
                   attempt.status AS attempt_status,
                   attempt.lease_epoch,
                   attempt.fencing_token,
                   CASE WHEN attempt.lease_expires_at > NOW() THEN 1 ELSE 0 END AS lease_valid,
                   project.deleted AS project_deleted,
                   project.status AS project_status,
                   project.asset_status AS project_asset_status,
                   model.deleted AS model_deleted,
                   model.delete_token AS model_delete_token,
                   model.archived_at AS model_archived_at,
                   model.published_revision_id AS model_published_revision_id,
                   file.deleted AS file_deleted,
                   file.delete_token AS file_delete_token,
                   file.logical_quarantine_record_id AS file_logical_quarantine_record_id,
                   file.source_state AS file_source_state,
                   file.process_status AS file_process_status,
                   file.current_revision_id AS file_current_revision_id,
                   revision.status AS revision_status,
                   revision.checksum AS revision_checksum,
                   revision.size_bytes AS revision_size_bytes,
                   revision.mime_type AS revision_mime_type,
                   source_binding.current_read AS source_current_read,
                   source_binding.retired_at AS source_retired_at,
                   source_version.active AS source_version_active,
                   source_version.deleted AS source_version_deleted,
                   source_version.delete_token AS source_version_delete_token,
                   source_version.storage_state AS source_version_state,
                   source_version.migration_status AS source_version_migration_status,
                   source_version.checksum AS source_version_checksum,
                   source_version.size_bytes AS source_version_size_bytes,
                   source_version.content_type AS source_version_mime_type,
                   source_version.storage_object_id AS source_version_storage_object_id,
                   source_object.id AS source_object_id,
                   source_object.deleted AS source_object_deleted,
                   source_object.delete_token AS source_object_delete_token,
                   source_object.provider AS source_object_provider,
                   source_object.storage_state AS source_object_state,
                   source_object.migration_status AS source_object_migration_status,
                   source_object.checksum AS source_object_checksum,
                   source_object.size_bytes AS source_object_size_bytes,
                   source_object.content_type AS source_object_mime_type,
                   source_object.exact_source_pin AS source_object_physical_version_id
            FROM visualization_bim_lw_attempts attempt
            JOIN visualization_bim_lw_jobs job
              ON job.id = attempt.job_id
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
            WHERE attempt.id = :attemptId
              AND attempt.job_id = :jobId
            FOR UPDATE
            """.formatted(BimLwV2DesiredTargetMapping.selectColumns());
    }

    private AttemptContextRow mapRow(
        ResultSet row,
        BimLwV2AttemptClaim claim,
        Set<String> acceptedAttemptStates
    ) throws SQLException {
        long attemptId = row.getLong("attempt_id");
        long jobId = row.getLong("job_id");
        int attemptNo = row.getInt("attempt_no");
        long leaseEpoch = row.getLong("lease_epoch");
        String fencingToken = row.getString("fencing_token");
        long projectId = row.getLong("project_id");
        long modelId = row.getLong("model_id");
        long fileId = row.getLong("file_id");
        String canonicalAssetUuid = normalizedUuid(
            row.getString("canonical_asset_uuid")
        );
        long revisionId = row.getLong("revision_id");
        long sourceRevisionObjectId = row.getLong("source_revision_object_id");
        long sourceObjectVersionId = row.getLong("source_object_version_id");
        long sourceStorageObjectId = row.getLong("source_storage_object_id");
        String sourcePhysicalObjectVersionId = requiredText(
            row.getString("source_physical_object_version_id")
        );
        String checksum = normalizedSha256(row.getString("job_source_checksum"));
        long sizeBytes = row.getLong("job_source_size_bytes");
        String mimeType = normalizedMime(row.getString("resolved_source_mime_type"));
        String desiredProfile = requiredText(row.getString("desired_profile"));
        String packageSchemaVersion = requiredText(row.getString("package_schema_version"));
        String providerId = requiredText(row.getString("provider_id"));
        BimLwV2DesiredTarget target = BimLwV2DesiredTargetMapping.mapDesired(row);
        BimLwV2DesiredTarget attemptTarget =
            BimLwV2DesiredTargetMapping.mapAttempt(row);

        validateFence(
            row,
            claim,
            attemptId,
            jobId,
            leaseEpoch,
            fencingToken,
            acceptedAttemptStates
        );
        validateLifecycle(row, projectId, modelId, fileId, revisionId,
            sourceRevisionObjectId, sourceObjectVersionId,
            sourceStorageObjectId, sourcePhysicalObjectVersionId);
        if (canonicalAssetUuid == null) {
            throw new IllegalStateException("BIM-LW canonical asset UUID is invalid");
        }
        validateCanonicalSource(row, checksum, sizeBytes, mimeType);
        validateTarget(
            target,
            attemptTarget,
            desiredProfile,
            packageSchemaVersion,
            providerId
        );

        return new AttemptContextRow(new BimLwV2AttemptContext(
            attemptId,
            jobId,
            attemptNo,
            leaseEpoch,
            fencingToken,
            projectId,
            modelId,
            fileId,
            canonicalAssetUuid,
            revisionId,
            sourceRevisionObjectId,
            sourceObjectVersionId,
            sourceStorageObjectId,
            sourcePhysicalObjectVersionId,
            checksum,
            sizeBytes,
            mimeType,
            desiredProfile,
            packageSchemaVersion,
            providerId,
            target
        ));
    }

    private void validateClaim(BimLwV2AttemptClaim claim) {
        if (claim == null
            || claim.attemptId() <= 0
            || claim.jobId() <= 0
            || claim.leaseEpoch() <= 0
            || !isSha256(claim.fencingToken())) {
            throw new IllegalArgumentException("BIM-LW attempt claim is invalid");
        }
    }

    private void validateFence(
        ResultSet row,
        BimLwV2AttemptClaim claim,
        long attemptId,
        long jobId,
        long leaseEpoch,
        String fencingToken,
        Set<String> acceptedAttemptStates
    ) throws SQLException {
        boolean exactFence = attemptId == claim.attemptId()
            && jobId == claim.jobId()
            && leaseEpoch == claim.leaseEpoch()
            && constantTimeEquals(fencingToken, claim.fencingToken());
        if (!exactFence) {
            throw new IllegalStateException("BIM-LW attempt fence does not match");
        }
        if (!"RUNNING".equals(row.getString("job_status"))
            || !acceptedAttemptStates.contains(row.getString("attempt_status"))) {
            throw new IllegalStateException("BIM-LW attempt is not executable");
        }
        if (row.getInt("lease_valid") != 1) {
            throw new IllegalStateException("BIM-LW attempt lease expired");
        }
    }

    private void validateLifecycle(
        ResultSet row,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        long sourceStorageObjectId,
        String sourcePhysicalObjectVersionId
    ) throws SQLException {
        if (projectId <= 0 || modelId <= 0 || fileId <= 0 || revisionId <= 0
            || sourceRevisionObjectId <= 0 || sourceObjectVersionId <= 0
            || sourceStorageObjectId <= 0
            || sourcePhysicalObjectVersionId == null) {
            throw new IllegalStateException("BIM-LW canonical binding is incomplete");
        }
        String projectStatus = normalizedUpper(row.getString("project_status"));
        String projectAssetStatus = normalizedUpper(
            row.getString("project_asset_status")
        );
        if (row.getInt("project_deleted") != 0
            || !"ACTIVE".equals(projectStatus)
            || !"ACTIVE".equals(projectAssetStatus)
            || row.getInt("model_deleted") != 0
            || row.getLong("model_delete_token") != 0
            || row.getObject("model_archived_at") != null
            || row.getInt("file_deleted") != 0
            || row.getLong("file_delete_token") != 0
            || row.getObject("file_logical_quarantine_record_id") != null
            || row.getLong("source_version_delete_token") != 0
            || row.getLong("source_object_delete_token") != 0
            || BLOCKED_FILE_STATES.contains(
                normalizedUpper(row.getString("file_process_status"))
            )
            || !"SOURCE_ACTIVE".equals(row.getString("file_source_state"))) {
            throw new IllegalStateException("BIM-LW canonical binding is inactive");
        }
        if (row.getLong("model_published_revision_id") != revisionId
            || row.getLong("file_current_revision_id") != revisionId
            || !"READY".equals(row.getString("revision_status"))
            || row.getInt("source_current_read") != 1
            || row.getObject("source_retired_at") != null
            || row.getInt("source_version_active") != 1
            || row.getInt("source_version_deleted") != 0
            || row.getInt("source_object_deleted") != 0) {
            throw new IllegalStateException("BIM-LW canonical source was superseded");
        }
    }

    private void validateCanonicalSource(
        ResultSet row,
        String checksum,
        long sizeBytes,
        String mimeType
    ) throws SQLException {
        if (!isSha256(checksum) || sizeBytes <= 0 || mimeType == null) {
            throw new IllegalStateException("BIM-LW canonical source metadata is invalid");
        }
        if (!"MINIO".equals(normalizedUpper(row.getString("source_object_provider")))
            || !"OBJECT_STORED".equals(row.getString("source_version_state"))
            || !"OBJECT_STORED".equals(row.getString("source_object_state"))
            || !isReadyMigrationState(row.getString("source_version_migration_status"))
            || !isReadyMigrationState(row.getString("source_object_migration_status"))) {
            throw new IllegalStateException("BIM-LW canonical source is not object-stored");
        }
        if (row.getLong("source_storage_object_id")
                != row.getLong("source_version_storage_object_id")
            || row.getLong("source_storage_object_id")
                != row.getLong("source_object_id")
            || !constantTimeEquals(
                row.getString("source_physical_object_version_id"),
                row.getString("source_object_physical_version_id")
            )) {
            throw new IllegalStateException(
                "BIM-LW canonical physical source binding drifted"
            );
        }
        if (!sameSha256(checksum, row.getString("revision_checksum"))
            || !sameSha256(checksum, row.getString("source_version_checksum"))
            || !sameSha256(checksum, row.getString("source_object_checksum"))
            || !sameSize(sizeBytes, row.getObject("source_version_size_bytes", Long.class))
            || !sameSize(sizeBytes, row.getObject("source_object_size_bytes", Long.class))
            || row.getLong("revision_size_bytes") != sizeBytes) {
            throw new IllegalStateException("BIM-LW canonical source checksum or size mismatch");
        }
        if (!sameMimeWhenPresent(mimeType, row.getString("revision_mime_type"))
            || !sameMimeWhenPresent(mimeType, row.getString("source_version_mime_type"))
            || !sameMimeWhenPresent(mimeType, row.getString("source_object_mime_type"))) {
            throw new IllegalStateException("BIM-LW canonical source MIME mismatch");
        }
    }

    private void validateTarget(
        BimLwV2DesiredTarget target,
        BimLwV2DesiredTarget attemptTarget,
        String desiredProfile,
        String packageSchemaVersion,
        String providerId
    ) {
        if (!"BIM_VIEW".equals(desiredProfile)
            || !BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION.equals(packageSchemaVersion)
            || providerId == null
            || target == null
            || requiredText(target.workerBuildId()) == null
            || requiredText(target.converterVersion()) == null
            || !isSha256(target.configDigest())
            || !isOciSha256Digest(target.providerVersion())) {
            throw new IllegalStateException("BIM-LW desired target is incomplete");
        }
        if (!target.equals(attemptTarget)) {
            throw new IllegalStateException(
                "BIM-LW attempt execution target differs from desired target"
            );
        }
    }

    private static boolean isReadyMigrationState(String value) {
        return READY_MIGRATION_STATES.contains(normalizedUpper(value));
    }

    private static boolean sameSize(long expected, Long actual) {
        return actual != null && actual == expected;
    }

    private static boolean sameSha256(String expected, String actual) {
        String normalized = normalizedSha256(actual);
        return normalized != null && constantTimeEquals(expected, normalized);
    }

    private static boolean sameMimeWhenPresent(String expected, String actual) {
        String normalized = normalizedMime(actual);
        return normalized == null || Objects.equals(expected, normalized);
    }

    private static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null) return false;
        return MessageDigest.isEqual(
            left.getBytes(StandardCharsets.US_ASCII),
            right.getBytes(StandardCharsets.US_ASCII)
        );
    }

    private static boolean isSha256(String value) {
        return value != null && value.matches("^[0-9a-f]{64}$");
    }

    private static boolean isOciSha256Digest(String value) {
        return value != null && value.matches("^sha256:[0-9a-f]{64}$");
    }

    private static String normalizedSha256(String value) {
        String normalized = requiredText(value);
        return normalized == null ? null : normalized.toLowerCase(Locale.ROOT);
    }

    private static String normalizedMime(String value) {
        String normalized = requiredText(value);
        return normalized == null ? null : normalized.toLowerCase(Locale.ROOT);
    }

    private static String normalizedUuid(String value) {
        String normalized = requiredText(value);
        if (normalized == null
            || !normalized.matches(
                "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}"
                    + "-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
            )) {
            return null;
        }
        try {
            return UUID.fromString(normalized).toString();
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static String normalizedUpper(String value) {
        String normalized = requiredText(value);
        return normalized == null ? "" : normalized.toUpperCase(Locale.ROOT);
    }

    private static String requiredText(String value) {
        if (value == null) return null;
        String normalized = value.trim();
        return normalized.isEmpty() ? null : normalized;
    }

    private record AttemptContextRow(BimLwV2AttemptContext context) {
    }
}
