-- DataHub and Collab unified, revocable browser-session foundation.
-- Existing collaboration credentials are invalidated later in this migration
-- after their new nullable binding columns have been added.

CREATE TABLE core_user_web_sessions (
    session_id CHAR(43) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    user_id BIGINT NOT NULL,
    account_auth_version BIGINT NOT NULL,
    refresh_token_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMP NOT NULL,
    last_seen_at TIMESTAMP NULL,
    revoked_at TIMESTAMP NULL,
    revoke_reason VARCHAR(128) NULL,
    device_label VARCHAR(128) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_core_web_session_refresh_hash (refresh_token_hash),
    KEY idx_core_web_session_user_status (user_id, status, expires_at),
    KEY idx_core_web_session_expiry (status, expires_at),
    CONSTRAINT fk_core_web_session_user FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT chk_core_web_session_auth_version CHECK (account_auth_version > 0),
    CONSTRAINT chk_core_web_session_status CHECK (status IN ('ACTIVE', 'REVOKED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE core_user_web_session_csrf_nonces (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_id CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    nonce_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMP NOT NULL,
    last_used_at TIMESTAMP NULL,
    revoked_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_core_web_csrf_nonce_hash (nonce_hash),
    KEY idx_core_web_csrf_session_status (session_id, status, expires_at),
    KEY idx_core_web_csrf_expiry (status, expires_at),
    CONSTRAINT fk_core_web_csrf_session
        FOREIGN KEY (session_id) REFERENCES core_user_web_sessions (session_id),
    CONSTRAINT chk_core_web_csrf_status CHECK (status IN ('ACTIVE', 'REVOKED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE collab_launch_tickets
    ADD COLUMN web_session_id CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER token_hash,
    ADD COLUMN account_auth_version BIGINT NULL AFTER user_id,
    ADD COLUMN audience VARCHAR(32) NULL AFTER target,
    ADD KEY idx_collab_launch_web_session (web_session_id, status, expires_at),
    ADD CONSTRAINT fk_collab_launch_web_session
        FOREIGN KEY (web_session_id) REFERENCES core_user_web_sessions (session_id),
    ADD CONSTRAINT chk_collab_launch_audience
        CHECK (audience IS NULL OR audience IN ('DATAHUB', 'COLLAB'));

ALTER TABLE collab_lobby_sessions
    ADD COLUMN web_session_id CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER token_hash,
    ADD COLUMN account_auth_version BIGINT NULL AFTER user_id,
    ADD COLUMN audience VARCHAR(32) NULL AFTER account_auth_version,
    ADD KEY idx_collab_lobby_web_session (web_session_id, status, expires_at),
    ADD CONSTRAINT fk_collab_lobby_web_session
        FOREIGN KEY (web_session_id) REFERENCES core_user_web_sessions (session_id),
    ADD CONSTRAINT chk_collab_lobby_audience
        CHECK (audience IS NULL OR audience IN ('DATAHUB', 'COLLAB'));

ALTER TABLE collab_workspace_sessions
    ADD COLUMN web_session_id CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER token_hash,
    ADD COLUMN account_auth_version BIGINT NULL AFTER user_id,
    ADD COLUMN audience VARCHAR(32) NULL AFTER account_auth_version,
    ADD KEY idx_collab_workspace_web_session (web_session_id, project_id, status, expires_at),
    ADD CONSTRAINT fk_collab_workspace_web_session
        FOREIGN KEY (web_session_id) REFERENCES core_user_web_sessions (session_id),
    ADD CONSTRAINT chk_collab_workspace_audience
        CHECK (audience IS NULL OR audience IN ('DATAHUB', 'COLLAB'));

-- Credentials issued before the unified browser-session rollout do not carry
-- an authoritative sid/authVersion/audience binding and must fail closed.
UPDATE collab_launch_tickets
SET status = 'REVOKED'
WHERE status = 'ISSUED';

UPDATE collab_lobby_sessions
SET status = 'REVOKED', revoked_at = COALESCE(revoked_at, CURRENT_TIMESTAMP)
WHERE status = 'ACTIVE';

UPDATE collab_workspace_sessions
SET status = 'REVOKED', revoked_at = COALESCE(revoked_at, CURRENT_TIMESTAMP)
WHERE status = 'ACTIVE';

UPDATE collab_viewer_sessions
SET status = 'REVOKED', revoked_at = COALESCE(revoked_at, CURRENT_TIMESTAMP)
WHERE status = 'ACTIVE';

UPDATE collab_asset_access_sessions
SET status = 'REVOKED', revoked_at = COALESCE(revoked_at, CURRENT_TIMESTAMP)
WHERE status = 'ACTIVE';

UPDATE collab_model_upload_sessions
SET status = 'ABORTED',
    aborted_at = COALESCE(aborted_at, CURRENT_TIMESTAMP),
    updated_at = CURRENT_TIMESTAMP
WHERE status IN ('PREPARED', 'UPLOADED');

INSERT INTO core_permissions (code, name, module_code)
VALUES
    ('COLLAB:ENTER:PROJECT', '进入项目协同空间', 'collaboration'),
    ('TEAM:VIEW:PROJECT', '查看项目成员', 'collaboration'),
    ('TEAM:MANAGE:PROJECT', '管理项目成员权限', 'collaboration'),
    ('CHAT:VIEW:PROJECT', '查看项目讨论和本人对话', 'collaboration'),
    ('CHAT:SEND:PROJECT', '发送协同消息', 'collaboration'),
    ('CHAT:MENTION:PROJECT', '在项目讨论中提醒成员', 'collaboration'),
    ('FILE:LIST:PROJECT', '查询项目文件元数据', 'collaboration'),
    ('FILE:VIEW:PROJECT', '查看项目文件详情', 'collaboration'),
    ('FILE:DOWNLOAD:PROJECT', '下载项目文件', 'collaboration'),
    ('FILE:SHARE:PROJECT', '分享项目文件引用', 'collaboration'),
    ('BIM:LIST:PROJECT', '查询项目模型元数据', 'collaboration'),
    ('BIM:VIEW_METADATA:PROJECT', '查看模型元数据', 'collaboration'),
    ('BIM:SHARE:PROJECT', '分享模型引用', 'collaboration'),
    ('DRAWING:VIEW:PROJECT', '查看项目图纸', 'collaboration'),
    ('DRAWING:DOWNLOAD:PROJECT', '下载项目图纸', 'collaboration'),
    ('BIM:VIEW_LIGHTWEIGHT:PROJECT', '查看轻量化模型', 'collaboration'),
    ('BIM:DOWNLOAD_IFC:PROJECT', '下载模型 IFC 版本', 'collaboration'),
    ('BIM:DOWNLOAD_RVT:PROJECT', '下载原始 RVT 版本', 'collaboration'),
    ('COLLAB_AUDIT:VIEW:PROJECT', '查看项目协同审计', 'collaboration')
ON DUPLICATE KEY UPDATE
    name = VALUES(name),
    module_code = VALUES(module_code),
    deleted = 0;
