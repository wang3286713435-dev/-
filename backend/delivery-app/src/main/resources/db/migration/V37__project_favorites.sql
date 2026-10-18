CREATE TABLE IF NOT EXISTS core_user_project_favorites (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted TINYINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_core_user_project_favorites_user_project (user_id, project_id),
    KEY idx_core_user_project_favorites_project (project_id),
    CONSTRAINT fk_core_user_project_favorites_user
        FOREIGN KEY (user_id) REFERENCES core_users(id),
    CONSTRAINT fk_core_user_project_favorites_project
        FOREIGN KEY (project_id) REFERENCES core_projects(id)
);
