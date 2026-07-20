-- M3Y-3: queue continuation, structured failure pool, circuit breaker and leases.

ALTER TABLE data_objectification_jobs
    ADD COLUMN parent_job_id BIGINT NULL AFTER id,
    ADD COLUMN continuation_root_id BIGINT NULL AFTER parent_job_id,
    ADD COLUMN continuation_sequence INT NOT NULL DEFAULT 0 AFTER continuation_root_id,
    ADD COLUMN consecutive_failed_batches INT NOT NULL DEFAULT 0 AFTER continuation_sequence,
    ADD COLUMN dominant_failure_category VARCHAR(64) NULL AFTER consecutive_failed_batches,
    ADD COLUMN circuit_state VARCHAR(32) NOT NULL DEFAULT 'CLOSED' AFTER dominant_failure_category,
    ADD COLUMN terminal_reason VARCHAR(255) NULL AFTER circuit_state,
    ADD COLUMN max_total_files INT NOT NULL DEFAULT 2000 AFTER terminal_reason,
    ADD COLUMN max_total_bytes BIGINT NOT NULL DEFAULT 4294967296 AFTER max_total_files,
    ADD COLUMN worker_lease_owner VARCHAR(128) NULL AFTER worker_lease_until,
    ADD COLUMN worker_heartbeat_at TIMESTAMP NULL AFTER worker_lease_owner,
    ADD KEY idx_objectification_job_parent (parent_job_id),
    ADD KEY idx_objectification_job_continuation (continuation_root_id, continuation_sequence),
    ADD KEY idx_objectification_job_lease_circuit (job_status, circuit_state, worker_lease_until);

ALTER TABLE data_objectification_job_items
    ADD COLUMN failure_code VARCHAR(64) NULL AFTER failure_reason,
    ADD COLUMN failure_category VARCHAR(64) NULL AFTER failure_code,
    ADD COLUMN retry_disposition VARCHAR(32) NULL AFTER failure_category,
    ADD COLUMN auto_retry_count INT NOT NULL DEFAULT 0 AFTER retry_count,
    ADD COLUMN next_retry_at TIMESTAMP NULL AFTER auto_retry_count,
    ADD COLUMN last_failed_at TIMESTAMP NULL AFTER next_retry_at,
    ADD COLUMN last_heartbeat_at TIMESTAMP NULL AFTER last_failed_at,
    ADD KEY idx_objectification_item_retry_due (item_status, next_retry_at, job_id),
    ADD KEY idx_objectification_item_failure_pool (project_id, item_status, failure_category, retry_disposition),
    ADD KEY idx_objectification_item_heartbeat (item_status, last_heartbeat_at);
