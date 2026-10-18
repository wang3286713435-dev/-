-- IMPORTANT: before merge, re-check latest main; V54 was verified after accepted M3Y-4/V51 and must be renumbered if occupied.
-- Historical lightweight jobs deliberately remain NULL: their exact source object version cannot be reconstructed safely.

ALTER TABLE visualization_lightweight_jobs
    ADD COLUMN source_object_version_id BIGINT NULL AFTER file_id,
    ADD KEY idx_lightweight_job_source_version (source_object_version_id),
    ADD CONSTRAINT fk_lightweight_job_source_version
        FOREIGN KEY (source_object_version_id) REFERENCES data_file_object_versions (id);
