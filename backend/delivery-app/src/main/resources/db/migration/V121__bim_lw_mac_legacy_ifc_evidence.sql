-- Exact attestation for an employee-selected NAS IFC; this is not a file-wide MIME allowlist.
CREATE TABLE visualization_bim_lw_mac_legacy_ifc_evidence (
    revision_object_id BIGINT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    object_version_id BIGINT NOT NULL,
    storage_object_id BIGINT NOT NULL,
    physical_pin_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_size BIGINT UNSIGNED NOT NULL,
    physical_mime VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    prefix_checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    verified_by BIGINT NOT NULL,
    verified_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_mac_legacy_ifc_binding
        FOREIGN KEY (project_id, file_id, revision_id, object_version_id, revision_object_id)
        REFERENCES data_file_revision_objects(project_id, file_id, revision_id, object_version_id, id),
    CONSTRAINT chk_mac_legacy_ifc_content
        CHECK (physical_mime IN ('text/plain','application/octet-stream','binary/octet-stream') AND source_size > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
