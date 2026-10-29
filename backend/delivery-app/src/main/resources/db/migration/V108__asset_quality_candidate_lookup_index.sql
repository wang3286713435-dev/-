-- Keep historical scan evidence; make project/review counts index-covered.
SET @v108_previous_lock_wait_timeout = @@SESSION.lock_wait_timeout;
SET SESSION lock_wait_timeout = 15;

ALTER TABLE data_asset_scan_candidates
    ADD INDEX idx_asset_candidate_quality_project (
        matched_project_id, deleted, review_status, scan_task_id
    ),
    ALGORITHM = INPLACE,
    LOCK = NONE;

SET SESSION lock_wait_timeout = @v108_previous_lock_wait_timeout;
