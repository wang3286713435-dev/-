-- Download quota is reserved when the backend issues a short-lived COS URL.
-- Signed URLs remain encrypted at rest and provider locations never enter API DTOs.

ALTER TABLE data_file_share_download_sessions
    ADD COLUMN signed_url_envelope TEXT NULL AFTER count_key_digest,
    ADD COLUMN issuance_mode VARCHAR(24) NOT NULL DEFAULT 'CLIENT_RECEIPT'
        AFTER signed_url_envelope,
    ADD CONSTRAINT chk_file_share_download_issuance_mode
        CHECK (issuance_mode IN ('CLIENT_RECEIPT', 'SIGNED_URL_ISSUED')),
    ADD CONSTRAINT chk_file_share_download_issued_reservation
        CHECK (
            issuance_mode = 'CLIENT_RECEIPT'
            OR (counted_download = 1 AND signed_url_envelope IS NOT NULL)
        );

CREATE TABLE data_file_delivery_internal_download_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    source_revision_object_id BIGINT NOT NULL,
    source_object_version_id BIGINT NOT NULL,
    source_checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cache_entry_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    source_client VARCHAR(24) NOT NULL,
    idempotency_key_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    signed_url_envelope TEXT NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    row_version BIGINT NOT NULL DEFAULT 0,
    deleted TINYINT NOT NULL DEFAULT 0,
    deleted_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_delivery_internal_download_digest (session_digest),
    UNIQUE KEY uk_file_delivery_internal_download_idempotency (
        user_id, project_id, file_id, revision_id, source_client,
        idempotency_key_digest
    ),
    KEY idx_file_delivery_internal_download_cache (
        cache_entry_id, state, expires_at, deleted
    ),
    CONSTRAINT fk_file_delivery_internal_download_cache
        FOREIGN KEY (
            cache_entry_id, project_id, file_id, revision_id, source_checksum
        ) REFERENCES data_file_delivery_cache_entries (
            id, project_id, file_id, revision_id, source_checksum
        ),
    CONSTRAINT fk_file_delivery_internal_download_revision_object
        FOREIGN KEY (
            project_id, file_id, revision_id, source_revision_object_id
        ) REFERENCES data_file_revision_objects (
            project_id, file_id, revision_id, id
        ),
    CONSTRAINT fk_file_delivery_internal_download_object_version
        FOREIGN KEY (file_id, source_object_version_id)
        REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT fk_file_delivery_internal_download_user
        FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT chk_file_delivery_internal_download_checksum
        CHECK (source_checksum REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_file_delivery_internal_download_client
        CHECK (source_client IN ('DATAHUB', 'COLLAB', 'MOBILE')),
    CONSTRAINT chk_file_delivery_internal_download_state
        CHECK (state IN ('ACTIVE', 'EXPIRED', 'REVOKED')),
    CONSTRAINT chk_file_delivery_internal_download_deleted CHECK (deleted IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
