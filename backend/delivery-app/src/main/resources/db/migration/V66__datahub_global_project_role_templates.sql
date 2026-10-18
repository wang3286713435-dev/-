-- DataHub-owned reusable project role template baseline.
-- Existing project assignments remain untouched until AUTH-RBAC-2 performs
-- an explicit, transactional compatibility migration.

ALTER TABLE core_roles
    ADD COLUMN description VARCHAR(255) NULL AFTER name,
    ADD COLUMN template_type VARCHAR(32) NOT NULL DEFAULT 'LEGACY' AFTER description,
    ADD COLUMN template_status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE' AFTER template_type,
    ADD COLUMN is_protected TINYINT NOT NULL DEFAULT 0 AFTER template_status,
    ADD COLUMN sort_order INT NOT NULL DEFAULT 0 AFTER is_protected,
    ADD KEY idx_core_roles_template_catalog (
        template_type, template_status, sort_order, deleted
    ),
    ADD CONSTRAINT chk_core_roles_template_type
        CHECK (template_type IN ('SYSTEM_DEFAULT', 'CUSTOM', 'LEGACY')),
    ADD CONSTRAINT chk_core_roles_template_status
        CHECK (template_status IN ('ACTIVE', 'DISABLED')),
    ADD CONSTRAINT chk_core_roles_protected
        CHECK (is_protected IN (0, 1));

ALTER TABLE core_role_permissions
    ADD COLUMN data_scope VARCHAR(32) NOT NULL DEFAULT 'PROJECT' AFTER permission_id,
    ADD CONSTRAINT chk_core_role_permissions_data_scope
        CHECK (data_scope IN ('SELF', 'UNIT', 'DISCIPLINE', 'SHARED', 'PROJECT'));

