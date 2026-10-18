-- DataHub-owned unified authorization inheritance and deny-only exceptions.
-- This migration does not fan out system access into project grant rows.

INSERT INTO core_system_roles (code, name, created_by, updated_by, deleted)
VALUES ('COMPANY_MANAGEMENT', '公司管理层', NULL, NULL, 0)
ON DUPLICATE KEY UPDATE
    name = VALUES(name),
    updated_by = VALUES(updated_by),
    deleted = 0;

CREATE TABLE core_organization_unit_system_roles (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    organization_unit_id BIGINT NOT NULL,
    system_role_id BIGINT NOT NULL,
    assignment_source VARCHAR(32) NOT NULL DEFAULT 'SUPER_ADMIN_CONFIGURATION',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    revoked_at TIMESTAMP(6) NULL,
    revoked_by BIGINT NULL,
    deleted TINYINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_core_org_system_role (organization_unit_id, system_role_id),
    KEY idx_core_org_system_role_active (organization_unit_id, deleted),
    KEY idx_core_org_system_role_role (system_role_id, deleted),
    CONSTRAINT fk_core_org_system_role_org
        FOREIGN KEY (organization_unit_id) REFERENCES core_organization_units (id),
    CONSTRAINT fk_core_org_system_role_role
        FOREIGN KEY (system_role_id) REFERENCES core_system_roles (id),
    CONSTRAINT fk_core_org_system_role_revoker
        FOREIGN KEY (revoked_by) REFERENCES core_users (id),
    CONSTRAINT chk_core_org_system_role_source
        CHECK (assignment_source IN ('SUPER_ADMIN_CONFIGURATION')),
    CONSTRAINT chk_core_org_system_role_deleted CHECK (deleted IN (0, 1)),
    CONSTRAINT chk_core_org_system_role_revocation
        CHECK (
            (deleted = 0 AND revoked_at IS NULL AND revoked_by IS NULL)
            OR (deleted = 1 AND revoked_at IS NOT NULL AND revoked_by IS NOT NULL)
        )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE core_user_permission_denials (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    permission_id BIGINT NOT NULL,
    project_id BIGINT NULL,
    project_scope_id BIGINT GENERATED ALWAYS AS (COALESCE(project_id, 0)) STORED,
    reason VARCHAR(512) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    created_by BIGINT NOT NULL,
    updated_by BIGINT NOT NULL,
    revoked_at TIMESTAMP(6) NULL,
    revoked_by BIGINT NULL,
    deleted TINYINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_core_user_permission_denial (
        user_id, permission_id, project_scope_id
    ),
    KEY idx_core_user_permission_denial_active (user_id, project_id, deleted),
    KEY idx_core_user_permission_denial_permission (permission_id, deleted),
    CONSTRAINT fk_core_user_permission_denial_user
        FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT fk_core_user_permission_denial_permission
        FOREIGN KEY (permission_id) REFERENCES core_permissions (id),
    CONSTRAINT fk_core_user_permission_denial_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_core_user_permission_denial_creator
        FOREIGN KEY (created_by) REFERENCES core_users (id),
    CONSTRAINT fk_core_user_permission_denial_updater
        FOREIGN KEY (updated_by) REFERENCES core_users (id),
    CONSTRAINT fk_core_user_permission_denial_revoker
        FOREIGN KEY (revoked_by) REFERENCES core_users (id),
    CONSTRAINT chk_core_user_permission_denial_reason
        CHECK (CHAR_LENGTH(TRIM(reason)) > 0),
    CONSTRAINT chk_core_user_permission_denial_deleted CHECK (deleted IN (0, 1)),
    CONSTRAINT chk_core_user_permission_denial_revocation
        CHECK (
            (deleted = 0 AND revoked_at IS NULL AND revoked_by IS NULL)
            OR (deleted = 1 AND revoked_at IS NOT NULL AND revoked_by IS NOT NULL)
        )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE core_user_project_denials (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    reason VARCHAR(512) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    created_by BIGINT NOT NULL,
    updated_by BIGINT NOT NULL,
    revoked_at TIMESTAMP(6) NULL,
    revoked_by BIGINT NULL,
    deleted TINYINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_core_user_project_denial (user_id, project_id),
    KEY idx_core_user_project_denial_project (project_id, deleted),
    CONSTRAINT fk_core_user_project_denial_user
        FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT fk_core_user_project_denial_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_core_user_project_denial_creator
        FOREIGN KEY (created_by) REFERENCES core_users (id),
    CONSTRAINT fk_core_user_project_denial_updater
        FOREIGN KEY (updated_by) REFERENCES core_users (id),
    CONSTRAINT fk_core_user_project_denial_revoker
        FOREIGN KEY (revoked_by) REFERENCES core_users (id),
    CONSTRAINT chk_core_user_project_denial_reason
        CHECK (CHAR_LENGTH(TRIM(reason)) > 0),
    CONSTRAINT chk_core_user_project_denial_deleted CHECK (deleted IN (0, 1)),
    CONSTRAINT chk_core_user_project_denial_revocation
        CHECK (
            (deleted = 0 AND revoked_at IS NULL AND revoked_by IS NULL)
            OR (deleted = 1 AND revoked_at IS NOT NULL AND revoked_by IS NOT NULL)
        )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
