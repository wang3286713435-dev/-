-- Expand-only tables for public BIM-LW preview guest accounts, login sessions,
-- and share-bound synchronized team viewpoints.

CREATE TABLE visualization_bim_lw_public_review_accounts (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    username VARCHAR(64) NOT NULL,
    display_name VARCHAR(128) NOT NULL,
    password_algorithm VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'BCRYPT',
    password_salt VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    password_hash VARCHAR(255) NOT NULL,
    pbkdf2_iterations INT NULL,
    enabled TINYINT(1) NOT NULL DEFAULT 1,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_public_review_account_username (username),
    CONSTRAINT chk_bim_lw_public_review_account_algo
        CHECK (password_algorithm IN ('BCRYPT', 'PBKDF2_SHA256'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_public_review_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    account_source VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    account_ref VARCHAR(128) NOT NULL,
    username VARCHAR(64) NOT NULL,
    display_name VARCHAR(128) NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_bim_lw_public_review_session_token (session_token_hash),
    KEY idx_bim_lw_public_review_session_expiry (expires_at),
    CONSTRAINT chk_bim_lw_public_review_session_source
        CHECK (account_source IN ('CORE_USER', 'GUEST_ACCOUNT')),
    CONSTRAINT chk_bim_lw_public_review_session_token_hash
        CHECK (session_token_hash REGEXP '^[0-9a-f]{64}$')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_lw_public_review_viewpoints (
    id CHAR(32) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    share_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    binding_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'viewpoint',
    name VARCHAR(256) NOT NULL,
    version BIGINT NOT NULL DEFAULT 1,
    created_by_username VARCHAR(64) NOT NULL,
    created_by_display_name VARCHAR(128) NOT NULL,
    updated_by_username VARCHAR(64) NOT NULL,
    binding_json TEXT NOT NULL,
    payload_json MEDIUMTEXT NOT NULL,
    idempotency_key VARCHAR(128) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted_at TIMESTAMP NULL,
    UNIQUE KEY uk_bim_lw_public_viewpoint_idempotency (share_id, created_by_username, idempotency_key),
    KEY idx_bim_lw_public_viewpoint_list (share_id, binding_digest, deleted_at, created_at),
    CONSTRAINT fk_bim_lw_public_viewpoint_share
        FOREIGN KEY (share_id) REFERENCES visualization_bim_lw_preview_shares (id),
    CONSTRAINT chk_bim_lw_public_viewpoint_id
        CHECK (id REGEXP '^[0-9a-f]{32}$'),
    CONSTRAINT chk_bim_lw_public_viewpoint_digest
        CHECK (binding_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_lw_public_viewpoint_kind
        CHECK (kind = 'viewpoint')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
