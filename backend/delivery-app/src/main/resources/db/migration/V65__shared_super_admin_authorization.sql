-- Candidate-only shared SUPER_ADMIN authorization baseline.
-- V62-V64 remain reserved for M3Y/FM and must land before any formal V65 release.

ALTER TABLE core_users
    ADD COLUMN auth_version BIGINT NOT NULL DEFAULT 1 AFTER status,
    ADD CONSTRAINT chk_core_users_auth_version CHECK (auth_version > 0);

CREATE TABLE core_system_roles (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    deleted TINYINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_core_system_roles_code (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE core_user_system_roles (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    system_role_id BIGINT NOT NULL,
    assignment_source VARCHAR(32) NOT NULL DEFAULT 'MANUAL',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    deleted TINYINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_core_user_system_role (user_id, system_role_id),
    KEY idx_core_user_system_role_active (user_id, deleted),
    CONSTRAINT fk_core_usr_user FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT fk_core_usr_role FOREIGN KEY (system_role_id) REFERENCES core_system_roles (id),
    CONSTRAINT chk_core_usr_source CHECK (assignment_source IN ('BOOTSTRAP', 'MANUAL'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE core_user_project_roles
    ADD COLUMN grant_source VARCHAR(32) NOT NULL DEFAULT 'MANUAL' AFTER role_id,
    DROP INDEX uk_core_upr_user_project_role,
    ADD UNIQUE KEY uk_core_upr_user_project_role_source (
        user_id, project_id, role_id, grant_source
    ),
    ADD KEY idx_core_upr_source_active (user_id, grant_source, deleted),
    ADD CONSTRAINT chk_core_upr_grant_source
        CHECK (grant_source IN ('MANUAL', 'SYSTEM_SUPER_ADMIN'));

ALTER TABLE mobile_device_sessions
    ADD COLUMN user_auth_version BIGINT NOT NULL DEFAULT 1 AFTER user_id,
    ADD KEY idx_mobile_device_user_auth (user_id, user_auth_version, status);

UPDATE mobile_device_sessions session
JOIN core_users employee ON employee.id = session.user_id
SET session.user_auth_version = employee.auth_version;

INSERT INTO core_system_roles (code, name, created_by, updated_by)
SELECT 'SUPER_ADMIN', '超级管理员', NULL, NULL
WHERE NOT EXISTS (
    SELECT 1 FROM core_system_roles
    WHERE code = 'SUPER_ADMIN'
);

INSERT INTO core_user_system_roles (
    user_id, system_role_id, assignment_source, created_by, updated_by
)
SELECT employee.id, role.id, 'BOOTSTRAP', employee.id, employee.id
FROM core_users employee
JOIN core_system_roles role ON role.code = 'SUPER_ADMIN' AND role.deleted = 0
WHERE LOWER(employee.username) IN ('admin', 'platform.admin')
  AND employee.account_type = 'COMPANY'
  AND employee.status = 'ACTIVE'
  AND employee.deleted = 0
ON DUPLICATE KEY UPDATE
    assignment_source = VALUES(assignment_source),
    deleted = 0,
    updated_by = VALUES(updated_by);

INSERT INTO core_user_project_roles (
    user_id, project_id, role_id, grant_source, created_by, updated_by, deleted
)
SELECT assignment.user_id, project.id, project_admin.id,
       'SYSTEM_SUPER_ADMIN', assignment.user_id, assignment.user_id, 0
FROM core_user_system_roles assignment
JOIN core_system_roles system_role
  ON system_role.id = assignment.system_role_id
 AND system_role.code = 'SUPER_ADMIN'
 AND system_role.deleted = 0
JOIN core_users employee
  ON employee.id = assignment.user_id
 AND employee.status = 'ACTIVE'
 AND employee.deleted = 0
JOIN core_projects project
  ON project.status = 'ACTIVE'
 AND project.deleted = 0
 AND COALESCE(project.asset_status, 'ACTIVE') <> 'ARCHIVED'
JOIN core_roles project_admin
  ON project_admin.code = 'PROJECT_ADMIN'
 AND project_admin.deleted = 0
WHERE assignment.deleted = 0
ON DUPLICATE KEY UPDATE
    deleted = 0,
    updated_by = VALUES(updated_by);
