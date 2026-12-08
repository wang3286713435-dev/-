ALTER TABLE data_file_upload_entries
    ADD COLUMN ifc_scan_binding_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN ifc_conflict_file_row_version BIGINT NULL;

ALTER TABLE visualization_bim_lw_mac_legacy_ifc_evidence
    DROP CHECK chk_mac_legacy_ifc_content,
    ADD CONSTRAINT chk_mac_legacy_ifc_content CHECK (
        physical_mime IN ('text/plain','application/octet-stream','binary/octet-stream','application/ifc')
        AND source_size > 0
    );
