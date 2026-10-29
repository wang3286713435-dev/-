-- Preserve the audit history while covering project-scoped latest-event lookups.
SET @v109_previous_lock_wait_timeout = @@SESSION.lock_wait_timeout;
SET SESSION lock_wait_timeout = 15;

ALTER TABLE data_asset_events
    ADD INDEX idx_asset_event_project_created_operator (
        project_id, created_at, operator_id
    ),
    ALGORITHM = INPLACE,
    LOCK = NONE;

SET SESSION lock_wait_timeout = @v109_previous_lock_wait_timeout;
