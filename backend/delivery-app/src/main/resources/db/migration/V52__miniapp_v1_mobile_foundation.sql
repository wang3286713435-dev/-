-- MINIAPP-0 / MINIAPP-1 shared mobile foundation.
-- V51 is occupied by the accepted M3Y-4 storage batch on main.

CREATE TABLE core_organization_units (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_core_organization_unit_code (code),
    UNIQUE KEY uk_core_organization_unit_name (name),
    CONSTRAINT chk_core_organization_unit_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE core_positions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_core_position_code (code),
    UNIQUE KEY uk_core_position_name (name),
    CONSTRAINT chk_core_position_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO core_organization_units (code, name, status)
SELECT DISTINCT
    CONCAT('LEGACY_', SUBSTRING(SHA2(TRIM(department_name), 256), 1, 16)),
    TRIM(department_name),
    'ACTIVE'
FROM core_users
WHERE department_name IS NOT NULL AND TRIM(department_name) <> '';

INSERT INTO core_positions (code, name, status) VALUES
    ('EMPLOYEE', '员工', 'ACTIVE'),
    ('PROJECT_MANAGER', '项目经理', 'ACTIVE'),
    ('DELIVERY_ENGINEER', '交付工程师', 'ACTIVE');

ALTER TABLE core_users
    ADD COLUMN nickname VARCHAR(128) NULL AFTER display_name,
    ADD COLUMN avatar_url VARCHAR(512) NULL AFTER nickname,
    ADD COLUMN organization_unit_id BIGINT NULL AFTER department_name,
    ADD COLUMN position_id BIGINT NULL AFTER organization_unit_id,
    ADD COLUMN position_name VARCHAR(128) NULL AFTER position_id,
    ADD COLUMN phone_verified_at TIMESTAMP NULL AFTER phone_number;

UPDATE core_users u
JOIN core_organization_units o
    ON o.name COLLATE utf8mb4_unicode_ci = TRIM(u.department_name) COLLATE utf8mb4_unicode_ci
SET u.organization_unit_id = o.id
WHERE u.department_name IS NOT NULL AND TRIM(u.department_name) <> '';

UPDATE core_users u
JOIN core_positions p ON p.code = 'EMPLOYEE'
SET u.position_id = p.id,
    u.position_name = p.name
WHERE u.position_id IS NULL;

ALTER TABLE core_users
    ADD CONSTRAINT fk_core_user_organization_unit
        FOREIGN KEY (organization_unit_id) REFERENCES core_organization_units (id),
    ADD CONSTRAINT fk_core_user_position
        FOREIGN KEY (position_id) REFERENCES core_positions (id);

CREATE TABLE mobile_registration_intents (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    token_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    tenant_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    subject_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    phone_number VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ISSUED',
    expires_at TIMESTAMP NOT NULL,
    consumed_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_mobile_registration_intent_token (token_hash),
    KEY idx_mobile_registration_intent_subject (provider, tenant_key, subject_hash, status, expires_at),
    CONSTRAINT chk_mobile_registration_intent_status
        CHECK (status IN ('ISSUED', 'CONSUMED', 'REVOKED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE mobile_employee_registrations (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    provider VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    tenant_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    subject_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    phone_number VARCHAR(32) NOT NULL,
    real_name VARCHAR(128) NOT NULL,
    nickname VARCHAR(128) NULL,
    department_application VARCHAR(255) NULL,
    password_hash VARCHAR(255) NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    status_token_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    organization_unit_id BIGINT NULL,
    position_id BIGINT NULL,
    approved_user_id BIGINT NULL,
    rejection_reason VARCHAR(512) NULL,
    decided_by BIGINT NULL,
    decided_at TIMESTAMP NULL,
    submitted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_mobile_registration_identity (provider, tenant_key, subject_hash),
    UNIQUE KEY uk_mobile_registration_phone (phone_number),
    UNIQUE KEY uk_mobile_registration_status_token (status_token_hash),
    KEY idx_mobile_registration_state_id (state, id),
    CONSTRAINT fk_mobile_registration_organization_unit
        FOREIGN KEY (organization_unit_id) REFERENCES core_organization_units (id),
    CONSTRAINT fk_mobile_registration_position FOREIGN KEY (position_id) REFERENCES core_positions (id),
    CONSTRAINT fk_mobile_registration_user FOREIGN KEY (approved_user_id) REFERENCES core_users (id),
    CONSTRAINT fk_mobile_registration_decider FOREIGN KEY (decided_by) REFERENCES core_users (id),
    CONSTRAINT chk_mobile_registration_state CHECK (state IN ('PENDING', 'APPROVED', 'REJECTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE mobile_device_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    device_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    device_name VARCHAR(128) NULL,
    platform VARCHAR(32) NOT NULL,
    system_info VARCHAR(255) NULL,
    access_token_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    refresh_token_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    access_expires_at TIMESTAMP NOT NULL,
    refresh_expires_at TIMESTAMP NOT NULL,
    current_project_id BIGINT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    rotation_counter BIGINT NOT NULL DEFAULT 0,
    last_seen_at TIMESTAMP NULL,
    revoked_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_mobile_device_user_device (user_id, device_id),
    UNIQUE KEY uk_mobile_device_access_hash (access_token_hash),
    UNIQUE KEY uk_mobile_device_refresh_hash (refresh_token_hash),
    KEY idx_mobile_device_user_status (user_id, status, updated_at),
    KEY idx_mobile_device_access_expiry (status, access_expires_at),
    KEY idx_mobile_device_refresh_expiry (status, refresh_expires_at),
    CONSTRAINT fk_mobile_device_user FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT fk_mobile_device_project FOREIGN KEY (current_project_id) REFERENCES core_projects (id),
    CONSTRAINT chk_mobile_device_status CHECK (status IN ('ACTIVE', 'REVOKED')),
    CONSTRAINT chk_mobile_device_rotation CHECK (rotation_counter >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE mobile_employee_avatars (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    storage_object_id BIGINT NOT NULL,
    content_type VARCHAR(64) NOT NULL,
    size_bytes BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_mobile_avatar_user (user_id),
    KEY idx_mobile_avatar_storage_object (storage_object_id),
    CONSTRAINT fk_mobile_avatar_user FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT fk_mobile_avatar_storage_object
        FOREIGN KEY (storage_object_id) REFERENCES data_storage_objects (id),
    CONSTRAINT chk_mobile_avatar_content_type
        CHECK (content_type IN ('image/jpeg', 'image/png', 'image/heic')),
    CONSTRAINT chk_mobile_avatar_size CHECK (size_bytes > 0 AND size_bytes <= 5242880)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE mobile_pending_downloads (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_mobile_pending_download_user_file (user_id, file_id),
    KEY idx_mobile_pending_download_user_created (user_id, created_at),
    CONSTRAINT fk_mobile_pending_download_user FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT fk_mobile_pending_download_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_mobile_pending_download_file FOREIGN KEY (file_id) REFERENCES data_file_resources (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE data_nas_directory_records
    ADD COLUMN system_key VARCHAR(64) NULL AFTER display_name,
    ADD UNIQUE KEY uk_nas_directory_project_system_key (project_id, system_key);

CREATE TABLE mobile_file_upload_requests (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'UPLOADING',
    file_id BIGINT NULL,
    original_name VARCHAR(255) NOT NULL,
    safe_name VARCHAR(255) NOT NULL,
    detected_content_type VARCHAR(128) NOT NULL,
    size_bytes BIGINT NOT NULL,
    note VARCHAR(500) NULL,
    error_code VARCHAR(64) NULL,
    error_message VARCHAR(512) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_mobile_upload_idempotency (project_id, user_id, idempotency_key),
    KEY idx_mobile_upload_project_state_updated (project_id, state, updated_at),
    KEY idx_mobile_upload_file (file_id),
    CONSTRAINT fk_mobile_upload_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_mobile_upload_user FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT fk_mobile_upload_file FOREIGN KEY (file_id) REFERENCES data_file_resources (id),
    CONSTRAINT chk_mobile_upload_state
        CHECK (state IN ('UPLOADING', 'SCANNING', 'AVAILABLE', 'REJECTED')),
    CONSTRAINT chk_mobile_upload_size CHECK (size_bytes >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
