CREATE TABLE data_file_platform_asset_codes (
    id BIGINT NOT NULL AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    platform_asset_code VARCHAR(128)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    assigned_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    assigned_by BIGINT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT uk_file_platform_asset_code_file
        UNIQUE (project_id, file_id),
    CONSTRAINT uk_file_platform_asset_code_value
        UNIQUE (platform_asset_code),
    CONSTRAINT fk_file_platform_asset_code_file
        FOREIGN KEY (project_id, file_id)
        REFERENCES data_file_resources (project_id, id),
    CONSTRAINT chk_file_platform_asset_code_format
        CHECK (platform_asset_code REGEXP '^[A-Z0-9][A-Z0-9._-]{2,127}$'
            AND platform_asset_code REGEXP '[A-Z]'
        )
) ENGINE=InnoDB;

-- DataHub owns assignments. This migration intentionally performs no backfill
-- and exposes no allocator; unassigned files remain unassigned.
