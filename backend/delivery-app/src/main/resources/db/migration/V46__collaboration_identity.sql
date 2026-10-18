-- G0 collaboration identity: durable provider binding and one-time project invitations.

CREATE TABLE collab_provider_identity_bindings (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    provider VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    tenant_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    subject_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    bound_via VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    last_seen_at TIMESTAMP NULL,
    created_by BIGINT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_identity_provider_subject (provider, tenant_key, subject_hash),
    UNIQUE KEY uk_collab_identity_provider_user (provider, tenant_key, user_id),
    KEY idx_collab_identity_user_status (user_id, status),
    CONSTRAINT fk_collab_identity_user FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT fk_collab_identity_creator FOREIGN KEY (created_by) REFERENCES core_users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_project_invitations (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    token_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    target_user_id BIGINT NOT NULL,
    phone_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target VARCHAR(32) NOT NULL,
    job_id BIGINT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ISSUED',
    expires_at TIMESTAMP NOT NULL,
    consumed_at TIMESTAMP NULL,
    consumed_subject_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_invitation_token_hash (token_hash),
    KEY idx_collab_invitation_scope (project_id, target_user_id, provider, status),
    KEY idx_collab_invitation_expiry (status, expires_at),
    CONSTRAINT fk_collab_invitation_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_collab_invitation_target_user FOREIGN KEY (target_user_id) REFERENCES core_users (id),
    CONSTRAINT fk_collab_invitation_job FOREIGN KEY (job_id) REFERENCES visualization_lightweight_jobs (id),
    CONSTRAINT fk_collab_invitation_creator FOREIGN KEY (created_by) REFERENCES core_users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