CREATE TABLE core_role_aliases (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    alias_code VARCHAR(64) NOT NULL,
    canonical_role_code VARCHAR(64) NOT NULL,
    source_platform VARCHAR(32) NOT NULL DEFAULT 'DATAHUB',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    deleted TINYINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_core_role_aliases_alias (alias_code),
    KEY idx_core_role_aliases_canonical (canonical_role_code, deleted),
    CONSTRAINT fk_core_role_aliases_canonical
        FOREIGN KEY (canonical_role_code) REFERENCES core_roles (code),
    CONSTRAINT chk_core_role_aliases_source
        CHECK (source_platform IN ('DATAHUB', 'COLLAB', 'LEGACY')),
    CONSTRAINT chk_core_role_aliases_deleted CHECK (deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

UPDATE core_roles
SET template_type = 'LEGACY',
    template_status = 'ACTIVE',
    is_protected = 1
WHERE code IN ('PROJECT_ADMIN', 'DELIVERY_ENGINEER', 'PROJECT_VIEWER');

INSERT INTO core_roles (
    code, name, description, template_type, template_status,
    is_protected, sort_order
) VALUES
    (
        'PROJECT_OWNER', '项目负责人',
        '管理项目成员、主数据、交付、BIM 和项目经营信息',
        'SYSTEM_DEFAULT', 'ACTIVE', 1, 10
    ),
    (
        'BIM_LEAD', 'BIM 负责人',
        '管理模型版本、轻量化、BIM 协作及相关文件',
        'SYSTEM_DEFAULT', 'ACTIVE', 1, 20
    ),
    (
        'DELIVERY_MEMBER', '交付人员',
        '维护交付文件、版本和提交过程',
        'SYSTEM_DEFAULT', 'ACTIVE', 1, 30
    ),
    (
        'PARTICIPANT', '参与者',
        '处理本人职责范围内的文件、模型和交付事项',
        'SYSTEM_DEFAULT', 'ACTIVE', 1, 40
    ),
    (
        'OBSERVER', '观察者',
        '只读查看被授权项目的共享内容',
        'SYSTEM_DEFAULT', 'ACTIVE', 1, 50
    )
ON DUPLICATE KEY UPDATE
    name = VALUES(name),
    description = VALUES(description),
    template_type = VALUES(template_type),
    template_status = VALUES(template_status),
    is_protected = VALUES(is_protected),
    sort_order = VALUES(sort_order),
    deleted = 0;

INSERT INTO core_role_aliases (
    alias_code, canonical_role_code, source_platform
) VALUES
    ('PROJECT_ADMIN', 'PROJECT_OWNER', 'DATAHUB'),
    ('DELIVERY_ENGINEER', 'DELIVERY_MEMBER', 'DATAHUB'),
    ('PROJECT_VIEWER', 'OBSERVER', 'DATAHUB'),
    ('DOCUMENT_CONTROLLER', 'DELIVERY_MEMBER', 'COLLAB')
ON DUPLICATE KEY UPDATE
    canonical_role_code = VALUES(canonical_role_code),
    source_platform = VALUES(source_platform),
    deleted = 0;

-- Preserve proven DataHub permissions for the direct compatibility templates.
INSERT INTO core_role_permissions (
    role_id, permission_id, data_scope, created_by, updated_by, deleted
)
SELECT canonical.id, assignment.permission_id, assignment.data_scope,
       assignment.created_by, assignment.updated_by, 0
FROM core_roles canonical
JOIN core_role_aliases alias
  ON alias.canonical_role_code = canonical.code
 AND alias.deleted = 0
JOIN core_roles legacy
  ON legacy.code = alias.alias_code
 AND legacy.deleted = 0
JOIN core_role_permissions assignment
  ON assignment.role_id = legacy.id
 AND assignment.deleted = 0
JOIN core_permissions permission
  ON permission.id = assignment.permission_id
 AND permission.deleted = 0
WHERE canonical.code IN ('PROJECT_OWNER', 'DELIVERY_MEMBER', 'OBSERVER')
  AND NOT (
      canonical.code = 'OBSERVER'
      AND permission.code IN ('DATA_STEWARD_FIELD_UPLOAD')
  )
ON DUPLICATE KEY UPDATE
    data_scope = VALUES(data_scope),
    updated_by = VALUES(updated_by),
    deleted = 0;

-- BIM lead receives only explicit model, preview, project-read and related
-- master-data capabilities. Project business amounts are intentionally absent.
INSERT INTO core_role_permissions (
    role_id, permission_id, data_scope, deleted
)
SELECT role.id, permission.id, 'PROJECT', 0
FROM core_roles role
JOIN core_permissions permission
  ON permission.deleted = 0
 AND permission.code IN (
     'WORKCENTER_HOME_VIEW',
     'WORKCENTER_DASHBOARD_VIEW',
     'CORE_PROJECT_SWITCH',
     'CORE_USER_READ',
     'DATA_STEWARD_ASSET_READ',
     'DATA_STEWARD_FILE_READ',
     'DATA_STEWARD_FILE_PREVIEW',
     'DATA_STEWARD_FILE_DOWNLOAD',
     'DATA_STEWARD_FILE_MANAGE',
     'DATA_STEWARD_MODEL_READ',
     'DATA_STEWARD_MODEL_MANAGE',
     'MASTERDATA_SECTION_READ',
     'MASTERDATA_NODE_TYPE_READ',
     'MASTERDATA_DELIVERABLE_READ',
     'MASTERDATA_DIR_TEMPLATE_READ',
     'WORKCENTER_DELIVERY_READ',
     'VISUALIZATION_WORKBENCH_VIEW',
     'VISUALIZATION_LIGHTWEIGHT_REQUEST'
 )
WHERE role.code = 'BIM_LEAD'
  AND role.deleted = 0
ON DUPLICATE KEY UPDATE
    data_scope = VALUES(data_scope),
    deleted = 0;

-- Participants can read project context but their write/request capabilities
-- are constrained to SELF until AUTH-RBAC-2 introduces the unified evaluator.
INSERT INTO core_role_permissions (
    role_id, permission_id, data_scope, deleted
)
SELECT role.id, permission.id, 'PROJECT', 0
FROM core_roles role
JOIN core_permissions permission
  ON permission.deleted = 0
 AND permission.code IN (
     'WORKCENTER_HOME_VIEW',
     'WORKCENTER_DASHBOARD_VIEW',
     'CORE_PROJECT_SWITCH',
     'CORE_USER_READ',
     'DATA_STEWARD_ASSET_READ',
     'DATA_STEWARD_FILE_READ',
     'DATA_STEWARD_FILE_PREVIEW',
     'DATA_STEWARD_FILE_DOWNLOAD',
     'DATA_STEWARD_MODEL_READ',
     'MASTERDATA_SECTION_READ',
     'MASTERDATA_NODE_TYPE_READ',
     'MASTERDATA_DELIVERABLE_READ',
     'MASTERDATA_DIR_TEMPLATE_READ',
     'WORKCENTER_DELIVERY_READ',
     'VISUALIZATION_WORKBENCH_VIEW'
 )
WHERE role.code = 'PARTICIPANT'
  AND role.deleted = 0
ON DUPLICATE KEY UPDATE
    data_scope = VALUES(data_scope),
    deleted = 0;

INSERT INTO core_role_permissions (
    role_id, permission_id, data_scope, deleted
)
SELECT role.id, permission.id, 'SELF', 0
FROM core_roles role
JOIN core_permissions permission
  ON permission.deleted = 0
 AND permission.code IN (
     'DATA_STEWARD_FILE_MANAGE',
     'DATA_STEWARD_FIELD_UPLOAD',
     'VISUALIZATION_LIGHTWEIGHT_REQUEST'
 )
WHERE role.code = 'PARTICIPANT'
  AND role.deleted = 0
ON DUPLICATE KEY UPDATE
    data_scope = VALUES(data_scope),
    deleted = 0;
