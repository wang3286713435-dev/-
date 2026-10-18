-- BIM-LW automatic discovery, policy and stable priority control plane.
-- All policies start disabled. This migration creates no jobs or attempts.

CREATE TABLE visualization_bim_lw_global_automation_policy (
    singleton_id TINYINT UNSIGNED PRIMARY KEY,
    enabled TINYINT(1) NOT NULL DEFAULT 0,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    updated_by_user_id BIGINT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT chk_bim_lw_global_policy_singleton CHECK (singleton_id = 1),
    CONSTRAINT chk_bim_lw_global_policy_enabled CHECK (enabled IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO visualization_bim_lw_global_automation_policy (
    singleton_id, enabled, row_version
) VALUES (1, 0, 0);

CREATE TABLE visualization_bim_lw_project_automation_policies (
    project_id BIGINT PRIMARY KEY,
    enabled TINYINT(1) NOT NULL DEFAULT 0,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    updated_by_user_id BIGINT NOT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_bim_lw_project_policy_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT chk_bim_lw_project_policy_enabled CHECK (enabled IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_automation_policy_decisions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scope_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NULL,
    previous_enabled TINYINT(1) NOT NULL,
    resulting_enabled TINYINT(1) NOT NULL,
    expected_row_version BIGINT UNSIGNED NOT NULL,
    resulting_row_version BIGINT UNSIGNED NOT NULL,
    actor_user_id BIGINT NOT NULL,
    reason VARCHAR(512) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_policy_decision_event (event_id),
    UNIQUE KEY uk_bim_lw_policy_decision_idempotency (idempotency_key),
    KEY idx_bim_lw_policy_decision_project (project_id, created_at, id),
    CONSTRAINT fk_bim_lw_policy_decision_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT chk_bim_lw_policy_decision_scope CHECK (
        (scope_type = 'GLOBAL' AND project_id IS NULL)
        OR (scope_type = 'PROJECT' AND project_id IS NOT NULL)
    ),
    CONSTRAINT chk_bim_lw_policy_decision_values CHECK (
        previous_enabled IN (0, 1) AND resulting_enabled IN (0, 1)
    ),
    CONSTRAINT chk_bim_lw_policy_decision_idempotency
        CHECK (idempotency_key REGEXP '^[0-9a-f]{64}$')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE visualization_bim_lw_jobs
    ADD COLUMN priority_class VARCHAR(24)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'LEGACY'
        AFTER status,
    ADD COLUMN request_origin VARCHAR(16)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'LEGACY'
        AFTER priority_class,
    ADD COLUMN requested_by_user_id BIGINT NULL AFTER request_origin,
    ADD COLUMN first_queued_at TIMESTAMP NULL AFTER requested_by_user_id,
    ADD COLUMN priority_boosted_at TIMESTAMP NULL AFTER first_queued_at,
    ADD COLUMN priority_rank TINYINT UNSIGNED
        GENERATED ALWAYS AS (
            CASE priority_class
                WHEN 'MANUAL_HIGH' THEN 0
                WHEN 'AUTO_NORMAL' THEN 1
                ELSE 2
            END
        ) STORED AFTER priority_boosted_at;

UPDATE visualization_bim_lw_jobs
SET first_queued_at = created_at
WHERE first_queued_at IS NULL;

ALTER TABLE visualization_bim_lw_jobs
    MODIFY COLUMN first_queued_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD KEY idx_bim_lw_job_stable_claim (
        status, priority_rank, first_queued_at, id
    ),
    ADD CONSTRAINT chk_bim_lw_job_priority CHECK (
        priority_class IN ('MANUAL_HIGH', 'AUTO_NORMAL', 'LEGACY')
    ),
    ADD CONSTRAINT chk_bim_lw_job_origin CHECK (
        request_origin IN ('MANUAL', 'AUTO', 'LEGACY')
    ),
    ADD CONSTRAINT chk_bim_lw_job_request_actor CHECK (
        (request_origin = 'MANUAL' AND requested_by_user_id IS NOT NULL)
        OR (request_origin IN ('AUTO', 'LEGACY'))
    );

CREATE TABLE visualization_bim_lw_priority_decisions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    idempotency_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    job_id BIGINT NOT NULL,
    previous_priority VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    resulting_priority VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_user_id BIGINT NOT NULL,
    reason VARCHAR(512) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_priority_idempotency (idempotency_key),
    KEY idx_bim_lw_priority_job (job_id, created_at, id),
    CONSTRAINT fk_bim_lw_priority_job FOREIGN KEY (job_id)
        REFERENCES visualization_bim_lw_jobs (id),
    CONSTRAINT chk_bim_lw_priority_values CHECK (
        previous_priority IN ('MANUAL_HIGH', 'AUTO_NORMAL', 'LEGACY')
        AND resulting_priority = 'MANUAL_HIGH'
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_auto_discovery_events (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    event_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    source_revision_object_id BIGINT NOT NULL,
    source_object_version_id BIGINT NOT NULL,
    state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    job_id BIGINT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_discovery_event (event_key),
    KEY idx_bim_lw_discovery_project (project_id, state, id),
    CONSTRAINT fk_bim_lw_discovery_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_bim_lw_discovery_job
        FOREIGN KEY (job_id) REFERENCES visualization_bim_lw_jobs (id),
    CONSTRAINT chk_bim_lw_discovery_key
        CHECK (event_key REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_discovery_state CHECK (
        state IN ('RECEIVED', 'SUBMITTED', 'SKIPPED', 'FAILED')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_auto_discovery_cursors (
    project_id BIGINT PRIMARY KEY,
    cursor_file_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_bim_lw_discovery_cursor_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
