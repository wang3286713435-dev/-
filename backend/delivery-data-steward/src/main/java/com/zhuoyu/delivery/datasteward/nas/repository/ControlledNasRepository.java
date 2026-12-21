package com.zhuoyu.delivery.datasteward.nas.repository;

import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.NasOperationRecordResponse;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.NasQuarantineRecordResponse;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class ControlledNasRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ControlledNasRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<TrialConfigRecord> findTrialConfig(Long projectId) {
        List<TrialConfigRecord> rows = jdbcTemplate.query("""
            SELECT id, project_id, enabled, allowed_relative_roots_json,
                   allowed_role_codes_json, allowed_user_ids_json,
                   trial_mode_notice, updated_at, updated_by
            FROM data_nas_write_trial_configs
            WHERE project_id = :projectId
              AND deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId), ControlledNasRepository::mapTrialConfig);
        return rows.stream().findFirst();
    }

    public void upsertTrialConfig(
        Long projectId,
        boolean enabled,
        String allowedRelativeRootsJson,
        String allowedRoleCodesJson,
        String allowedUserIdsJson,
        String trialModeNotice,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            INSERT INTO data_nas_write_trial_configs (
                project_id, enabled, allowed_relative_roots_json,
                allowed_role_codes_json, allowed_user_ids_json,
                trial_mode_notice, created_by, updated_by
            ) VALUES (
                :projectId, :enabled, :allowedRelativeRootsJson,
                :allowedRoleCodesJson, :allowedUserIdsJson,
                :trialModeNotice, :operatorId, :operatorId
            )
            ON DUPLICATE KEY UPDATE
                enabled = VALUES(enabled),
                allowed_relative_roots_json = VALUES(allowed_relative_roots_json),
                allowed_role_codes_json = VALUES(allowed_role_codes_json),
                allowed_user_ids_json = VALUES(allowed_user_ids_json),
                trial_mode_notice = VALUES(trial_mode_notice),
                updated_by = VALUES(updated_by)
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("enabled", enabled ? 1 : 0)
            .addValue("allowedRelativeRootsJson", allowedRelativeRootsJson)
            .addValue("allowedRoleCodesJson", allowedRoleCodesJson)
            .addValue("allowedUserIdsJson", allowedUserIdsJson)
            .addValue("trialModeNotice", blankToNull(trialModeNotice))
            .addValue("operatorId", operatorId));
    }

    public Long insertDirectory(
        Long projectId,
        String relativePath,
        String displayName,
        String parentRelativePath,
        Long operatorId
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_nas_directory_records (
                project_id, relative_path, display_name, parent_relative_path,
                status, created_by, updated_by
            ) VALUES (
                :projectId, :relativePath, :displayName, :parentRelativePath,
                'ACTIVE', :operatorId, :operatorId
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("relativePath", relativePath)
            .addValue("displayName", displayName)
            .addValue("parentRelativePath", blankToNull(parentRelativePath))
            .addValue("operatorId", operatorId), keyHolder);
        return keyHolder.getKey().longValue();
    }

    public Optional<DirectoryRecord> findDirectory(Long projectId, String relativePath) {
        List<DirectoryRecord> rows = jdbcTemplate.query("""
            SELECT id, project_id, relative_path, display_name, parent_relative_path,
                   status, quarantine_record_id
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND relative_path = :relativePath
              AND deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("relativePath", relativePath), ControlledNasRepository::mapDirectory);
        return rows.stream().findFirst();
    }

    public boolean activeDirectoryExists(Long projectId, String relativePath) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND relative_path = :relativePath
              AND status = 'ACTIVE'
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("relativePath", relativePath), Integer.class);
        return count != null && count > 0;
    }

    public void updateDirectoryPrefix(
        Long projectId,
        String sourceRelativePath,
        String targetRelativePath,
        String targetDisplayName,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            UPDATE data_nas_directory_records
            SET relative_path = CASE
                    WHEN relative_path = :sourcePath THEN :targetPath
                    ELSE CONCAT(:targetPath, SUBSTRING(relative_path, CHAR_LENGTH(:sourcePath) + 1))
                END,
                display_name = CASE
                    WHEN relative_path = :sourcePath THEN :targetDisplayName
                    ELSE display_name
                END,
                status = 'ACTIVE',
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND deleted = 0
              AND status = 'ACTIVE'
              AND (relative_path = :sourcePath OR relative_path LIKE :sourcePathLike)
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("sourcePath", sourceRelativePath)
            .addValue("sourcePathLike", sourceRelativePath + "/%")
            .addValue("targetPath", targetRelativePath)
            .addValue("targetDisplayName", targetDisplayName)
            .addValue("operatorId", operatorId));
    }

    public void markDirectoryPrefixQuarantined(
        Long projectId,
        String sourceRelativePath,
        Long quarantineRecordId,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            UPDATE data_nas_directory_records
            SET status = 'QUARANTINED',
                quarantine_record_id = :quarantineRecordId,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND deleted = 0
              AND (relative_path = :sourcePath OR relative_path LIKE :sourcePathLike)
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("sourcePath", sourceRelativePath)
            .addValue("sourcePathLike", sourceRelativePath + "/%")
            .addValue("quarantineRecordId", quarantineRecordId)
            .addValue("operatorId", operatorId));
    }

    public void restoreDirectoryPrefix(Long projectId, Long quarantineRecordId, Long operatorId) {
        jdbcTemplate.update("""
            UPDATE data_nas_directory_records
            SET status = 'ACTIVE',
                quarantine_record_id = NULL,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND quarantine_record_id = :quarantineRecordId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("quarantineRecordId", quarantineRecordId)
            .addValue("operatorId", operatorId));
    }

    public Optional<FileRecord> findFile(Long projectId, Long fileId) {
        return findFile(projectId, fileId, false);
    }

    /**
     * Reads the file and its currently active object version under the same
     * database lock used by model/revision adoption. This prevents a newly
     * uploaded object version from replacing the source while the canonical
     * revision binding is being created.
     */
    public Optional<FileRecord> findFileForUpdate(Long projectId, Long fileId) {
        return findFile(projectId, fileId, true);
    }

    private Optional<FileRecord> findFile(Long projectId, Long fileId, boolean forUpdate) {
        List<FileRecord> rows = jdbcTemplate.query("""
            SELECT file.id, file.asset_uuid, file.project_id, file.original_name, file.file_kind,
                   file.mime_type, file.size_bytes, file.storage_uri, file.storage_provider,
                   file.logical_path, file.logical_directory_id, file.checksum,
                   file.business_tag, file.discipline, file.version_no, file.process_status,
                   file.current_revision_id, file.row_version,
                   version.id AS active_object_version_id,
                   version.storage_object_id,
                   version.checksum AS active_object_checksum,
                   version.size_bytes AS active_object_size_bytes,
                   object.provider AS object_provider
            FROM data_file_resources file
            LEFT JOIN data_file_object_versions version
              ON version.file_id = file.id
             AND version.active = 1
             AND version.storage_state = 'OBJECT_STORED'
             AND version.deleted = 0
            LEFT JOIN data_storage_objects object
              ON object.id = version.storage_object_id
             AND object.storage_state = 'OBJECT_STORED'
             AND object.deleted = 0
            WHERE file.project_id = :projectId
              AND file.id = :fileId
              AND file.deleted = 0
            ORDER BY version.id DESC
            LIMIT 1
            """ + (forUpdate ? " FOR UPDATE" : ""), new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId), ControlledNasRepository::mapFile);
        return rows.stream().findFirst();
    }

    public Optional<FileRecord> findActiveFileByDirectoryAndName(
        Long projectId,
        Long logicalDirectoryId,
        String originalName
    ) {
        List<Long> rows = jdbcTemplate.query("""
            SELECT id
            FROM data_file_resources
            WHERE project_id = :projectId
              AND logical_directory_id = :logicalDirectoryId
              AND original_name = :originalName
              AND deleted = 0
              AND delete_token = 0
              AND logical_quarantine_record_id IS NULL
              AND process_status <> 'QUARANTINED'
            ORDER BY id DESC
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("logicalDirectoryId", logicalDirectoryId)
            .addValue("originalName", originalName), (rs, rowNum) -> rs.getLong("id"));
        return rows.isEmpty() ? Optional.empty() : findFile(projectId, rows.getFirst());
    }

    public Long insertUploadedFile(
        Long projectId,
        String originalName,
        String fileKind,
        String mimeType,
        Long sizeBytes,
        String storageUri,
        String logicalPath,
        String discipline,
        String versionNo,
        Long operatorId
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_resources (
                asset_uuid, project_id, original_name, file_kind, mime_type, size_bytes,
                storage_uri, storage_provider, storage_key, logical_path, source_path_digest,
                checksum, business_tag, discipline, source_type, version_no,
                process_status, processed_at, review_status, confidence_level,
                last_verified_at, created_by, updated_by
            ) VALUES (
                :assetUuid, :projectId, :originalName, :fileKind, :mimeType, :sizeBytes,
                :storageUri, 'NAS', NULL, :logicalPath, SHA2(:storageUri, 256),
                NULL, :discipline, :discipline, 'USER_UPLOAD', :versionNo,
                'PROCESSED', CURRENT_TIMESTAMP, 'APPROVED', 'HIGH',
                CURRENT_TIMESTAMP, :operatorId, :operatorId
            )
            """, new MapSqlParameterSource()
            .addValue("assetUuid", UUID.randomUUID().toString())
            .addValue("projectId", projectId)
            .addValue("originalName", originalName)
            .addValue("fileKind", fileKind)
            .addValue("mimeType", blankToNull(mimeType))
            .addValue("sizeBytes", sizeBytes)
            .addValue("storageUri", storageUri)
            .addValue("logicalPath", logicalPath)
            .addValue("discipline", blankToNull(discipline))
            .addValue("versionNo", versionNo)
            .addValue("operatorId", operatorId), keyHolder);
        return keyHolder.getKey().longValue();
    }

    public Long insertObjectUploadedFile(
        String assetUuid,
        Long projectId,
        Long logicalDirectoryId,
        String originalName,
        String fileKind,
        String mimeType,
        Long sizeBytes,
        String storageUri,
        String logicalPath,
        String checksum,
        String discipline,
        String versionNo,
        Long operatorId
    ) {
        return insertObjectUploadedFile(
            assetUuid,
            projectId,
            logicalDirectoryId,
            originalName,
            fileKind,
            mimeType,
            sizeBytes,
            storageUri,
            logicalPath,
            checksum,
            discipline,
            versionNo,
            "USER_UPLOAD",
            operatorId
        );
    }

    public Long insertMobileUploadedFile(
        String assetUuid,
        Long projectId,
        Long logicalDirectoryId,
        String originalName,
        String fileKind,
        String mimeType,
        Long sizeBytes,
        String storageUri,
        String logicalPath,
        String checksum,
        String discipline,
        String versionNo,
        Long operatorId
    ) {
        return insertObjectUploadedFile(
            assetUuid,
            projectId,
            logicalDirectoryId,
            originalName,
            fileKind,
            mimeType,
            sizeBytes,
            storageUri,
            logicalPath,
            checksum,
            discipline,
            versionNo,
            "MOBILE",
            operatorId
        );
    }

    private Long insertObjectUploadedFile(
        String assetUuid,
        Long projectId,
        Long logicalDirectoryId,
        String originalName,
        String fileKind,
        String mimeType,
        Long sizeBytes,
        String storageUri,
        String logicalPath,
        String checksum,
        String discipline,
        String versionNo,
        String sourceType,
        Long operatorId
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_resources (
                asset_uuid, project_id, original_name, file_kind, mime_type, size_bytes,
                storage_uri, storage_provider, storage_key, logical_path, logical_directory_id, source_path_digest,
                checksum, business_tag, discipline, source_type, version_no,
                process_status, processed_at, review_status, confidence_level,
                last_verified_at, created_by, updated_by
            ) VALUES (
                :assetUuid, :projectId, :originalName, :fileKind, :mimeType, :sizeBytes,
                :storageUri, 'OBJECT_STORAGE', NULL, :logicalPath, :logicalDirectoryId, SHA2(:storageUri, 256),
                :checksum, :discipline, :discipline, :sourceType, :versionNo,
                'PROCESSED', CURRENT_TIMESTAMP, 'APPROVED', 'HIGH',
                CURRENT_TIMESTAMP, :operatorId, :operatorId
            )
            """, new MapSqlParameterSource()
            .addValue("assetUuid", assetUuid)
            .addValue("projectId", projectId)
            .addValue("logicalDirectoryId", logicalDirectoryId)
            .addValue("originalName", originalName)
            .addValue("fileKind", fileKind)
            .addValue("mimeType", blankToNull(mimeType))
            .addValue("sizeBytes", sizeBytes)
            .addValue("storageUri", storageUri)
            .addValue("logicalPath", logicalPath)
            .addValue("checksum", blankToNull(checksum))
            .addValue("discipline", blankToNull(discipline))
            .addValue("sourceType", sourceType)
            .addValue("versionNo", versionNo)
            .addValue("operatorId", operatorId), keyHolder);
        return keyHolder.getKey().longValue();
    }

    public boolean activeLogicalFileExists(Long projectId, String logicalPath) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_file_resources
            WHERE project_id = :projectId
              AND logical_path = :logicalPath
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("logicalPath", logicalPath), Integer.class);
        return count != null && count > 0;
    }

    public Long upsertStorageObject(StorageService.ObjectWriteResult object, Long operatorId) {
        jdbcTemplate.update("""
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, etag, checksum, content_type, size_bytes,
                source_provider, source_uri_digest, source_path_digest,
                storage_state, migration_status, last_verified_at, created_by, updated_by
            ) VALUES (
                :provider, :bucket, :objectKey, :etag, :checksum, :contentType, :sizeBytes,
                'USER_UPLOAD', :sourceUriDigest, NULL,
                'OBJECT_STORED', 'COMPLETED', :verifiedAt, :operatorId, :operatorId
            )
            ON DUPLICATE KEY UPDATE
                etag = VALUES(etag),
                checksum = VALUES(checksum),
                content_type = VALUES(content_type),
                size_bytes = VALUES(size_bytes),
                source_provider = VALUES(source_provider),
                source_uri_digest = VALUES(source_uri_digest),
                storage_state = 'OBJECT_STORED',
                migration_status = 'COMPLETED',
                last_verified_at = VALUES(last_verified_at),
                updated_by = VALUES(updated_by),
                deleted = 0,
                delete_token = 0
            """, new MapSqlParameterSource()
            .addValue("provider", object.provider())
            .addValue("bucket", object.bucket())
            .addValue("objectKey", object.objectKey())
            .addValue("etag", object.etag())
            .addValue("checksum", object.checksum())
            .addValue("contentType", object.contentType())
            .addValue("sizeBytes", object.sizeBytes())
            .addValue("sourceUriDigest", object.sourceUriDigest())
            .addValue("verifiedAt", Timestamp.from(object.verifiedAt()))
            .addValue("operatorId", operatorId));
        List<Long> rows = jdbcTemplate.query("""
            SELECT id
            FROM data_storage_objects
            WHERE provider = :provider
              AND bucket = :bucket
              AND object_key = :objectKey
              AND deleted = 0
            ORDER BY id DESC
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("provider", object.provider())
            .addValue("bucket", object.bucket())
            .addValue("objectKey", object.objectKey()), (rs, rowNum) -> rs.getLong("id"));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public Long insertActiveObjectVersion(
        Long fileId,
        Long storageObjectId,
        String versionNo,
        StorageService.ObjectWriteResult object,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            UPDATE data_file_object_versions
            SET active = 0,
                updated_by = :operatorId
            WHERE file_id = :fileId
              AND active = 1
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("operatorId", operatorId));
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_object_versions (
                file_id, storage_object_id, version_no, active,
                storage_state, migration_status, checksum, content_type, size_bytes,
                last_verified_at, created_by, updated_by
            ) VALUES (
                :fileId, :storageObjectId, :versionNo, 1,
                'OBJECT_STORED', 'COMPLETED', :checksum, :contentType, :sizeBytes,
                :verifiedAt, :operatorId, :operatorId
            )
            """, new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("storageObjectId", storageObjectId)
            .addValue("versionNo", versionNo)
            .addValue("checksum", object.checksum())
            .addValue("contentType", object.contentType())
            .addValue("sizeBytes", object.sizeBytes())
            .addValue("verifiedAt", Timestamp.from(object.verifiedAt()))
            .addValue("operatorId", operatorId), keyHolder);
        return keyHolder.getKey().longValue();
    }

    public void updateObjectVersionLabel(Long objectVersionId, String versionLabel, Long operatorId) {
        jdbcTemplate.update("""
            UPDATE data_file_object_versions
            SET version_no = :versionLabel,
                updated_by = :operatorId
            WHERE id = :objectVersionId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("objectVersionId", objectVersionId)
            .addValue("versionLabel", versionLabel)
            .addValue("operatorId", operatorId));
    }

    public void updateObjectFileContent(
        Long projectId,
        Long fileId,
        String versionLabel,
        String mimeType,
        Long sizeBytes,
        String checksum,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            UPDATE data_file_resources
            SET mime_type = :mimeType,
                size_bytes = :sizeBytes,
                checksum = :checksum,
                version_no = :versionLabel,
                process_status = 'PROCESSED',
                review_status = 'APPROVED',
                confidence_level = 'HIGH',
                last_verified_at = CURRENT_TIMESTAMP,
                updated_by = :operatorId,
                row_version = row_version + 1
            WHERE project_id = :projectId
              AND id = :fileId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("versionLabel", versionLabel)
            .addValue("mimeType", blankToNull(mimeType))
            .addValue("sizeBytes", sizeBytes)
            .addValue("checksum", blankToNull(checksum))
            .addValue("operatorId", operatorId));
    }

    public Long insertCopiedObjectVersion(
        Long fileId,
        Long storageObjectId,
        String versionNo,
        String checksum,
        String contentType,
        Long sizeBytes,
        Long operatorId
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_object_versions (
                file_id, storage_object_id, version_no, active,
                storage_state, migration_status, checksum, content_type, size_bytes,
                last_verified_at, created_by, updated_by
            ) VALUES (
                :fileId, :storageObjectId, :versionNo, 1,
                'OBJECT_STORED', 'COMPLETED', :checksum, :contentType, :sizeBytes,
                CURRENT_TIMESTAMP, :operatorId, :operatorId
            )
            """, new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("storageObjectId", storageObjectId)
            .addValue("versionNo", versionNo)
            .addValue("checksum", checksum)
            .addValue("contentType", blankToNull(contentType))
            .addValue("sizeBytes", sizeBytes)
            .addValue("operatorId", operatorId), keyHolder);
        return keyHolder.getKey().longValue();
    }

    public void lockCopyActor(Long userId) {
        List<Long> rows = jdbcTemplate.query("""
            SELECT id
            FROM core_users
            WHERE id = :userId
              AND deleted = 0
            FOR UPDATE
            """, new MapSqlParameterSource("userId", userId), (rs, rowNum) -> rs.getLong("id"));
        if (rows.size() != 1) {
            throw new IllegalStateException("Copy actor is not active");
        }
    }

    public Optional<FileCopyOrigin> findCopyOrigin(
        Long projectId,
        Long userId,
        String idempotencyKey
    ) {
        List<FileCopyOrigin> rows = jdbcTemplate.query("""
            SELECT origin.id, origin.project_id, origin.source_file_id,
                   origin.source_revision_id, origin.source_object_version_id,
                   origin.target_file_id, origin.target_revision_id,
                   origin.target_object_version_id, origin.idempotency_key,
                   origin.created_by
            FROM data_file_copy_origins origin
            WHERE origin.project_id = :projectId
              AND origin.created_by = :userId
              AND origin.idempotency_key = :idempotencyKey
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("idempotencyKey", idempotencyKey), (rs, rowNum) -> new FileCopyOrigin(
                rs.getLong("id"),
                rs.getLong("project_id"),
                rs.getLong("source_file_id"),
                rs.getObject("source_revision_id", Long.class),
                rs.getLong("source_object_version_id"),
                rs.getLong("target_file_id"),
                rs.getLong("target_revision_id"),
                rs.getLong("target_object_version_id"),
                rs.getString("idempotency_key"),
                rs.getLong("created_by")
            ));
        return rows.stream().findFirst();
    }

    public Long insertCopyOrigin(
        Long projectId,
        Long sourceFileId,
        Long sourceRevisionId,
        Long sourceObjectVersionId,
        Long targetFileId,
        Long targetRevisionId,
        Long targetObjectVersionId,
        String idempotencyKey,
        Long userId
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_copy_origins (
                project_id, source_file_id, source_revision_id, source_object_version_id,
                target_file_id, target_revision_id, target_object_version_id,
                idempotency_key, created_by
            ) VALUES (
                :projectId, :sourceFileId, :sourceRevisionId, :sourceObjectVersionId,
                :targetFileId, :targetRevisionId, :targetObjectVersionId,
                :idempotencyKey, :userId
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("sourceFileId", sourceFileId)
            .addValue("sourceRevisionId", sourceRevisionId)
            .addValue("sourceObjectVersionId", sourceObjectVersionId)
            .addValue("targetFileId", targetFileId)
            .addValue("targetRevisionId", targetRevisionId)
            .addValue("targetObjectVersionId", targetObjectVersionId)
            .addValue("idempotencyKey", idempotencyKey)
            .addValue("userId", userId), keyHolder);
        return keyHolder.getKey().longValue();
    }

    public void updateObjectFileLogicalPosition(
        Long projectId,
        Long fileId,
        Long logicalDirectoryId,
        String originalName,
        String logicalPath,
        Long operatorId
    ) {
        int updated = jdbcTemplate.update("""
            UPDATE data_file_resources file
            SET file.original_name = :originalName,
                file.logical_directory_id = :logicalDirectoryId,
                file.logical_path = :logicalPath,
                file.process_status = 'PROCESSED',
                file.review_status = 'APPROVED',
                file.confidence_level = 'HIGH',
                file.row_version = file.row_version + 1,
                file.updated_by = :operatorId
            WHERE file.project_id = :projectId
              AND file.id = :fileId
              AND file.deleted = 0
              AND EXISTS (
                  SELECT 1
                  FROM data_file_object_versions version
                  JOIN data_storage_objects object ON object.id = version.storage_object_id
                  WHERE version.file_id = file.id
                    AND version.active = 1
                    AND version.storage_state = 'OBJECT_STORED'
                    AND version.deleted = 0
                    AND object.storage_state = 'OBJECT_STORED'
                    AND object.deleted = 0
              )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("logicalDirectoryId", logicalDirectoryId)
            .addValue("originalName", originalName)
            .addValue("logicalPath", logicalPath)
            .addValue("operatorId", operatorId));
        if (updated != 1) {
            throw new IllegalStateException("Object-primary file update lost its active object version");
        }
    }

    public void markObjectFileQuarantined(
        Long projectId,
        Long fileId,
        Long quarantineRecordId,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            UPDATE data_file_resources file
            SET file.process_status = 'QUARANTINED',
                file.logical_quarantine_record_id = :quarantineRecordId,
                file.delete_token = file.id,
                file.row_version = file.row_version + 1,
                file.lifecycle_epoch = file.lifecycle_epoch + 1,
                file.updated_by = :operatorId
            WHERE file.project_id = :projectId
              AND file.id = :fileId
              AND file.deleted = 0
              AND EXISTS (
                  SELECT 1
                  FROM data_file_object_versions version
                  WHERE version.file_id = file.id
                    AND version.active = 1
                    AND version.storage_state = 'OBJECT_STORED'
                    AND version.deleted = 0
              )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("quarantineRecordId", quarantineRecordId)
            .addValue("operatorId", operatorId));
    }

    public void restoreObjectFile(
        Long projectId,
        Long fileId,
        Long quarantineRecordId,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            UPDATE data_file_resources file
            SET file.process_status = 'PROCESSED',
                file.review_status = 'APPROVED',
                file.logical_quarantine_record_id = NULL,
                file.delete_token = 0,
                file.row_version = file.row_version + 1,
                file.lifecycle_epoch = file.lifecycle_epoch + 1,
                file.updated_by = :operatorId
            WHERE file.project_id = :projectId
              AND file.id = :fileId
              AND file.logical_quarantine_record_id = :quarantineRecordId
              AND file.deleted = 0
              AND EXISTS (
                  SELECT 1
                  FROM data_file_object_versions version
                  WHERE version.file_id = file.id
                    AND version.active = 1
                    AND version.storage_state = 'OBJECT_STORED'
                    AND version.deleted = 0
              )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("quarantineRecordId", quarantineRecordId)
            .addValue("operatorId", operatorId));
    }

    public void updateFilePathAndName(
        Long projectId,
        Long fileId,
        String originalName,
        String storageUri,
        String logicalPath,
        Long sizeBytes,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            UPDATE data_file_resources
            SET original_name = :originalName,
                storage_uri = :storageUri,
                logical_path = :logicalPath,
                source_path_digest = SHA2(:storageUri, 256),
                size_bytes = :sizeBytes,
                process_status = 'PROCESSED',
                review_status = 'APPROVED',
                confidence_level = 'HIGH',
                last_verified_at = CURRENT_TIMESTAMP,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND id = :fileId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("originalName", originalName)
            .addValue("storageUri", storageUri)
            .addValue("logicalPath", logicalPath)
            .addValue("sizeBytes", sizeBytes)
            .addValue("operatorId", operatorId));
    }

    public void updateFilePrefix(
        Long projectId,
        String sourceStoragePrefix,
        String targetStoragePrefix,
        String sourceLogicalPrefix,
        String targetLogicalPrefix,
        String processStatus,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            UPDATE data_file_resources
            SET storage_uri = CASE
                    WHEN storage_uri = :sourceStorage THEN :targetStorage
                    ELSE CONCAT(:targetStorage, SUBSTRING(storage_uri, CHAR_LENGTH(:sourceStorage) + 1))
                END,
                logical_path = CASE
                    WHEN logical_path = :sourceLogical THEN :targetLogical
                    ELSE CONCAT(:targetLogical, SUBSTRING(logical_path, CHAR_LENGTH(:sourceLogical) + 1))
                END,
                source_path_digest = SHA2(CASE
                    WHEN storage_uri = :sourceStorage THEN :targetStorage
                    ELSE CONCAT(:targetStorage, SUBSTRING(storage_uri, CHAR_LENGTH(:sourceStorage) + 1))
                END, 256),
                process_status = :processStatus,
                review_status = CASE WHEN :processStatus = 'PROCESSED' THEN 'APPROVED' ELSE review_status END,
                confidence_level = 'HIGH',
                last_verified_at = CURRENT_TIMESTAMP,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND deleted = 0
              AND (logical_path = :sourceLogical OR logical_path LIKE :sourceLogicalLike)
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("sourceStorage", sourceStoragePrefix)
            .addValue("targetStorage", targetStoragePrefix)
            .addValue("sourceLogical", sourceLogicalPrefix)
            .addValue("targetLogical", targetLogicalPrefix)
            .addValue("sourceLogicalLike", sourceLogicalPrefix + "/%")
            .addValue("processStatus", processStatus)
            .addValue("operatorId", operatorId));
    }

    public void markFileQuarantined(
        Long projectId,
        Long fileId,
        String quarantineStorageUri,
        String quarantineLogicalPath,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            UPDATE data_file_resources
            SET storage_uri = :storageUri,
                logical_path = :logicalPath,
                source_path_digest = SHA2(:storageUri, 256),
                process_status = 'QUARANTINED',
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND id = :fileId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("storageUri", quarantineStorageUri)
            .addValue("logicalPath", quarantineLogicalPath)
            .addValue("operatorId", operatorId));
    }

    public void restoreFile(
        Long projectId,
        Long fileId,
        String storageUri,
        String logicalPath,
        Long sizeBytes,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            UPDATE data_file_resources
            SET storage_uri = :storageUri,
                logical_path = :logicalPath,
                source_path_digest = SHA2(:storageUri, 256),
                size_bytes = :sizeBytes,
                process_status = 'PROCESSED',
                review_status = 'APPROVED',
                confidence_level = 'HIGH',
                last_verified_at = CURRENT_TIMESTAMP,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND id = :fileId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("storageUri", storageUri)
            .addValue("logicalPath", logicalPath)
            .addValue("sizeBytes", sizeBytes)
            .addValue("operatorId", operatorId));
    }

    public void markBindingsFileQuarantined(Long projectId, Long fileId, Long operatorId) {
        jdbcTemplate.update("""
            UPDATE work_delivery_bindings
            SET binding_status = 'FILE_QUARANTINED',
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND file_resource_id = :fileId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("operatorId", operatorId));
    }

    public void restoreBindingsForFile(Long projectId, Long fileId, Long operatorId) {
        jdbcTemplate.update("""
            UPDATE work_delivery_bindings
            SET binding_status = 'BOUND',
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND file_resource_id = :fileId
              AND binding_status = 'FILE_QUARANTINED'
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("operatorId", operatorId));
    }

    public Long insertQuarantineRecord(
        Long projectId,
        String targetType,
        Long fileId,
        Long directoryId,
        String originalRelativePath,
        String quarantineRelativePath,
        String displayName,
        String reason,
        Instant quarantineUntil,
        Long operatorId
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_nas_quarantine_records (
                project_id, target_type, file_id, directory_id,
                original_relative_path, quarantine_relative_path, display_name,
                status, reason, quarantine_until, created_by
            ) VALUES (
                :projectId, :targetType, :fileId, :directoryId,
                :originalPath, :quarantinePath, :displayName,
                'QUARANTINED', :reason, :quarantineUntil, :operatorId
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("targetType", targetType)
            .addValue("fileId", fileId)
            .addValue("directoryId", directoryId)
            .addValue("originalPath", originalRelativePath)
            .addValue("quarantinePath", quarantineRelativePath)
            .addValue("displayName", displayName)
            .addValue("reason", blankToNull(reason))
            .addValue("quarantineUntil", Timestamp.from(quarantineUntil))
            .addValue("operatorId", operatorId), keyHolder);
        return keyHolder.getKey().longValue();
    }

    public Optional<QuarantineRecord> findQuarantineRecord(Long projectId, Long quarantineRecordId) {
        List<QuarantineRecord> rows = jdbcTemplate.query("""
            SELECT id, project_id, target_type, file_id, directory_id,
                   original_relative_path, quarantine_relative_path, display_name,
                   status, reason, quarantine_until, created_by, row_version
            FROM data_nas_quarantine_records
            WHERE project_id = :projectId
              AND id = :id
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("id", quarantineRecordId), ControlledNasRepository::mapQuarantineRecord);
        return rows.stream().findFirst();
    }

    public Optional<QuarantineRecord> findQuarantineRecordForUpdate(
        Long projectId,
        String opaqueDigest
    ) {
        List<QuarantineRecord> rows = jdbcTemplate.query("""
            SELECT quarantine.id, quarantine.project_id, quarantine.target_type,
                   quarantine.file_id, quarantine.directory_id,
                   quarantine.original_relative_path, quarantine.quarantine_relative_path,
                   quarantine.display_name, quarantine.status, quarantine.reason,
                   quarantine.quarantine_until, quarantine.created_by, quarantine.row_version
            FROM data_nas_quarantine_records quarantine
            JOIN data_project_storage_workspaces workspace
              ON workspace.project_id = quarantine.project_id
             AND workspace.deleted = 0
             AND workspace.delete_token = 0
            WHERE quarantine.project_id = :projectId
              AND SHA2(CONCAT(workspace.namespace_key, ':T:', quarantine.id), 256) = :digest
            LIMIT 2
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("digest", opaqueDigest), ControlledNasRepository::mapQuarantineRecord);
        return rows.size() == 1 ? Optional.of(rows.getFirst()) : Optional.empty();
    }

    public void markQuarantineRestored(Long projectId, Long quarantineRecordId, Long operatorId, String failureReason) {
        jdbcTemplate.update("""
            UPDATE data_nas_quarantine_records
            SET status = CASE WHEN :failureReason IS NULL THEN 'RESTORED' ELSE 'FAILED' END,
                restored_by = :operatorId,
                restored_at = CURRENT_TIMESTAMP,
                failure_reason = :failureReason
            WHERE project_id = :projectId
              AND id = :id
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("id", quarantineRecordId)
            .addValue("operatorId", operatorId)
            .addValue("failureReason", blankToNull(failureReason)));
    }

    public Long insertOperation(
        Long projectId,
        String operationType,
        String targetType,
        Long targetId,
        Long fileId,
        Long directoryId,
        Long quarantineRecordId,
        String sourcePathHash,
        String targetPathHash,
        String sourceDisplayPath,
        String targetDisplayPath,
        String status,
        String message,
        String failureReason,
        String traceId,
        Long operatorId
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_nas_operation_records (
                project_id, operation_type, target_type, target_id, file_id, directory_id,
                quarantine_record_id, source_path_hash, target_path_hash, source_display_path,
                target_display_path, status, message, failure_reason, trace_id, created_by
            ) VALUES (
                :projectId, :operationType, :targetType, :targetId, :fileId, :directoryId,
                :quarantineRecordId, :sourcePathHash, :targetPathHash, :sourceDisplayPath,
                :targetDisplayPath, :status, :message, :failureReason, :traceId, :operatorId
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("operationType", operationType)
            .addValue("targetType", targetType)
            .addValue("targetId", targetId)
            .addValue("fileId", fileId)
            .addValue("directoryId", directoryId)
            .addValue("quarantineRecordId", quarantineRecordId)
            .addValue("sourcePathHash", sourcePathHash)
            .addValue("targetPathHash", targetPathHash)
            .addValue("sourceDisplayPath", blankToNull(sourceDisplayPath))
            .addValue("targetDisplayPath", blankToNull(targetDisplayPath))
            .addValue("status", status)
            .addValue("message", blankToNull(message))
            .addValue("failureReason", blankToNull(failureReason))
            .addValue("traceId", traceId)
            .addValue("operatorId", operatorId), keyHolder);
        return keyHolder.getKey().longValue();
    }

    public Optional<DirectoryCreateOrigin> findDirectoryCreateOrigin(
        Long projectId,
        Long userId,
        String idempotencyKey
    ) {
        return jdbcTemplate.query("""
            SELECT directory_id, command_request_hash
            FROM data_nas_operation_records
            WHERE project_id = :projectId
              AND created_by = :userId
              AND operation_type = 'DIRECTORY_CREATE'
              AND command_idempotency_key = :idempotencyKey
              AND status = 'SUCCEEDED'
            LIMIT 2
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("idempotencyKey", idempotencyKey),
            (rs, rowNum) -> new DirectoryCreateOrigin(
                rs.getLong("directory_id"), rs.getString("command_request_hash")
            )).stream().findFirst();
    }

    public void insertDirectoryCreateOrigin(
        Long projectId,
        Long userId,
        Long directoryId,
        String idempotencyKey,
        String requestHash,
        String displayPath,
        String traceId
    ) {
        jdbcTemplate.update("""
            INSERT INTO data_nas_operation_records (
                project_id, operation_type, target_type, target_id, directory_id,
                target_display_path, status, message, trace_id, created_by,
                command_idempotency_key, command_request_hash
            ) VALUES (
                :projectId, 'DIRECTORY_CREATE', 'DIRECTORY', :directoryId, :directoryId,
                :displayPath, 'SUCCEEDED', '逻辑文件夹已创建', :traceId, :userId,
                :idempotencyKey, :requestHash
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("directoryId", directoryId)
            .addValue("displayPath", blankToNull(displayPath))
            .addValue("traceId", traceId)
            .addValue("userId", userId)
            .addValue("idempotencyKey", idempotencyKey)
            .addValue("requestHash", requestHash));
    }

    public List<NasOperationRecordResponse> listOperations(Long projectId, int limit) {
        return jdbcTemplate.query("""
            SELECT id, project_id, operation_type, target_type, target_id, file_id,
                   directory_id, quarantine_record_id, source_display_path,
                   target_display_path, status, message, failure_reason,
                   trace_id, created_at, created_by
            FROM data_nas_operation_records
            WHERE project_id = :projectId
            ORDER BY id DESC
            LIMIT :limit
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("limit", Math.max(1, Math.min(limit, 100))), ControlledNasRepository::mapOperationResponse);
    }

    public List<NasQuarantineRecordResponse> listQuarantineRecords(Long projectId, String status, int limit) {
        return listQuarantineRecords(projectId, status, limit, 0);
    }

    public List<NasQuarantineRecordResponse> listQuarantineRecords(
        Long projectId,
        String status,
        int limit,
        int offset
    ) {
        return jdbcTemplate.query("""
            SELECT id, project_id, target_type, file_id, directory_id,
                   original_relative_path, display_name, status, reason,
                   quarantine_until, created_at, created_by, restored_by,
                   restored_at, failure_reason, row_version
            FROM data_nas_quarantine_records
            WHERE project_id = :projectId
              AND (:status IS NULL OR status = :status)
            ORDER BY id DESC
            LIMIT :limit
            OFFSET :offset
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("status", blankToNull(status))
            .addValue("limit", Math.max(1, Math.min(limit, 101)))
            .addValue("offset", Math.max(0, offset)), ControlledNasRepository::mapQuarantineResponse);
    }

    private static DirectoryRecord mapDirectory(ResultSet rs, int rowNum) throws SQLException {
        Long quarantineRecordId = rs.getObject("quarantine_record_id") == null ? null : rs.getLong("quarantine_record_id");
        return new DirectoryRecord(
            rs.getLong("id"),
            rs.getLong("project_id"),
            rs.getString("relative_path"),
            rs.getString("display_name"),
            rs.getString("parent_relative_path"),
            rs.getString("status"),
            quarantineRecordId
        );
    }

    private static TrialConfigRecord mapTrialConfig(ResultSet rs, int rowNum) throws SQLException {
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        Long updatedBy = rs.getObject("updated_by") == null ? null : rs.getLong("updated_by");
        return new TrialConfigRecord(
            rs.getLong("id"),
            rs.getLong("project_id"),
            rs.getBoolean("enabled"),
            rs.getString("allowed_relative_roots_json"),
            rs.getString("allowed_role_codes_json"),
            rs.getString("allowed_user_ids_json"),
            rs.getString("trial_mode_notice"),
            updatedAt == null ? null : updatedAt.toInstant(),
            updatedBy
        );
    }

    private static FileRecord mapFile(ResultSet rs, int rowNum) throws SQLException {
        Long logicalDirectoryId = rs.getObject("logical_directory_id") == null
            ? null : rs.getLong("logical_directory_id");
        Long activeObjectVersionId = rs.getObject("active_object_version_id") == null
            ? null : rs.getLong("active_object_version_id");
        Long storageObjectId = rs.getObject("storage_object_id") == null
            ? null : rs.getLong("storage_object_id");
        Long activeObjectSizeBytes = rs.getObject("active_object_size_bytes") == null
            ? null : rs.getLong("active_object_size_bytes");
        return new FileRecord(
            rs.getLong("id"),
            rs.getString("asset_uuid"),
            rs.getLong("project_id"),
            rs.getString("original_name"),
            rs.getString("file_kind"),
            rs.getString("mime_type"),
            rs.getLong("size_bytes"),
            rs.getString("storage_uri"),
            rs.getString("storage_provider"),
            rs.getString("logical_path"),
            logicalDirectoryId,
            rs.getString("checksum"),
            rs.getString("business_tag"),
            rs.getString("discipline"),
            rs.getString("version_no"),
            rs.getString("process_status"),
            activeObjectVersionId,
            storageObjectId,
            rs.getString("active_object_checksum"),
            activeObjectSizeBytes,
            rs.getString("object_provider"),
            rs.getObject("current_revision_id", Long.class),
            rs.getLong("row_version")
        );
    }

    private static QuarantineRecord mapQuarantineRecord(ResultSet rs, int rowNum) throws SQLException {
        Long fileId = rs.getObject("file_id") == null ? null : rs.getLong("file_id");
        Long directoryId = rs.getObject("directory_id") == null ? null : rs.getLong("directory_id");
        Timestamp quarantineUntil = rs.getTimestamp("quarantine_until");
        return new QuarantineRecord(
            rs.getLong("id"),
            rs.getLong("project_id"),
            rs.getString("target_type"),
            fileId,
            directoryId,
            rs.getString("original_relative_path"),
            rs.getString("quarantine_relative_path"),
            rs.getString("display_name"),
            rs.getString("status"),
            rs.getString("reason"),
            quarantineUntil == null ? null : quarantineUntil.toInstant(),
            rs.getLong("created_by"),
            rs.getLong("row_version")
        );
    }

    private static NasOperationRecordResponse mapOperationResponse(ResultSet rs, int rowNum) throws SQLException {
        Timestamp createdAt = rs.getTimestamp("created_at");
        Long targetId = rs.getObject("target_id") == null ? null : rs.getLong("target_id");
        Long fileId = rs.getObject("file_id") == null ? null : rs.getLong("file_id");
        Long directoryId = rs.getObject("directory_id") == null ? null : rs.getLong("directory_id");
        Long quarantineRecordId = rs.getObject("quarantine_record_id") == null ? null : rs.getLong("quarantine_record_id");
        Long createdBy = rs.getObject("created_by") == null ? null : rs.getLong("created_by");
        return new NasOperationRecordResponse(
            rs.getLong("id"),
            rs.getLong("project_id"),
            rs.getString("operation_type"),
            rs.getString("target_type"),
            targetId,
            fileId,
            directoryId,
            quarantineRecordId,
            rs.getString("source_display_path"),
            rs.getString("target_display_path"),
            rs.getString("status"),
            rs.getString("message"),
            rs.getString("failure_reason"),
            rs.getString("trace_id"),
            createdAt == null ? null : createdAt.toInstant(),
            createdBy
        );
    }

    private static NasQuarantineRecordResponse mapQuarantineResponse(ResultSet rs, int rowNum) throws SQLException {
        Timestamp quarantineUntil = rs.getTimestamp("quarantine_until");
        Timestamp createdAt = rs.getTimestamp("created_at");
        Timestamp restoredAt = rs.getTimestamp("restored_at");
        Long fileId = rs.getObject("file_id") == null ? null : rs.getLong("file_id");
        Long directoryId = rs.getObject("directory_id") == null ? null : rs.getLong("directory_id");
        Long createdBy = rs.getObject("created_by") == null ? null : rs.getLong("created_by");
        Long restoredBy = rs.getObject("restored_by") == null ? null : rs.getLong("restored_by");
        return new NasQuarantineRecordResponse(
            rs.getLong("id"),
            rs.getLong("project_id"),
            rs.getString("target_type"),
            fileId,
            directoryId,
            rs.getString("original_relative_path"),
            rs.getString("display_name"),
            rs.getString("status"),
            rs.getString("reason"),
            quarantineUntil == null ? null : quarantineUntil.toInstant(),
            createdAt == null ? null : createdAt.toInstant(),
            createdBy,
            restoredBy,
            restoredAt == null ? null : restoredAt.toInstant(),
            rs.getString("failure_reason"),
            rs.getLong("row_version")
        );
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public record DirectoryRecord(
        Long id,
        Long projectId,
        String relativePath,
        String displayName,
        String parentRelativePath,
        String status,
        Long quarantineRecordId
    ) {
    }

    public record TrialConfigRecord(
        Long id,
        Long projectId,
        boolean enabled,
        String allowedRelativeRootsJson,
        String allowedRoleCodesJson,
        String allowedUserIdsJson,
        String trialModeNotice,
        Instant updatedAt,
        Long updatedBy
    ) {
    }

    public record FileRecord(
        Long id,
        String assetUuid,
        Long projectId,
        String originalName,
        String fileKind,
        String mimeType,
        Long sizeBytes,
        String storageUri,
        String storageProvider,
        String logicalPath,
        Long logicalDirectoryId,
        String checksum,
        String businessTag,
        String discipline,
        String versionNo,
        String processStatus,
        Long activeObjectVersionId,
        Long storageObjectId,
        String activeObjectChecksum,
        Long activeObjectSizeBytes,
        String objectProvider,
        Long currentRevisionId,
        long rowVersion
    ) {
        public FileRecord(
            Long id,
            String assetUuid,
            Long projectId,
            String originalName,
            String fileKind,
            String mimeType,
            Long sizeBytes,
            String storageUri,
            String storageProvider,
            String logicalPath,
            Long logicalDirectoryId,
            String checksum,
            String businessTag,
            String discipline,
            String versionNo,
            String processStatus,
            Long activeObjectVersionId,
            Long storageObjectId,
            String activeObjectChecksum,
            Long activeObjectSizeBytes,
            String objectProvider,
            Long currentRevisionId
        ) {
            this(
                id, assetUuid, projectId, originalName, fileKind, mimeType, sizeBytes,
                storageUri, storageProvider, logicalPath, logicalDirectoryId, checksum,
                businessTag, discipline, versionNo, processStatus, activeObjectVersionId,
                storageObjectId, activeObjectChecksum, activeObjectSizeBytes, objectProvider,
                currentRevisionId, 0L
            );
        }

        public boolean objectStored() {
            return activeObjectVersionId != null && storageObjectId != null;
        }
    }

    public record FileCopyOrigin(
        Long id,
        Long projectId,
        Long sourceFileId,
        Long sourceRevisionId,
        Long sourceObjectVersionId,
        Long targetFileId,
        Long targetRevisionId,
        Long targetObjectVersionId,
        String idempotencyKey,
        Long createdBy
    ) {
    }

    public record DirectoryCreateOrigin(Long directoryId, String requestHash) {
    }

    public record QuarantineRecord(
        Long id,
        Long projectId,
        String targetType,
        Long fileId,
        Long directoryId,
        String originalRelativePath,
        String quarantineRelativePath,
        String displayName,
        String status,
        String reason,
        Instant quarantineUntil,
        Long createdBy,
        long rowVersion
    ) {
        public QuarantineRecord(
            Long id,
            Long projectId,
            String targetType,
            Long fileId,
            Long directoryId,
            String originalRelativePath,
            String quarantineRelativePath,
            String displayName,
            String status,
            String reason,
            Instant quarantineUntil,
            Long createdBy
        ) {
            this(
                id, projectId, targetType, fileId, directoryId, originalRelativePath,
                quarantineRelativePath, displayName, status, reason, quarantineUntil,
                createdBy, 0L
            );
        }
    }
}
