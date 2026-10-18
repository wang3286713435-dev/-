-- BIM-LW V2 publication preparation.
-- Keep provider storage coordinates behind the artifact-store adapter by
-- persisting only opaque contract handles for one immutable attempt batch.

-- Publication resolves one immutable batch by its provider-neutral digest.
-- Keep the digest first so the locking read touches only that batch instead of
-- scanning every provider row that precedes it in the legacy composite index.
ALTER TABLE data_storage_objects
    ADD KEY idx_storage_object_uri_digest_id (source_uri_digest, id);

CREATE TABLE visualization_bim_lw_attempt_artifact_batches (
    attempt_id BIGINT PRIMARY KEY,
    job_id BIGINT NOT NULL,
    batch_handle CHAR(73) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_handle CHAR(75) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key CHAR(71) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    batch_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_batch_handle (batch_handle),
    UNIQUE KEY uk_bim_lw_attempt_handle (attempt_handle),
    UNIQUE KEY uk_bim_lw_batch_digest (batch_digest),
    KEY idx_bim_lw_attempt_batch_scope (job_id, attempt_id),
    CONSTRAINT fk_bim_lw_attempt_batch_attempt
        FOREIGN KEY (job_id, attempt_id)
        REFERENCES visualization_bim_lw_attempts (job_id, id),
    CONSTRAINT chk_bim_lw_batch_handle
        CHECK (batch_handle REGEXP '^bimbatch_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_attempt_handle
        CHECK (attempt_handle REGEXP '^bimattempt_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_batch_idempotency
        CHECK (idempotency_key REGEXP '^bimcmd_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_batch_digest
        CHECK (batch_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_batch_handle_digest
        CHECK (batch_digest = SUBSTRING(batch_handle, 10))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Existing projection rows have no descriptors, so the all-NULL form remains
-- valid. Newly described rows must include nonblank name and category values.
ALTER TABLE visualization_bim_lw_component_projection_rows
    ADD COLUMN component_name VARCHAR(512) NULL AFTER mapping_status,
    ADD COLUMN component_category VARCHAR(255) NULL AFTER component_name,
    ADD COLUMN component_type VARCHAR(512) NULL AFTER component_category,
    ADD COLUMN floor_name VARCHAR(512) NULL AFTER component_type,
    ADD CONSTRAINT chk_bim_lw_projection_descriptors CHECK (
        (
            component_name IS NULL
            AND component_category IS NULL
            AND component_type IS NULL
            AND floor_name IS NULL
        )
        OR (
            component_name IS NOT NULL
            AND CHAR_LENGTH(TRIM(component_name)) > 0
            AND component_category IS NOT NULL
            AND CHAR_LENGTH(TRIM(component_category)) > 0
            AND (component_type IS NULL
                 OR CHAR_LENGTH(TRIM(component_type)) > 0)
            AND (floor_name IS NULL
                 OR CHAR_LENGTH(TRIM(floor_name)) > 0)
        )
    );
