-- BIM-LW V2 scope and desired-target hardening.
-- V67 is immutable. This additive migration fails closed when legacy projection
-- rows cannot be proven to belong to the same project/model/file scope.

ALTER TABLE visualization_bim_lw_jobs
    ADD COLUMN desired_worker_build_id VARCHAR(128)
        CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER package_schema_version,
    ADD COLUMN desired_converter_version VARCHAR(128)
        CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER desired_worker_build_id,
    ADD COLUMN desired_config_hash CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER desired_converter_version;

ALTER TABLE visualization_bim_lw_attempts
    ADD COLUMN converter_version VARCHAR(128)
        CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER worker_build_id;

UPDATE visualization_bim_lw_attempts
SET converter_version = 'legacy-v67-unbound';

UPDATE visualization_bim_lw_jobs job
LEFT JOIN (
    SELECT attempt.job_id,
           attempt.worker_build_id,
           attempt.converter_version,
           attempt.config_digest
    FROM visualization_bim_lw_attempts attempt
    JOIN (
        SELECT job_id, MIN(id) AS first_attempt_id
        FROM visualization_bim_lw_attempts
        GROUP BY job_id
    ) first_attempt
      ON first_attempt.job_id = attempt.job_id
     AND first_attempt.first_attempt_id = attempt.id
) desired
  ON desired.job_id = job.id
LEFT JOIN (
    SELECT job_id,
           COUNT(DISTINCT CONCAT_WS(
               ':', worker_build_id, config_digest
           )) AS execution_target_count
    FROM visualization_bim_lw_attempts
    GROUP BY job_id
) history
  ON history.job_id = job.id
SET job.desired_worker_build_id = COALESCE(
        NULLIF(desired.worker_build_id, ''),
        'legacy-v67-unbound'
    ),
    job.desired_converter_version = 'legacy-v67-unbound',
    job.desired_config_hash = COALESCE(
        NULLIF(desired.config_digest, ''),
        SHA2(CONCAT('legacy-v67:', job.job_key), 256)
    ),
    job.status = CASE
        WHEN desired.job_id IS NULL OR history.execution_target_count > 1
            THEN 'SUPERSEDED'
        ELSE job.status
    END;

ALTER TABLE visualization_bim_lw_jobs
    MODIFY COLUMN desired_worker_build_id VARCHAR(128)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    MODIFY COLUMN desired_converter_version VARCHAR(128)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    MODIFY COLUMN desired_config_hash CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    ADD UNIQUE KEY uk_bim_lw_job_target_v68 (
        project_id, model_id, revision_id, source_object_version_id,
        desired_profile, package_schema_version,
        desired_worker_build_id, desired_converter_version, desired_config_hash
    ),
    ADD CONSTRAINT chk_bim_lw_job_desired_worker
        CHECK (desired_worker_build_id <> ''),
    ADD CONSTRAINT chk_bim_lw_job_desired_converter
        CHECK (desired_converter_version <> ''),
    ADD CONSTRAINT chk_bim_lw_job_desired_config
        CHECK (desired_config_hash REGEXP '^[0-9a-f]{64}$');

ALTER TABLE visualization_bim_lw_attempts
    MODIFY COLUMN converter_version VARCHAR(128)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    ADD CONSTRAINT chk_bim_lw_attempt_converter
        CHECK (converter_version <> '');

-- Historical V67 attempts are immutable execution facts and may legitimately
-- differ after provider fallback or old worker/config changes. V68 therefore
-- does not retrofit a target FK onto them. New attempts are checked against the
-- desired job target by BimLwV2PublicationRepository before insert.

ALTER TABLE visualization_bim_lw_jobs
    DROP INDEX uk_bim_lw_job_target;

ALTER TABLE visualization_bim_lw_artifact_sets
    ADD UNIQUE KEY uk_bim_lw_artifact_projection_scope (
        id, project_id, model_id, file_id
    );

ALTER TABLE visualization_bim_lw_component_identities
    ADD UNIQUE KEY uk_bim_lw_component_identity_scope (
        id, project_id, model_id, file_id
    );

ALTER TABLE visualization_bim_lw_component_projection_rows
    ADD COLUMN project_id BIGINT NULL AFTER artifact_set_id,
    ADD COLUMN model_id BIGINT NULL AFTER project_id,
    ADD COLUMN file_id BIGINT NULL AFTER model_id;

UPDATE visualization_bim_lw_component_projection_rows projection
JOIN visualization_bim_lw_artifact_sets artifact
  ON artifact.id = projection.artifact_set_id
SET projection.project_id = artifact.project_id,
    projection.model_id = artifact.model_id,
    projection.file_id = artifact.file_id;

ALTER TABLE visualization_bim_lw_component_projection_rows
    MODIFY COLUMN project_id BIGINT NOT NULL,
    MODIFY COLUMN model_id BIGINT NOT NULL,
    MODIFY COLUMN file_id BIGINT NOT NULL,
    ADD KEY idx_bim_lw_projection_set_scope (
        artifact_set_id, project_id, model_id, file_id
    ),
    ADD KEY idx_bim_lw_projection_identity_scope (
        component_identity_id, project_id, model_id, file_id
    ),
    ADD CONSTRAINT fk_bim_lw_projection_row_set_scope
        FOREIGN KEY (artifact_set_id, project_id, model_id, file_id)
        REFERENCES visualization_bim_lw_artifact_sets (
            id, project_id, model_id, file_id
        ),
    ADD CONSTRAINT fk_bim_lw_projection_row_identity_scope
        FOREIGN KEY (component_identity_id, project_id, model_id, file_id)
        REFERENCES visualization_bim_lw_component_identities (
            id, project_id, model_id, file_id
        );

ALTER TABLE visualization_bim_lw_component_projection_rows
    DROP FOREIGN KEY fk_bim_lw_projection_row_set,
    DROP FOREIGN KEY fk_bim_lw_projection_row_identity;

-- Adding the VISUAL-only check validates existing rows before the wider V67
-- constraint is removed. Any legacy COLLAB pointer therefore blocks migration.
ALTER TABLE visualization_bim_lw_ready_pointers
    ADD CONSTRAINT chk_bim_lw_ready_visual_only
        CHECK (readiness_level = 'VISUAL');

ALTER TABLE visualization_bim_lw_ready_pointers
    DROP CHECK chk_bim_lw_ready_level;
