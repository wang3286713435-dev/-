CREATE TABLE visualization_bim_lw_local_attempt_cleanup (
    attempt_id BIGINT PRIMARY KEY,
    job_id BIGINT NOT NULL,
    attempt_lease_epoch BIGINT UNSIGNED NOT NULL,
    cleanup_node_id_hash CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cleanup_nonce_hash CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(16)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    available_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lease_until TIMESTAMP NULL,
    claim_epoch BIGINT UNSIGNED NOT NULL DEFAULT 0,
    retry_count INT UNSIGNED NOT NULL DEFAULT 0,
    last_error_code VARCHAR(96)
        CHARACTER SET ascii COLLATE ascii_bin NULL,
    completed_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
        ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_bim_lw_local_cleanup_ready (
        cleanup_node_id_hash, state, available_at, lease_until, attempt_id
    ),
    CONSTRAINT fk_bim_lw_local_cleanup_attempt
        FOREIGN KEY (job_id, attempt_id)
        REFERENCES visualization_bim_lw_attempts (job_id, id),
    CONSTRAINT chk_bim_lw_local_cleanup_epoch
        CHECK (attempt_lease_epoch > 0),
    CONSTRAINT chk_bim_lw_local_cleanup_node
        CHECK (cleanup_node_id_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_local_cleanup_nonce
        CHECK (cleanup_nonce_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_local_cleanup_state
        CHECK (state IN ('PENDING', 'LEASED', 'COMPLETED', 'BLOCKED')),
    CONSTRAINT chk_bim_lw_local_cleanup_claim
        CHECK (claim_epoch >= 0),
    CONSTRAINT chk_bim_lw_local_cleanup_retry
        CHECK (retry_count >= 0),
    CONSTRAINT chk_bim_lw_local_cleanup_error
        CHECK (
            last_error_code IS NULL
            OR last_error_code REGEXP '^[A-Z0-9_]{1,96}$'
        )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
