-- M3Y-5A2: dynamic NAS source binding and source-snapshot objectification.
-- Raw source locators stay backend-only. Public APIs must expose neither these
-- locators nor object-storage coordinates.

CREATE TABLE data_file_source_bindings (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    file_id BIGINT NOT NULL,
    asset_uuid CHAR(36) NOT NULL,
    project_id BIGINT NOT NULL,
    mapping_id BIGINT NULL,
    source_provider VARCHAR(32) NOT NULL DEFAULT 'NAS',
    source_locator VARCHAR(2048) NOT NULL,
    source_path_digest CHAR(64) NOT NULL,
    source_file_key_digest CHAR(64) NULL,
    size_bytes BIGINT NOT NULL DEFAULT 0,
    source_mtime_millis BIGINT NOT NULL DEFAULT 0,
    quick_fingerprint CHAR(64) NULL,
    checksum CHAR(64) NULL,
    source_state VARCHAR(32) NOT NULL DEFAULT 'SOURCE_ACTIVE',
    authority_mode VARCHAR(32) NOT NULL DEFAULT 'NAS_SOURCE',
    content_state VARCHAR(32) NOT NULL DEFAULT 'AWAITING_STABILITY',
    stable_observation_count INT NOT NULL DEFAULT 0,
    objectified_size_bytes BIGINT NULL,
    objectified_source_mtime_millis BIGINT NULL,
    objectified_checksum CHAR(64) NULL,
    first_seen_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_seen_at TIMESTAMP NULL,
    missing_count INT NOT NULL DEFAULT 0,
    row_version BIGINT NOT NULL DEFAULT 0,
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted TINYINT NOT NULL DEFAULT 0,
    delete_token BIGINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_file_source_binding_file_token (file_id, delete_token),
    UNIQUE KEY uk_file_source_binding_locator_token (
        project_id, mapping_id, source_path_digest, delete_token
    ),
    KEY idx_file_source_binding_mapping_key (
        project_id, mapping_id, source_file_key_digest, source_state
    ),
    KEY idx_file_source_binding_checksum (
        project_id, mapping_id, checksum, size_bytes, source_state
    ),
    KEY idx_file_source_binding_fingerprint (
        project_id, mapping_id, quick_fingerprint, size_bytes, source_state
    ),
    KEY idx_file_source_binding_stability (
        project_id, authority_mode, content_state, stable_observation_count
    ),
    KEY idx_file_source_binding_last_seen (mapping_id, last_seen_at, source_state),
    CONSTRAINT fk_file_source_binding_file
        FOREIGN KEY (file_id) REFERENCES data_file_resources (id),
    CONSTRAINT fk_file_source_binding_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_file_source_binding_mapping
        FOREIGN KEY (mapping_id) REFERENCES data_asset_project_path_mappings (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_file_source_governance_items (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    mapping_id BIGINT NULL,
    binding_id BIGINT NULL,
    observed_path_digest CHAR(64) NOT NULL,
    evidence_kind VARCHAR(64) NOT NULL,
    candidate_binding_ids_json JSON NULL,
    observed_size_bytes BIGINT NOT NULL DEFAULT 0,
    observed_quick_fingerprint CHAR(64) NULL,
    observed_checksum CHAR(64) NULL,
    governance_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    evidence_hash CHAR(64) NOT NULL,
    review_note VARCHAR(512) NULL,
    reviewed_by BIGINT NULL,
    reviewed_at TIMESTAMP NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted TINYINT NOT NULL DEFAULT 0,
    delete_token BIGINT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_file_source_governance_evidence_token (
        project_id, evidence_hash, delete_token
    ),
    KEY idx_file_source_governance_project_status (
        project_id, governance_status, evidence_kind, id
    ),
    KEY idx_file_source_governance_binding (binding_id, governance_status),
    CONSTRAINT fk_file_source_governance_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_file_source_governance_mapping
        FOREIGN KEY (mapping_id) REFERENCES data_asset_project_path_mappings (id),
    CONSTRAINT fk_file_source_governance_binding
        FOREIGN KEY (binding_id) REFERENCES data_file_source_bindings (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO data_file_source_bindings (
    file_id, asset_uuid, project_id, mapping_id,
    source_provider, source_locator, source_path_digest,
    size_bytes, source_mtime_millis, checksum,
    source_state, authority_mode, content_state, stable_observation_count,
    objectified_size_bytes, objectified_source_mtime_millis, objectified_checksum,
    first_seen_at, last_seen_at, missing_count, created_by, updated_by
)
SELECT
    f.id,
    f.asset_uuid,
    f.project_id,
    (
        SELECT mapping.id
        FROM data_asset_project_path_mappings mapping
        WHERE mapping.project_id = f.project_id
          AND mapping.deleted = 0
          AND mapping.enabled = 1
          AND (
              CASE
                  WHEN f.storage_key IS NOT NULL AND f.storage_key <> '' THEN f.storage_key
                  WHEN LOWER(f.storage_uri) LIKE 'nas://%' THEN SUBSTRING(f.storage_uri, 7)
                  ELSE f.storage_uri
              END = mapping.nas_path
              OR LEFT(
                  CASE
                      WHEN f.storage_key IS NOT NULL AND f.storage_key <> '' THEN f.storage_key
                      WHEN LOWER(f.storage_uri) LIKE 'nas://%' THEN SUBSTRING(f.storage_uri, 7)
                      ELSE f.storage_uri
                  END,
                  CHAR_LENGTH(CONCAT(mapping.nas_path, '/'))
              ) = CONCAT(mapping.nas_path, '/')
          )
        ORDER BY CHAR_LENGTH(mapping.nas_path) DESC, mapping.id
        LIMIT 1
    ),
    'NAS',
    CASE
        WHEN f.storage_key IS NOT NULL AND f.storage_key <> '' THEN f.storage_key
        WHEN LOWER(f.storage_uri) LIKE 'nas://%' THEN SUBSTRING(f.storage_uri, 7)
        ELSE f.storage_uri
    END,
    SHA2(
        CASE
            WHEN f.storage_key IS NOT NULL AND f.storage_key <> '' THEN f.storage_key
            WHEN LOWER(f.storage_uri) LIKE 'nas://%' THEN SUBSTRING(f.storage_uri, 7)
            ELSE f.storage_uri
        END,
        256
    ),
    COALESCE(f.size_bytes, 0),
    COALESCE(observation.observed_mtime_millis, 0),
    LOWER(COALESCE(active_object.checksum, f.checksum)),
    COALESCE(f.source_state, 'SOURCE_ACTIVE'),
    'NAS_SOURCE',
    CASE
        WHEN active_object.file_id IS NOT NULL THEN 'IN_SYNC'
        WHEN observation.stable = 1 THEN 'NEW_CONTENT_READY'
        ELSE 'AWAITING_STABILITY'
    END,
    CASE
        WHEN observation.stable = 1 THEN 2
        WHEN observation.file_id IS NOT NULL THEN 1
        ELSE 0
    END,
    active_object.size_bytes,
    CASE
        WHEN active_object.file_id IS NOT NULL THEN observation.observed_mtime_millis
        ELSE NULL
    END,
    LOWER(active_object.checksum),
    f.created_at,
    COALESCE(observation.observed_at, f.last_verified_at, f.updated_at),
    COALESCE(f.source_missing_count, 0),
    f.created_by,
    f.updated_by
FROM data_file_resources f
LEFT JOIN data_objectification_scan_observations observation
  ON observation.file_id = f.id
LEFT JOIN (
    SELECT
        version.file_id,
        COALESCE(version.checksum, object.checksum) AS checksum,
        COALESCE(version.size_bytes, object.size_bytes) AS size_bytes
    FROM data_file_object_versions version
    JOIN data_storage_objects object
      ON object.id = version.storage_object_id
     AND object.deleted = 0
    WHERE version.active = 1
      AND version.deleted = 0
      AND version.storage_state = 'OBJECT_STORED'
) active_object
  ON active_object.file_id = f.id
WHERE f.deleted = 0
  AND (
      UPPER(COALESCE(f.storage_provider, 'NAS')) = 'NAS'
      OR LOWER(f.storage_uri) LIKE 'nas://%'
      OR f.storage_uri LIKE '/%'
  );

ALTER TABLE data_objectification_job_items
    ADD COLUMN source_binding_id BIGINT NULL AFTER file_id,
    ADD COLUMN source_snapshot_size_bytes BIGINT NULL AFTER checksum,
    ADD COLUMN source_snapshot_mtime_millis BIGINT NULL AFTER source_snapshot_size_bytes,
    ADD COLUMN source_snapshot_path_digest CHAR(64) NULL AFTER source_snapshot_mtime_millis,
    ADD COLUMN source_snapshot_row_version BIGINT NULL AFTER source_snapshot_path_digest,
    ADD KEY idx_objectification_item_source_binding (source_binding_id),
    ADD CONSTRAINT fk_objectification_item_source_binding
        FOREIGN KEY (source_binding_id) REFERENCES data_file_source_bindings (id);

-- Preserve the existing queue across the V60 upgrade. These values are the
-- source snapshot that the restarted worker must validate before publishing.
UPDATE data_objectification_job_items item
JOIN data_file_source_bindings binding
  ON binding.file_id = item.file_id
 AND binding.project_id = item.project_id
 AND binding.deleted = 0
 AND binding.authority_mode = 'NAS_SOURCE'
SET item.source_binding_id = binding.id,
    item.source_snapshot_size_bytes = binding.size_bytes,
    item.source_snapshot_mtime_millis = binding.source_mtime_millis,
    item.source_snapshot_path_digest = binding.source_path_digest,
    item.source_snapshot_row_version = binding.row_version
WHERE item.deleted = 0
  AND item.source_binding_id IS NULL;

ALTER TABLE data_file_access_tickets
    DROP CHECK chk_access_ticket_read_policy,
    DROP CHECK chk_access_ticket_read_binding,
    ADD CONSTRAINT chk_access_ticket_read_policy
        CHECK (read_policy IN (
            'STANDARD', 'MOBILE_MINIO_ONLY', 'OBJECT_VERSION_PINNED'
        )),
    ADD CONSTRAINT chk_access_ticket_read_binding
        CHECK (
            (read_policy = 'STANDARD' AND source_object_version_id IS NULL)
            OR (
                read_policy IN ('MOBILE_MINIO_ONLY', 'OBJECT_VERSION_PINNED')
                AND source_object_version_id IS NOT NULL
            )
        );
