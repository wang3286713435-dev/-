-- BIM-LW V2 rollout cohorts and exact execution admission.
-- Conversion workers remain disabled by default. This migration stores only
-- canonical ledger identities and provider-neutral desired targets.

ALTER TABLE visualization_bim_lw_jobs
    ADD UNIQUE KEY uk_bim_lw_job_rollout_scope (
        id, project_id, model_id, file_id, revision_id,
        source_revision_object_id, source_object_version_id,
        desired_profile, package_schema_version,
        desired_worker_build_id, desired_converter_version,
        desired_config_hash, target_generation
    );

CREATE TABLE visualization_bim_lw_rollout_cohorts (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    cohort_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    stage VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cohort_version BIGINT UNSIGNED NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'APPROVED',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    approved_by VARCHAR(128) NOT NULL,
    approval_reason VARCHAR(512) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
        ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_rollout_cohort_key (cohort_key),
    UNIQUE KEY uk_bim_lw_rollout_cohort_version (cohort_version),
    UNIQUE KEY uk_bim_lw_rollout_cohort_scope (id, cohort_version),
    CONSTRAINT chk_bim_lw_rollout_cohort_key
        CHECK (cohort_key REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_rollout_cohort_version
        CHECK (cohort_version > 0),
    CONSTRAINT chk_bim_lw_rollout_cohort_stage CHECK (
        stage IN (
            'CANDIDATE', 'PILOT_2', 'PILOT_20', 'PILOT_100', 'GENERAL'
        )
    ),
    CONSTRAINT chk_bim_lw_rollout_cohort_status CHECK (
        status IN ('APPROVED', 'PAUSED', 'CLOSED')
    ),
    CONSTRAINT chk_bim_lw_rollout_cohort_actor
        CHECK (CHAR_LENGTH(TRIM(approved_by)) > 0),
    CONSTRAINT chk_bim_lw_rollout_cohort_reason
        CHECK (CHAR_LENGTH(TRIM(approval_reason)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_rollout_cohort_projects (
    cohort_id BIGINT NOT NULL,
    cohort_version BIGINT UNSIGNED NOT NULL,
    project_id BIGINT NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'ALLOWED',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    approved_by VARCHAR(128) NOT NULL,
    approval_reason VARCHAR(512) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
        ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (cohort_id, project_id),
    UNIQUE KEY uk_bim_lw_rollout_project_scope (
        cohort_id, cohort_version, project_id
    ),
    KEY idx_bim_lw_rollout_project_lookup (project_id, status, cohort_id),
    CONSTRAINT fk_bim_lw_rollout_project_cohort
        FOREIGN KEY (cohort_id, cohort_version)
        REFERENCES visualization_bim_lw_rollout_cohorts (
            id, cohort_version
        ),
    CONSTRAINT fk_bim_lw_rollout_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT chk_bim_lw_rollout_project_status CHECK (
        status IN ('ALLOWED', 'REMOVED')
    ),
    CONSTRAINT chk_bim_lw_rollout_project_actor
        CHECK (CHAR_LENGTH(TRIM(approved_by)) > 0),
    CONSTRAINT chk_bim_lw_rollout_project_reason
        CHECK (CHAR_LENGTH(TRIM(approval_reason)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_rollout_admissions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    admission_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cohort_id BIGINT NOT NULL,
    cohort_version BIGINT UNSIGNED NOT NULL,
    job_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    model_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    source_revision_object_id BIGINT NOT NULL,
    source_object_version_id BIGINT NOT NULL,
    desired_profile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    package_schema_version VARCHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    desired_worker_build_id VARCHAR(128)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    desired_converter_version VARCHAR(128)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    desired_config_hash CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_generation BIGINT UNSIGNED NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'APPROVED',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    approved_by VARCHAR(128) NOT NULL,
    approval_reason VARCHAR(512) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
        ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_rollout_admission_key (admission_key),
    UNIQUE KEY uk_bim_lw_rollout_admission_job (job_id),
    KEY idx_bim_lw_rollout_admission_status (
        status, cohort_id, project_id, updated_at
    ),
    CONSTRAINT fk_bim_lw_rollout_admission_project_allowlist
        FOREIGN KEY (cohort_id, cohort_version, project_id)
        REFERENCES visualization_bim_lw_rollout_cohort_projects (
            cohort_id, cohort_version, project_id
        ),
    CONSTRAINT fk_bim_lw_rollout_admission_job
        FOREIGN KEY (
            job_id, project_id, model_id, file_id, revision_id,
            source_revision_object_id, source_object_version_id,
            desired_profile, package_schema_version,
            desired_worker_build_id, desired_converter_version,
            desired_config_hash, target_generation
        ) REFERENCES visualization_bim_lw_jobs (
            id, project_id, model_id, file_id, revision_id,
            source_revision_object_id, source_object_version_id,
            desired_profile, package_schema_version,
            desired_worker_build_id, desired_converter_version,
            desired_config_hash, target_generation
        ),
    CONSTRAINT chk_bim_lw_rollout_admission_key
        CHECK (admission_key REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_rollout_admission_profile
        CHECK (desired_profile = 'BIM_VIEW'),
    CONSTRAINT chk_bim_lw_rollout_admission_config
        CHECK (desired_config_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_rollout_admission_generation
        CHECK (target_generation > 0),
    CONSTRAINT chk_bim_lw_rollout_admission_status CHECK (
        status IN ('APPROVED', 'PAUSED', 'REVOKED')
    ),
    CONSTRAINT chk_bim_lw_rollout_admission_actor
        CHECK (CHAR_LENGTH(TRIM(approved_by)) > 0),
    CONSTRAINT chk_bim_lw_rollout_admission_reason
        CHECK (CHAR_LENGTH(TRIM(approval_reason)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- This is an append-only decision/audit ledger. Application repositories may
-- insert decisions but never update or delete historical rows.
CREATE TABLE visualization_bim_lw_rollout_decisions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cohort_id BIGINT NOT NULL,
    admission_id BIGINT NULL,
    project_id BIGINT NULL,
    scope_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    decision_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    previous_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL,
    resulting_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expected_row_version BIGINT UNSIGNED NULL,
    resulting_row_version BIGINT UNSIGNED NOT NULL,
    actor_principal VARCHAR(128) NOT NULL,
    reason VARCHAR(512) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_rollout_decision_event (event_id),
    UNIQUE KEY uk_bim_lw_rollout_decision_idempotency (idempotency_key),
    KEY idx_bim_lw_rollout_decision_scope (
        cohort_id, admission_id, project_id, created_at
    ),
    CONSTRAINT fk_bim_lw_rollout_decision_cohort
        FOREIGN KEY (cohort_id)
        REFERENCES visualization_bim_lw_rollout_cohorts (id),
    CONSTRAINT fk_bim_lw_rollout_decision_admission
        FOREIGN KEY (admission_id)
        REFERENCES visualization_bim_lw_rollout_admissions (id),
    CONSTRAINT fk_bim_lw_rollout_decision_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT chk_bim_lw_rollout_decision_event CHECK (
        event_id REGEXP
            '^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$'
    ),
    CONSTRAINT chk_bim_lw_rollout_decision_idempotency
        CHECK (idempotency_key REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_rollout_decision_scope CHECK (
        (scope_type = 'COHORT' AND admission_id IS NULL AND project_id IS NULL)
        OR (scope_type = 'PROJECT' AND admission_id IS NULL AND project_id IS NOT NULL)
        OR (scope_type = 'ADMISSION' AND admission_id IS NOT NULL AND project_id IS NOT NULL)
    ),
    CONSTRAINT chk_bim_lw_rollout_decision_type CHECK (
        decision_type IN (
            'COHORT_APPROVED', 'COHORT_PAUSED', 'COHORT_RESUMED',
            'COHORT_CLOSED', 'PROJECT_ALLOWED', 'PROJECT_REMOVED',
            'ADMISSION_APPROVED', 'ADMISSION_PAUSED',
            'ADMISSION_RESUMED', 'ADMISSION_REVOKED'
        )
    ),
    CONSTRAINT chk_bim_lw_rollout_decision_actor
        CHECK (CHAR_LENGTH(TRIM(actor_principal)) > 0),
    CONSTRAINT chk_bim_lw_rollout_decision_reason
        CHECK (CHAR_LENGTH(TRIM(reason)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
