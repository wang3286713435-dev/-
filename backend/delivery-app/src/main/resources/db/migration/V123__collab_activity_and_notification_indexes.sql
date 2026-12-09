-- Additive covering indexes for Collab project upload notifications and /bim-lw/activity polling.
SET @v123_previous_lock_wait_timeout = @@SESSION.lock_wait_timeout;
SET SESSION lock_wait_timeout = 15;

ALTER TABLE core_notifications
    ADD INDEX idx_core_notifications_collab_project (
        recipient_user_id, notification_type, source_ref_type, source_ref_id,
        deleted, active, read_at, created_at
    ),
    ALGORITHM = INPLACE,
    LOCK = NONE;

ALTER TABLE visualization_bim_lw_jobs
    ADD INDEX idx_bim_lw_job_collab_activity (
        project_id, requested_by_user_id, priority_class, request_origin,
        status, updated_at
    ),
    ALGORITHM = INPLACE,
    LOCK = NONE;

SET SESSION lock_wait_timeout = @v123_previous_lock_wait_timeout;
