-- DataHub-owned project contract and six-stage receivables ledger.
-- Existing business summaries remain unchanged until an authorized user saves
-- a complete six-stage allocation through the application service.

ALTER TABLE core_project_business_profiles
    ADD COLUMN payment_reminder_lead_days TINYINT NOT NULL DEFAULT 3
        AFTER expected_payment_date,
    ADD CONSTRAINT chk_project_business_profile_reminder_lead
        CHECK (payment_reminder_lead_days IN (0, 3, 7));

CREATE TABLE core_project_payment_stages (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    stage_no TINYINT NOT NULL,
    stage_name VARCHAR(128) NOT NULL,
    planned_percent DECIMAL(5, 2) NOT NULL,
    received_percent DECIMAL(5, 2) NOT NULL DEFAULT 0,
    row_version BIGINT NOT NULL DEFAULT 1,
    deleted TINYINT NOT NULL DEFAULT 0,
    active_stage_no TINYINT GENERATED ALWAYS AS (
        CASE WHEN deleted = 0 THEN stage_no ELSE NULL END
    ) STORED,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    UNIQUE KEY uk_project_payment_stage_active (project_id, active_stage_no),
    KEY idx_project_payment_stage_project (project_id, deleted, stage_no),
    CONSTRAINT fk_project_payment_stage_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_project_payment_stage_creator
        FOREIGN KEY (created_by) REFERENCES core_users (id),
    CONSTRAINT fk_project_payment_stage_updater
        FOREIGN KEY (updated_by) REFERENCES core_users (id),
    CONSTRAINT chk_project_payment_stage_no CHECK (stage_no BETWEEN 1 AND 6),
    CONSTRAINT chk_project_payment_stage_name CHECK (CHAR_LENGTH(TRIM(stage_name)) > 0),
    CONSTRAINT chk_project_payment_stage_planned
        CHECK (planned_percent BETWEEN 0 AND 100),
    CONSTRAINT chk_project_payment_stage_received
        CHECK (received_percent BETWEEN 0 AND planned_percent),
    CONSTRAINT chk_project_payment_stage_row_version CHECK (row_version > 0),
    CONSTRAINT chk_project_payment_stage_deleted CHECK (deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO core_permissions (code, name, module_code)
SELECT 'PROJECT_CONTRACT:VIEW', '查看项目合同额', 'data-steward'
WHERE NOT EXISTS (
    SELECT 1
    FROM core_permissions
    WHERE code = 'PROJECT_CONTRACT:VIEW'
);

INSERT INTO core_permissions (code, name, module_code)
SELECT 'PROJECT_CONTRACT:MANAGE', '维护项目合同额', 'data-steward'
WHERE NOT EXISTS (
    SELECT 1
    FROM core_permissions
    WHERE code = 'PROJECT_CONTRACT:MANAGE'
);

UPDATE core_permissions
SET name = CASE code
        WHEN 'PROJECT_CONTRACT:VIEW' THEN '查看项目合同额'
        ELSE '维护项目合同额'
    END,
    module_code = 'data-steward',
    deleted = 0
WHERE code IN ('PROJECT_CONTRACT:VIEW', 'PROJECT_CONTRACT:MANAGE');

INSERT INTO core_role_permissions (
    role_id, permission_id, data_scope, created_by, updated_by, deleted
)
SELECT role.id, permission.id, 'PROJECT', NULL, NULL, 0
FROM core_roles role
JOIN core_permissions permission
  ON permission.code IN ('PROJECT_CONTRACT:VIEW', 'PROJECT_CONTRACT:MANAGE')
 AND permission.deleted = 0
WHERE role.code IN ('PROJECT_OWNER', 'PROJECT_ADMIN')
  AND role.deleted = 0
ON DUPLICATE KEY UPDATE
    data_scope = VALUES(data_scope),
    updated_by = VALUES(updated_by),
    deleted = 0;
