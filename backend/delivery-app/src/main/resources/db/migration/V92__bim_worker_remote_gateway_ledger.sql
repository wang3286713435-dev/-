-- Restart-safe, provider-neutral ledger for remote BIM-LW worker transport.
--
-- This migration deliberately does not duplicate jobs, attempts, artifacts,
-- READY pointers or MinIO coordinates. It stores only opaque public handles,
-- hashes of credentials/certificates/fences, transfer progress and publication
-- reconciliation state. Physical model and artifact ownership remains in the
-- V67+ BIM-LW and objectification ledgers.

-- MySQL 8.4 requires an explicit composite unique key for the remote
-- job/project foreign key. The job id is already the primary key; this additive
-- key only makes the existing project ownership usable as an FK target.
ALTER TABLE visualization_bim_lw_jobs
    ADD UNIQUE KEY uk_bim_lw_job_remote_scope (id, project_id);

CREATE TABLE visualization_bim_worker_nodes (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    node_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    display_name VARCHAR(128) NOT NULL,
    node_kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'ACTIVE',
    max_concurrency INT UNSIGNED NOT NULL DEFAULT 1,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    last_seen_at TIMESTAMP(6) NULL,
    revoked_at TIMESTAMP(6) NULL,
    revocation_reason_code VARCHAR(96)
        CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_node_handle (node_handle),
    KEY idx_bim_worker_node_status (status, updated_at, id),
    CONSTRAINT chk_bim_worker_node_handle
        CHECK (node_handle REGEXP '^bimnode_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_node_name
        CHECK (CHAR_LENGTH(TRIM(display_name)) BETWEEN 1 AND 128),
    CONSTRAINT chk_bim_worker_node_kind
        CHECK (node_kind IN ('WINDOWS_ONE_STOP', 'LINUX_CONTAINER')),
    CONSTRAINT chk_bim_worker_node_status
        CHECK (status IN ('ACTIVE', 'PAUSED', 'REVOKED')),
    CONSTRAINT chk_bim_worker_node_concurrency
        CHECK (max_concurrency BETWEEN 1 AND 64),
    CONSTRAINT chk_bim_worker_node_revocation CHECK (
        (status = 'REVOKED' AND revoked_at IS NOT NULL
            AND revocation_reason_code REGEXP '^[A-Z0-9_]{1,96}$')
        OR (status <> 'REVOKED' AND revoked_at IS NULL
            AND revocation_reason_code IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_node_certificates (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    node_id BIGINT NOT NULL,
    certificate_fingerprint_sha256 CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    certificate_serial_digest CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'ACTIVE',
    active_node_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN state = 'ACTIVE' THEN node_id ELSE NULL END
    ) STORED,
    valid_from TIMESTAMP(6) NOT NULL,
    valid_until TIMESTAMP(6) NOT NULL,
    activated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    retired_at TIMESTAMP(6) NULL,
    revoked_at TIMESTAMP(6) NULL,
    revocation_reason_code VARCHAR(96)
        CHARACTER SET ascii COLLATE ascii_bin NULL,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_certificate_fingerprint (
        certificate_fingerprint_sha256
    ),
    UNIQUE KEY uk_bim_worker_certificate_active_node (active_node_id),
    KEY idx_bim_worker_certificate_node (node_id, state, updated_at),
    CONSTRAINT fk_bim_worker_certificate_node FOREIGN KEY (node_id)
        REFERENCES visualization_bim_worker_nodes (id),
    CONSTRAINT chk_bim_worker_certificate_fingerprint
        CHECK (certificate_fingerprint_sha256 REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_certificate_serial
        CHECK (certificate_serial_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_certificate_state
        CHECK (state IN ('ACTIVE', 'RETIRED', 'REVOKED')),
    CONSTRAINT chk_bim_worker_certificate_validity
        CHECK (valid_until > valid_from),
    CONSTRAINT chk_bim_worker_certificate_terminal CHECK (
        (state = 'ACTIVE' AND retired_at IS NULL AND revoked_at IS NULL
            AND revocation_reason_code IS NULL)
        OR (state = 'RETIRED' AND retired_at IS NOT NULL
            AND revoked_at IS NULL AND revocation_reason_code IS NULL)
        OR (state = 'REVOKED' AND revoked_at IS NOT NULL
            AND revocation_reason_code REGEXP '^[A-Z0-9_]{1,96}$')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_attempt_bindings (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    node_id BIGINT NOT NULL,
    attempt_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    credential_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fencing_token_digest CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_lease_epoch BIGINT UNSIGNED NOT NULL,
    lease_owner VARCHAR(128) NOT NULL,
    lease_expires_at TIMESTAMP(6) NOT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'ACTIVE',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    revoked_at TIMESTAMP(6) NULL,
    revocation_reason_code VARCHAR(96)
        CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_binding_attempt (attempt_id),
    UNIQUE KEY uk_bim_worker_binding_handle (attempt_handle),
    UNIQUE KEY uk_bim_worker_binding_scope (
        id, job_id, attempt_id, project_id, node_id
    ),
    KEY idx_bim_worker_binding_node (
        node_id, state, lease_expires_at, attempt_id
    ),
    CONSTRAINT fk_bim_worker_binding_attempt
        FOREIGN KEY (job_id, attempt_id)
        REFERENCES visualization_bim_lw_attempts (job_id, id),
    CONSTRAINT fk_bim_worker_binding_job_project
        FOREIGN KEY (job_id, project_id)
        REFERENCES visualization_bim_lw_jobs (id, project_id),
    CONSTRAINT fk_bim_worker_binding_node FOREIGN KEY (node_id)
        REFERENCES visualization_bim_worker_nodes (id),
    CONSTRAINT chk_bim_worker_binding_handle
        CHECK (attempt_handle REGEXP '^bimattempt_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_binding_credential
        CHECK (credential_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_binding_fence
        CHECK (fencing_token_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_binding_epoch
        CHECK (attempt_lease_epoch > 0),
    CONSTRAINT chk_bim_worker_binding_owner
        CHECK (CHAR_LENGTH(TRIM(lease_owner)) BETWEEN 1 AND 128),
    CONSTRAINT chk_bim_worker_binding_state
        CHECK (state IN ('ACTIVE', 'REVOKED', 'EXPIRED', 'SUPERSEDED')),
    CONSTRAINT chk_bim_worker_binding_revocation CHECK (
        (state = 'REVOKED' AND revoked_at IS NOT NULL
            AND revocation_reason_code REGEXP '^[A-Z0-9_]{1,96}$')
        OR (state <> 'REVOKED' AND revoked_at IS NULL
            AND revocation_reason_code IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_request_replays (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    node_id BIGINT NOT NULL,
    request_id VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    operation VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    control_outcome VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL,
    response_binding_id BIGINT NULL,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    sent_at TIMESTAMP(6) NOT NULL,
    received_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_request_global (request_id),
    KEY idx_bim_worker_request_expiry (expires_at, id),
    KEY idx_bim_worker_request_node (node_id, received_at, id),
    CONSTRAINT fk_bim_worker_request_node FOREIGN KEY (node_id)
        REFERENCES visualization_bim_worker_nodes (id),
    CONSTRAINT fk_bim_worker_request_response_binding
        FOREIGN KEY (response_binding_id)
        REFERENCES visualization_bim_worker_attempt_bindings (id),
    CONSTRAINT chk_bim_worker_request_id
        CHECK (request_id REGEXP '^bimrequest_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_request_operation CHECK (
        operation IN (
            'SOURCE_EXPORT_TICKET', 'SOURCE_TICKET_EXCHANGE',
            'SOURCE_RANGE_READ', 'ARTIFACT_UPLOAD_CREATE',
            'ARTIFACT_PART_WRITE', 'ARTIFACT_OBJECT_COMPLETE',
            'ARTIFACT_FINALIZE', 'PUBLICATION_STATUS',
            'CLEANUP_ACKNOWLEDGE',
            'NODE_REGISTER', 'NODE_HEARTBEAT', 'NODE_DRAIN', 'ATTEMPT_CLAIM',
            'ATTEMPT_HEARTBEAT', 'ATTEMPT_FINAL_STATUS',
            'ATTEMPT_CANCEL_ACK', 'ATTEMPT_TERMINAL_CLEANUP_AUTHORIZE',
            'ATTEMPT_TERMINAL_CLEANUP_ACK', 'ATTEMPT_RECOVERY'
        )
    ),
    CONSTRAINT chk_bim_worker_request_digest CHECK (
        request_digest IS NULL
        OR request_digest REGEXP '^[0-9a-f]{64}$'
    ),
    CONSTRAINT chk_bim_worker_request_control_outcome CHECK (
        control_outcome IS NULL
        OR control_outcome IN (
            'CONSUMED', 'NO_WORK', 'CLAIMED', 'DRAINED', 'RECOVERED',
            'CANCEL_ACKED', 'CLEANUP_ALLOWED', 'CLEANUP_ACKED'
        )
    ),
    CONSTRAINT chk_bim_worker_request_control_shape CHECK (
        (operation IN (
            'SOURCE_EXPORT_TICKET', 'SOURCE_TICKET_EXCHANGE',
            'SOURCE_RANGE_READ', 'ARTIFACT_UPLOAD_CREATE',
            'ARTIFACT_PART_WRITE', 'ARTIFACT_OBJECT_COMPLETE',
            'ARTIFACT_FINALIZE', 'PUBLICATION_STATUS',
            'CLEANUP_ACKNOWLEDGE'
        ) AND request_digest IS NULL
          AND control_outcome IS NULL
          AND response_binding_id IS NULL)
        OR
        (operation IN (
            'NODE_REGISTER', 'NODE_HEARTBEAT', 'NODE_DRAIN', 'ATTEMPT_CLAIM',
            'ATTEMPT_HEARTBEAT', 'ATTEMPT_FINAL_STATUS',
            'ATTEMPT_CANCEL_ACK', 'ATTEMPT_TERMINAL_CLEANUP_AUTHORIZE',
            'ATTEMPT_TERMINAL_CLEANUP_ACK', 'ATTEMPT_RECOVERY'
        ) AND request_digest REGEXP '^[0-9a-f]{64}$'
          AND (
              (operation = 'ATTEMPT_CLAIM'
                AND ((control_outcome = 'CLAIMED'
                        AND response_binding_id IS NOT NULL)
                    OR (control_outcome IN ('NO_WORK', 'DRAINED')
                        AND response_binding_id IS NULL)
                    OR (control_outcome IS NULL
                        AND response_binding_id IS NULL)))
              OR (operation = 'ATTEMPT_RECOVERY'
                AND (control_outcome IS NULL
                    OR control_outcome = 'RECOVERED')
                AND response_binding_id IS NULL)
              OR (operation = 'NODE_DRAIN'
                AND (control_outcome IS NULL
                    OR control_outcome = 'DRAINED')
                AND response_binding_id IS NULL)
              OR (operation = 'ATTEMPT_CANCEL_ACK'
                AND ((control_outcome IS NULL
                        AND response_binding_id IS NULL)
                    OR (control_outcome = 'CANCEL_ACKED'
                        AND response_binding_id IS NOT NULL)))
              OR (operation = 'ATTEMPT_TERMINAL_CLEANUP_AUTHORIZE'
                AND ((control_outcome IS NULL
                        AND response_binding_id IS NULL)
                    OR (control_outcome = 'CLEANUP_ALLOWED'
                        AND response_binding_id IS NOT NULL)))
              OR (operation = 'ATTEMPT_TERMINAL_CLEANUP_ACK'
                AND ((control_outcome IS NULL
                        AND response_binding_id IS NULL)
                    OR (control_outcome = 'CLEANUP_ACKED'
                        AND response_binding_id IS NOT NULL)))
              OR (operation IN (
                    'NODE_REGISTER', 'NODE_HEARTBEAT',
                    'ATTEMPT_HEARTBEAT', 'ATTEMPT_FINAL_STATUS'
                  )
                AND (control_outcome IS NULL
                    OR control_outcome = 'CONSUMED')
                AND response_binding_id IS NULL)
          ))
    ),
    CONSTRAINT chk_bim_worker_request_time
        CHECK (expires_at > received_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_node_drain_events (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    node_id BIGINT NOT NULL,
    request_replay_id BIGINT NOT NULL,
    mode VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    requested_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_node_drain_request (request_replay_id),
    KEY idx_bim_worker_node_drain_node (node_id, requested_at, id),
    CONSTRAINT fk_bim_worker_node_drain_node FOREIGN KEY (node_id)
        REFERENCES visualization_bim_worker_nodes (id),
    CONSTRAINT fk_bim_worker_node_drain_request FOREIGN KEY (request_replay_id)
        REFERENCES visualization_bim_worker_request_replays (id),
    CONSTRAINT chk_bim_worker_node_drain_mode
        CHECK (mode IN ('GRACEFUL', 'EMERGENCY')),
    CONSTRAINT chk_bim_worker_node_drain_reason CHECK (
        reason IN (
            'OPERATOR_REQUEST', 'LOW_WORK_DISK', 'LOW_MEMORY',
            'CERTIFICATE_ROTATION', 'SOFTWARE_UPDATE', 'HEALTH_CHECK_FAILED'
        )
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_attempt_cancel_acknowledgements (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    request_replay_id BIGINT NOT NULL,
    binding_id BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    node_id BIGINT NOT NULL,
    receipt_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    interrupted_phase VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    acknowledged_at TIMESTAMP(6) NOT NULL,
    received_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_cancel_ack_request (request_replay_id),
    UNIQUE KEY uk_bim_worker_cancel_ack_binding (binding_id),
    UNIQUE KEY uk_bim_worker_cancel_ack_receipt (receipt_handle),
    CONSTRAINT fk_bim_worker_cancel_ack_request FOREIGN KEY (request_replay_id)
        REFERENCES visualization_bim_worker_request_replays (id),
    CONSTRAINT fk_bim_worker_cancel_ack_binding
        FOREIGN KEY (binding_id, job_id, attempt_id, project_id, node_id)
        REFERENCES visualization_bim_worker_attempt_bindings (
            id, job_id, attempt_id, project_id, node_id
        ),
    CONSTRAINT chk_bim_worker_cancel_ack_receipt
        CHECK (receipt_handle REGEXP '^bimcancelack_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_cancel_ack_reason CHECK (
        reason IN (
            'OPERATOR_CANCELED', 'SOURCE_SUPERSEDED',
            'SOURCE_BINDING_CHANGED', 'PROJECT_ACCESS_REVOKED',
            'NODE_CERTIFICATE_REVOKED', 'LEASE_LOST'
        )
    ),
    CONSTRAINT chk_bim_worker_cancel_ack_phase CHECK (
        interrupted_phase IN (
            'CLAIMED', 'DOWNLOADING', 'CONVERTING', 'UPLOADING',
            'AWAITING_PUBLICATION', 'CLEANING'
        )
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_terminal_cleanup_authorizations (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    request_replay_id BIGINT NOT NULL,
    binding_id BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    node_id BIGINT NOT NULL,
    authorization_handle VARCHAR(96)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cleanup_credential_hash CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    terminal_status VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'ISSUED',
    active_binding_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN state = 'ISSUED' THEN binding_id ELSE NULL END
    ) STORED,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    issued_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    acknowledged_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_terminal_cleanup_request (request_replay_id),
    UNIQUE KEY uk_bim_worker_terminal_cleanup_handle (authorization_handle),
    UNIQUE KEY uk_bim_worker_terminal_cleanup_credential (
        cleanup_credential_hash
    ),
    UNIQUE KEY uk_bim_worker_terminal_cleanup_active (active_binding_id),
    UNIQUE KEY uk_bim_worker_terminal_cleanup_scope (
        id, binding_id, job_id, attempt_id, project_id, node_id
    ),
    KEY idx_bim_worker_terminal_cleanup_expiry (state, expires_at, id),
    CONSTRAINT fk_bim_worker_terminal_cleanup_request
        FOREIGN KEY (request_replay_id)
        REFERENCES visualization_bim_worker_request_replays (id),
    CONSTRAINT fk_bim_worker_terminal_cleanup_binding
        FOREIGN KEY (binding_id, job_id, attempt_id, project_id, node_id)
        REFERENCES visualization_bim_worker_attempt_bindings (
            id, job_id, attempt_id, project_id, node_id
        ),
    CONSTRAINT chk_bim_worker_terminal_cleanup_auth_handle CHECK (
        authorization_handle REGEXP
            '^bimattemptcleanupauth_[0-9a-f]{64}$'
    ),
    CONSTRAINT chk_bim_worker_terminal_cleanup_credential CHECK (
        cleanup_credential_hash REGEXP '^[0-9a-f]{64}$'
    ),
    CONSTRAINT chk_bim_worker_terminal_cleanup_status CHECK (
        terminal_status IN ('RETRYABLE_FAILED', 'FINAL_FAILED', 'CANCELED')
    ),
    CONSTRAINT chk_bim_worker_terminal_cleanup_state CHECK (
        state IN ('ISSUED', 'ACKNOWLEDGED', 'FAILED', 'EXPIRED')
    ),
    CONSTRAINT chk_bim_worker_terminal_cleanup_time
        CHECK (expires_at > issued_at),
    CONSTRAINT chk_bim_worker_terminal_cleanup_ack_time CHECK (
        (state IN ('ISSUED', 'EXPIRED') AND acknowledged_at IS NULL)
        OR (state IN ('ACKNOWLEDGED', 'FAILED')
            AND acknowledged_at IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_terminal_cleanup_acknowledgements (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    request_replay_id BIGINT NOT NULL,
    authorization_id BIGINT NOT NULL,
    binding_id BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    node_id BIGINT NOT NULL,
    receipt_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    result VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    failure_code VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NULL,
    failure_summary VARCHAR(512) NULL,
    evidence_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    completed_at TIMESTAMP(6) NOT NULL,
    received_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_terminal_cleanup_ack_request (request_replay_id),
    UNIQUE KEY uk_bim_worker_terminal_cleanup_ack_authorization (
        authorization_id
    ),
    UNIQUE KEY uk_bim_worker_terminal_cleanup_ack_receipt (receipt_handle),
    CONSTRAINT fk_bim_worker_terminal_cleanup_ack_request
        FOREIGN KEY (request_replay_id)
        REFERENCES visualization_bim_worker_request_replays (id),
    CONSTRAINT fk_bim_worker_terminal_cleanup_ack_authorization
        FOREIGN KEY (
            authorization_id, binding_id, job_id, attempt_id,
            project_id, node_id
        ) REFERENCES visualization_bim_worker_terminal_cleanup_authorizations (
            id, binding_id, job_id, attempt_id, project_id, node_id
        ),
    CONSTRAINT chk_bim_worker_terminal_cleanup_ack_receipt CHECK (
        receipt_handle REGEXP '^bimattemptcleanupack_[0-9a-f]{64}$'
    ),
    CONSTRAINT chk_bim_worker_terminal_cleanup_ack_result
        CHECK (result IN ('DELETED', 'ALREADY_ABSENT', 'FAILED')),
    CONSTRAINT chk_bim_worker_terminal_cleanup_ack_failure CHECK (
        (result = 'FAILED'
            AND failure_code REGEXP '^[A-Z][A-Z0-9_]{0,95}$'
            AND CHAR_LENGTH(TRIM(failure_summary)) BETWEEN 1 AND 512)
        OR (result <> 'FAILED'
            AND failure_code IS NULL AND failure_summary IS NULL)
    ),
    CONSTRAINT chk_bim_worker_terminal_cleanup_ack_evidence
        CHECK (evidence_digest REGEXP '^[0-9a-f]{64}$')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_source_tickets (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    binding_id BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    node_id BIGINT NOT NULL,
    ticket_credential_hash CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    issuer_instance_handle VARCHAR(96)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_binding_digest CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    max_bytes BIGINT UNSIGNED NOT NULL,
    attempt_lease_epoch BIGINT UNSIGNED NOT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'ISSUED',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    issued_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    consumed_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_source_ticket_hash (ticket_credential_hash),
    UNIQUE KEY uk_bim_worker_source_ticket_scope (
        id, binding_id, job_id, attempt_id, project_id, node_id
    ),
    KEY idx_bim_worker_source_ticket_expiry (state, expires_at, id),
    CONSTRAINT fk_bim_worker_source_ticket_binding
        FOREIGN KEY (binding_id, job_id, attempt_id, project_id, node_id)
        REFERENCES visualization_bim_worker_attempt_bindings (
            id, job_id, attempt_id, project_id, node_id
        ),
    CONSTRAINT chk_bim_worker_source_ticket_credential
        CHECK (ticket_credential_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_source_ticket_instance
        CHECK (issuer_instance_handle REGEXP '^biminstance_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_source_ticket_handle
        CHECK (source_handle REGEXP '^bimsource_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_source_ticket_binding_digest
        CHECK (source_binding_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_source_ticket_bounds
        CHECK (max_bytes > 0 AND attempt_lease_epoch > 0),
    CONSTRAINT chk_bim_worker_source_ticket_state
        CHECK (state IN ('ISSUED', 'CONSUMED', 'EXPIRED', 'REVOKED')),
    CONSTRAINT chk_bim_worker_source_ticket_time CHECK (
        expires_at > issued_at
        AND ((state = 'CONSUMED' AND consumed_at IS NOT NULL)
            OR (state <> 'CONSUMED' AND consumed_at IS NULL))
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_source_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    ticket_id BIGINT NOT NULL,
    binding_id BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    node_id BIGINT NOT NULL,
    session_credential_hash CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    issuer_instance_handle VARCHAR(96)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_binding_digest CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_size_bytes BIGINT UNSIGNED NOT NULL,
    source_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    max_range_bytes INT UNSIGNED NOT NULL,
    next_offset BIGINT UNSIGNED NOT NULL DEFAULT 0,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'ACTIVE',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    issued_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    completed_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_source_session_ticket (ticket_id),
    UNIQUE KEY uk_bim_worker_source_session_hash (session_credential_hash),
    KEY idx_bim_worker_source_session_expiry (state, expires_at, id),
    CONSTRAINT fk_bim_worker_source_session_ticket
        FOREIGN KEY (
            ticket_id, binding_id, job_id, attempt_id, project_id, node_id
        ) REFERENCES visualization_bim_worker_source_tickets (
            id, binding_id, job_id, attempt_id, project_id, node_id
        ),
    CONSTRAINT chk_bim_worker_source_session_credential
        CHECK (session_credential_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_source_session_instance
        CHECK (issuer_instance_handle REGEXP '^biminstance_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_source_session_handle
        CHECK (source_handle REGEXP '^bimsource_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_source_session_binding_digest
        CHECK (source_binding_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_source_session_sha
        CHECK (source_sha256 REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_source_session_bounds CHECK (
        source_size_bytes > 0
        AND max_range_bytes BETWEEN 1 AND 67108864
        AND next_offset <= source_size_bytes
    ),
    CONSTRAINT chk_bim_worker_source_session_state
        CHECK (state IN ('ACTIVE', 'COMPLETED', 'ABORTED', 'EXPIRED')),
    CONSTRAINT chk_bim_worker_source_session_time CHECK (
        expires_at > issued_at
        AND ((state = 'COMPLETED' AND completed_at IS NOT NULL)
            OR (state <> 'COMPLETED' AND completed_at IS NULL))
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_upload_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    binding_id BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    node_id BIGINT NOT NULL,
    session_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    credential_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    batch_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    command_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    inventory_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expected_member_count INT UNSIGNED NOT NULL DEFAULT 9,
    state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'UPLOADING',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    expires_at TIMESTAMP(6) NOT NULL,
    completed_at TIMESTAMP(6) NULL,
    last_error_code VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_upload_attempt (attempt_id),
    UNIQUE KEY uk_bim_worker_upload_session_handle (session_handle),
    UNIQUE KEY uk_bim_worker_upload_batch_handle (batch_handle),
    UNIQUE KEY uk_bim_worker_upload_command_handle (command_handle),
    UNIQUE KEY uk_bim_worker_upload_scope (
        id, job_id, attempt_id, project_id, command_handle, batch_handle
    ),
    KEY idx_bim_worker_upload_expiry (state, expires_at, id),
    CONSTRAINT fk_bim_worker_upload_binding
        FOREIGN KEY (binding_id, job_id, attempt_id, project_id, node_id)
        REFERENCES visualization_bim_worker_attempt_bindings (
            id, job_id, attempt_id, project_id, node_id
        ),
    CONSTRAINT chk_bim_worker_upload_session_handle
        CHECK (session_handle REGEXP '^bimupload_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_upload_credential
        CHECK (credential_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_upload_batch
        CHECK (batch_handle REGEXP '^bimbatch_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_upload_command
        CHECK (command_handle REGEXP '^bimcmd_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_upload_inventory
        CHECK (inventory_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_upload_member_count
        CHECK (expected_member_count = 9),
    CONSTRAINT chk_bim_worker_upload_state CHECK (
        state IN (
            'UPLOADING', 'VERIFYING', 'PUBLISHING', 'OUTCOME_UNKNOWN',
            'ACCEPTED', 'REJECTED', 'ABORTED', 'EXPIRED'
        )
    ),
    CONSTRAINT chk_bim_worker_upload_terminal CHECK (
        (state IN ('ACCEPTED', 'REJECTED', 'ABORTED', 'EXPIRED')
            AND completed_at IS NOT NULL)
        OR (state NOT IN ('ACCEPTED', 'REJECTED', 'ABORTED', 'EXPIRED')
            AND completed_at IS NULL)
    ),
    CONSTRAINT chk_bim_worker_upload_error CHECK (
        last_error_code IS NULL
        OR last_error_code REGEXP '^[A-Z0-9_]{1,96}$'
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_upload_members (
    session_id BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    command_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    batch_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    slot_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    object_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    declared_size_bytes BIGINT UNSIGNED NOT NULL,
    declared_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    declared_mime_type VARCHAR(128) NOT NULL,
    actual_size_bytes BIGINT UNSIGNED NULL,
    actual_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    actual_mime_type VARCHAR(128) NULL,
    next_part_number INT UNSIGNED NOT NULL DEFAULT 1,
    next_offset BIGINT UNSIGNED NOT NULL DEFAULT 0,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'PENDING',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    completed_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (session_id, slot_code),
    UNIQUE KEY uk_bim_worker_upload_object_handle (object_handle),
    UNIQUE KEY uk_bim_worker_upload_member_scope (
        session_id, slot_code, job_id, attempt_id, project_id,
        command_handle, batch_handle
    ),
    CONSTRAINT fk_bim_worker_upload_member_session
        FOREIGN KEY (
            session_id, job_id, attempt_id, project_id,
            command_handle, batch_handle
        ) REFERENCES visualization_bim_worker_upload_sessions (
            id, job_id, attempt_id, project_id, command_handle, batch_handle
        ),
    CONSTRAINT chk_bim_worker_upload_slot CHECK (
        slot_code IN (
            'FRAGMENTS_MODEL', 'PROPERTIES', 'RELATIONS',
            'COMPONENT_INDEX', 'MODEL_METADATA', 'QUALITY_REPORT',
            'THUMBNAIL_IMAGE', 'PREVIEW_IMAGE', 'CANDIDATE_MANIFEST'
        )
    ),
    CONSTRAINT chk_bim_worker_upload_object_handle
        CHECK (object_handle REGEXP '^bimuploadobject_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_upload_member_sizes CHECK (
        declared_size_bytes > 0
        AND next_part_number > 0
        AND next_offset <= declared_size_bytes
        AND (actual_size_bytes IS NULL OR actual_size_bytes > 0)
    ),
    CONSTRAINT chk_bim_worker_upload_member_digests CHECK (
        declared_sha256 REGEXP '^[0-9a-f]{64}$'
        AND (actual_sha256 IS NULL OR actual_sha256 REGEXP '^[0-9a-f]{64}$')
    ),
    CONSTRAINT chk_bim_worker_upload_member_state
        CHECK (state IN ('PENDING', 'UPLOADING', 'COMPLETE', 'VERIFIED', 'REJECTED')),
    CONSTRAINT chk_bim_worker_upload_member_complete CHECK (
        (state IN ('COMPLETE', 'VERIFIED')
            AND actual_size_bytes IS NOT NULL
            AND actual_sha256 IS NOT NULL
            AND actual_mime_type IS NOT NULL
            AND completed_at IS NOT NULL)
        OR (state NOT IN ('COMPLETE', 'VERIFIED') AND completed_at IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_upload_parts (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_id BIGINT NOT NULL,
    slot_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    part_number INT UNSIGNED NOT NULL,
    part_offset BIGINT UNSIGNED NOT NULL,
    part_length INT UNSIGNED NOT NULL,
    content_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    receipt_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    final_part BOOLEAN NOT NULL DEFAULT FALSE,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'RESERVED',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    committed_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_upload_part_no (
        session_id, slot_code, part_number
    ),
    UNIQUE KEY uk_bim_worker_upload_part_offset (
        session_id, slot_code, part_offset
    ),
    UNIQUE KEY uk_bim_worker_upload_part_receipt (receipt_handle),
    CONSTRAINT fk_bim_worker_upload_part_member
        FOREIGN KEY (session_id, slot_code)
        REFERENCES visualization_bim_worker_upload_members (
            session_id, slot_code
        ),
    CONSTRAINT chk_bim_worker_upload_part_number
        CHECK (part_number > 0),
    CONSTRAINT chk_bim_worker_upload_part_length
        CHECK (part_length BETWEEN 1 AND 67108864),
    CONSTRAINT chk_bim_worker_upload_part_sha
        CHECK (content_sha256 REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_upload_part_receipt
        CHECK (receipt_handle REGEXP '^bimpart_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_upload_part_state
        CHECK (state IN ('RESERVED', 'COMMITTED', 'REJECTED')),
    CONSTRAINT chk_bim_worker_upload_part_commit CHECK (
        (state = 'COMMITTED' AND committed_at IS NOT NULL)
        OR (state <> 'COMMITTED' AND committed_at IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_upload_publications (
    session_id BIGINT PRIMARY KEY,
    job_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    command_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    batch_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    semantic_candidate_digest CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'PENDING',
    publication_handle VARCHAR(96)
        CHARACTER SET ascii COLLATE ascii_bin NULL,
    artifact_set_id BIGINT NULL,
    publisher_handle VARCHAR(96)
        CHARACTER SET ascii COLLATE ascii_bin NULL,
    reservation_handle VARCHAR(96)
        CHARACTER SET ascii COLLATE ascii_bin NULL,
    reservation_expires_at TIMESTAMP(6) NULL,
    reconcile_count INT UNSIGNED NOT NULL DEFAULT 0,
    last_error_code VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NULL,
    safe_reason_code VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'PUBLICATION_PENDING',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    decided_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_publication_command (command_handle),
    UNIQUE KEY uk_bim_worker_publication_batch (batch_handle),
    UNIQUE KEY uk_bim_worker_publication_reservation (reservation_handle),
    KEY idx_bim_worker_publication_reconcile (state, updated_at, session_id),
    CONSTRAINT fk_bim_worker_publication_session
        FOREIGN KEY (
            session_id, job_id, attempt_id, project_id,
            command_handle, batch_handle
        ) REFERENCES visualization_bim_worker_upload_sessions (
            id, job_id, attempt_id, project_id, command_handle, batch_handle
        ),
    CONSTRAINT fk_bim_worker_publication_artifact
        FOREIGN KEY (artifact_set_id)
        REFERENCES visualization_bim_lw_artifact_sets (id),
    CONSTRAINT chk_bim_worker_publication_digest
        CHECK (semantic_candidate_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_publication_state CHECK (
        state IN ('PENDING', 'ACCEPTED', 'REJECTED', 'OUTCOME_UNKNOWN')
    ),
    CONSTRAINT chk_bim_worker_publication_handle CHECK (
        publication_handle IS NULL
        OR publication_handle REGEXP '^bimpublication_[0-9a-f]{64}$'
    ),
    CONSTRAINT chk_bim_worker_publication_publisher CHECK (
        publisher_handle IS NULL
        OR publisher_handle REGEXP '^bimpublisher_[0-9a-f]{64}$'
    ),
    CONSTRAINT chk_bim_worker_publication_reservation CHECK (
        (reservation_handle IS NULL AND reservation_expires_at IS NULL)
        OR (reservation_handle REGEXP '^bimpubreservation_[0-9a-f]{64}$'
            AND reservation_expires_at IS NOT NULL)
    ),
    CONSTRAINT chk_bim_worker_publication_decision CHECK (
        (state = 'PENDING' AND decided_at IS NULL)
        OR (state IN ('ACCEPTED', 'REJECTED', 'OUTCOME_UNKNOWN')
            AND decided_at IS NOT NULL)
    ),
    CONSTRAINT chk_bim_worker_publication_error CHECK (
        last_error_code IS NULL
        OR last_error_code REGEXP '^[A-Z0-9_]{1,96}$'
    ),
    CONSTRAINT chk_bim_worker_publication_reason CHECK (
        safe_reason_code REGEXP '^[A-Z0-9_]{2,128}$'
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_cleanup_authorizations (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    publication_session_id BIGINT NOT NULL,
    binding_id BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    node_id BIGINT NOT NULL,
    issued_request_id VARCHAR(96)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    authorization_handle VARCHAR(96)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cleanup_credential_hash CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    publication_handle VARCHAR(96)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    batch_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    artifact_set_digest CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'ISSUED',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    issued_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    acknowledged_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_cleanup_authorization_handle (
        authorization_handle
    ),
    UNIQUE KEY uk_bim_worker_cleanup_authorization_request (
        issued_request_id
    ),
    UNIQUE KEY uk_bim_worker_cleanup_authorization_credential (
        cleanup_credential_hash
    ),
    UNIQUE KEY uk_bim_worker_cleanup_authorization_publication (
        publication_session_id
    ),
    UNIQUE KEY uk_bim_worker_cleanup_authorization_scope (
        id, publication_session_id, binding_id, job_id, attempt_id,
        project_id, node_id
    ),
    CONSTRAINT fk_bim_worker_cleanup_publication
        FOREIGN KEY (publication_session_id)
        REFERENCES visualization_bim_worker_upload_publications (session_id),
    CONSTRAINT fk_bim_worker_cleanup_binding
        FOREIGN KEY (binding_id, job_id, attempt_id, project_id, node_id)
        REFERENCES visualization_bim_worker_attempt_bindings (
            id, job_id, attempt_id, project_id, node_id
        ),
    CONSTRAINT chk_bim_worker_cleanup_authorization_handle
        CHECK (authorization_handle REGEXP '^bimcleanupauth_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_cleanup_authorization_request
        CHECK (issued_request_id REGEXP '^bimrequest_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_cleanup_authorization_credential
        CHECK (cleanup_credential_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_cleanup_publication_handle
        CHECK (publication_handle REGEXP '^bimpublication_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_cleanup_batch
        CHECK (batch_handle REGEXP '^bimbatch_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_cleanup_artifact_digest
        CHECK (artifact_set_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_cleanup_authorization_state
        CHECK (state IN ('ISSUED', 'ACKNOWLEDGED', 'EXPIRED', 'REVOKED')),
    CONSTRAINT chk_bim_worker_cleanup_authorization_time CHECK (
        expires_at > issued_at
        AND ((state = 'ACKNOWLEDGED' AND acknowledged_at IS NOT NULL)
            OR (state <> 'ACKNOWLEDGED' AND acknowledged_at IS NULL))
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visualization_bim_worker_cleanup_acknowledgements (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    authorization_id BIGINT NOT NULL,
    publication_session_id BIGINT NOT NULL,
    binding_id BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    attempt_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    node_id BIGINT NOT NULL,
    request_id VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    receipt_handle VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    result VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    failure_code VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NULL,
    failure_summary VARCHAR(512) NULL,
    cleanup_evidence_digest CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    completed_at TIMESTAMP(6) NOT NULL,
    received_at TIMESTAMP(6) NOT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'ACCEPTED',
    successful_authorization_id BIGINT GENERATED ALWAYS AS (
        CASE
            WHEN state = 'ACCEPTED'
             AND result IN ('DELETED', 'ALREADY_ABSENT')
            THEN authorization_id
            ELSE NULL
        END
    ) STORED,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_bim_worker_cleanup_ack_request (request_id),
    UNIQUE KEY uk_bim_worker_cleanup_ack_receipt (receipt_handle),
    UNIQUE KEY uk_bim_worker_cleanup_ack_success (
        successful_authorization_id
    ),
    CONSTRAINT fk_bim_worker_cleanup_ack_authorization
        FOREIGN KEY (
            authorization_id, publication_session_id, binding_id, job_id,
            attempt_id, project_id, node_id
        ) REFERENCES visualization_bim_worker_cleanup_authorizations (
            id, publication_session_id, binding_id, job_id,
            attempt_id, project_id, node_id
        ),
    CONSTRAINT chk_bim_worker_cleanup_ack_request
        CHECK (request_id REGEXP '^bimrequest_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_cleanup_ack_receipt
        CHECK (receipt_handle REGEXP '^bimcleanupack_[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_cleanup_ack_result
        CHECK (result IN ('DELETED', 'ALREADY_ABSENT', 'FAILED')),
    CONSTRAINT chk_bim_worker_cleanup_ack_state
        CHECK (state IN ('ACCEPTED', 'REJECTED')),
    CONSTRAINT chk_bim_worker_cleanup_ack_failure CHECK (
        (result = 'FAILED'
            AND failure_code REGEXP '^[A-Z0-9_]{1,96}$'
            AND CHAR_LENGTH(TRIM(failure_summary)) BETWEEN 1 AND 512)
        OR (result <> 'FAILED'
            AND failure_code IS NULL AND failure_summary IS NULL)
    ),
    CONSTRAINT chk_bim_worker_cleanup_ack_evidence
        CHECK (cleanup_evidence_digest REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_bim_worker_cleanup_ack_time
        CHECK (received_at >= completed_at - INTERVAL 5 SECOND)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
