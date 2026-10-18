-- Reusable public shares keep the public verification digest while storing the
-- creator-only extract code in an authenticated, versioned envelope.

-- V99 allowed more than one active share for the same immutable scope. Reconcile
-- that history before installing the V100 uniqueness fence. The newest row wins;
-- older rows and their sessions remain as audit history but become unusable.
CREATE TEMPORARY TABLE file_share_v100_duplicate_reconciliation (
    share_id BIGINT PRIMARY KEY,
    retained_share_id BIGINT NOT NULL,
    share_uuid CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cache_entry_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL
) ENGINE=InnoDB;

START TRANSACTION;

INSERT INTO file_share_v100_duplicate_reconciliation (
    share_id,
    retained_share_id,
    share_uuid,
    cache_entry_id,
    project_id
)
SELECT
    ranked.id,
    ranked.retained_share_id,
    ranked.share_uuid,
    ranked.cache_entry_id,
    ranked.project_id
FROM (
    SELECT
        grants.id,
        grants.share_uuid,
        grants.cache_entry_id,
        grants.project_id,
        FIRST_VALUE(grants.id) OVER (
            PARTITION BY grants.created_by, grants.project_id,
                grants.file_id, grants.revision_id
            ORDER BY created_at DESC, id DESC
        ) AS retained_share_id,
        ROW_NUMBER() OVER (
            PARTITION BY grants.created_by, grants.project_id,
                grants.file_id, grants.revision_id
            ORDER BY created_at DESC, id DESC
        ) AS active_rank
    FROM data_file_share_grants grants
    WHERE grants.state IN ('ACTIVE', 'PENDING_CACHE')
      AND grants.deleted = 0
) ranked
WHERE ranked.active_rank > 1;

UPDATE data_file_share_download_sessions sessions
JOIN file_share_v100_duplicate_reconciliation duplicate_share
  ON duplicate_share.share_id = sessions.share_grant_id
SET sessions.state = 'REVOKED',
    sessions.deleted = 1,
    sessions.deleted_at = COALESCE(sessions.deleted_at, CURRENT_TIMESTAMP)
WHERE sessions.deleted = 0;

UPDATE data_file_share_access_sessions sessions
JOIN file_share_v100_duplicate_reconciliation duplicate_share
  ON duplicate_share.share_id = sessions.share_grant_id
SET sessions.state = 'REVOKED',
    sessions.deleted = 1,
    sessions.deleted_at = COALESCE(sessions.deleted_at, CURRENT_TIMESTAMP)
WHERE sessions.deleted = 0;

INSERT INTO core_audit_logs (
    project_id,
    module_code,
    action_code,
    target_type,
    target_id,
    operator_id,
    trace_id,
    details_json
)
SELECT
    duplicate_share.project_id,
    'file-delivery',
    'file.share.migration.revoke-duplicate',
    'FILE_SHARE',
    duplicate_share.share_uuid,
    NULL,
    NULL,
    JSON_OBJECT(
        'reason', 'HISTORICAL_DUPLICATE_ACTIVE_SCOPE',
        'retainedShareId', duplicate_share.retained_share_id
    )
FROM file_share_v100_duplicate_reconciliation duplicate_share;

UPDATE data_file_share_grants grants
JOIN file_share_v100_duplicate_reconciliation duplicate_share
  ON duplicate_share.share_id = grants.id
SET grants.state = 'REVOKED',
    grants.revoked_at = COALESCE(grants.revoked_at, CURRENT_TIMESTAMP),
    grants.row_version = grants.row_version + 1
WHERE grants.state IN ('ACTIVE', 'PENDING_CACHE')
  AND grants.deleted = 0;

UPDATE data_file_delivery_cache_entries cache_entry
JOIN (
    SELECT cache_entry_id, COUNT(*) AS revoked_share_count
    FROM file_share_v100_duplicate_reconciliation
    GROUP BY cache_entry_id
) revoked_shares
  ON revoked_shares.cache_entry_id = cache_entry.id
SET cache_entry.active_reference_count = GREATEST(
        cache_entry.active_reference_count - revoked_shares.revoked_share_count,
        0
    ),
    cache_entry.row_version = cache_entry.row_version + 1;

COMMIT;

DROP TEMPORARY TABLE file_share_v100_duplicate_reconciliation;

ALTER TABLE data_file_share_grants
    ADD COLUMN extract_code_ciphertext VARCHAR(256)
        CHARACTER SET ascii COLLATE ascii_bin NULL AFTER extract_code_digest,
    ADD COLUMN extract_code_nonce VARCHAR(32)
        CHARACTER SET ascii COLLATE ascii_bin NULL AFTER extract_code_ciphertext,
    ADD COLUMN extract_code_key_version VARCHAR(32)
        CHARACTER SET ascii COLLATE ascii_bin NULL AFTER extract_code_nonce,
    ADD COLUMN active_scope_created_by BIGINT GENERATED ALWAYS AS (
        CASE WHEN state IN ('ACTIVE', 'PENDING_CACHE') AND deleted = 0
            THEN created_by ELSE NULL END
    ) STORED,
    ADD COLUMN active_scope_project_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN state IN ('ACTIVE', 'PENDING_CACHE') AND deleted = 0
            THEN project_id ELSE NULL END
    ) STORED,
    ADD COLUMN active_scope_file_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN state IN ('ACTIVE', 'PENDING_CACHE') AND deleted = 0
            THEN file_id ELSE NULL END
    ) STORED,
    ADD COLUMN active_scope_revision_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN state IN ('ACTIVE', 'PENDING_CACHE') AND deleted = 0
            THEN revision_id ELSE NULL END
    ) STORED,
    ADD CONSTRAINT chk_file_share_extract_code_envelope CHECK (
        (extract_code_ciphertext IS NULL
            AND extract_code_nonce IS NULL
            AND extract_code_key_version IS NULL)
        OR
        (extract_code_ciphertext IS NOT NULL
            AND extract_code_nonce IS NOT NULL
            AND extract_code_key_version IS NOT NULL)
    ),
    ADD UNIQUE KEY uk_file_share_active_scope (
        active_scope_created_by,
        active_scope_project_id,
        active_scope_file_id,
        active_scope_revision_id
    );
