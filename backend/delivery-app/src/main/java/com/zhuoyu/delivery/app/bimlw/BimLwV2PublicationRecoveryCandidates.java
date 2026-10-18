package com.zhuoyu.delivery.app.bimlw;

import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** Read-only candidate discovery for the authoritative publication recovery. */
final class BimLwV2PublicationRecoveryCandidates
    implements BimLwV2CompletedPublicationRecoveryLoop.CandidateSource {

    private static final String SELECT_EXPIRED_PUBLICATIONS = """
        SELECT attempt.job_id, attempt.id AS attempt_id
        FROM visualization_bim_lw_attempts attempt
        JOIN visualization_bim_lw_jobs job ON job.id = attempt.job_id
        WHERE (
            (
                job.status = 'RUNNING'
                AND attempt.status = 'PUBLISHING'
                AND attempt.lease_expires_at IS NOT NULL
                AND attempt.lease_expires_at <= NOW()
            )
            OR
            (
                job.status = 'OUTCOME_UNKNOWN'
                AND attempt.status = 'OUTCOME_UNKNOWN'
                AND (
                    (
                        attempt.lease_owner IS NULL
                        AND attempt.lease_expires_at IS NULL
                    )
                    OR attempt.lease_expires_at <= NOW()
                )
            )
        )
          AND EXISTS (
              SELECT 1
              FROM visualization_bim_lw_attempt_artifact_batches batch
              WHERE batch.job_id = attempt.job_id
                AND batch.attempt_id = attempt.id
          )
          AND EXISTS (
              SELECT 1
              FROM visualization_bim_lw_artifact_sets artifact
              WHERE artifact.job_id = attempt.job_id
                AND artifact.attempt_id = attempt.id
                AND artifact.status = 'VALIDATING'
          )
          AND NOT EXISTS (
              SELECT 1
              FROM visualization_bim_lw_jobs newer
              WHERE newer.project_id = job.project_id
                AND newer.model_id = job.model_id
                AND newer.revision_id = job.revision_id
                AND newer.source_object_version_id =
                    job.source_object_version_id
                AND newer.desired_profile = job.desired_profile
                AND newer.target_generation > job.target_generation
          )
        ORDER BY
            attempt.lease_expires_at IS NOT NULL,
            attempt.lease_expires_at,
            attempt.id
        LIMIT :maxAttempts
        """;

    private final NamedParameterJdbcTemplate jdbc;

    BimLwV2PublicationRecoveryCandidates(
        NamedParameterJdbcTemplate jdbc
    ) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public List<BimLwV2CompletedPublicationRecoveryLoop.Candidate> find(
        int maxAttempts
    ) {
        if (maxAttempts < 1 || maxAttempts > 128) {
            throw new IllegalArgumentException(
                "BIM-LW recovery batch size is invalid"
            );
        }
        return jdbc.query(
            SELECT_EXPIRED_PUBLICATIONS,
            new MapSqlParameterSource("maxAttempts", maxAttempts),
            (row, rowNumber) ->
                new BimLwV2CompletedPublicationRecoveryLoop.Candidate(
                    row.getLong("job_id"),
                    row.getLong("attempt_id")
                )
        );
    }
}
