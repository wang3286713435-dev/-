-- Stable technical project ids remain untouched. This migration adds a
-- reusable business sequence for display and a project-managed code prefix.

ALTER TABLE core_projects
    ADD COLUMN project_sequence_no INT NULL AFTER code,
    ADD COLUMN project_code_prefix VARCHAR(64) NULL AFTER project_sequence_no;

UPDATE core_projects project
JOIN (
    SELECT id, ROW_NUMBER() OVER (ORDER BY created_at, id) AS sequence_no
    FROM core_projects
    WHERE deleted = 0
      AND status = 'ACTIVE'
      AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
) ranked ON ranked.id = project.id
SET project.project_sequence_no = ranked.sequence_no
WHERE project.project_sequence_no IS NULL;

ALTER TABLE core_projects
    ADD COLUMN active_project_sequence_no INT GENERATED ALWAYS AS (
        CASE
            WHEN deleted = 0
             AND status = 'ACTIVE'
             AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            THEN project_sequence_no
            ELSE NULL
        END
    ) STORED,
    ADD UNIQUE KEY uk_core_projects_active_sequence (active_project_sequence_no),
    ADD KEY idx_core_projects_display_identity (
        project_sequence_no, project_code_prefix, deleted
    ),
    ADD CONSTRAINT chk_core_projects_sequence_positive
        CHECK (project_sequence_no IS NULL OR project_sequence_no > 0),
    ADD CONSTRAINT chk_core_projects_code_prefix
        CHECK (
            project_code_prefix IS NULL
            OR CHAR_LENGTH(TRIM(project_code_prefix)) BETWEEN 1 AND 64
        );

CREATE TABLE core_project_sequence_assignments (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    assignment_version BIGINT NOT NULL,
    sequence_no INT NOT NULL,
    assignment_status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    active_project_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN assignment_status = 'ACTIVE' THEN project_id ELSE NULL END
    ) STORED,
    active_sequence_no INT GENERATED ALWAYS AS (
        CASE WHEN assignment_status = 'ACTIVE' THEN sequence_no ELSE NULL END
    ) STORED,
    assigned_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    released_at TIMESTAMP(6) NULL,
    created_by BIGINT NULL,
    released_by BIGINT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_core_project_sequence_assignment_version (
        project_id, assignment_version
    ),
    UNIQUE KEY uk_core_project_sequence_assignment_active_project (
        active_project_id
    ),
    UNIQUE KEY uk_core_project_sequence_assignment_active_sequence (
        active_sequence_no
    ),
    KEY idx_core_project_sequence_assignment_active (
        sequence_no, assignment_status
    ),
    CONSTRAINT fk_core_project_sequence_assignment_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_core_project_sequence_assignment_creator
        FOREIGN KEY (created_by) REFERENCES core_users (id),
    CONSTRAINT fk_core_project_sequence_assignment_releaser
        FOREIGN KEY (released_by) REFERENCES core_users (id),
    CONSTRAINT chk_core_project_sequence_assignment_sequence
        CHECK (sequence_no > 0),
    CONSTRAINT chk_core_project_sequence_assignment_version
        CHECK (assignment_version > 0),
    CONSTRAINT chk_core_project_sequence_assignment_status
        CHECK (assignment_status IN ('ACTIVE', 'RELEASED')),
    CONSTRAINT chk_core_project_sequence_assignment_release
        CHECK (
            (assignment_status = 'ACTIVE' AND released_at IS NULL AND released_by IS NULL)
            OR (assignment_status = 'RELEASED' AND released_at IS NOT NULL)
        )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO core_project_sequence_assignments (
    project_id, assignment_version, sequence_no, assignment_status,
    assigned_at, created_by
)
SELECT id, 1, project_sequence_no, 'ACTIVE', COALESCE(created_at, CURRENT_TIMESTAMP(6)), created_by
FROM core_projects
WHERE active_project_sequence_no IS NOT NULL;

CREATE TABLE core_project_sequence_allocator (
    id TINYINT PRIMARY KEY,
    row_version BIGINT NOT NULL DEFAULT 1,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT chk_core_project_sequence_allocator_singleton CHECK (id = 1),
    CONSTRAINT chk_core_project_sequence_allocator_version CHECK (row_version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO core_project_sequence_allocator (id, row_version)
VALUES (1, 1);

INSERT INTO core_permissions (code, name, module_code)
SELECT 'CORE_PROJECT_IDENTITY_MANAGE', '维护项目展示编号', 'core'
WHERE NOT EXISTS (
    SELECT 1
    FROM core_permissions
    WHERE code = 'CORE_PROJECT_IDENTITY_MANAGE'
);

UPDATE core_permissions
SET name = '维护项目展示编号',
    module_code = 'core',
    deleted = 0
WHERE code = 'CORE_PROJECT_IDENTITY_MANAGE';

INSERT INTO core_role_permissions (
    role_id, permission_id, data_scope, created_by, updated_by, deleted
)
SELECT role.id, permission.id, 'PROJECT', NULL, NULL, 0
FROM core_roles role
JOIN core_permissions permission
  ON permission.code = 'CORE_PROJECT_IDENTITY_MANAGE'
 AND permission.deleted = 0
WHERE role.code IN ('PROJECT_OWNER', 'PROJECT_ADMIN')
  AND role.deleted = 0
ON DUPLICATE KEY UPDATE
    data_scope = VALUES(data_scope),
    updated_by = VALUES(updated_by),
    deleted = 0;
