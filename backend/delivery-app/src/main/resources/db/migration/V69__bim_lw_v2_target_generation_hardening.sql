-- BIM-LW V2 desired-target generation and supersession hardening.
-- V67/V68 are immutable. A generation is ordered across different desired
-- targets within one canonical model/revision/source/profile scope; attempt_no
-- remains ordered only within one job.

-- MySQL DDL is not transactionally rolled back by Flyway. Validate every
-- historical READY pointer before the first permanent ALTER so corrupt V68
-- data cannot leave a half-applied, non-rerunnable V69 schema. The guard is a
-- connection-local temporary table and therefore leaves no persistent schema
-- behind when its CHECK rejects a violation.
CREATE TEMPORARY TABLE bim_lw_v69_preflight_guard (
    check_id TINYINT UNSIGNED PRIMARY KEY,
    violation_count BIGINT UNSIGNED NOT NULL,
    CONSTRAINT chk_bim_lw_v69_preflight_clean
        CHECK (violation_count = 0)
) ENGINE=InnoDB;

INSERT INTO bim_lw_v69_preflight_guard (check_id, violation_count)
SELECT 1, COUNT(*)
FROM visualization_bim_lw_ready_pointers pointer
LEFT JOIN visualization_bim_lw_artifact_sets artifact
  ON artifact.id = pointer.current_artifact_set_id
 AND artifact.project_id = pointer.project_id
 AND artifact.model_id = pointer.model_id
 AND artifact.file_id = pointer.file_id
 AND artifact.revision_id = pointer.revision_id
 AND artifact.source_object_version_id = pointer.source_object_version_id
 AND artifact.desired_profile = pointer.desired_profile
LEFT JOIN visualization_bim_lw_jobs job
  ON job.id = artifact.job_id
 AND job.project_id = pointer.project_id
 AND job.model_id = pointer.model_id
 AND job.file_id = pointer.file_id
 AND job.revision_id = pointer.revision_id
 AND job.source_object_version_id = pointer.source_object_version_id
 AND job.desired_profile = pointer.desired_profile
WHERE artifact.id IS NULL OR job.id IS NULL;

DROP TEMPORARY TABLE bim_lw_v69_preflight_guard;

ALTER TABLE visualization_bim_lw_jobs
    ADD COLUMN target_generation BIGINT UNSIGNED NULL
        AFTER desired_config_hash;

UPDATE visualization_bim_lw_jobs job
JOIN (
    SELECT numbered.id, numbered.target_generation
    FROM (
        SELECT id,
               ROW_NUMBER() OVER (
                   PARTITION BY project_id, model_id, revision_id,
                                source_object_version_id, desired_profile
                   ORDER BY created_at, id
               ) AS target_generation
        FROM visualization_bim_lw_jobs
    ) numbered
) generations ON generations.id = job.id
SET job.target_generation = generations.target_generation;

-- Only the newest desired target in a canonical scope remains executable.
-- Existing READY pointers keep serving their immutable artifact until the new
-- target publishes, but their old job can no longer start or publish work.
UPDATE visualization_bim_lw_jobs job
JOIN (
    SELECT project_id, model_id, revision_id,
           source_object_version_id, desired_profile,
           MAX(target_generation) AS newest_generation
    FROM visualization_bim_lw_jobs
    GROUP BY project_id, model_id, revision_id,
             source_object_version_id, desired_profile
) newest
  ON newest.project_id = job.project_id
 AND newest.model_id = job.model_id
 AND newest.revision_id = job.revision_id
 AND newest.source_object_version_id = job.source_object_version_id
 AND newest.desired_profile = job.desired_profile
SET job.status = 'SUPERSEDED',
    job.row_version = job.row_version + 1
WHERE job.target_generation < newest.newest_generation
  AND job.status <> 'SUPERSEDED';

-- A superseded job must not retain an active generated active_job_id or lease.
-- This update also repairs V68 rows that were already marked SUPERSEDED while
-- their historical attempt was still RUNNING/PUBLISHING/OUTCOME_UNKNOWN.
UPDATE visualization_bim_lw_attempts attempt
JOIN visualization_bim_lw_jobs job ON job.id = attempt.job_id
SET attempt.status = 'SUPERSEDED',
    attempt.lease_owner = NULL,
    attempt.lease_expires_at = NULL,
    attempt.finished_at = COALESCE(attempt.finished_at, NOW()),
    attempt.failure_code = COALESCE(attempt.failure_code, 'TARGET_SUPERSEDED'),
    attempt.failure_message = COALESCE(
        attempt.failure_message,
        'Desired target was superseded by a newer generation'
    )
WHERE job.status = 'SUPERSEDED'
  AND attempt.status IN (
      'QUEUED', 'RUNNING', 'VALIDATING', 'PUBLISHING', 'OUTCOME_UNKNOWN'
  );

ALTER TABLE visualization_bim_lw_jobs
    DROP INDEX uk_bim_lw_job_target_v68,
    MODIFY COLUMN target_generation BIGINT UNSIGNED NOT NULL,
    ADD UNIQUE KEY uk_bim_lw_job_scope_generation (
        project_id, model_id, revision_id,
        source_object_version_id, desired_profile, target_generation
    ),
    ADD CONSTRAINT chk_bim_lw_job_target_generation
        CHECK (target_generation > 0);

ALTER TABLE visualization_bim_lw_ready_pointers
    ADD COLUMN current_target_generation BIGINT UNSIGNED NULL
        AFTER current_artifact_set_id;

UPDATE visualization_bim_lw_ready_pointers pointer
JOIN visualization_bim_lw_artifact_sets artifact
  ON artifact.id = pointer.current_artifact_set_id
JOIN visualization_bim_lw_jobs job
  ON job.id = artifact.job_id
SET pointer.current_target_generation = job.target_generation;

ALTER TABLE visualization_bim_lw_ready_pointers
    MODIFY COLUMN current_target_generation BIGINT UNSIGNED NOT NULL,
    ADD CONSTRAINT chk_bim_lw_ready_target_generation
        CHECK (current_target_generation > 0);
