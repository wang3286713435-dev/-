-- Close the immutable revision gap for legacy files objectified after V57.
-- The strict candidate set is materialized once, then revision, binding and
-- current-pointer writes are applied as set operations in one transaction.
-- Ambiguous or stale rows remain untouched.

START TRANSACTION;
SET @v95_stage_started_at = NOW(6);

-- V95_STAGE_1_MATERIALIZE_ACTIVE_OBJECTS
CREATE TEMPORARY TABLE tmp_v95_active_object_rollup (
    file_id BIGINT NOT NULL,
    active_count BIGINT NOT NULL,
    readable_count BIGINT NOT NULL,
    object_version_id BIGINT NULL,
    storage_object_id BIGINT NULL,
    PRIMARY KEY (file_id),
    UNIQUE KEY uk_tmp_v95_object_version (object_version_id)
) ENGINE=InnoDB;

INSERT INTO tmp_v95_active_object_rollup (
    file_id,
    active_count,
    readable_count,
    object_version_id,
    storage_object_id
)
SELECT
    object_version.file_id,
    COUNT(*) AS active_count,
    SUM(
        CASE
            WHEN object_version.storage_state = 'OBJECT_STORED'
             AND storage_object.id IS NOT NULL
             AND storage_object.deleted = 0
             AND storage_object.delete_token = 0
             AND storage_object.storage_state = 'OBJECT_STORED'
             AND object_version.checksum REGEXP '^[0-9a-fA-F]{64}$'
             AND storage_object.checksum REGEXP '^[0-9a-fA-F]{64}$'
             AND LOWER(object_version.checksum) = LOWER(storage_object.checksum)
             AND object_version.size_bytes > 0
             AND object_version.size_bytes = storage_object.size_bytes
             AND object_version.last_verified_at IS NOT NULL
             AND storage_object.last_verified_at IS NOT NULL
            THEN 1
            ELSE 0
        END
    ) AS readable_count,
    MAX(
        CASE
            WHEN object_version.storage_state = 'OBJECT_STORED'
             AND storage_object.id IS NOT NULL
             AND storage_object.deleted = 0
             AND storage_object.delete_token = 0
             AND storage_object.storage_state = 'OBJECT_STORED'
             AND object_version.checksum REGEXP '^[0-9a-fA-F]{64}$'
             AND storage_object.checksum REGEXP '^[0-9a-fA-F]{64}$'
             AND LOWER(object_version.checksum) = LOWER(storage_object.checksum)
             AND object_version.size_bytes > 0
             AND object_version.size_bytes = storage_object.size_bytes
             AND object_version.last_verified_at IS NOT NULL
             AND storage_object.last_verified_at IS NOT NULL
            THEN object_version.id
            ELSE NULL
        END
    ) AS object_version_id,
    MAX(
        CASE
            WHEN object_version.storage_state = 'OBJECT_STORED'
             AND storage_object.id IS NOT NULL
             AND storage_object.deleted = 0
             AND storage_object.delete_token = 0
             AND storage_object.storage_state = 'OBJECT_STORED'
             AND object_version.checksum REGEXP '^[0-9a-fA-F]{64}$'
             AND storage_object.checksum REGEXP '^[0-9a-fA-F]{64}$'
             AND LOWER(object_version.checksum) = LOWER(storage_object.checksum)
             AND object_version.size_bytes > 0
             AND object_version.size_bytes = storage_object.size_bytes
             AND object_version.last_verified_at IS NOT NULL
             AND storage_object.last_verified_at IS NOT NULL
            THEN storage_object.id
            ELSE NULL
        END
    ) AS storage_object_id
FROM data_file_object_versions object_version
LEFT JOIN data_storage_objects storage_object
  ON storage_object.id = object_version.storage_object_id
WHERE object_version.active = 1
  AND object_version.deleted = 0
  AND object_version.delete_token = 0
GROUP BY object_version.file_id
HAVING COUNT(*) = 1
   AND SUM(
       CASE
           WHEN object_version.storage_state = 'OBJECT_STORED'
            AND storage_object.id IS NOT NULL
            AND storage_object.deleted = 0
            AND storage_object.delete_token = 0
            AND storage_object.storage_state = 'OBJECT_STORED'
            AND object_version.checksum REGEXP '^[0-9a-fA-F]{64}$'
            AND storage_object.checksum REGEXP '^[0-9a-fA-F]{64}$'
            AND LOWER(object_version.checksum) = LOWER(storage_object.checksum)
            AND object_version.size_bytes > 0
            AND object_version.size_bytes = storage_object.size_bytes
            AND object_version.last_verified_at IS NOT NULL
            AND storage_object.last_verified_at IS NOT NULL
           THEN 1
           ELSE 0
       END
   ) = 1;

