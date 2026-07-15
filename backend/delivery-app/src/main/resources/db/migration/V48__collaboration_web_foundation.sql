-- V48 WEB-G1 collaboration foundation: distinguish company accounts from restricted external collaborators.

ALTER TABLE core_users
    ADD COLUMN account_type VARCHAR(32) NOT NULL DEFAULT 'COMPANY' AFTER status,
    ADD CONSTRAINT chk_core_users_account_type
        CHECK (account_type IN ('COMPANY', 'COLLAB_EXTERNAL'));

CREATE TABLE collab_project_spaces (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    initialized_by BIGINT NOT NULL,
    initialized_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_project_space_project (project_id),
    CONSTRAINT fk_collab_project_space_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_collab_project_space_initializer FOREIGN KEY (initialized_by) REFERENCES core_users (id),
    CONSTRAINT chk_collab_project_space_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_launch_tickets (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    token_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    target VARCHAR(32) NOT NULL,
    target_path VARCHAR(512) NOT NULL,
    job_id BIGINT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ISSUED',
    expires_at TIMESTAMP NOT NULL,
    consumed_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_launch_token_hash (token_hash),
    KEY idx_collab_launch_scope (user_id, project_id, status, expires_at),
    KEY idx_collab_launch_expiry (status, expires_at),
    CONSTRAINT fk_collab_launch_user FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT fk_collab_launch_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT chk_collab_launch_status CHECK (status IN ('ISSUED', 'CONSUMED', 'REVOKED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_lobby_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    token_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMP NOT NULL,
    last_seen_at TIMESTAMP NULL,
    revoked_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_lobby_token_hash (token_hash),
    KEY idx_collab_lobby_user_status (user_id, status, expires_at),
    KEY idx_collab_lobby_expiry (status, expires_at),
    CONSTRAINT fk_collab_lobby_user FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT chk_collab_lobby_status CHECK (status IN ('ACTIVE', 'REVOKED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_workspace_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    token_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    member_auth_version BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMP NOT NULL,
    revoked_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_workspace_token_hash (token_hash),
    KEY idx_collab_workspace_scope (user_id, project_id, status, expires_at),
    KEY idx_collab_workspace_member (project_id, member_id, member_auth_version, status),
    KEY idx_collab_workspace_expiry (status, expires_at),
    CONSTRAINT fk_collab_workspace_user FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT fk_collab_workspace_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT chk_collab_workspace_status CHECK (status IN ('ACTIVE', 'REVOKED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_viewer_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    handle_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cookie_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    workspace_session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    member_auth_version BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    lightweight_name VARCHAR(255) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMP NOT NULL,
    revoked_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_viewer_handle_hash (handle_hash),
    KEY idx_collab_viewer_scope (project_id, job_id, status, expires_at),
    KEY idx_collab_viewer_member (project_id, member_id, member_auth_version, status),
    KEY idx_collab_viewer_expiry (status, expires_at),
    CONSTRAINT fk_collab_viewer_workspace FOREIGN KEY (workspace_session_id) REFERENCES collab_workspace_sessions (id),
    CONSTRAINT fk_collab_viewer_user FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT fk_collab_viewer_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT chk_collab_viewer_status CHECK (status IN ('ACTIVE', 'REVOKED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_units (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(255) NOT NULL,
    unit_type VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_unit_project_code (project_id, code),
    UNIQUE KEY uk_collab_unit_project_id (project_id, id),
    CONSTRAINT fk_collab_unit_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_collab_unit_creator FOREIGN KEY (created_by) REFERENCES core_users (id),
    CONSTRAINT chk_collab_unit_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_project_members (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    unit_id BIGINT NULL,
    member_type VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    auth_version BIGINT NOT NULL DEFAULT 1,
    invited_by BIGINT NULL,
    joined_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    disabled_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_member_project_user (project_id, user_id),
    UNIQUE KEY uk_collab_member_project_id (project_id, id),
    KEY idx_collab_member_user_status (user_id, status),
    CONSTRAINT fk_collab_member_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_collab_member_user FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT fk_collab_member_unit FOREIGN KEY (project_id, unit_id) REFERENCES collab_units (project_id, id),
    CONSTRAINT fk_collab_member_inviter FOREIGN KEY (invited_by) REFERENCES core_users (id),
    CONSTRAINT chk_collab_member_type CHECK (member_type IN ('INTERNAL', 'EXTERNAL')),
    CONSTRAINT chk_collab_member_status CHECK (status IN ('ACTIVE', 'DISABLED')),
    CONSTRAINT chk_collab_member_auth_version CHECK (auth_version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_roles (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    description VARCHAR(512) NULL,
    role_type VARCHAR(16) NOT NULL DEFAULT 'CUSTOM',
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_role_project_code (project_id, code),
    UNIQUE KEY uk_collab_role_project_id (project_id, id),
    CONSTRAINT fk_collab_role_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_collab_role_creator FOREIGN KEY (created_by) REFERENCES core_users (id),
    CONSTRAINT chk_collab_role_type CHECK (role_type IN ('SYSTEM', 'CUSTOM')),
    CONSTRAINT chk_collab_role_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_role_permissions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    module_code VARCHAR(64) NOT NULL,
    action_code VARCHAR(64) NOT NULL,
    data_scope VARCHAR(32) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_role_permission (project_id, role_id, module_code, action_code),
    CONSTRAINT fk_collab_role_permission_role FOREIGN KEY (project_id, role_id)
        REFERENCES collab_roles (project_id, id),
    CONSTRAINT fk_collab_role_permission_creator FOREIGN KEY (created_by) REFERENCES core_users (id),
    CONSTRAINT chk_collab_role_permission_scope
        CHECK (data_scope IN ('SELF', 'UNIT', 'DISCIPLINE', 'SHARED', 'PROJECT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_member_roles (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    assigned_by BIGINT NOT NULL,
    assigned_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_member_role (project_id, member_id, role_id),
    CONSTRAINT fk_collab_member_role_member FOREIGN KEY (project_id, member_id)
        REFERENCES collab_project_members (project_id, id),
    CONSTRAINT fk_collab_member_role_role FOREIGN KEY (project_id, role_id)
        REFERENCES collab_roles (project_id, id),
    CONSTRAINT fk_collab_member_role_assigner FOREIGN KEY (assigned_by) REFERENCES core_users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_web_invitations (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    token_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    invitee_name VARCHAR(128) NOT NULL,
    phone_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    phone_masked VARCHAR(32) NOT NULL,
    unit_id BIGINT NULL,
    role_id BIGINT NOT NULL,
    target_user_id BIGINT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ISSUED',
    expires_at TIMESTAMP NOT NULL,
    activated_at TIMESTAMP NULL,
    revoked_at TIMESTAMP NULL,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_web_invitation_token_hash (token_hash),
    KEY idx_collab_web_invitation_scope (project_id, status, expires_at),
    CONSTRAINT fk_collab_web_invitation_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_collab_web_invitation_unit FOREIGN KEY (project_id, unit_id)
        REFERENCES collab_units (project_id, id),
    CONSTRAINT fk_collab_web_invitation_role FOREIGN KEY (project_id, role_id)
        REFERENCES collab_roles (project_id, id),
    CONSTRAINT fk_collab_web_invitation_target_user FOREIGN KEY (target_user_id) REFERENCES core_users (id),
    CONSTRAINT fk_collab_web_invitation_creator FOREIGN KEY (created_by) REFERENCES core_users (id),
    CONSTRAINT chk_collab_web_invitation_status
        CHECK (status IN ('ISSUED', 'ACTIVATED', 'REVOKED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_audit_logs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    actor_user_id BIGINT NULL,
    action_code VARCHAR(128) NOT NULL,
    target_type VARCHAR(64) NOT NULL,
    target_id VARCHAR(128) NULL,
    trace_id VARCHAR(64) NULL,
    details_json JSON NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_collab_audit_project_time (project_id, created_at),
    KEY idx_collab_audit_project_action (project_id, action_code, created_at),
    KEY idx_collab_audit_project_id (project_id, id),
    CONSTRAINT fk_collab_audit_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_collab_audit_actor FOREIGN KEY (actor_user_id) REFERENCES core_users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE collab_workspace_sessions
    ADD CONSTRAINT fk_collab_workspace_member FOREIGN KEY (project_id, member_id)
        REFERENCES collab_project_members (project_id, id);

ALTER TABLE collab_viewer_sessions
    ADD CONSTRAINT fk_collab_viewer_member FOREIGN KEY (project_id, member_id)
        REFERENCES collab_project_members (project_id, id);
