-- Discovery proofs prepare the existing project ledger; they do not duplicate file data.
SET SESSION lock_wait_timeout = 15;

ALTER TABLE data_nas_initialization_roots
    ADD UNIQUE KEY uk_nas_initialization_physical_root (root_identity_digest);

CREATE TABLE data_nas_root_discoveries (
    candidate_handle CHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    scan_handle CHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    requested_by BIGINT NOT NULL,
    authority_identity_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    root_identity_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    source_path VARCHAR(2048) COLLATE utf8mb4_bin NOT NULL,
    source_path_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    directory_name VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
    observed_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expires_at TIMESTAMP(6) NOT NULL,
    admitted_project_id BIGINT NULL,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    UNIQUE KEY uk_nas_discovery_scan_path (scan_handle, source_path_digest),
    KEY idx_nas_discovery_actor_expiry (requested_by, expires_at),
    CONSTRAINT fk_nas_discovery_operator FOREIGN KEY (requested_by) REFERENCES core_users(id),
    CONSTRAINT fk_nas_discovery_project FOREIGN KEY (admitted_project_id) REFERENCES core_projects(id),
    CONSTRAINT ck_nas_discovery_expiry CHECK (expires_at > observed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