SET @v95_active_rollup_seconds =
    TIMESTAMPDIFF(MICROSECOND, @v95_stage_started_at, NOW(6)) / 1000000;
SET @v95_stage_started_at = NOW(6);

-- V95_STAGE_2_MATERIALIZE_STRICT_CANDIDATES
CREATE TEMPORARY TABLE tmp_v95_candidates (
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    object_version_id BIGINT NOT NULL,
    storage_object_id BIGINT NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    mime_type VARCHAR(128) NULL,
    size_bytes BIGINT NOT NULL,
    checksum VARCHAR(128) NOT NULL,
    uploaded_by BIGINT NULL,
    uploaded_at TIMESTAMP NOT NULL,
    processed_at TIMESTAMP NULL,
    revision_id BIGINT NULL,
    binding_id BIGINT NULL,
    pointer_confirmed TINYINT NOT NULL DEFAULT 0,
    PRIMARY KEY (project_id, file_id),
    UNIQUE KEY uk_tmp_v95_candidate_object (object_version_id)
) ENGINE=InnoDB;

INSERT INTO tmp_v95_candidates (
    project_id,
    file_id,
    object_version_id,
    storage_object_id,
    original_name,
    mime_type,
    size_bytes,
    checksum,
    uploaded_by,
    uploaded_at,
    processed_at
)
SELECT
    file.project_id,
    file.id,
    object_version.id,
    storage_object.id,
    file.original_name,
    COALESCE(object_version.content_type, file.mime_type),
    object_version.size_bytes,
    LOWER(object_version.checksum),
    COALESCE(object_version.updated_by, object_version.created_by, file.updated_by, file.created_by),
    COALESCE(object_version.created_at, file.created_at, CURRENT_TIMESTAMP),
    COALESCE(object_version.last_verified_at, storage_object.last_verified_at)
FROM data_file_resources file
JOIN tmp_v95_active_object_rollup rollup
  ON rollup.file_id = file.id
 AND rollup.active_count = 1
 AND rollup.readable_count = 1
JOIN data_file_object_versions object_version
  ON object_version.file_id = file.id
 AND object_version.id = rollup.object_version_id
 AND object_version.active = 1
 AND object_version.deleted = 0
 AND object_version.delete_token = 0
 AND object_version.storage_state = 'OBJECT_STORED'
JOIN data_storage_objects storage_object
  ON storage_object.id = rollup.storage_object_id
 AND storage_object.id = object_version.storage_object_id
 AND storage_object.deleted = 0
 AND storage_object.delete_token = 0
 AND storage_object.storage_state = 'OBJECT_STORED'
LEFT JOIN data_file_revisions existing_revision
  ON existing_revision.project_id = file.project_id
 AND existing_revision.file_id = file.id
WHERE file.current_revision_id IS NULL
  AND file.deleted = 0
  AND file.delete_token = 0
  AND file.logical_quarantine_record_id IS NULL
  AND UPPER(COALESCE(file.process_status, 'ACTIVE')) NOT IN (
      'QUARANTINED', 'DELETED', 'DELETE_REQUESTED', 'PENDING_DELETE'
  )
  AND file.original_name IS NOT NULL
  AND TRIM(file.original_name) <> ''
  AND object_version.checksum REGEXP '^[0-9a-fA-F]{64}$'
  AND storage_object.checksum REGEXP '^[0-9a-fA-F]{64}$'
  AND LOWER(object_version.checksum) = LOWER(storage_object.checksum)
  AND object_version.size_bytes > 0
  AND object_version.size_bytes = storage_object.size_bytes
  AND object_version.last_verified_at IS NOT NULL
  AND storage_object.last_verified_at IS NOT NULL
  AND existing_revision.id IS NULL;

SET @v95_candidate_materialization_seconds =
    TIMESTAMPDIFF(MICROSECOND, @v95_stage_started_at, NOW(6)) / 1000000;
SET @v95_candidate_count = (SELECT COUNT(*) FROM tmp_v95_candidates);
SET @v95_stage_started_at = NOW(6);

CREATE TEMPORARY TABLE tmp_v95_guard (
    ok TINYINT NOT NULL,
    CONSTRAINT chk_tmp_v95_guard CHECK (ok = 1)
) ENGINE=InnoDB;

-- V95_STAGE_3_INSERT_REVISIONS
INSERT INTO data_file_revisions (
    project_id,
    file_id,
    revision_no,
    version_label,
    supersedes_revision_id,
    source_upload_session_id,
    original_name,
    mime_type,
    size_bytes,
    checksum,
    remark,
    status,
    uploaded_by,
    uploaded_at,
    processed_at
)
SELECT
    candidate.project_id,
    candidate.file_id,
    1,
    'V1',
    NULL,
    CONCAT(
        'OBJECTIFIED:PROVEN-V1:',
        candidate.file_id,
        ':',
        candidate.object_version_id
    ),
    candidate.original_name,
    candidate.mime_type,
    candidate.size_bytes,
    candidate.checksum,
    '对象化唯一可证明版本接入',
    'READY',
    candidate.uploaded_by,
    candidate.uploaded_at,
    candidate.processed_at
