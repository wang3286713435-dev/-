-- REMOTE-DEMO-2: bind controlled download tickets to trace and download mode.

ALTER TABLE data_file_access_tickets
    ADD COLUMN trace_id VARCHAR(64) NULL AFTER action,
    ADD COLUMN download_mode VARCHAR(32) NOT NULL DEFAULT 'STANDARD' AFTER trace_id,
    ADD KEY idx_access_ticket_trace (trace_id);
