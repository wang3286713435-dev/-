package com.zhuoyu.delivery.datasteward.storage.port;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Worker-only issuer that resolves the complete source identity from the
 * canonical database ledger before minting an in-process grant.
 */
final class CanonicalExactSourceGrantService
    implements ExactSourceGrantIssuer, ExactSourceGrantValidator {

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final TransactionTemplate transaction;
    private final InProcessExactSourceGrantAuthority authority;

    CanonicalExactSourceGrantService(
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager,
        Duration timeToLive
    ) {
        this.jdbcTemplate = Objects.requireNonNull(
            jdbcTemplate,
            "jdbcTemplate"
        );
        this.transaction = new TransactionTemplate(
            Objects.requireNonNull(transactionManager, "transactionManager")
        );
        ExactSourceGrantCapabilities.Pair capabilities =
            ExactSourceGrantCapabilities.create(
                Objects.requireNonNull(timeToLive, "timeToLive")
            );
        this.authority = capabilities.issuer();
    }

    CanonicalExactSourceGrantService(
        NamedParameterJdbcTemplate jdbcTemplate,
        TransactionTemplate transaction,
        byte[] secret,
        Clock clock,
        Duration timeToLive
    ) {
        this.jdbcTemplate = Objects.requireNonNull(
            jdbcTemplate,
            "jdbcTemplate"
        );
        this.transaction = Objects.requireNonNull(transaction, "transaction");
        this.authority = new InProcessExactSourceGrantAuthority(
            secret,
            clock,
            timeToLive
        );
    }

    @Override
    public ExactSourceGrant issue(ExactSourceGrantClaim claim) {
        ExactSourceGrantClaim safe = Objects.requireNonNull(claim, "claim");
        ExactSourceGrantRequest canonical = transaction.execute(
            ignored -> resolveCanonicalRequest(safe)
        );
        if (canonical == null) {
            throw unavailable();
        }
        return authority.issue(canonical);
    }

    @Override
    public void validateDescribe(ExactSourceGrant grant) {
        revalidateCanonical(grant);
        authority.validateDescribe(grant);
    }

    @Override
    public void invalidate(ExactSourceGrant grant) {
        authority.invalidate(grant);
    }

    @Override
    public ExactSourceRangePermit authorizeRange(
        ExactSourceGrant grant,
        long offset,
        long length
    ) {
        revalidateCanonical(grant);
        return authority.authorizeRange(grant, offset, length);
    }

    private void revalidateCanonical(ExactSourceGrant grant) {
        ExactSourceGrant safe = Objects.requireNonNull(grant, "grant");
        try {
            ExactSourceGrantRequest canonical = transaction.execute(
                ignored -> resolveCanonicalRequest(safe)
            );
            if (canonical == null || !canonical.equals(safe.request())) {
                throw unavailable();
            }
        } catch (RuntimeException rejected) {
            authority.invalidate(safe);
            if (rejected instanceof ExactSourceGrantRejectedException exact) {
                throw exact;
            }
            throw unavailable();
        }
    }

    private ExactSourceGrantRequest resolveCanonicalRequest(
        ExactSourceGrantClaim claim
    ) {
        List<ExactSourceGrantRequest> rows = jdbcTemplate.query(
            canonicalSql(claim.purpose(), true),
            new MapSqlParameterSource()
                .addValue("attemptId", claim.attemptId())
                .addValue("jobId", claim.jobId())
                .addValue("leaseEpoch", claim.leaseEpoch())
                .addValue("fencingToken", claim.fencingToken()),
            (row, rowNumber) -> new ExactSourceGrantRequest(
                new ExactSourceBinding(
                    row.getLong("project_id"),
                    row.getLong("file_id"),
                    row.getLong("revision_id"),
                    row.getLong("source_revision_object_id"),
                    row.getLong("source_object_version_id"),
                    row.getLong("source_storage_object_id"),
                    row.getString("source_physical_object_version_id"),
                    row.getString("source_checksum"),
                    row.getLong("source_size_bytes"),
                    row.getString("source_mime_type"),
                    sourceFormat(row.getString("original_name"), claim.purpose())
                ),
                new ExactSourceExecutionScope(
                    claim.attemptId(),
                    claim.jobId(),
                    claim.leaseEpoch(),
                    sha256(claim.fencingToken()),
                    claim.purpose().audience()
                )
            )
        );
        if (rows.size() != 1) {
            throw unavailable();
        }
        return rows.getFirst();
    }

    private ExactSourceGrantRequest resolveCanonicalRequest(
        ExactSourceGrant grant
    ) {
        ExactSourceGrantPurpose purpose;
        try {
            purpose = ExactSourceGrantPurpose.fromAudience(grant.audience());
        } catch (IllegalArgumentException exception) {
            throw unavailable();
        }
        List<ExactSourceGrantRequest> rows = jdbcTemplate.query(
            canonicalSql(purpose, false),
            new MapSqlParameterSource()
                .addValue("attemptId", grant.attemptId())
                .addValue("jobId", grant.jobId())
                .addValue("leaseEpoch", grant.leaseEpoch()),
            (row, rowNumber) -> new ExactSourceGrantRequest(
                new ExactSourceBinding(
                    row.getLong("project_id"),
                    row.getLong("file_id"),
                    row.getLong("revision_id"),
                    row.getLong("source_revision_object_id"),
                    row.getLong("source_object_version_id"),
                    row.getLong("source_storage_object_id"),
                    row.getString("source_physical_object_version_id"),
                    row.getString("source_checksum"),
                    row.getLong("source_size_bytes"),
                    row.getString("source_mime_type"),
                    sourceFormat(row.getString("original_name"), purpose)
                ),
                new ExactSourceExecutionScope(
                    grant.attemptId(),
                    grant.jobId(),
                    grant.leaseEpoch(),
                    sha256(row.getString("canonical_fencing_token")),
                    purpose.audience()
                )
            )
        );
        if (rows.size() != 1) {
            throw unavailable();
        }
        return rows.getFirst();
    }

    private static String canonicalSql(
        ExactSourceGrantPurpose purpose,
        boolean requireExactFence
    ) {
        if (purpose == ExactSourceGrantPurpose.FILE_DELIVERY) {
            return fileDeliveryCanonicalSql(requireExactFence);
        }
        if (purpose == ExactSourceGrantPurpose.BIM_LW_DISCOVERY) {
            return bimLwDiscoveryCanonicalSql(requireExactFence);
        }
        String exactFence = requireExactFence
            ? "AND attempt.fencing_token = :fencingToken"
            : "";
        return """
            SELECT job.project_id,
                   job.file_id,
                   job.revision_id,
                   job.source_revision_object_id,
                   job.source_object_version_id,
                   job.source_storage_object_id,
                   job.source_physical_object_version_id,
                   job.source_checksum,
                   job.source_size_bytes,
                   attempt.fencing_token AS canonical_fencing_token,
                   COALESCE(job.source_mime_type, revision.mime_type,
                            object_version.content_type,
                            storage_object.content_type) AS source_mime_type,
                   file.original_name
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
              JOIN data_file_object_versions object_version
                ON object_version.file_id = job.file_id
               AND object_version.id = job.source_object_version_id
               AND object_version.storage_object_id = job.source_storage_object_id
              JOIN data_storage_objects storage_object
                ON storage_object.id = job.source_storage_object_id
               AND storage_object.exact_source_pin = job.source_physical_object_version_id
             WHERE attempt.id = :attemptId
               AND attempt.job_id = :jobId
               AND attempt.lease_epoch = :leaseEpoch
               %s
               AND attempt.status = 'RUNNING'
               AND attempt.lease_expires_at > NOW()
               AND job.status = 'RUNNING'
               AND project.deleted = 0
               AND project.status = 'ACTIVE'
               AND project.asset_status = 'ACTIVE'
               AND model.status = 'PUBLISHED'
               AND model.deleted = 0
               AND model.delete_token = 0
               AND model.archived_at IS NULL
               AND model.published_revision_id = job.revision_id
               AND file.deleted = 0
               AND file.delete_token = 0
               AND file.logical_quarantine_record_id IS NULL
               AND file.source_state = 'SOURCE_ACTIVE'
               AND file.process_status NOT IN (
                   'ARCHIVED', 'QUARANTINED', 'DELETED',
                   'DELETE_REQUESTED', 'PENDING_DELETE'
               )
               AND file.current_revision_id = job.revision_id
               AND revision.status = 'READY'
               AND source_binding.current_read = 1
               AND source_binding.retired_at IS NULL
               AND object_version.active = 1
               AND object_version.deleted = 0
               AND object_version.delete_token = 0
               AND object_version.storage_state = 'OBJECT_STORED'
               AND object_version.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
               AND storage_object.deleted = 0
               AND storage_object.delete_token = 0
               AND storage_object.provider = 'MINIO'
               AND storage_object.storage_state = 'OBJECT_STORED'
               AND storage_object.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
               AND storage_object.checksum = job.source_checksum
               AND storage_object.size_bytes = job.source_size_bytes
               AND storage_object.exact_source_pin IS NOT NULL
               AND storage_object.exact_source_pin <> ''
             FOR UPDATE
            """.formatted(exactFence);
    }

    private static String bimLwDiscoveryCanonicalSql(
        boolean requireExactFence
    ) {
        String exactFence = requireExactFence
            ? "AND event.event_key = :fencingToken"
            : "";
        return """
            SELECT event.project_id,
                   event.file_id,
                   event.revision_id,
                   event.source_revision_object_id,
                   event.source_object_version_id,
                   object_version.storage_object_id AS source_storage_object_id,
                   storage_object.exact_source_pin AS source_physical_object_version_id,
                   LOWER(REPLACE(revision.checksum, 'sha256:', '')) AS source_checksum,
                   revision.size_bytes AS source_size_bytes,
                   event.event_key AS canonical_fencing_token,
                   revision.mime_type AS source_mime_type,
                   file.original_name
              FROM visualization_bim_lw_auto_discovery_events event
              JOIN visualization_bim_lw_global_automation_policy global_policy
                ON global_policy.singleton_id = 1
               AND global_policy.enabled = 1
              JOIN visualization_bim_lw_project_automation_policies project_policy
                ON project_policy.project_id = event.project_id
               AND project_policy.enabled = 1
              JOIN core_projects project
                ON project.id = event.project_id
              JOIN data_file_resources file
                ON file.project_id = event.project_id
               AND file.id = event.file_id
              JOIN data_file_revisions revision
                ON revision.project_id = event.project_id
               AND revision.file_id = event.file_id
               AND revision.id = event.revision_id
              JOIN data_file_revision_objects source_binding
                ON source_binding.project_id = event.project_id
               AND source_binding.file_id = event.file_id
               AND source_binding.revision_id = event.revision_id
               AND source_binding.id = event.source_revision_object_id
               AND source_binding.object_version_id = event.source_object_version_id
              JOIN data_file_object_versions object_version
                ON object_version.file_id = event.file_id
               AND object_version.id = event.source_object_version_id
              JOIN data_storage_objects storage_object
                ON storage_object.id = object_version.storage_object_id
             WHERE event.id = :attemptId
               AND event.file_id = :jobId
               AND :leaseEpoch = 1
               %s
               AND event.state = 'RECEIVED'
               AND project.deleted = 0
               AND project.status = 'ACTIVE'
               AND project.asset_status = 'ACTIVE'
               AND file.deleted = 0
               AND file.delete_token = 0
               AND file.logical_quarantine_record_id IS NULL
               AND file.source_state = 'SOURCE_ACTIVE'
               AND file.process_status = 'PROCESSED'
               AND file.file_kind = 'MODEL'
               AND LOWER(file.original_name) LIKE '%%.ifc'
               AND file.current_revision_id = event.revision_id
               AND revision.status = 'READY'
               AND source_binding.current_read = 1
               AND source_binding.retired_at IS NULL
               AND object_version.active = 1
               AND object_version.deleted = 0
               AND object_version.delete_token = 0
               AND object_version.storage_state = 'OBJECT_STORED'
               AND object_version.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
               AND storage_object.deleted = 0
               AND storage_object.delete_token = 0
               AND storage_object.provider = 'MINIO'
               AND storage_object.storage_state = 'OBJECT_STORED'
               AND storage_object.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
               AND file.mime_type = 'application/octet-stream'
               AND revision.mime_type = 'application/octet-stream'
               AND object_version.content_type = 'application/octet-stream'
               AND storage_object.content_type = 'application/octet-stream'
               AND LOWER(REPLACE(file.checksum, 'sha256:', '')) =
                   LOWER(REPLACE(revision.checksum, 'sha256:', ''))
               AND LOWER(REPLACE(revision.checksum, 'sha256:', '')) =
                   LOWER(REPLACE(object_version.checksum, 'sha256:', ''))
               AND LOWER(REPLACE(revision.checksum, 'sha256:', '')) =
                   LOWER(REPLACE(storage_object.checksum, 'sha256:', ''))
               AND file.size_bytes = revision.size_bytes
               AND revision.size_bytes = object_version.size_bytes
               AND revision.size_bytes = storage_object.size_bytes
               AND revision.size_bytes > 0
               AND storage_object.exact_source_pin IS NOT NULL
               AND storage_object.exact_source_pin <> ''
             FOR UPDATE
            """.formatted(exactFence);
    }

    private static String fileDeliveryCanonicalSql(boolean requireExactFence) {
        String exactFence = requireExactFence
            ? "AND attempt.fencing_token = :fencingToken"
            : "";
        return """
            SELECT cache.project_id,
                   cache.file_id,
                   cache.revision_id,
                   cache.source_revision_object_id,
                   cache.source_object_version_id,
                   object_version.storage_object_id AS source_storage_object_id,
                   storage_object.exact_source_pin AS source_physical_object_version_id,
                   cache.source_checksum,
                   cache.source_size_bytes,
                   attempt.fencing_token AS canonical_fencing_token,
                   COALESCE(cache.source_mime_type, revision.mime_type,
                            object_version.content_type,
                            storage_object.content_type) AS source_mime_type,
                   file.original_name
              FROM data_file_delivery_cache_attempts attempt
              JOIN data_file_delivery_cache_entries cache
                ON cache.id = attempt.cache_entry_id
              JOIN core_projects project
                ON project.id = cache.project_id
              JOIN data_file_resources file
                ON file.project_id = cache.project_id
               AND file.id = cache.file_id
              JOIN data_file_revisions revision
                ON revision.project_id = cache.project_id
               AND revision.file_id = cache.file_id
               AND revision.id = cache.revision_id
              JOIN data_file_revision_objects source_binding
                ON source_binding.project_id = cache.project_id
               AND source_binding.file_id = cache.file_id
               AND source_binding.revision_id = cache.revision_id
               AND source_binding.id = cache.source_revision_object_id
               AND source_binding.object_version_id = cache.source_object_version_id
              JOIN data_file_object_versions object_version
                ON object_version.file_id = cache.file_id
               AND object_version.id = cache.source_object_version_id
              JOIN data_storage_objects storage_object
                ON storage_object.id = object_version.storage_object_id
             WHERE attempt.id = :attemptId
               AND attempt.cache_entry_id = :jobId
               AND cache.id = :jobId
               AND attempt.lease_epoch = :leaseEpoch
               %s
               AND attempt.state IN ('UPLOADING', 'VERIFYING')
               AND attempt.lease_until > NOW()
               AND cache.state IN ('UPLOADING', 'VERIFYING')
               AND cache.deleted = 0
               AND project.deleted = 0
               AND project.status = 'ACTIVE'
               AND project.asset_status = 'ACTIVE'
               AND file.deleted = 0
               AND file.delete_token = 0
               AND file.logical_quarantine_record_id IS NULL
               AND file.source_state = 'SOURCE_ACTIVE'
               AND file.process_status NOT IN (
                   'ARCHIVED', 'QUARANTINED', 'DELETED',
                   'DELETE_REQUESTED', 'PENDING_DELETE'
               )
               AND file.current_revision_id = cache.revision_id
               AND revision.status = 'READY'
               AND source_binding.current_read = 1
               AND source_binding.retired_at IS NULL
               AND object_version.active = 1
               AND object_version.deleted = 0
               AND object_version.delete_token = 0
               AND object_version.storage_state = 'OBJECT_STORED'
               AND object_version.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
               AND object_version.checksum = cache.source_checksum
               AND object_version.size_bytes = cache.source_size_bytes
               AND storage_object.deleted = 0
               AND storage_object.delete_token = 0
               AND storage_object.provider = 'MINIO'
               AND storage_object.storage_state = 'OBJECT_STORED'
               AND storage_object.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
               AND storage_object.checksum = cache.source_checksum
               AND storage_object.size_bytes = cache.source_size_bytes
               AND storage_object.exact_source_pin IS NOT NULL
               AND storage_object.exact_source_pin <> ''
             FOR UPDATE
            """.formatted(exactFence);
    }

    private static String sourceFormat(
        String originalName,
        ExactSourceGrantPurpose purpose
    ) {
        String safe = Objects.requireNonNull(
            originalName,
            "originalName"
        ).trim().toLowerCase(Locale.ROOT);
        if (safe.endsWith(".ifc")) return "IFC";
        if (safe.endsWith(".rvt")) return "RVT";
        if (purpose == ExactSourceGrantPurpose.BIM_LW
            || purpose == ExactSourceGrantPurpose.BIM_LW_DISCOVERY) {
            throw unavailable();
        }
        int separator = safe.lastIndexOf('.');
        if (separator >= 0 && separator < safe.length() - 1) {
            String extension = safe.substring(separator + 1).toUpperCase(Locale.ROOT);
            if (extension.matches("[A-Z0-9]{1,16}")) {
                return extension;
            }
        }
        return "BINARY";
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

    private static ExactSourceGrantRejectedException unavailable() {
        return new ExactSourceGrantRejectedException(
            "OBJECTIFIED_SOURCE_GRANT_CANONICAL_CONTEXT_UNAVAILABLE",
            "对象化源文件读取授权上下文不可用。"
        );
    }

    @Override
    public String toString() {
        return "CanonicalExactSourceGrantService[<redacted>]";
    }
}