FROM tmp_v95_candidates candidate
JOIN data_file_resources file
  ON file.project_id = candidate.project_id
 AND file.id = candidate.file_id
 AND file.current_revision_id IS NULL
 AND file.deleted = 0
 AND file.delete_token = 0
 AND file.logical_quarantine_record_id IS NULL
JOIN data_file_object_versions object_version
  ON object_version.file_id = candidate.file_id
 AND object_version.id = candidate.object_version_id
 AND object_version.active = 1
 AND object_version.deleted = 0
 AND object_version.delete_token = 0
 AND object_version.storage_state = 'OBJECT_STORED'
JOIN data_storage_objects storage_object
  ON storage_object.id = candidate.storage_object_id
 AND storage_object.id = object_version.storage_object_id
 AND storage_object.deleted = 0
 AND storage_object.delete_token = 0
 AND storage_object.storage_state = 'OBJECT_STORED'
LEFT JOIN data_file_revisions existing_revision
  ON existing_revision.project_id = candidate.project_id
 AND existing_revision.file_id = candidate.file_id
WHERE candidate.revision_id IS NULL
  AND existing_revision.id IS NULL
  AND object_version.checksum REGEXP '^[0-9a-fA-F]{64}$'
  AND storage_object.checksum REGEXP '^[0-9a-fA-F]{64}$'
  AND LOWER(object_version.checksum) = LOWER(candidate.checksum)
  AND LOWER(object_version.checksum) = LOWER(storage_object.checksum)
  AND object_version.size_bytes = candidate.size_bytes
  AND object_version.size_bytes = storage_object.size_bytes
  AND object_version.last_verified_at IS NOT NULL
  AND storage_object.last_verified_at IS NOT NULL;

UPDATE tmp_v95_candidates candidate
JOIN data_file_revisions revision
  ON revision.project_id = candidate.project_id
 AND revision.file_id = candidate.file_id
 AND revision.revision_no = 1
 AND revision.version_label = 'V1'
 AND revision.status = 'READY'
 AND revision.source_upload_session_id = CONCAT(
     'OBJECTIFIED:PROVEN-V1:',
     candidate.file_id,
     ':',
     candidate.object_version_id
 )
 AND LOWER(revision.checksum) = LOWER(candidate.checksum)
 AND revision.size_bytes = candidate.size_bytes
SET candidate.revision_id = revision.id;

INSERT INTO tmp_v95_guard (ok)
SELECT IF(
    COUNT(*) = COALESCE(SUM(revision_id IS NOT NULL), 0),
    1,
    0
)
FROM tmp_v95_candidates;
DELETE FROM tmp_v95_guard;

SET @v95_revision_seconds =
    TIMESTAMPDIFF(MICROSECOND, @v95_stage_started_at, NOW(6)) / 1000000;
SET @v95_stage_started_at = NOW(6);

-- V95_STAGE_4_INSERT_BINDINGS
INSERT INTO data_file_revision_objects (
    project_id,
    file_id,
    revision_id,
    object_version_id,
    binding_type,
    current_read,
    created_by
)
SELECT
    candidate.project_id,
    candidate.file_id,
    candidate.revision_id,
    candidate.object_version_id,
    'OBJECTIFICATION_PROVEN',
    1,
    candidate.uploaded_by
FROM tmp_v95_candidates candidate
JOIN data_file_revisions revision
  ON revision.project_id = candidate.project_id
 AND revision.file_id = candidate.file_id
 AND revision.id = candidate.revision_id
 AND revision.status = 'READY'
JOIN data_file_object_versions object_version
  ON object_version.file_id = candidate.file_id
 AND object_version.id = candidate.object_version_id
 AND object_version.active = 1
 AND object_version.deleted = 0
 AND object_version.delete_token = 0
 AND object_version.storage_state = 'OBJECT_STORED'
JOIN data_storage_objects storage_object
  ON storage_object.id = candidate.storage_object_id
 AND storage_object.id = object_version.storage_object_id
 AND storage_object.deleted = 0
 AND storage_object.delete_token = 0
 AND storage_object.storage_state = 'OBJECT_STORED'
WHERE candidate.binding_id IS NULL
  AND LOWER(revision.checksum) = LOWER(candidate.checksum)
  AND LOWER(object_version.checksum) = LOWER(candidate.checksum)
  AND LOWER(storage_object.checksum) = LOWER(candidate.checksum)
  AND revision.size_bytes = candidate.size_bytes
  AND object_version.size_bytes = candidate.size_bytes
  AND storage_object.size_bytes = candidate.size_bytes
  AND object_version.last_verified_at IS NOT NULL
  AND storage_object.last_verified_at IS NOT NULL;

