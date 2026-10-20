-- A retired binding is historical evidence, not the current owner of a locator.
-- Preserve all source/file/version rows and the independent file-identity key.
-- One atomic ALTER keeps current-locator uniqueness enforced during replacement.
SET @v107_previous_lock_wait_timeout = @@SESSION.lock_wait_timeout;
SET SESSION lock_wait_timeout = 15;

ALTER TABLE data_file_source_bindings
    ADD COLUMN current_locator_digest CHAR(64)
        GENERATED ALWAYS AS (
            CASE WHEN deleted = 0 AND source_state <> 'SOURCE_RETIRED'
                THEN source_path_digest ELSE NULL END
        ) VIRTUAL,
    ADD UNIQUE KEY uk_file_source_binding_current_locator (
        project_id, mapping_id, current_locator_digest
    ),
    ADD KEY idx_file_source_binding_locator_history (
        project_id, mapping_id, source_path_digest, delete_token
    ),
    DROP INDEX uk_file_source_binding_locator_token;

SET SESSION lock_wait_timeout = @v107_previous_lock_wait_timeout;
