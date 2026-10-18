-- Collab M1 grants the existing shared file commands to active internal
-- system-role templates. Custom, observer and external roles remain unchanged.

INSERT INTO collab_role_permissions (
    project_id, role_id, module_code, action_code, data_scope, created_by
)
SELECT
    role.project_id,
    role.id,
    'FILE',
    action.action_code,
    'PROJECT',
    role.created_by
FROM collab_roles role
CROSS JOIN (
    SELECT 'CREATE_DIR' AS action_code
    UNION ALL SELECT 'UPLOAD'
    UNION ALL SELECT 'UPLOAD_VERSION'
    UNION ALL SELECT 'COPY'
    UNION ALL SELECT 'MOVE'
    UNION ALL SELECT 'RENAME'
    UNION ALL SELECT 'TRASH'
    UNION ALL SELECT 'RESTORE'
) action
WHERE role.role_type = 'SYSTEM'
  AND role.status = 'ACTIVE'
  AND role.code IN (
      'PROJECT_OWNER',
      'DISCIPLINE_LEAD',
      'PARTICIPANT',
      'REVIEWER',
      'DOCUMENT_CONTROLLER',
      'BIM_LEAD'
  )
ON DUPLICATE KEY UPDATE
    data_scope = 'PROJECT';

-- M1 command DTOs use optimistic row versions for directory and quarantine
-- mutations. The triggers are separate from V82's immutable-identity and
-- projection triggers and advance exactly once for every successful update.

ALTER TABLE data_nas_directory_records
    ADD COLUMN row_version BIGINT NOT NULL DEFAULT 0 AFTER updated_by,
    ADD CONSTRAINT chk_nas_directory_row_version CHECK (row_version >= 0);

ALTER TABLE data_nas_quarantine_records
    ADD COLUMN row_version BIGINT NOT NULL DEFAULT 0 AFTER failure_reason,
    ADD CONSTRAINT chk_nas_quarantine_row_version CHECK (row_version >= 0);

CREATE TRIGGER trg_v97_directory_row_version
BEFORE UPDATE ON data_nas_directory_records
FOR EACH ROW
SET NEW.row_version = OLD.row_version + 1;

CREATE TRIGGER trg_v97_quarantine_row_version
BEFORE UPDATE ON data_nas_quarantine_records
FOR EACH ROW
SET NEW.row_version = OLD.row_version + 1;

-- Directory creation reuses the existing shared NAS operation ledger for
-- request idempotency. No second file or directory ledger is introduced.
ALTER TABLE data_nas_operation_records
    ADD COLUMN command_idempotency_key VARCHAR(128) NULL AFTER created_by,
    ADD COLUMN command_request_hash CHAR(64) NULL AFTER command_idempotency_key,
    ADD UNIQUE KEY uq_nas_operation_actor_idempotency (
        project_id, created_by, operation_type, command_idempotency_key
    );
