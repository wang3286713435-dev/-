-- Existing objectified files were written before MinIO bucket versioning was
-- enabled, so their physical object_version is NULL even though the ledger has
-- a verified immutable object key, SHA-256, size and ETag. Expose one canonical
-- exact-source pin without rewriting or copying any object:
--   * versioned objects retain their native MinIO version ID;
--   * legacy unversioned objects use a tagged ETag pin and are read with
--     conditional If-Match requests.
-- The tagged value is internal only and never exposes bucket or object_key.

ALTER TABLE data_storage_objects
    ADD COLUMN exact_source_pin VARCHAR(255)
        CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (
            CASE
                WHEN object_version IS NOT NULL AND object_version <> ''
                    THEN object_version
                WHEN etag IS NOT NULL AND etag <> ''
                    THEN CONCAT(
                        'etag:',
                        LOWER(REPLACE(TRIM(etag), '"', ''))
                    )
                ELSE NULL
            END
        ) STORED AFTER object_version,
    ADD KEY idx_storage_object_exact_source_pin (exact_source_pin);
