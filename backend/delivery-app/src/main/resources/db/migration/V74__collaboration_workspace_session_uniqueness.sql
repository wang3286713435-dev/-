-- One authoritative collaboration workspace per unified browser session and project.
-- MySQL permits multiple NULL values in a unique index, so revoked legacy rows
-- without a V73 web-session binding remain migration-compatible.

ALTER TABLE collab_workspace_sessions
    ADD UNIQUE KEY uk_collab_workspace_sid_project
        (web_session_id, project_id);
