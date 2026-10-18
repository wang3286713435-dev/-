-- BIM-LW V2 exact physical source freeze.
--
-- Existing rows intentionally remain NULL. V84 cannot prove which physical
-- MinIO object version an already-created historical job actually consumed.
-- Runtime publication therefore fails closed for historical NULL bindings;
-- only newly created jobs may publish READY after canonically resolving both
-- the storage-object ledger ID and its immutable physical object version.

ALTER TABLE visualization_bim_lw_jobs
    ADD COLUMN source_storage_object_id BIGINT NULL
        AFTER source_object_version_id,
    ADD COLUMN source_physical_object_version_id VARCHAR(255)
        CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER source_storage_object_id,
    ADD KEY idx_bim_lw_job_source_storage (source_storage_object_id),
    ADD UNIQUE KEY uk_bim_lw_job_physical_scope (
        id, project_id, model_id, file_id, revision_id,
        source_object_version_id, desired_profile,
        source_storage_object_id, source_physical_object_version_id
    ),
    ADD CONSTRAINT fk_bim_lw_job_source_storage
        FOREIGN KEY (source_storage_object_id)
        REFERENCES data_storage_objects (id),
    -- Keep both source fields null for historical rows, or require both.
    -- Explicit IS NOT NULL guards are required because MySQL CHECK accepts
    -- UNKNOWN, which a comparison against a lone NULL would otherwise yield.
    ADD CONSTRAINT chk_bim_lw_job_physical_source CHECK (
        (
            source_storage_object_id IS NULL
            AND source_physical_object_version_id IS NULL
        )
        OR (
            source_storage_object_id IS NOT NULL
            AND source_physical_object_version_id IS NOT NULL
            AND
            source_storage_object_id > 0
            AND CHAR_LENGTH(TRIM(source_physical_object_version_id)) > 0
        )
    );

ALTER TABLE visualization_bim_lw_artifact_sets
    ADD COLUMN source_storage_object_id BIGINT NULL
        AFTER source_object_version_id,
    ADD COLUMN source_physical_object_version_id VARCHAR(255)
        CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER source_storage_object_id,
    ADD KEY idx_bim_lw_artifact_source_storage (source_storage_object_id),
    ADD CONSTRAINT fk_bim_lw_artifact_source_storage
        FOREIGN KEY (source_storage_object_id)
        REFERENCES data_storage_objects (id),
    ADD CONSTRAINT fk_bim_lw_artifact_physical_scope
        FOREIGN KEY (
            job_id, project_id, model_id, file_id, revision_id,
            source_object_version_id, desired_profile,
            source_storage_object_id, source_physical_object_version_id
        ) REFERENCES visualization_bim_lw_jobs (
            id, project_id, model_id, file_id, revision_id,
            source_object_version_id, desired_profile,
            source_storage_object_id, source_physical_object_version_id
        ),
    -- Repeat the same two-column nullability invariant for artifact sets.
    ADD CONSTRAINT chk_bim_lw_artifact_physical_source CHECK (
        (
            source_storage_object_id IS NULL
            AND source_physical_object_version_id IS NULL
        )
        OR (
            source_storage_object_id IS NOT NULL
            AND source_physical_object_version_id IS NOT NULL
            AND
            source_storage_object_id > 0
            AND CHAR_LENGTH(TRIM(source_physical_object_version_id)) > 0
        )
    );
