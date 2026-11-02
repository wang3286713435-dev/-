CREATE TABLE data_file_content_evidence (
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    revision_object_id BIGINT NOT NULL PRIMARY KEY,
    object_version_id BIGINT NOT NULL,
    storage_object_id BIGINT NOT NULL,
    checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    size_bytes BIGINT UNSIGNED NOT NULL,
    source_binding_id BIGINT NOT NULL,
    source_row_version BIGINT UNSIGNED NOT NULL,
    integrity_state VARCHAR(16) NOT NULL,
    scan_state VARCHAR(16) NOT NULL,
    observed_at TIMESTAMP(6) NOT NULL,
    scanned_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY idx_content_evidence_current (project_id,file_id,revision_id),
    CONSTRAINT fk_content_evidence_revision FOREIGN KEY (project_id,file_id,revision_id)
        REFERENCES data_file_revisions(project_id,file_id,id),
    CONSTRAINT fk_content_evidence_binding FOREIGN KEY (revision_object_id) REFERENCES data_file_revision_objects(id),
    CONSTRAINT fk_content_evidence_version FOREIGN KEY (file_id,object_version_id) REFERENCES data_file_object_versions(file_id,id),
    CONSTRAINT fk_content_evidence_object FOREIGN KEY (storage_object_id) REFERENCES data_storage_objects(id),
    CONSTRAINT fk_content_evidence_source FOREIGN KEY (source_binding_id) REFERENCES data_file_source_bindings(id),
    CONSTRAINT ck_content_evidence_integrity CHECK (integrity_state='VERIFIED'),
    CONSTRAINT ck_content_evidence_checksum CHECK (checksum REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT ck_content_evidence_scan CHECK (
        (scan_state='SAFE' AND scanned_at IS NOT NULL)
        OR (scan_state='NOT_SCANNED' AND scanned_at IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
