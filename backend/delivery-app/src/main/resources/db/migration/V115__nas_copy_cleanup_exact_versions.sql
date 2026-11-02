-- Unreleased V115 candidate following the real V114 content-evidence migration.
-- Default-off maintenance metadata. No source, business version or artifact is removed here.
CREATE TABLE data_nas_copy_cleanup_plans (
    plan_handle CHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    project_id BIGINT NOT NULL,
    requested_by BIGINT NOT NULL,
    idempotency_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    manifest_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cutoff_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    max_delete_bytes BIGINT UNSIGNED NOT NULL,
    status VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DRAFT',
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    execution_command_id BIGINT NULL,
    execution_epoch BIGINT UNSIGNED NOT NULL DEFAULT 0,
    execution_token_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    execution_lease_expires_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_nas_copy_plan_request (project_id,requested_by,idempotency_digest),
    CONSTRAINT fk_nas_copy_plan_project FOREIGN KEY (project_id) REFERENCES core_projects(id),
    CONSTRAINT fk_nas_copy_plan_actor FOREIGN KEY (requested_by) REFERENCES core_users(id),
    CONSTRAINT ck_nas_copy_plan_bytes CHECK (max_delete_bytes>0),
    CONSTRAINT ck_nas_copy_plan_execution CHECK (
        (execution_command_id IS NULL AND execution_token_digest IS NULL AND execution_lease_expires_at IS NULL)
        OR (execution_command_id IS NOT NULL AND execution_token_digest IS NOT NULL AND execution_lease_expires_at IS NOT NULL)),
    CONSTRAINT ck_nas_copy_plan_status CHECK (status IN ('DRAFT','RUNNING','PAUSING','PAUSED','COMPLETED','COMPLETED_WITH_ISSUES'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_nas_copy_cleanup_items (
    item_handle CHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    plan_handle CHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    item_sequence INT UNSIGNED NOT NULL,
    storage_object_id BIGINT NOT NULL,
    file_id BIGINT NULL,
    source_binding_id BIGINT NULL,
    source_row_version BIGINT UNSIGNED NULL,
    source_mtime_millis BIGINT NULL,
    source_uri_digest VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    source_path_digest VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    source_observed_at TIMESTAMP(6) NULL,
    provider VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    bucket VARCHAR(255) COLLATE utf8mb4_bin NULL,
    object_key VARCHAR(1024) COLLATE utf8mb4_bin NULL,
    physical_version VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NULL,
    etag VARCHAR(255) COLLATE utf8mb4_bin NULL,
    checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    size_bytes BIGINT UNSIGNED NULL,
    object_created_at TIMESTAMP(6) NULL,
    object_updated_at TIMESTAMP(6) NULL,
    key_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    physical_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    provider_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    snapshot_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason_code VARCHAR(80) CHARACTER SET ascii COLLATE ascii_bin NULL,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    lease_epoch BIGINT UNSIGNED NOT NULL DEFAULT 0,
    lease_token_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_expires_at TIMESTAMP(6) NULL,
    intent_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    delete_submitted TINYINT NOT NULL DEFAULT 0,
    delete_acknowledged TINYINT NOT NULL DEFAULT 0,
    absence_confirmed_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_nas_copy_item_sequence (plan_handle,item_sequence),
    KEY idx_nas_copy_item_work (plan_handle,status,item_sequence),
    KEY idx_nas_copy_item_object (storage_object_id,status),
    KEY idx_nas_copy_item_key (key_digest,status),
    KEY idx_nas_copy_item_physical (physical_digest,status),
    CONSTRAINT fk_nas_copy_item_plan FOREIGN KEY (plan_handle) REFERENCES data_nas_copy_cleanup_plans(plan_handle),
    CONSTRAINT fk_nas_copy_item_object FOREIGN KEY (storage_object_id) REFERENCES data_storage_objects(id),
    CONSTRAINT fk_nas_copy_item_file FOREIGN KEY (file_id) REFERENCES data_file_resources(id),
    CONSTRAINT fk_nas_copy_item_source FOREIGN KEY (source_binding_id) REFERENCES data_file_source_bindings(id),
    CONSTRAINT ck_nas_copy_item_status CHECK (status IN ('READY','RETAINED','DELETE_REQUESTED','OUTCOME_UNKNOWN','ABSENT_CONFIRMED','FAILED')),
    CONSTRAINT ck_nas_copy_item_lease CHECK ((lease_token_digest IS NULL)=(lease_expires_at IS NULL)),
    CONSTRAINT ck_nas_copy_item_intent CHECK (status NOT IN ('DELETE_REQUESTED','OUTCOME_UNKNOWN','ABSENT_CONFIRMED') OR intent_digest IS NOT NULL),
    CONSTRAINT ck_nas_copy_item_absence CHECK (status<>'ABSENT_CONFIRMED' OR absence_confirmed_at IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE data_nas_copy_cleanup_commands (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    plan_handle CHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    requested_by BIGINT NOT NULL,
    idempotency_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    operation VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'RECEIVED',
    safe_receipt_json JSON NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    completed_at TIMESTAMP(6) NULL,
    UNIQUE KEY uk_nas_copy_command_request (plan_handle,requested_by,idempotency_digest),
    UNIQUE KEY uk_nas_copy_command_plan (id,plan_handle),
    CONSTRAINT fk_nas_copy_command_plan FOREIGN KEY (plan_handle) REFERENCES data_nas_copy_cleanup_plans(plan_handle),
    CONSTRAINT fk_nas_copy_command_actor FOREIGN KEY (requested_by) REFERENCES core_users(id),
    CONSTRAINT ck_nas_copy_command_operation CHECK (operation IN ('EXECUTE','PAUSE','RETRY')),
    CONSTRAINT ck_nas_copy_command_status CHECK (status IN ('RECEIVED','RUNNING','COMPLETED','FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE data_nas_copy_cleanup_plans ADD CONSTRAINT fk_nas_copy_plan_execution
    FOREIGN KEY (execution_command_id,plan_handle) REFERENCES data_nas_copy_cleanup_commands(id,plan_handle);

CREATE TABLE data_nas_copy_key_fences (
    key_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    provider VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    bucket VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
    object_key TEXT COLLATE utf8mb4_bin NOT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'OPEN',
    owner_item_handle CHAR(40) CHARACTER SET ascii COLLATE ascii_bin NULL,
    row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_nas_copy_fence_item FOREIGN KEY (owner_item_handle) REFERENCES data_nas_copy_cleanup_items(item_handle),
    CONSTRAINT ck_nas_copy_fence_state CHECK (state IN ('OPEN','FENCED')),
    CONSTRAINT ck_nas_copy_fence_owner CHECK ((state='OPEN')=(owner_item_handle IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

DELIMITER $$
CREATE TRIGGER tr_ncc_content_evidence_bi BEFORE INSERT ON data_file_content_evidence FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_content_evidence_bu BEFORE UPDATE ON data_file_content_evidence FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_receipt_bu BEFORE UPDATE ON data_nas_copy_cleanup_items FOR EACH ROW
BEGIN
    IF OLD.status='ABSENT_CONFIRMED' THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_RECEIPT_IMMUTABLE';
    END IF;
    IF OLD.intent_digest IS NOT NULL AND (NOT (OLD.intent_digest<=>NEW.intent_digest)
        OR NEW.status NOT IN ('DELETE_REQUESTED','OUTCOME_UNKNOWN','ABSENT_CONFIRMED')) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_INTENT_IMMUTABLE';
    END IF;
    IF NOT (OLD.item_handle<=>NEW.item_handle) OR NOT (OLD.plan_handle<=>NEW.plan_handle)
        OR NOT (OLD.item_sequence<=>NEW.item_sequence) OR NOT (OLD.storage_object_id<=>NEW.storage_object_id)
        OR NOT (OLD.file_id<=>NEW.file_id) OR NOT (OLD.source_binding_id<=>NEW.source_binding_id)
        OR NOT (OLD.source_row_version<=>NEW.source_row_version) OR NOT (OLD.source_mtime_millis<=>NEW.source_mtime_millis)
        OR NOT (OLD.source_uri_digest<=>NEW.source_uri_digest) OR NOT (OLD.source_path_digest<=>NEW.source_path_digest)
        OR NOT (OLD.source_observed_at<=>NEW.source_observed_at)
        OR NOT (CAST(OLD.provider AS BINARY)<=>CAST(NEW.provider AS BINARY))
        OR NOT (CAST(OLD.bucket AS BINARY)<=>CAST(NEW.bucket AS BINARY))
        OR NOT (CAST(OLD.object_key AS BINARY)<=>CAST(NEW.object_key AS BINARY))
        OR NOT (CAST(OLD.physical_version AS BINARY)<=>CAST(NEW.physical_version AS BINARY))
        OR NOT (CAST(OLD.etag AS BINARY)<=>CAST(NEW.etag AS BINARY))
        OR NOT (OLD.checksum<=>NEW.checksum) OR NOT (OLD.size_bytes<=>NEW.size_bytes)
        OR NOT (OLD.object_created_at<=>NEW.object_created_at) OR NOT (OLD.object_updated_at<=>NEW.object_updated_at)
        OR NOT (OLD.key_digest<=>NEW.key_digest) OR NOT (OLD.physical_digest<=>NEW.physical_digest)
        OR NOT (OLD.provider_digest<=>NEW.provider_digest) OR NOT (OLD.snapshot_digest<=>NEW.snapshot_digest)
        OR NOT (OLD.created_at<=>NEW.created_at) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_TARGET_IMMUTABLE';
    END IF;
END$$
CREATE TRIGGER tr_ncc_receipt_bd BEFORE DELETE ON data_nas_copy_cleanup_items FOR EACH ROW
BEGIN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_RECEIPT_IMMUTABLE';
END$$
CREATE TRIGGER tr_ncc_fence_bu BEFORE UPDATE ON data_nas_copy_key_fences FOR EACH ROW
BEGIN
    DECLARE v_receipt CHAR(40) DEFAULT NULL;
    DECLARE CONTINUE HANDLER FOR NOT FOUND SET v_receipt=NULL;
    IF NOT (OLD.key_digest<=>NEW.key_digest)
        OR NOT (CAST(OLD.provider AS BINARY)<=>CAST(NEW.provider AS BINARY))
        OR NOT (CAST(OLD.bucket AS BINARY)<=>CAST(NEW.bucket AS BINARY))
        OR NOT (CAST(OLD.object_key AS BINARY)<=>CAST(NEW.object_key AS BINARY)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_FENCE_IMMUTABLE';
    END IF;
    IF OLD.state='FENCED' AND NEW.state='FENCED' AND NOT (OLD.owner_item_handle<=>NEW.owner_item_handle) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_FENCE_OWNER_IMMUTABLE';
    END IF;
    IF OLD.state='FENCED' AND NEW.state='OPEN' THEN
        SELECT item.item_handle INTO v_receipt FROM data_nas_copy_cleanup_items item
            JOIN data_storage_objects object ON object.id=item.storage_object_id
            WHERE item.item_handle=OLD.owner_item_handle AND item.status='ABSENT_CONFIRMED'
              AND item.absence_confirmed_at IS NOT NULL AND item.intent_digest IS NOT NULL
              AND item.key_digest=OLD.key_digest AND object.deleted=1 AND object.delete_token=object.id
              AND CAST(item.provider AS BINARY)=CAST(OLD.provider AS BINARY)
              AND CAST(item.bucket AS BINARY)=CAST(OLD.bucket AS BINARY)
              AND CAST(item.object_key AS BINARY)=CAST(OLD.object_key AS BINARY)
            FOR SHARE;
        IF v_receipt IS NULL THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_FENCE_RELEASE_REQUIRES_RECEIPT';
        END IF;
    END IF;
END$$
CREATE TRIGGER tr_ncc_fence_bd BEFORE DELETE ON data_nas_copy_key_fences FOR EACH ROW
BEGIN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_FENCE_IMMUTABLE';
END$$

CREATE PROCEDURE nas_copy_assert_key(IN p_provider VARCHAR(32), IN p_bucket VARCHAR(255), IN p_key TEXT)
guard_key: BEGIN
    DECLARE v_digest CHAR(64);
    DECLARE v_provider VARCHAR(32);
    DECLARE v_bucket VARCHAR(255);
    DECLARE v_key TEXT;
    DECLARE v_state VARCHAR(16);
    IF p_provider IS NULL OR UPPER(TRIM(p_provider)) NOT IN ('MINIO','S3_COMPATIBLE') THEN
        LEAVE guard_key;
    END IF;
    IF p_bucket IS NULL OR p_bucket='' OR OCTET_LENGTH(p_bucket)<>CHAR_LENGTH(p_bucket)
        OR p_bucket NOT REGEXP '^[A-Za-z0-9][A-Za-z0-9.-]{0,254}$'
        OR p_key IS NULL OR p_key='' OR OCTET_LENGTH(p_key)>1024 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_LOCATOR_UNRESOLVED';
    END IF;
    SET v_digest=SHA2(CONCAT('nas-copy-key-v1|5:MINIO|',OCTET_LENGTH(p_bucket),':',p_bucket,
        '|',OCTET_LENGTH(p_key),':',p_key),256);
    INSERT INTO data_nas_copy_key_fences(key_digest,provider,bucket,object_key)
        VALUES (v_digest,'MINIO',p_bucket,p_key)
        ON DUPLICATE KEY UPDATE key_digest=key_digest;
    SELECT provider,bucket,object_key,state INTO v_provider,v_bucket,v_key,v_state
        FROM data_nas_copy_key_fences WHERE key_digest=v_digest FOR UPDATE;
    IF NOT (CAST(v_provider AS BINARY)<=>CAST('MINIO' AS BINARY))
        OR NOT (CAST(v_bucket AS BINARY)<=>CAST(p_bucket AS BINARY))
        OR NOT (CAST(v_key AS BINARY)<=>CAST(p_key AS BINARY)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_KEY_IDENTITY_CHANGED';
    END IF;
    IF v_state<>'OPEN' THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_KEY_FENCED';
    END IF;
END$$

CREATE PROCEDURE nas_copy_assert_frozen_object(IN p_object BIGINT, IN p_provider VARCHAR(32),
    IN p_bucket VARCHAR(255), IN p_key TEXT, IN p_version VARCHAR(255))
BEGIN
    DECLARE v_current_provider VARCHAR(32);
    DECLARE v_current_bucket VARCHAR(255);
    DECLARE v_current_key TEXT;
    DECLARE v_current_version VARCHAR(255);
    DECLARE v_retired CHAR(40) DEFAULT NULL;
    DECLARE v_missing BOOLEAN DEFAULT FALSE;
    DECLARE CONTINUE HANDLER FOR NOT FOUND SET v_missing=TRUE;
    SELECT provider,bucket,object_key,object_version INTO v_current_provider,v_current_bucket,v_current_key,v_current_version
        FROM data_storage_objects WHERE id=p_object FOR SHARE;
    IF v_missing THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_OBJECT_REQUIRED';
    END IF;
    IF NOT (CAST(p_provider AS BINARY)<=>CAST(v_current_provider AS BINARY))
        OR NOT (CAST(p_bucket AS BINARY)<=>CAST(v_current_bucket AS BINARY))
        OR NOT (CAST(p_key AS BINARY)<=>CAST(v_current_key AS BINARY))
        OR NOT (CAST(p_version AS BINARY)<=>CAST(v_current_version AS BINARY)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_OBJECT_CHANGED';
    END IF;
    SELECT item_handle INTO v_retired FROM data_nas_copy_cleanup_items
        WHERE storage_object_id=p_object AND status='ABSENT_CONFIRMED' LIMIT 1 FOR SHARE;
    IF v_retired IS NOT NULL THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_OBJECT_RETIRED';
    END IF;
END$$

CREATE PROCEDURE nas_copy_assert_objects(IN p_objects JSON)
guard_objects: BEGIN
    DECLARE v_frozen JSON;
    DECLARE v_object BIGINT;
    DECLARE v_provider VARCHAR(32);
    DECLARE v_bucket VARCHAR(255);
    DECLARE v_key TEXT;
    DECLARE v_done BOOLEAN DEFAULT FALSE;
    DECLARE v_digest CHAR(64);
    DECLARE v_version VARCHAR(255);
    DECLARE key_cursor CURSOR FOR
        SELECT DISTINCT CAST(bucket AS BINARY) AS bucket_bytes,CAST(object_key AS BINARY) AS key_bytes,
            SHA2(CONCAT('nas-copy-key-v1|5:MINIO|',OCTET_LENGTH(bucket),':',bucket,
                '|',OCTET_LENGTH(object_key),':',object_key),256) AS key_digest
        FROM JSON_TABLE(v_frozen,'$[*]' COLUMNS (
            provider VARCHAR(32) PATH '$.provider', bucket VARCHAR(255) PATH '$.bucket',
            object_key TEXT PATH '$.key')) frozen
        WHERE CAST(UPPER(TRIM(provider)) AS BINARY) IN ('MINIO','S3_COMPATIBLE')
        ORDER BY key_digest,bucket_bytes,key_bytes;
    DECLARE object_cursor CURSOR FOR
        SELECT object_id,provider,bucket,object_key,object_version FROM JSON_TABLE(v_frozen,'$[*]' COLUMNS (
            object_id BIGINT PATH '$.id', provider VARCHAR(32) PATH '$.provider',
            bucket VARCHAR(255) PATH '$.bucket', object_key TEXT PATH '$.key',
            object_version VARCHAR(255) PATH '$.version')) frozen ORDER BY object_id;
    DECLARE CONTINUE HANDLER FOR NOT FOUND SET v_done=TRUE;
    IF p_objects IS NULL OR JSON_TYPE(p_objects)<>'ARRAY' OR JSON_LENGTH(p_objects)>32 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_REFERENCE_SET_INVALID';
    END IF;
    -- Freeze every tuple before the first key lock; never lock in caller column order.
    SELECT JSON_ARRAYAGG(JSON_OBJECT('id',ids.object_id,'found',object.id,'provider',object.provider,
        'bucket',object.bucket,'key',object.object_key,'version',object.object_version)) INTO v_frozen
        FROM (SELECT DISTINCT object_id FROM JSON_TABLE(p_objects,'$[*]' COLUMNS (
            object_id BIGINT PATH '$' ERROR ON ERROR)) input_ids WHERE object_id IS NOT NULL) ids
        LEFT JOIN data_storage_objects object ON object.id=ids.object_id;
    IF v_frozen IS NULL THEN LEAVE guard_objects; END IF;
    IF EXISTS (SELECT 1 FROM JSON_TABLE(v_frozen,'$[*]' COLUMNS (found BIGINT PATH '$.found')) frozen
        WHERE found IS NULL) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_OBJECT_REQUIRED';
    END IF;
    IF EXISTS (SELECT 1 FROM JSON_TABLE(v_frozen,'$[*]' COLUMNS (provider VARCHAR(32) PATH '$.provider')) frozen
        WHERE provider IS NULL OR CAST(UPPER(TRIM(provider)) AS BINARY) NOT IN ('MINIO','S3_COMPATIBLE','NAS')) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_LOCATOR_UNRESOLVED';
    END IF;
    OPEN key_cursor;
    key_loop: LOOP
        FETCH key_cursor INTO v_bucket,v_key,v_digest;
        IF v_done THEN LEAVE key_loop; END IF;
        CALL nas_copy_assert_key('MINIO',v_bucket,v_key);
    END LOOP;
    CLOSE key_cursor;
    SET v_done=FALSE;
    OPEN object_cursor;
    object_loop: LOOP
        FETCH object_cursor INTO v_object,v_provider,v_bucket,v_key,v_version;
        IF v_done THEN LEAVE object_loop; END IF;
        CALL nas_copy_assert_frozen_object(v_object,v_provider,v_bucket,v_key,v_version);
    END LOOP;
    CLOSE object_cursor;
END$$

CREATE PROCEDURE nas_copy_assert_object(IN p_object BIGINT)
BEGIN
    CALL nas_copy_assert_objects(JSON_ARRAY(p_object));
END$$

CREATE FUNCTION nas_copy_decode_locator(p_provider VARCHAR(32),p_locator TEXT) RETURNS JSON
DETERMINISTIC NO SQL
decode_locator: BEGIN
    DECLARE v_path TEXT;
    DECLARE v_slash INT;
    IF p_locator IS NULL OR p_locator='' THEN RETURN NULL; END IF;
    IF CAST(LEFT(LOWER(p_locator),6) AS BINARY)=CAST('nas://' AS BINARY)
        OR (LEFT(p_locator,1)='/' AND CAST(UPPER(p_provider) AS BINARY)=CAST('NAS' AS BINARY)) THEN
        IF CAST(UPPER(p_provider) AS BINARY) IN ('MINIO','S3_COMPATIBLE') THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_LOCATOR_UNRESOLVED';
        END IF;
        RETURN NULL;
    END IF;
    IF p_locator REGEXP '^object://asset/[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}$' THEN
        RETURN NULL;
    END IF;
    IF CAST(LEFT(LOWER(p_locator),8) AS BINARY)=CAST('minio://' AS BINARY) THEN SET v_path=SUBSTRING(p_locator,9);
    ELSEIF CAST(LEFT(LOWER(p_locator),5) AS BINARY)=CAST('s3://' AS BINARY) THEN SET v_path=SUBSTRING(p_locator,6);
    ELSEIF CAST(LEFT(LOWER(p_locator),6) AS BINARY)=CAST('oss://' AS BINARY) THEN SET v_path=SUBSTRING(p_locator,7);
    ELSEIF CAST(UPPER(p_provider) AS BINARY) IN ('MINIO','S3_COMPATIBLE') AND LOCATE('://',p_locator)=0 THEN SET v_path=p_locator;
    ELSE SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_LOCATOR_UNRESOLVED';
    END IF;
    -- No URL decoding, endpoint guessing or normalization of ambiguous raw references.
    IF NOT (CAST(p_locator AS BINARY)<=>CAST(TRIM(p_locator) AS BINARY))
        OR LOCATE('%',v_path)>0 OR LOCATE('?',v_path)>0 OR LOCATE('#',v_path)>0
        OR LOCATE(CHAR(92),v_path)>0 OR LOCATE('..',v_path)>0 OR v_path REGEXP '[[:cntrl:]]' THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_LOCATOR_UNRESOLVED';
    END IF;
    SET v_slash=LOCATE('/',v_path);
    IF v_slash<=1 OR v_slash=CHAR_LENGTH(v_path) OR SUBSTRING(v_path,v_slash+1,1)='/' THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_LOCATOR_UNRESOLVED';
    END IF;
    RETURN JSON_OBJECT('provider','MINIO','bucket',LEFT(v_path,v_slash-1),'key',SUBSTRING(v_path,v_slash+1));
END$$

CREATE PROCEDURE nas_copy_assert_raw_key(IN p_bucket VARCHAR(255),IN p_key TEXT)
BEGIN
    DECLARE v_digest CHAR(64);
    DECLARE v_retired CHAR(40) DEFAULT NULL;
    DECLARE v_live BIGINT DEFAULT NULL;
    DECLARE CONTINUE HANDLER FOR NOT FOUND SET v_live=NULL;
    CALL nas_copy_assert_key('MINIO',p_bucket,p_key);
    SET v_digest=SHA2(CONCAT('nas-copy-key-v1|5:MINIO|',OCTET_LENGTH(p_bucket),':',p_bucket,
        '|',OCTET_LENGTH(p_key),':',p_key),256);
    SELECT item_handle INTO v_retired FROM data_nas_copy_cleanup_items
        WHERE key_digest=v_digest AND status='ABSENT_CONFIRMED' LIMIT 1 FOR SHARE;
    IF v_retired IS NOT NULL THEN
        SELECT object.id INTO v_live FROM data_storage_objects object
            WHERE object.provider IN ('MINIO','S3_COMPATIBLE') AND object.deleted=0 AND object.delete_token=0
              AND object.storage_state='OBJECT_STORED'
              AND CAST(object.bucket AS BINARY)=CAST(p_bucket AS BINARY)
              AND CAST(object.object_key AS BINARY)=CAST(p_key AS BINARY)
              AND object.object_version IS NOT NULL AND object.object_version<>''
              AND LOWER(object.object_version)<>'null' AND LOWER(LEFT(object.object_version,5))<>'etag:'
              AND NOT EXISTS (SELECT 1 FROM data_nas_copy_cleanup_items retired
                  WHERE retired.key_digest=v_digest AND retired.status='ABSENT_CONFIRMED'
                    AND (retired.storage_object_id=object.id
                      OR CAST(retired.physical_version AS BINARY)=CAST(object.object_version AS BINARY)))
            ORDER BY object.id LIMIT 1 FOR SHARE;
        IF v_live IS NULL THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_RAW_RECREATION_UNPROVEN';
        END IF;
    END IF;
END$$

CREATE PROCEDURE nas_copy_assert_raw_keys(IN p_keys JSON)
BEGIN
    DECLARE v_provider VARCHAR(32);
    DECLARE v_bucket VARCHAR(255);
    DECLARE v_key TEXT;
    DECLARE v_digest CHAR(64);
    DECLARE v_done BOOLEAN DEFAULT FALSE;
    DECLARE key_cursor CURSOR FOR
        SELECT DISTINCT CASE WHEN CAST(UPPER(TRIM(provider)) AS BINARY) IN ('MINIO','S3_COMPATIBLE')
                THEN 'MINIO' ELSE provider END AS normalized_provider,
            CAST(bucket AS BINARY) AS bucket_bytes,CAST(object_key AS BINARY) AS key_bytes,
            SHA2(CONCAT('nas-copy-key-v1|5:MINIO|',OCTET_LENGTH(bucket),':',bucket,
                '|',OCTET_LENGTH(object_key),':',object_key),256) AS key_digest
        FROM JSON_TABLE(p_keys,'$[*]' COLUMNS (provider VARCHAR(32) PATH '$.provider',
            bucket VARCHAR(255) PATH '$.bucket',object_key TEXT PATH '$.key')) frozen
        WHERE provider IS NOT NULL OR bucket IS NOT NULL OR object_key IS NOT NULL
        ORDER BY key_digest,bucket_bytes,key_bytes,normalized_provider;
    DECLARE CONTINUE HANDLER FOR NOT FOUND SET v_done=TRUE;
    OPEN key_cursor;
    key_loop: LOOP
        FETCH key_cursor INTO v_provider,v_bucket,v_key,v_digest;
        IF v_done THEN LEAVE key_loop; END IF;
        IF v_provider IS NULL OR CAST(v_provider AS BINARY)<>CAST('MINIO' AS BINARY) THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_LOCATOR_UNRESOLVED';
        END IF;
        CALL nas_copy_assert_raw_key(v_bucket,v_key);
    END LOOP;
    CLOSE key_cursor;
END$$

CREATE TRIGGER tr_ncc_file_locator_bi BEFORE INSERT ON data_file_resources FOR EACH ROW
BEGIN
    CALL nas_copy_assert_raw_keys(JSON_ARRAY(nas_copy_decode_locator(NEW.storage_provider,NEW.storage_uri),
        nas_copy_decode_locator(NEW.storage_provider,NEW.storage_key)));
END$$
CREATE TRIGGER tr_ncc_file_locator_bu BEFORE UPDATE ON data_file_resources FOR EACH ROW
BEGIN
    CALL nas_copy_assert_raw_keys(JSON_ARRAY(nas_copy_decode_locator(NEW.storage_provider,NEW.storage_uri),
        nas_copy_decode_locator(NEW.storage_provider,NEW.storage_key)));
END$$

CREATE TRIGGER tr_ncc_mobile_locator_bi BEFORE INSERT ON mobile_upload_object_artifacts FOR EACH ROW
BEGIN
    CALL nas_copy_assert_raw_keys(JSON_ARRAY(JSON_OBJECT('provider',NEW.provider,'bucket',NEW.bucket,'key',NEW.object_key)));
END$$
CREATE TRIGGER tr_ncc_mobile_locator_bu BEFORE UPDATE ON mobile_upload_object_artifacts FOR EACH ROW
BEGIN
    CALL nas_copy_assert_raw_keys(JSON_ARRAY(JSON_OBJECT('provider',NEW.provider,'bucket',NEW.bucket,'key',NEW.object_key)));
END$$
CREATE TRIGGER tr_ncc_inventory_locator_bi BEFORE INSERT ON data_nas_intake_inventory FOR EACH ROW
BEGIN
    IF NEW.manifest_bucket IS NOT NULL OR NEW.manifest_object_key IS NOT NULL THEN
        CALL nas_copy_assert_raw_keys(JSON_ARRAY(JSON_OBJECT('provider','MINIO','bucket',NEW.manifest_bucket,'key',NEW.manifest_object_key)));
    END IF;
END$$
CREATE TRIGGER tr_ncc_inventory_locator_bu BEFORE UPDATE ON data_nas_intake_inventory FOR EACH ROW
BEGIN
    IF NEW.manifest_bucket IS NOT NULL OR NEW.manifest_object_key IS NOT NULL THEN
        CALL nas_copy_assert_raw_keys(JSON_ARRAY(JSON_OBJECT('provider','MINIO','bucket',NEW.manifest_bucket,'key',NEW.manifest_object_key)));
    END IF;
END$$

CREATE PROCEDURE nas_copy_assert_delivery_ref(IN p_provider VARCHAR(32),IN p_ref TEXT)
guard_delivery: BEGIN
    IF p_ref IS NULL THEN LEAVE guard_delivery; END IF;
    -- This table's only supported namespace is the separate COS cache, not a MinIO URL.
    IF NOT (CAST(p_provider AS BINARY)<=>CAST('TENCENT_COS' AS BINARY)) OR p_ref=''
        OR LOCATE('://',p_ref)>0 OR LOCATE('..',p_ref)>0 OR LOCATE('/v1/',p_ref)<=1
        OR p_ref NOT REGEXP '^[A-Za-z0-9._/-]+$' THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_LOCATOR_UNRESOLVED';
    END IF;
END$$
CREATE TRIGGER tr_ncc_delivery_locator_bi BEFORE INSERT ON data_file_delivery_cache_entries FOR EACH ROW
BEGIN
    CALL nas_copy_assert_delivery_ref(NEW.cache_provider,NEW.provider_object_ref);
END$$
CREATE TRIGGER tr_ncc_delivery_locator_bu BEFORE UPDATE ON data_file_delivery_cache_entries FOR EACH ROW
BEGIN
    CALL nas_copy_assert_delivery_ref(NEW.cache_provider,NEW.provider_object_ref);
END$$

CREATE TRIGGER tr_ncc_fov_bi BEFORE INSERT ON data_file_object_versions FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_fov_bu BEFORE UPDATE ON data_file_object_versions FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_01_bi BEFORE INSERT ON collab_model_upload_sessions FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.staging_object_id);
END$$
CREATE TRIGGER tr_ncc_object_01_bu BEFORE UPDATE ON collab_model_upload_sessions FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.staging_object_id);
END$$
CREATE TRIGGER tr_ncc_object_02_bi BEFORE INSERT ON data_collaboration_file_task_artifacts FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_02_bu BEFORE UPDATE ON data_collaboration_file_task_artifacts FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_03_bi BEFORE INSERT ON data_collaboration_file_task_items FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.result_storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_03_bu BEFORE UPDATE ON data_collaboration_file_task_items FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.result_storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_04_bi BEFORE INSERT ON data_collaboration_file_tasks FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.result_storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_04_bu BEFORE UPDATE ON data_collaboration_file_tasks FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.result_storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_05_bi BEFORE INSERT ON data_file_derivatives FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_05_bu BEFORE UPDATE ON data_file_derivatives FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_06_bi BEFORE INSERT ON data_file_thumbnail_access_tickets FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.thumbnail_storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_06_bu BEFORE UPDATE ON data_file_thumbnail_access_tickets FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.thumbnail_storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_07_bi BEFORE INSERT ON data_file_thumbnail_bindings FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.thumbnail_storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_07_bu BEFORE UPDATE ON data_file_thumbnail_bindings FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.thumbnail_storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_08_bi BEFORE INSERT ON data_file_upload_cleanup_tasks FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_08_bu BEFORE UPDATE ON data_file_upload_cleanup_tasks FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_09_bi BEFORE INSERT ON data_file_upload_entries FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.staging_storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_09_bu BEFORE UPDATE ON data_file_upload_entries FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.staging_storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_10_bi BEFORE INSERT ON data_file_upload_parts FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_10_bu BEFORE UPDATE ON data_file_upload_parts FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_11_bi BEFORE INSERT ON data_object_migration_tasks FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.target_object_id);
END$$
CREATE TRIGGER tr_ncc_object_11_bu BEFORE UPDATE ON data_object_migration_tasks FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.target_object_id);
END$$
CREATE TRIGGER tr_ncc_object_12_bi BEFORE INSERT ON data_objectification_job_items FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_12_bu BEFORE UPDATE ON data_objectification_job_items FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_13_bi BEFORE INSERT ON data_preview_artifacts FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_13_bu BEFORE UPDATE ON data_preview_artifacts FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_14_bi BEFORE INSERT ON data_project_storage_workspaces FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.marker_storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_14_bu BEFORE UPDATE ON data_project_storage_workspaces FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.marker_storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_15_bi BEFORE INSERT ON mobile_employee_avatars FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_15_bu BEFORE UPDATE ON mobile_employee_avatars FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_16_bi BEFORE INSERT ON visualization_bim_lw_artifact_sets FOR EACH ROW
BEGIN
    CALL nas_copy_assert_objects(JSON_ARRAY(NEW.manifest_storage_object_id,NEW.source_storage_object_id));
END$$
CREATE TRIGGER tr_ncc_object_16_bu BEFORE UPDATE ON visualization_bim_lw_artifact_sets FOR EACH ROW
BEGIN
    CALL nas_copy_assert_objects(JSON_ARRAY(NEW.manifest_storage_object_id,NEW.source_storage_object_id));
END$$
CREATE TRIGGER tr_ncc_object_17_bi BEFORE INSERT ON visualization_bim_lw_artifact_slots FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_17_bu BEFORE UPDATE ON visualization_bim_lw_artifact_slots FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_18_bi BEFORE INSERT ON visualization_bim_lw_jobs FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.source_storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_18_bu BEFORE UPDATE ON visualization_bim_lw_jobs FOR EACH ROW
BEGIN
    CALL nas_copy_assert_object(NEW.source_storage_object_id);
END$$
CREATE TRIGGER tr_ncc_object_19_bi BEFORE INSERT ON visualization_conversion_attempts FOR EACH ROW
BEGIN
    CALL nas_copy_assert_objects(JSON_ARRAY(NEW.output_glb_object_id,NEW.thumbnail_object_id));
END$$
CREATE TRIGGER tr_ncc_object_19_bu BEFORE UPDATE ON visualization_conversion_attempts FOR EACH ROW
BEGIN
    CALL nas_copy_assert_objects(JSON_ARRAY(NEW.output_glb_object_id,NEW.thumbnail_object_id));
END$$
CREATE PROCEDURE nas_copy_assert_store_insert(IN p_provider VARCHAR(32),IN p_bucket VARCHAR(255),
    IN p_key TEXT,IN p_version VARCHAR(255))
guard_insert: BEGIN
    DECLARE v_digest CHAR(64);
    DECLARE v_retired CHAR(40) DEFAULT NULL;
    DECLARE CONTINUE HANDLER FOR NOT FOUND SET v_retired=NULL;
    CALL nas_copy_assert_key(p_provider,p_bucket,p_key);
    IF p_provider IS NULL OR UPPER(TRIM(p_provider)) NOT IN ('MINIO','S3_COMPATIBLE') THEN
        LEAVE guard_insert;
    END IF;
    SET v_digest=SHA2(CONCAT('nas-copy-key-v1|5:MINIO|',OCTET_LENGTH(p_bucket),':',p_bucket,
        '|',OCTET_LENGTH(p_key),':',p_key),256);
    SELECT item_handle INTO v_retired FROM data_nas_copy_cleanup_items
        WHERE key_digest=v_digest AND status='ABSENT_CONFIRMED' LIMIT 1 FOR SHARE;
    IF v_retired IS NOT NULL THEN
        IF p_version IS NULL OR p_version='' OR LOWER(p_version)='null' OR LOWER(LEFT(p_version,5))='etag:' THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_RECREATION_VERSION_REQUIRED';
        END IF;
        SET v_retired=NULL;
        SELECT item_handle INTO v_retired FROM data_nas_copy_cleanup_items
            WHERE key_digest=v_digest AND status='ABSENT_CONFIRMED'
              AND CAST(physical_version AS BINARY)=CAST(p_version AS BINARY) LIMIT 1 FOR SHARE;
        IF v_retired IS NOT NULL THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_PHYSICAL_VERSION_RETIRED';
        END IF;
    END IF;
END$$
CREATE TRIGGER tr_ncc_store_bi BEFORE INSERT ON data_storage_objects FOR EACH ROW
BEGIN
    CALL nas_copy_assert_store_insert(NEW.provider,NEW.bucket,NEW.object_key,NEW.object_version);
END$$
CREATE TRIGGER tr_ncc_store_bu BEFORE UPDATE ON data_storage_objects FOR EACH ROW
BEGIN
    DECLARE v_old_digest CHAR(64);
    DECLARE v_new_digest CHAR(64);
    DECLARE v_owner CHAR(40) DEFAULT NULL;
    DECLARE v_allow_tombstone BOOLEAN DEFAULT FALSE;
    DECLARE v_retired CHAR(40) DEFAULT NULL;
    DECLARE CONTINUE HANDLER FOR NOT FOUND BEGIN SET v_owner=NULL; SET v_retired=NULL; END;
    SET v_old_digest=SHA2(CONCAT('nas-copy-key-v1|5:MINIO|',OCTET_LENGTH(OLD.bucket),':',OLD.bucket,
        '|',OCTET_LENGTH(OLD.object_key),':',OLD.object_key),256);
    SET v_new_digest=SHA2(CONCAT('nas-copy-key-v1|5:MINIO|',OCTET_LENGTH(NEW.bucket),':',NEW.bucket,
        '|',OCTET_LENGTH(NEW.object_key),':',NEW.object_key),256);
    IF OLD.deleted=0 AND NEW.deleted=1 AND NEW.delete_token=OLD.id AND NEW.id=OLD.id
        AND (CAST(OLD.provider AS BINARY)<=>CAST(NEW.provider AS BINARY))
        AND (CAST(OLD.bucket AS BINARY)<=>CAST(NEW.bucket AS BINARY))
        AND (CAST(OLD.object_key AS BINARY)<=>CAST(NEW.object_key AS BINARY))
        AND (CAST(OLD.object_version AS BINARY)<=>CAST(NEW.object_version AS BINARY))
        AND (CAST(OLD.etag AS BINARY)<=>CAST(NEW.etag AS BINARY))
        AND (CAST(OLD.checksum AS BINARY)<=>CAST(NEW.checksum AS BINARY))
        AND (CAST(OLD.content_type AS BINARY)<=>CAST(NEW.content_type AS BINARY))
        AND (OLD.size_bytes<=>NEW.size_bytes)
        AND (CAST(OLD.source_provider AS BINARY)<=>CAST(NEW.source_provider AS BINARY))
        AND (CAST(OLD.source_uri_digest AS BINARY)<=>CAST(NEW.source_uri_digest AS BINARY))
        AND (CAST(OLD.source_path_digest AS BINARY)<=>CAST(NEW.source_path_digest AS BINARY)) THEN
        SELECT item.item_handle INTO v_owner
          FROM data_nas_copy_key_fences fence
          JOIN data_nas_copy_cleanup_items item ON item.item_handle=fence.owner_item_handle
          JOIN data_nas_copy_cleanup_plans plan ON plan.plan_handle=item.plan_handle
          WHERE fence.key_digest=v_old_digest AND fence.state='FENCED' AND item.storage_object_id=OLD.id
            AND item.status IN ('DELETE_REQUESTED','OUTCOME_UNKNOWN') AND item.intent_digest IS NOT NULL
            AND item.lease_epoch>0 AND item.lease_token_digest IS NOT NULL
            AND item.lease_expires_at>UTC_TIMESTAMP(6) AND plan.status IN ('RUNNING','PAUSING')
            AND CAST(item.provider AS BINARY)=CAST(OLD.provider AS BINARY)
            AND CAST(item.bucket AS BINARY)=CAST(OLD.bucket AS BINARY)
            AND CAST(item.object_key AS BINARY)=CAST(OLD.object_key AS BINARY)
            AND CAST(item.physical_version AS BINARY)=CAST(OLD.object_version AS BINARY)
            AND CAST(item.checksum AS BINARY)=CAST(OLD.checksum AS BINARY)
            AND item.size_bytes=OLD.size_bytes LIMIT 1 FOR UPDATE;
        SET v_allow_tombstone=(v_owner IS NOT NULL);
    END IF;
    IF NOT v_allow_tombstone THEN
        IF CAST(v_old_digest AS BINARY)<=CAST(v_new_digest AS BINARY) THEN
            CALL nas_copy_assert_key(OLD.provider,OLD.bucket,OLD.object_key);
            CALL nas_copy_assert_key(NEW.provider,NEW.bucket,NEW.object_key);
        ELSE
            CALL nas_copy_assert_key(NEW.provider,NEW.bucket,NEW.object_key);
            CALL nas_copy_assert_key(OLD.provider,OLD.bucket,OLD.object_key);
        END IF;
        SELECT item_handle INTO v_retired FROM data_nas_copy_cleanup_items
            WHERE storage_object_id=OLD.id AND status='ABSENT_CONFIRMED' LIMIT 1 FOR SHARE;
        IF v_retired IS NOT NULL THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NAS_COPY_OBJECT_RETIRED';
        END IF;
        CALL nas_copy_assert_store_insert(NEW.provider,NEW.bucket,NEW.object_key,NEW.object_version);
    END IF;
END$$
DELIMITER ;
