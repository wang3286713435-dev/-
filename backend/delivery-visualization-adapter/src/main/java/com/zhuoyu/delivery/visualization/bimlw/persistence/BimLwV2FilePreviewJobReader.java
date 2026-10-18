package com.zhuoyu.delivery.visualization.bimlw.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Read-only projection of the newest BIM-LW job for one immutable source. */
@Repository
public class BimLwV2FilePreviewJobReader {

    private final NamedParameterJdbcTemplate jdbc;

    public BimLwV2FilePreviewJobReader(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Transactional(readOnly = true)
    public Optional<JobSnapshot> find(ExactSource source) {
        Objects.requireNonNull(source, "source");
        List<JobSnapshot> rows = jdbc.query("""
            SELECT job.id, job.model_id, job.revision_id, job.status,
                   latest.status AS latest_attempt_status,
                   latest.failure_code, latest.failure_message,
                   latest.detail_phase,
                   latest.progress_basis_points,
                   latest.progress_completed_units,
                   latest.progress_total_units,
                   latest.progress_loaded_bytes,
                   latest.progress_total_bytes,
                   latest.progress_updated_at
            FROM visualization_bim_lw_jobs job
            LEFT JOIN visualization_bim_lw_attempts latest
              ON latest.job_id = job.id
             AND latest.attempt_no = (
                 SELECT MAX(numbered.attempt_no)
                 FROM visualization_bim_lw_attempts numbered
                 WHERE numbered.job_id = job.id
             )
            WHERE job.project_id = :projectId
              AND job.model_id = :modelId
              AND job.file_id = :fileId
              AND job.revision_id = :revisionId
              AND job.source_revision_object_id = :sourceRevisionObjectId
              AND job.source_object_version_id = :sourceObjectVersionId
              AND job.source_storage_object_id = :sourceStorageObjectId
              AND job.source_checksum = :sourceChecksum
              AND job.source_size_bytes = :sourceSizeBytes
              AND job.desired_profile = 'BIM_VIEW'
              AND job.status <> 'SUPERSEDED'
              AND job.target_generation = (
                  SELECT MAX(current_job.target_generation)
                  FROM visualization_bim_lw_jobs current_job
                  WHERE current_job.project_id = job.project_id
                    AND current_job.model_id = job.model_id
                    AND current_job.revision_id = job.revision_id
                    AND current_job.source_object_version_id = job.source_object_version_id
                    AND current_job.desired_profile = job.desired_profile
              )
            ORDER BY job.id DESC
            LIMIT 2
            """, new MapSqlParameterSource()
            .addValue("projectId", source.projectId())
            .addValue("modelId", source.modelId())
            .addValue("fileId", source.fileId())
            .addValue("revisionId", source.revisionId())
            .addValue("sourceRevisionObjectId", source.sourceRevisionObjectId())
            .addValue("sourceObjectVersionId", source.sourceObjectVersionId())
            .addValue("sourceStorageObjectId", source.sourceStorageObjectId())
            .addValue("sourceChecksum", source.sourceChecksum())
            .addValue("sourceSizeBytes", source.sourceSizeBytes()),
            (row, rowNumber) -> {
                String jobStatus = row.getString("status");
                String attemptStatus = row.getString("latest_attempt_status");
                String effective = effectiveStatus(jobStatus, attemptStatus);
                return new JobSnapshot(
                    row.getLong("id"),
                    row.getLong("model_id"),
                    row.getLong("revision_id"),
                    effective,
                    row.getString("failure_code"),
                    row.getString("failure_message"),
                    "RETRYABLE_FAILED".equals(jobStatus)
                        && "RETRYABLE_FAILED".equals(effective),
                    row.getString("detail_phase"),
                    nullableInteger(row.getObject("progress_basis_points")),
                    nullableLong(row.getObject("progress_completed_units")),
                    nullableLong(row.getObject("progress_total_units")),
                    nullableLong(row.getObject("progress_loaded_bytes")),
                    nullableLong(row.getObject("progress_total_bytes")),
                    row.getTimestamp("progress_updated_at") == null
                        ? null
                        : row.getTimestamp("progress_updated_at").toInstant()
                );
            });
        if (rows.size() > 1) {
            throw new IllegalStateException("BIM-LW exact source has multiple current jobs");
        }
        return rows.stream().findFirst();
    }

    static String effectiveStatus(String jobStatus, String latestAttemptStatus) {
        if ("PENDING".equals(jobStatus)) {
            return jobStatus;
        }
        return latestAttemptStatus == null ? jobStatus : latestAttemptStatus;
    }

    private static Integer nullableInteger(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }

    private static Long nullableLong(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    public record ExactSource(
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        long sourceStorageObjectId,
        String sourceChecksum,
        long sourceSizeBytes
    ) {
        public ExactSource {
            if (projectId <= 0L || modelId <= 0L || fileId <= 0L
                || revisionId <= 0L || sourceRevisionObjectId <= 0L
                || sourceObjectVersionId <= 0L || sourceStorageObjectId <= 0L
                || sourceSizeBytes <= 0L) {
                throw new IllegalArgumentException("BIM-LW exact source identity is invalid");
            }
            sourceChecksum = Objects.requireNonNull(sourceChecksum, "sourceChecksum");
            if (!sourceChecksum.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("BIM-LW exact source checksum is invalid");
            }
        }
    }

    public record JobSnapshot(
        long jobId,
        long modelId,
        long revisionId,
        String status,
        String failureCode,
        String failureMessage,
        boolean retryable,
        String detailPhase,
        Integer progressBasisPoints,
        Long completedUnits,
        Long totalUnits,
        Long loadedBytes,
        Long totalBytes,
        Instant progressUpdatedAt
    ) {
        public JobSnapshot(
            long jobId,
            long modelId,
            long revisionId,
            String status,
            String failureCode,
            String failureMessage,
            boolean retryable
        ) {
            this(
                jobId, modelId, revisionId, status, failureCode,
                failureMessage, retryable, null, null, null, null,
                null, null, null
            );
        }
    }
}
