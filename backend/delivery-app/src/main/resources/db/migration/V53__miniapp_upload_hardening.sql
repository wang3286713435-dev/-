-- MINIAPP V1 upload hardening. V53 was rechecked after rebasing accepted M3Y-4; recheck again before merge.

CREATE TABLE mobile_file_upload_batches (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    client_batch_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    kind VARCHAR(16) NOT NULL,
    expected_size TINYINT UNSIGNED NOT NULL,
    reserved_count TINYINT UNSIGNED NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_mobile_upload_batch_client (project_id, user_id, client_batch_id),
    KEY idx_mobile_upload_batch_user_created (user_id, created_at),
    CONSTRAINT fk_mobile_upload_batch_project FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_mobile_upload_batch_user FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT chk_mobile_upload_batch_kind CHECK (kind IN ('PHOTO', 'PDF')),
    CONSTRAINT chk_mobile_upload_batch_size CHECK (
        (kind = 'PHOTO' AND expected_size BETWEEN 1 AND 9)
        OR (kind = 'PDF' AND expected_size = 1)
    ),
    CONSTRAINT chk_mobile_upload_batch_reserved CHECK (reserved_count <= expected_size)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE mobile_file_upload_requests
    ADD COLUMN batch_id BIGINT NULL AFTER idempotency_key,
    ADD COLUMN batch_index TINYINT UNSIGNED NULL AFTER batch_id;

INSERT INTO mobile_file_upload_batches (
    project_id, user_id, client_batch_id, kind, expected_size, reserved_count, created_at, updated_at
)
SELECT
    request.project_id,
    request.user_id,
    CONCAT('legacy:', SHA2(CONCAT(request.project_id, ':', request.user_id, ':', request.id), 256)),
    CASE WHEN request.detected_content_type = 'application/pdf' THEN 'PDF' ELSE 'PHOTO' END,
    1,
    1,
    request.created_at,
    request.updated_at
FROM mobile_file_upload_requests request;

UPDATE mobile_file_upload_requests request
JOIN mobile_file_upload_batches batch
  ON batch.project_id = request.project_id
 AND batch.user_id = request.user_id
 AND batch.client_batch_id = CONCAT(
     'legacy:', SHA2(CONCAT(request.project_id, ':', request.user_id, ':', request.id), 256)
 )
SET request.batch_id = batch.id,
    request.batch_index = 0,
    request.updated_at = batch.updated_at;

ALTER TABLE mobile_file_upload_requests
    MODIFY COLUMN batch_id BIGINT NOT NULL,
    MODIFY COLUMN batch_index TINYINT UNSIGNED NOT NULL,
    ADD UNIQUE KEY uk_mobile_upload_batch_index (batch_id, batch_index),
    ADD CONSTRAINT fk_mobile_upload_request_batch
        FOREIGN KEY (batch_id) REFERENCES mobile_file_upload_batches (id);

CREATE TABLE mobile_upload_object_artifacts (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    upload_id BIGINT NOT NULL,
    object_role VARCHAR(16) NOT NULL,
    provider VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    bucket VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    object_key VARCHAR(1024) NOT NULL,
    object_key_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(24) NOT NULL DEFAULT 'PLANNED',
    attempt_count INT UNSIGNED NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP NULL,
    lease_owner VARCHAR(64) NULL,
    lease_until TIMESTAMP NULL,
    last_error VARCHAR(512) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_mobile_upload_artifact_role (upload_id, object_role),
    KEY idx_mobile_upload_artifact_due (state, next_attempt_at, updated_at),
    KEY idx_mobile_upload_artifact_lease (state, lease_until),
    CONSTRAINT fk_mobile_upload_artifact_request
        FOREIGN KEY (upload_id) REFERENCES mobile_file_upload_requests (id),
    CONSTRAINT chk_mobile_upload_artifact_role CHECK (object_role IN ('QUARANTINE', 'PROMOTED')),
    CONSTRAINT chk_mobile_upload_artifact_provider CHECK (provider IN ('MINIO', 'S3_COMPATIBLE')),
    CONSTRAINT chk_mobile_upload_artifact_state
        CHECK (state IN ('PLANNED', 'HELD', 'ATTACHED', 'CLEANUP_PENDING', 'CLEANING', 'CLEANED', 'DEAD'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