UPDATE tmp_v95_candidates candidate
JOIN data_file_revision_objects binding
  ON binding.project_id = candidate.project_id
 AND binding.file_id = candidate.file_id
 AND binding.revision_id = candidate.revision_id
 AND binding.object_version_id = candidate.object_version_id
 AND binding.binding_type = 'OBJECTIFICATION_PROVEN'
 AND binding.current_read = 1
 AND binding.retired_at IS NULL
SET candidate.binding_id = binding.id;

INSERT INTO tmp_v95_guard (ok)
SELECT IF(
    COUNT(*) = COALESCE(SUM(binding_id IS NOT NULL), 0),
    1,
    0
)
FROM tmp_v95_candidates;
DELETE FROM tmp_v95_guard;

SET @v95_binding_seconds =
    TIMESTAMPDIFF(MICROSECOND, @v95_stage_started_at, NOW(6)) / 1000000;
SET @v95_stage_started_at = NOW(6);

-- V95_STAGE_5_SWITCH_CURRENT_POINTERS
UPDATE data_file_resources file
JOIN tmp_v95_candidates candidate
  ON candidate.project_id = file.project_id
 AND candidate.file_id = file.id
JOIN data_file_revisions revision
  ON revision.project_id = candidate.project_id
 AND revision.file_id = candidate.file_id
 AND revision.id = candidate.revision_id
 AND revision.status = 'READY'
JOIN data_file_revision_objects binding
  ON binding.project_id = candidate.project_id
 AND binding.file_id = candidate.file_id
 AND binding.revision_id = candidate.revision_id
 AND binding.id = candidate.binding_id
 AND binding.object_version_id = candidate.object_version_id
 AND binding.binding_type = 'OBJECTIFICATION_PROVEN'
 AND binding.current_read = 1
 AND binding.retired_at IS NULL
JOIN data_file_object_versions object_version
  ON object_version.file_id = candidate.file_id
 AND object_version.id = candidate.object_version_id
 AND object_version.active = 1
 AND object_version.deleted = 0
 AND object_version.delete_token = 0
 AND object_version.storage_state = 'OBJECT_STORED'
JOIN data_storage_objects storage_object
  ON storage_object.id = candidate.storage_object_id
 AND storage_object.id = object_version.storage_object_id
 AND storage_object.deleted = 0
 AND storage_object.delete_token = 0
 AND storage_object.storage_state = 'OBJECT_STORED'
SET file.current_revision_id = candidate.revision_id,
    file.version_no = revision.version_label,
    file.row_version = file.row_version + 1
WHERE file.current_revision_id IS NULL
  AND file.deleted = 0
  AND file.delete_token = 0
  AND file.logical_quarantine_record_id IS NULL
  AND LOWER(revision.checksum) = LOWER(candidate.checksum)
  AND LOWER(object_version.checksum) = LOWER(candidate.checksum)
  AND LOWER(storage_object.checksum) = LOWER(candidate.checksum)
  AND revision.size_bytes = candidate.size_bytes
  AND object_version.size_bytes = candidate.size_bytes
  AND storage_object.size_bytes = candidate.size_bytes
  AND object_version.last_verified_at IS NOT NULL
  AND storage_object.last_verified_at IS NOT NULL;

UPDATE tmp_v95_candidates candidate
JOIN data_file_resources file
  ON file.project_id = candidate.project_id
 AND file.id = candidate.file_id
 AND file.current_revision_id = candidate.revision_id
SET candidate.pointer_confirmed = 1
WHERE candidate.pointer_confirmed = 0;

INSERT INTO tmp_v95_guard (ok)
SELECT IF(
    COUNT(*) = COALESCE(SUM(pointer_confirmed = 1), 0),
    1,
    0
)
FROM tmp_v95_candidates;
DELETE FROM tmp_v95_guard;

SET @v95_pointer_seconds =
    TIMESTAMPDIFF(MICROSECOND, @v95_stage_started_at, NOW(6)) / 1000000;

COMMIT;

SELECT JSON_OBJECT(
    'candidateCount', @v95_candidate_count,
    'activeObjectRollupSeconds', @v95_active_rollup_seconds,
    'candidateMaterializationSeconds', @v95_candidate_materialization_seconds,
    'revisionSeconds', @v95_revision_seconds,
    'bindingSeconds', @v95_binding_seconds,
    'pointerSeconds', @v95_pointer_seconds
) AS v95_stage_timings;

DROP TEMPORARY TABLE tmp_v95_guard;
DROP TEMPORARY TABLE tmp_v95_candidates;
DROP TEMPORARY TABLE tmp_v95_active_object_rollup;
