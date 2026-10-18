-- A cold fixed revision may be shared before its disposable COS cache is ready.
-- Preparation has its own 24-hour deadline; the selected share lifetime starts
-- only after the immutable cache becomes READY.

ALTER TABLE data_file_share_grants
    DROP CHECK chk_file_share_state,
    DROP INDEX uk_file_share_active_scope,
    MODIFY COLUMN expires_at TIMESTAMP NULL,
    ADD COLUMN requested_expiry_days SMALLINT NULL AFTER mime_type,
    ADD COLUMN preparation_deadline_at TIMESTAMP NULL AFTER requested_expiry_days,
    ADD COLUMN activated_at TIMESTAMP NULL AFTER preparation_deadline_at;

UPDATE data_file_share_grants
SET requested_expiry_days = CASE
        WHEN TIMESTAMPDIFF(HOUR, created_at, expires_at) <= 24 THEN 1
        WHEN TIMESTAMPDIFF(HOUR, created_at, expires_at) <= 72 THEN 3
        WHEN TIMESTAMPDIFF(HOUR, created_at, expires_at) <= 168 THEN 7
        ELSE 30
    END,
    preparation_deadline_at = DATE_ADD(created_at, INTERVAL 24 HOUR),
    activated_at = CASE
        WHEN state = 'PENDING_CACHE' THEN NULL
        ELSE created_at
    END;

UPDATE data_file_share_grants
SET expires_at = NULL
WHERE state = 'PENDING_CACHE';

ALTER TABLE data_file_share_grants
    MODIFY COLUMN requested_expiry_days SMALLINT NOT NULL,
    MODIFY COLUMN preparation_deadline_at TIMESTAMP NOT NULL,
    MODIFY COLUMN active_scope_created_by BIGINT GENERATED ALWAYS AS (
        CASE WHEN state IN ('ACTIVE', 'PENDING_CACHE', 'PREPARATION_FAILED')
                  AND deleted = 0 THEN created_by ELSE NULL END
    ) STORED,
    MODIFY COLUMN active_scope_project_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN state IN ('ACTIVE', 'PENDING_CACHE', 'PREPARATION_FAILED')
                  AND deleted = 0 THEN project_id ELSE NULL END
    ) STORED,
    MODIFY COLUMN active_scope_file_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN state IN ('ACTIVE', 'PENDING_CACHE', 'PREPARATION_FAILED')
                  AND deleted = 0 THEN file_id ELSE NULL END
    ) STORED,
    MODIFY COLUMN active_scope_revision_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN state IN ('ACTIVE', 'PENDING_CACHE', 'PREPARATION_FAILED')
                  AND deleted = 0 THEN revision_id ELSE NULL END
    ) STORED,
    ADD CONSTRAINT chk_file_share_requested_expiry_days CHECK (
        requested_expiry_days IN (1, 3, 7, 30)
    ),
    ADD CONSTRAINT chk_file_share_async_lifecycle CHECK (
        preparation_deadline_at > created_at
        AND (
            (state IN ('PENDING_CACHE', 'PREPARATION_FAILED')
                AND activated_at IS NULL AND expires_at IS NULL)
            OR
            (state IN ('ACTIVE', 'EXPIRED', 'EXHAUSTED')
                AND activated_at IS NOT NULL AND expires_at > activated_at)
            OR
            (state IN ('REVOKED', 'SOURCE_INVALID') AND (
                (activated_at IS NULL AND expires_at IS NULL)
                OR (activated_at IS NOT NULL AND expires_at > activated_at)
            ))
        )
    ),
    ADD CONSTRAINT chk_file_share_state CHECK (
        state IN ('PENDING_CACHE', 'PREPARATION_FAILED', 'ACTIVE', 'REVOKED',
                  'EXPIRED', 'EXHAUSTED', 'SOURCE_INVALID')
    ),
    ADD UNIQUE KEY uk_file_share_active_scope (
        active_scope_created_by,
        active_scope_project_id,
        active_scope_file_id,
        active_scope_revision_id
    ),
    ADD KEY idx_file_share_preparation_deadline (
        state, preparation_deadline_at, deleted
    );
