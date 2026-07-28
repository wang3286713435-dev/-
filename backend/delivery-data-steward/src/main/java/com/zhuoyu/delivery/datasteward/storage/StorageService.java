package com.zhuoyu.delivery.datasteward.storage;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileStorageStatusResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageProviderHealthResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageProviderReadinessResponse;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import io.minio.BucketExistsArgs;
import io.minio.CopyObjectArgs;
import io.minio.CopySource;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.errors.ErrorResponseException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import okhttp3.OkHttpClient;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class StorageService implements ObjectificationReadPort {

    private static final String MOBILE_UPLOAD_ARTIFACT_DIGEST_DOMAIN =
        "zhuoyu:mobile-upload-artifact:v1\u0000";
    private static final long MOBILE_UPLOAD_MAX_BYTES = 100L * 1024 * 1024;
    private static final Set<String> MOBILE_UPLOAD_CONTENT_TYPES = Set.of(
        "image/jpeg",
        "image/png",
        "image/heic",
        "image/heif",
        "application/pdf"
    );

    private final StorageProperties storageProperties;
    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final StorageMultipartUploadPolicy multipartUploadPolicy = new StorageMultipartUploadPolicy();

    public StorageService(StorageProperties storageProperties, NamedParameterJdbcTemplate jdbcTemplate) {
        this.storageProperties = storageProperties;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public ObjectifiedSource describe(
        long projectId,
        long fileId,
        long sourceObjectVersionId,
        String expectedChecksum
    ) {
        VerifiedPinnedObject verified = verifyPinnedObject(
            projectId, fileId, sourceObjectVersionId, expectedChecksum);
        PinnedObjectVersion pinned = verified.pinned();
        return new ObjectifiedSource(
            pinned.projectId(),
            pinned.fileId(),
            pinned.objectVersionId(),
            pinned.checksum(),
            pinned.sizeBytes(),
            verified.contentType(),
            sourceFormat(pinned.originalName()),
            pinned.lastVerifiedAt()
        );
    }

    @Override
    public ObjectRange openRange(
        long projectId,
        long fileId,
        long sourceObjectVersionId,
        String expectedChecksum,
        long offset,
        long length
    ) {
        VerifiedPinnedObject verified = verifyPinnedObject(
            projectId, fileId, sourceObjectVersionId, expectedChecksum);
        validateObjectRange(offset, length, verified.pinned().sizeBytes());
        try {
            InputStream stream = verified.client().getObject(GetObjectArgs.builder()
                .bucket(verified.pinned().bucket())
                .object(verified.pinned().objectKey())
                .offset(offset)
                .length(length)
                .build());
            return new ObjectRange(
                stream,
                verified.pinned().sizeBytes(),
                offset,
                length,
                verified.contentType(),
                verified.pinned().checksum()
            );
        } catch (Exception exception) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_RANGE_UNAVAILABLE",
                "对象化源文件分段读取失败。",
                HttpStatus.PRECONDITION_FAILED);
        }
    }

    public ReadDecision ensureReadable(FileAssetResponse file) {
        StoredObjectStatus objectStatus = activeObjectStatus(file.fileId());
        if (objectStatus == null) {
            throw fileNotObjectified();
        }
        if (!"OBJECT_STORED".equalsIgnoreCase(objectStatus.storageState())) {
            throw objectBodyUnavailable();
        }
        StorageReference activeObjectReference = activeObjectReference(file.fileId());
        if (activeObjectReference == null) {
            markObjectRepairRequired(objectStatus.objectVersionId());
            throw objectBodyUnavailable();
        }
        return ensureObjectReadable(
            activeObjectReference,
            objectStatus.objectVersionId(),
            objectStatus.checksum()
        );
    }

    public StoredResource openReadable(FileAssetResponse file) {
        StoredObjectStatus objectStatus = activeObjectStatus(file.fileId());
        if (objectStatus == null) {
            throw fileNotObjectified();
        }
        if (!"OBJECT_STORED".equalsIgnoreCase(objectStatus.storageState())) {
            throw objectBodyUnavailable();
        }
        StorageReference activeObjectReference = activeObjectReference(file.fileId());
        if (activeObjectReference == null) {
            markObjectRepairRequired(objectStatus.objectVersionId());
            throw objectBodyUnavailable();
        }
        return openObjectReadable(
            activeObjectReference, file, objectStatus.objectVersionId());
    }

    public LegacyNasDownloadSnapshot prepareLegacyNasDownload(
        Long projectId,
        Long fileId
    ) {
        NasSourceSnapshot binding = findPinnedLegacyNasSource(projectId, fileId)
            .orElseThrow(StorageService::legacyNasDownloadNotAllowed);
        Path path = resolveNasPath(new StorageReference("NAS", null, null, binding.sourceLocator()));
        SourceFileSnapshot actual = sourceFileSnapshot(path);
        if (binding.sizeBytes() != actual.sizeBytes()
            || binding.sourceMtimeMillis() != actual.sourceMtimeMillis()) {
            throw legacyNasSourceSnapshotChanged();
        }
        return new LegacyNasDownloadSnapshot(
            binding.id(),
            binding.rowVersion(),
            binding.sizeBytes(),
            binding.sourceMtimeMillis(),
            new ReadDecision(
                "NAS_ONLY",
                "LEGACY_NAS_READONLY",
                false,
                "legacy_nas_only_download",
                "SOURCE_READABLE",
                false,
                "文件尚未对象化，本次仅通过固定来源快照受控下载。",
                null,
                null
            )
        );
    }

    public StoredResource openPinnedLegacyNas(
        Long projectId,
        Long fileId,
        Long sourceBindingId,
        Long sourceBindingRowVersion,
        Long expectedSizeBytes,
        Long expectedSourceMtimeMillis,
        String fileName
    ) {
        if (projectId == null || fileId == null || sourceBindingId == null
            || sourceBindingRowVersion == null || expectedSizeBytes == null
            || expectedSourceMtimeMillis == null) {
            throw legacyNasDownloadNotAllowed();
        }
        NasSourceSnapshot binding = findPinnedLegacyNasSource(
            projectId,
            fileId,
            sourceBindingId,
            sourceBindingRowVersion,
            expectedSizeBytes,
            expectedSourceMtimeMillis
        ).orElseThrow(StorageService::legacyNasSourceSnapshotChanged);
        Path path = resolveNasPath(new StorageReference("NAS", null, null, binding.sourceLocator()));
        SourceFileSnapshot actual = sourceFileSnapshot(path);
        if (actual.sizeBytes() != expectedSizeBytes
            || actual.sourceMtimeMillis() != expectedSourceMtimeMillis) {
            throw legacyNasSourceSnapshotChanged();
        }
        try {
            return new StoredResource(
                new InputStreamResource(Files.newInputStream(path)),
                detectLegacyNasContentType(path, fileName),
                actual.sizeBytes(),
                "NAS",
                "NAS_ONLY",
                "LEGACY_NAS_READONLY",
                false,
                "legacy_nas_only_download",
                "SOURCE_READABLE",
                false,
                "文件通过固定 NAS 来源快照受控读取。"
            );
        } catch (IOException exception) {
            throw legacyNasSourceSnapshotChanged();
        }
    }

    public StoredResource openStoredObject(Long storageObjectId, String fallbackContentType) {
        StorageReference reference = jdbcTemplate.query("""
            SELECT provider, bucket, object_key
            FROM data_storage_objects
            WHERE id = :storageObjectId
              AND deleted = 0
              AND storage_state = 'OBJECT_STORED'
            """, new MapSqlParameterSource("storageObjectId", storageObjectId), (rs, rowNum) ->
            new StorageReference(rs.getString("provider"), rs.getString("bucket"),
                rs.getString("object_key"), null)).stream().findFirst()
            .orElseThrow(() -> new BusinessException("ASSET_OBJECT_NOT_READABLE",
                "预览产物不存在或不可读取。", HttpStatus.PRECONDITION_FAILED));
        ObjectStorageProvider provider = providerFor(reference.provider());
        try {
            StatObjectResponse stat = provider.client().statObject(StatObjectArgs.builder()
                .bucket(reference.bucket()).object(reference.objectKey()).build());
            verifyMinimalRange(
                provider.client(), reference.bucket(), reference.objectKey(), stat.size());
            String contentType = hasText(stat.contentType()) ? stat.contentType()
                : hasText(fallbackContentType) ? fallbackContentType : "application/octet-stream";
            return new StoredResource(
                new InputStreamResource(provider.client().getObject(GetObjectArgs.builder()
                    .bucket(reference.bucket()).object(reference.objectKey()).build())),
                contentType, stat.size(), reference.provider(), "OBJECT_STORED", "OBJECT_STORAGE",
                false, "fallback_disabled", "OBJECT_READABLE", true,
                "预览产物已通过受控对象存储入口读取。");
        } catch (Exception exception) {
            throw new BusinessException("ASSET_OBJECT_NOT_READABLE",
                "预览产物不存在或不可读取。", HttpStatus.PRECONDITION_FAILED);
        }
    }

    public StoredRangeResource openStoredObjectRange(
        Long storageObjectId,
        String fallbackContentType,
        Long expectedTotalLength,
        Long requestedOffset,
        Long requestedLength
    ) {
        StorageReference reference = jdbcTemplate.query("""
            SELECT provider, bucket, object_key
            FROM data_storage_objects
            WHERE id = :storageObjectId
              AND deleted = 0
              AND storage_state = 'OBJECT_STORED'
            """, new MapSqlParameterSource("storageObjectId", storageObjectId), (rs, rowNum) ->
            new StorageReference(rs.getString("provider"), rs.getString("bucket"),
                rs.getString("object_key"), null)).stream().findFirst()
            .orElseThrow(() -> new BusinessException("ASSET_OBJECT_NOT_READABLE",
                "预览产物不存在或不可读取。", HttpStatus.PRECONDITION_FAILED));
        ObjectStorageProvider provider = providerFor(reference.provider());
        try {
            StatObjectResponse stat = provider.client().statObject(StatObjectArgs.builder()
                .bucket(reference.bucket()).object(reference.objectKey()).build());
            requireExpectedTotalLength(expectedTotalLength, stat.size());
            long offset = requestedOffset == null ? 0L : requestedOffset;
            long length = requestedLength == null ? stat.size() : requestedLength;
            if (offset < 0 || length <= 0 || offset >= stat.size() || length > stat.size() - offset) {
                throw new BusinessException("ASSET_OBJECT_RANGE_NOT_SATISFIABLE",
                    "预览产物分段范围无效。", HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE);
            }
            verifyMinimalRange(provider.client(), reference.bucket(), reference.objectKey(), stat.size());
            String contentType = hasText(stat.contentType()) ? stat.contentType()
                : hasText(fallbackContentType) ? fallbackContentType : "application/octet-stream";
            return new StoredRangeResource(
                new InputStreamResource(provider.client().getObject(GetObjectArgs.builder()
                    .bucket(reference.bucket()).object(reference.objectKey())
                    .offset(offset).length(length).build())),
                contentType, stat.size(), offset, length
            );
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BusinessException("ASSET_OBJECT_NOT_READABLE",
                "预览产物不存在或不可读取。", HttpStatus.PRECONDITION_FAILED);
        }
    }

    static void requireExpectedTotalLength(Long expectedTotalLength, long actualTotalLength) {
        if (actualTotalLength <= 0
            || expectedTotalLength == null
            || expectedTotalLength <= 0
            || expectedTotalLength != actualTotalLength) {
            throw new BusinessException("ASSET_OBJECT_NOT_READABLE",
                "预览产物不存在或不可读取。", HttpStatus.PRECONDITION_FAILED);
        }
    }

    public StoredResource openExactObjectVersion(
        Long fileId,
        Long objectVersionId,
        String expectedChecksum,
        String fallbackContentType
    ) {
        String normalizedExpectedChecksum = normalizedChecksum(expectedChecksum);
        if (fileId == null || objectVersionId == null || normalizedExpectedChecksum == null) {
            throw new BusinessException("STORAGE_OBJECT_VERSION_TARGET_REQUIRED",
                "对象版本读取目标不完整", HttpStatus.BAD_REQUEST);
        }
        List<ExactObjectVersion> rows = jdbcTemplate.query("""
            SELECT ov.id, ov.file_id, ov.storage_object_id,
                   COALESCE(ov.checksum, so.checksum) AS checksum,
                   COALESCE(ov.content_type, so.content_type) AS content_type,
                   COALESCE(ov.size_bytes, so.size_bytes) AS size_bytes,
                   ov.storage_state, ov.deleted AS version_deleted, so.deleted AS object_deleted
            FROM data_file_object_versions ov
            JOIN data_storage_objects so ON so.id = ov.storage_object_id
            WHERE ov.file_id = :fileId AND ov.id = :objectVersionId
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("objectVersionId", objectVersionId), (rs, rowNum) -> new ExactObjectVersion(
            rs.getLong("id"),
            rs.getLong("storage_object_id"),
            rs.getString("checksum"),
            rs.getString("content_type"),
            rs.getObject("size_bytes", Long.class),
            rs.getString("storage_state"),
            rs.getBoolean("version_deleted"),
            rs.getBoolean("object_deleted")
        ));
        ExactObjectVersion version = rows.stream().findFirst()
            .orElseThrow(() -> new BusinessException("STORAGE_OBJECT_VERSION_NOT_FOUND",
                "固定对象版本不存在", HttpStatus.NOT_FOUND));
        if ("OBJECT_REPAIR_REQUIRED".equalsIgnoreCase(version.storageState())) {
            throw objectBodyUnavailable();
        }
        if (version.versionDeleted() || version.objectDeleted()
            || !"OBJECT_STORED".equalsIgnoreCase(version.storageState())) {
            throw new BusinessException("STORAGE_OBJECT_VERSION_NOT_READABLE",
                "固定对象版本当前不可读取", HttpStatus.CONFLICT);
        }
        if (!normalizedExpectedChecksum.equals(normalizedChecksum(version.checksum()))) {
            throw new BusinessException("STORAGE_OBJECT_VERSION_CHECKSUM_MISMATCH",
                "固定对象版本校验失败", HttpStatus.CONFLICT);
        }
        try {
            return openStoredObject(version.storageObjectId(),
                hasText(version.contentType()) ? version.contentType() : fallbackContentType);
        } catch (BusinessException exception) {
            markObjectRepairRequired(version.objectVersionId());
            throw objectBodyUnavailable();
        }
    }

    private StoredResource openObjectReadable(
        StorageReference reference,
        FileAssetResponse file,
        Long objectVersionId
    ) {
        ObjectStorageProvider provider = providerFor(reference.provider());
        try {
            StatObjectResponse stat = provider.client().statObject(StatObjectArgs.builder()
                .bucket(reference.bucket())
                .object(reference.objectKey())
                .build());
            verifyMinimalRange(
                provider.client(), reference.bucket(), reference.objectKey(), stat.size());
            return new StoredResource(
                new InputStreamResource(provider.client().getObject(GetObjectArgs.builder()
                    .bucket(reference.bucket())
                    .object(reference.objectKey())
                    .build())),
                contentTypeFrom(stat.contentType(), file),
                stat.size(),
                reference.provider(),
                "OBJECT_STORED",
                "OBJECT_STORAGE",
                false,
                "fallback_disabled",
                "OBJECT_READABLE",
                true,
                "文件已从对象存储读取；未暴露底层对象定位信息或原始路径。"
            );
        } catch (Exception exception) {
            markObjectRepairRequired(objectVersionId);
            throw objectBodyUnavailable();
        }
    }

    private ReadDecision ensureObjectReadable(
        StorageReference reference,
        Long objectVersionId,
        String objectChecksum
    ) {
        ObjectStorageProvider provider = providerFor(reference.provider());
        try {
            StatObjectResponse stat = provider.client().statObject(StatObjectArgs.builder()
                .bucket(reference.bucket())
                .object(reference.objectKey())
                .build());
            verifyMinimalRange(
                provider.client(), reference.bucket(), reference.objectKey(), stat.size());
            return new ReadDecision(
                "OBJECT_STORED",
                "OBJECT_STORAGE",
                false,
                "fallback_disabled",
                "OBJECT_READABLE",
                true,
                "文件已准备从对象存储读取；不会返回底层对象定位信息或原始路径。",
                objectVersionId,
                objectChecksum
            );
        } catch (Exception exception) {
            markObjectRepairRequired(objectVersionId);
            throw objectBodyUnavailable();
        }
    }

    private void assertMigrationReadable(MigrationStatus migrationStatus) {
        if (migrationStatus == null) {
            return;
        }
        String status = safeMigrationStatus(migrationStatus.migrationStatus(), "PENDING");
        if ("FAILED".equals(status) || "PARTIAL_FAILED".equals(status)) {
            throw new BusinessException("ASSET_OBJECT_MIGRATION_FAILED",
                "对象化迁移失败，不能伪装为对象存储读取；请先处理迁移失败记录。", HttpStatus.PRECONDITION_FAILED);
        }
        if (List.of("PENDING", "RUNNING", "QUEUED").contains(status)) {
            throw new BusinessException("ASSET_OBJECT_MIGRATION_PENDING",
                "对象化迁移尚未完成，请等待任务完成后再访问。", HttpStatus.PRECONDITION_FAILED);
        }
    }

    public ObjectMirrorResult mirrorNasFileToObject(FileAssetResponse file, String targetProvider) {
        String providerCode = normalizeTargetProvider(targetProvider);
        ObjectStorageProvider provider = providerFor(providerCode);
        String bucket = defaultBucket(providerCode);
        NasSourceSnapshot binding = requireObjectificationSourceSnapshot(file.fileId());
        StorageReference sourceReference = new StorageReference(
            "NAS", null, null, binding.sourceLocator());
        Path sourcePath = resolveNasPath(sourceReference);
        SourceFileSnapshot before = sourceFileSnapshot(sourcePath);
        assertSourceSnapshotMatches(binding, before);
        String checksum = sha256File(sourcePath);
        assertSourceSnapshotUnchanged(sourcePath, before);
        Long sizeBytes = before.sizeBytes();
        String contentType = detectNasContentType(sourcePath, file);
        ReusableProjectObject reusable = reusableProjectObject(
            file.projectId(), file.fileId(), provider, checksum, sizeBytes);
        if (reusable != null) {
            assertSourceSnapshotUnchanged(sourcePath, before);
            return new ObjectMirrorResult(
                providerCode,
                reusable.bucket(),
                reusable.objectKey(),
                reusable.etag(),
                checksum,
                hasText(reusable.contentType()) ? reusable.contentType() : contentType,
                sizeBytes,
                "NAS",
                sha256Text(sourceReference.rawReference()),
                binding.sourcePathDigest(),
                Instant.now(),
                binding.id(),
                binding.sourceMtimeMillis(),
                binding.rowVersion(),
                reusable.storageObjectId()
            );
        }
        String objectKey = stableObjectKey(file, checksum);
        boolean uploaded = false;
        try {
            ensureBucket(provider.client(), bucket);
            ObjectProbeResult existing = probeObject(
                providerCode, bucket, objectKey, sizeBytes);
            if (existing.verified()) {
                String existingChecksum = sha256Object(
                    provider.client(), bucket, objectKey);
                assertSourceSnapshotUnchanged(sourcePath, before);
                if (checksum.equalsIgnoreCase(existingChecksum)) {
                    return new ObjectMirrorResult(
                        providerCode,
                        bucket,
                        objectKey,
                        existing.etag(),
                        checksum,
                        contentType,
                        sizeBytes,
                        "NAS",
                        sha256Text(sourceReference.rawReference()),
                        binding.sourcePathDigest(),
                        Instant.now(),
                        binding.id(),
                        binding.sourceMtimeMillis(),
                        binding.rowVersion(),
                        null
                    );
                }
            }
            try (InputStream inputStream = Files.newInputStream(sourcePath)) {
                multipartUploadPolicy.upload(
                    provider.client(), bucket, objectKey, contentType, inputStream, sizeBytes);
            }
            uploaded = true;
            assertSourceSnapshotUnchanged(sourcePath, before);
            StatObjectResponse stat = provider.client().statObject(StatObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .build());
            if (stat.size() != sizeBytes) {
                throw new BusinessException("STORAGE_MIGRATION_VERIFY_FAILED",
                    "对象存储校验失败：文件大小不一致", HttpStatus.PRECONDITION_FAILED);
            }
            String objectChecksum = sha256Object(provider.client(), bucket, objectKey);
            if (!checksum.equalsIgnoreCase(objectChecksum)) {
                throw new BusinessException("STORAGE_MIGRATION_CHECKSUM_FAILED",
                    "对象存储校验失败：内容校验值不一致", HttpStatus.PRECONDITION_FAILED);
            }
            verifyMinimalRange(provider.client(), bucket, objectKey, stat.size());
            assertSourceSnapshotUnchanged(sourcePath, before);
            Instant verifiedAt = Instant.now();
            return new ObjectMirrorResult(
                providerCode,
                bucket,
                objectKey,
                stat.etag(),
                checksum,
                contentType,
                sizeBytes,
                "NAS",
                sha256Text(sourceReference.rawReference()),
                binding.sourcePathDigest(),
                verifiedAt,
                binding.id(),
                binding.sourceMtimeMillis(),
                binding.rowVersion(),
                null
            );
        } catch (BusinessException exception) {
            if (uploaded) {
                removeObjectQuietly(provider.client(), bucket, objectKey);
            }
            throw exception;
        } catch (Exception exception) {
            if (uploaded) {
                removeObjectQuietly(provider.client(), bucket, objectKey);
            }
            throw new BusinessException("STORAGE_MIGRATION_UPLOAD_FAILED",
                "对象存储镜像上传失败", HttpStatus.PRECONDITION_FAILED);
        }
    }

    public boolean sourceRequiresObjectification(Long fileId) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_file_source_bindings binding
            JOIN data_asset_project_path_mappings mapping
              ON mapping.id = binding.mapping_id
             AND mapping.project_id = binding.project_id
             AND mapping.deleted = 0
             AND mapping.enabled = 1
            WHERE binding.file_id = :fileId
              AND binding.deleted = 0
              AND binding.source_state = 'SOURCE_ACTIVE'
              AND binding.authority_mode = 'NAS_SOURCE'
              AND binding.stable_observation_count >= 2
              AND (
                  binding.content_state IN ('NEW_CONTENT_READY', 'CONTENT_CHANGE_READY')
                  OR EXISTS (
                      SELECT 1
                      FROM data_file_object_versions version
                      WHERE version.file_id = binding.file_id
                        AND version.active = 1
                        AND version.deleted = 0
                        AND version.storage_state = 'OBJECT_REPAIR_REQUIRED'
                  )
              )
            """, new MapSqlParameterSource("fileId", fileId), Integer.class);
        return count != null && count > 0;
    }

    public void assertSourceSnapshotCurrent(ObjectMirrorResult mirror) {
        if (mirror == null || mirror.sourceBindingId() == null) {
            return;
        }
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_file_source_bindings binding
            JOIN data_asset_project_path_mappings mapping
              ON mapping.id = binding.mapping_id
             AND mapping.project_id = binding.project_id
             AND mapping.deleted = 0
             AND mapping.enabled = 1
            WHERE binding.id = :bindingId
              AND binding.deleted = 0
              AND binding.source_state = 'SOURCE_ACTIVE'
              AND binding.authority_mode = 'NAS_SOURCE'
              AND binding.size_bytes = :sizeBytes
              AND binding.source_mtime_millis = :sourceMtimeMillis
              AND binding.source_path_digest = :sourcePathDigest
              AND binding.row_version = :rowVersion
            """, new MapSqlParameterSource()
            .addValue("bindingId", mirror.sourceBindingId())
            .addValue("sizeBytes", mirror.sizeBytes())
            .addValue("sourceMtimeMillis", mirror.sourceMtimeMillis())
            .addValue("sourcePathDigest", mirror.sourcePathDigest())
            .addValue("rowVersion", mirror.sourceBindingRowVersion()), Integer.class);
        if (count == null || count != 1) {
            throw sourceSnapshotChanged();
        }
    }

    public void markSourceObjectified(
        Long fileId,
        ObjectMirrorResult mirror,
        Long userId
    ) {
        if (mirror == null || mirror.sourceBindingId() == null) {
            return;
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_file_source_bindings binding
            SET checksum = :checksum,
                objectified_size_bytes = :sizeBytes,
                objectified_source_mtime_millis = :sourceMtimeMillis,
                objectified_checksum = :checksum,
                content_state = 'IN_SYNC',
                row_version = row_version + 1,
                updated_by = :userId
            WHERE binding.id = :bindingId
              AND binding.file_id = :fileId
              AND binding.deleted = 0
              AND binding.source_state = 'SOURCE_ACTIVE'
              AND binding.authority_mode = 'NAS_SOURCE'
              AND binding.size_bytes = :sizeBytes
              AND binding.source_mtime_millis = :sourceMtimeMillis
              AND binding.source_path_digest = :sourcePathDigest
              AND binding.row_version = :rowVersion
              AND EXISTS (
                  SELECT 1
                  FROM data_asset_project_path_mappings mapping
                  WHERE mapping.id = binding.mapping_id
                    AND mapping.project_id = binding.project_id
                    AND mapping.deleted = 0
                    AND mapping.enabled = 1
              )
            """, new MapSqlParameterSource()
            .addValue("bindingId", mirror.sourceBindingId())
            .addValue("fileId", fileId)
            .addValue("checksum", mirror.checksum())
            .addValue("sizeBytes", mirror.sizeBytes())
            .addValue("sourceMtimeMillis", mirror.sourceMtimeMillis())
            .addValue("sourcePathDigest", mirror.sourcePathDigest())
            .addValue("rowVersion", mirror.sourceBindingRowVersion())
            .addValue("userId", userId));
        if (updated != 1) {
            throw sourceSnapshotChanged();
        }
        jdbcTemplate.update("""
            UPDATE data_file_source_governance_items
            SET governance_status = 'RESOLVED',
                disposition = 'OBJECTIFIED',
                review_note = '对象化已完成，平台自动关闭该来源治理项。',
                applied_action = 'OBJECTIFIED',
                applied_by = :userId,
                applied_at = CURRENT_TIMESTAMP,
                row_version = row_version + 1,
                updated_by = :userId,
                updated_at = CURRENT_TIMESTAMP
            WHERE binding_id = :bindingId
              AND deleted = 0
              AND governance_status = 'PENDING'
              AND LEFT(evidence_kind, 16) = 'OBJECTIFICATION_'
            """, new MapSqlParameterSource()
            .addValue("bindingId", mirror.sourceBindingId())
            .addValue("userId", userId));
    }

    public ObjectWriteResult writeUploadToObject(
        Long projectId,
        String assetUuid,
        String fileName,
        String checksum,
        String contentType,
        Long sizeBytes,
        InputStream inputStream,
        String targetProvider
    ) {
        String providerCode = normalizeTargetProvider(targetProvider);
        ObjectStorageProvider provider = providerFor(providerCode);
        String bucket = defaultBucket(providerCode);
        String objectKey = ObjectPrimaryObjectKey.create();
        String safeContentType = hasText(contentType) ? contentType : contentTypeFromFileName(fileName);
        boolean uploaded = false;
        try (InputStream uploadStream = inputStream) {
            ensureBucket(provider.client(), bucket);
            provider.client().putObject(PutObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .contentType(safeContentType)
                .stream(uploadStream, sizeBytes == null ? -1 : sizeBytes, -1)
                .build());
            uploaded = true;
            StatObjectResponse stat = provider.client().statObject(StatObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .build());
            if (sizeBytes != null && stat.size() != sizeBytes) {
                throw new BusinessException("OBJECT_UPLOAD_VERIFY_FAILED",
                    "对象存储写入校验失败：文件大小不一致", HttpStatus.PRECONDITION_FAILED);
            }
            String verifiedChecksum = sha256Object(provider.client(), bucket, objectKey);
            if (hasText(checksum) && !checksum.equalsIgnoreCase(verifiedChecksum)) {
                throw new BusinessException("OBJECT_UPLOAD_CHECKSUM_FAILED",
                    "对象存储写入校验失败：SHA-256 不一致", HttpStatus.PRECONDITION_FAILED);
            }
            Instant verifiedAt = Instant.now();
            return new ObjectWriteResult(
                providerCode,
                bucket,
                objectKey,
                stat.etag(),
                verifiedChecksum,
                safeContentType,
                stat.size(),
                sha256Text("USER_UPLOAD:" + assetUuid),
                verifiedAt
            );
        } catch (BusinessException exception) {
            if (uploaded) {
                removeObjectQuietly(provider.client(), bucket, objectKey);
            }
            throw exception;
        } catch (Exception exception) {
            if (uploaded) {
                removeObjectQuietly(provider.client(), bucket, objectKey);
            }
            throw new BusinessException("OBJECT_UPLOAD_FAILED",
                "对象存储暂不可用，新增文件未写入", HttpStatus.PRECONDITION_FAILED);
        }
    }

    public MobileUploadObjectPlan planMobileUploadObjects() {
        String provider = "MINIO";
        providerFor(provider);
        String bucket = defaultBucket(provider);
        String quarantineId = UUID.randomUUID().toString().replace("-", "");
        String quarantineKey = "quarantine/mobile/"
            + quarantineId.substring(0, 2)
            + "/"
            + quarantineId;
        String promotedKey = ObjectPrimaryObjectKey.create();
        return new MobileUploadObjectPlan(
            mobileUploadArtifact("QUARANTINE", provider, bucket, quarantineKey),
            mobileUploadArtifact("PROMOTED", provider, bucket, promotedKey)
        );
    }

    public ObjectWriteResult writeMobileUploadQuarantine(
        MobileUploadObjectPlan plan,
        String contentType,
        Long sizeBytes,
        InputStream inputStream
    ) {
        requireMobileUploadPlan(plan);
        MobileUploadArtifactReference quarantine = plan.quarantine();
        String canonicalContentType = requireMobileUploadContentType(contentType);
        long expectedSize = requireMobileUploadSize(sizeBytes);
        if (inputStream == null) {
            throw new BusinessException(
                "FIELD_UPLOAD_CONTENT_REQUIRED",
                "上传文件内容不能为空",
                HttpStatus.BAD_REQUEST
            );
        }
        ObjectStorageProvider provider = providerFor(quarantine.provider());
        boolean uploaded = false;
        try (InputStream uploadStream = inputStream) {
            ensureBucket(provider.client(), quarantine.bucket());
            provider.client().putObject(PutObjectArgs.builder()
                .bucket(quarantine.bucket())
                .object(quarantine.objectKey())
                .contentType(canonicalContentType)
                .stream(uploadStream, expectedSize, -1)
                .build());
            uploaded = true;
            StatObjectResponse stat = provider.client().statObject(StatObjectArgs.builder()
                .bucket(quarantine.bucket())
                .object(quarantine.objectKey())
                .build());
            if (stat.size() != expectedSize) {
                throw new BusinessException(
                    "FIELD_UPLOAD_QUARANTINE_VERIFY_FAILED",
                    "隔离区写入校验失败：文件大小不一致",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            String checksum = sha256Object(
                provider.client(),
                quarantine.bucket(),
                quarantine.objectKey()
            );
            return new ObjectWriteResult(
                quarantine.provider(),
                quarantine.bucket(),
                quarantine.objectKey(),
                stat.etag(),
                checksum,
                canonicalContentType,
                stat.size(),
                quarantine.objectKeyDigest(),
                Instant.now()
            );
        } catch (BusinessException exception) {
            if (uploaded) {
                tryRemoveMobileUploadArtifact(quarantine);
            }
            throw exception;
        } catch (Exception exception) {
            if (uploaded) {
                tryRemoveMobileUploadArtifact(quarantine);
            }
            throw new BusinessException(
                "FIELD_UPLOAD_QUARANTINE_FAILED",
                "文件未能写入安全隔离区",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    public InputStream openMobileUploadQuarantine(
        MobileUploadArtifactReference quarantine
    ) {
        requireMobileUploadArtifact(quarantine, "QUARANTINE");
        try {
            ObjectStorageProvider provider = providerFor(quarantine.provider());
            return provider.client().getObject(GetObjectArgs.builder()
                .bucket(quarantine.bucket())
                .object(quarantine.objectKey())
                .build());
        } catch (Exception exception) {
            throw new BusinessException(
                "FIELD_UPLOAD_QUARANTINE_NOT_READABLE",
                "隔离区文件不可读取，上传已安全中止",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    public ObjectWriteResult promoteMobileUploadQuarantine(
        MobileUploadObjectPlan plan,
        String checksum,
        String contentType,
        Long sizeBytes
    ) {
        requireMobileUploadPlan(plan);
        MobileUploadArtifactReference quarantine = plan.quarantine();
        MobileUploadArtifactReference promoted = plan.promoted();
        String expectedChecksum = requireMobileUploadChecksum(checksum);
        String canonicalContentType = requireMobileUploadContentType(contentType);
        long expectedSize = requireMobileUploadSize(sizeBytes);
        ObjectStorageProvider provider = providerFor(quarantine.provider());
        boolean copied = false;
        try {
            StatObjectResponse quarantineStat = provider.client().statObject(
                StatObjectArgs.builder()
                    .bucket(quarantine.bucket())
                    .object(quarantine.objectKey())
                    .build()
            );
            if (quarantineStat.size() != expectedSize
                || !expectedChecksum.equals(sha256Object(
                    provider.client(),
                    quarantine.bucket(),
                    quarantine.objectKey()
                ))) {
                throw new BusinessException(
                    "FIELD_UPLOAD_QUARANTINE_VERIFY_FAILED",
                    "隔离区对象与已扫描内容不一致",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            provider.client().copyObject(CopyObjectArgs.builder()
                .bucket(promoted.bucket())
                .object(promoted.objectKey())
                .source(CopySource.builder()
                    .bucket(quarantine.bucket())
                    .object(quarantine.objectKey())
                    .build())
                .build());
            copied = true;
            StatObjectResponse promotedStat = provider.client().statObject(
                StatObjectArgs.builder()
                    .bucket(promoted.bucket())
                    .object(promoted.objectKey())
                    .build()
            );
            String promotedChecksum = promotedStat.size() == expectedSize
                ? sha256Object(provider.client(), promoted.bucket(), promoted.objectKey())
                : null;
            if (promotedStat.size() != expectedSize
                || !expectedChecksum.equals(promotedChecksum)) {
                throw new BusinessException(
                    "FIELD_UPLOAD_PROMOTION_VERIFY_FAILED",
                    "正式对象写入校验失败",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            return new ObjectWriteResult(
                promoted.provider(),
                promoted.bucket(),
                promoted.objectKey(),
                promotedStat.etag(),
                promotedChecksum,
                canonicalContentType,
                promotedStat.size(),
                promoted.objectKeyDigest(),
                Instant.now()
            );
        } catch (BusinessException exception) {
            if (copied) {
                tryRemoveMobileUploadArtifact(promoted);
            }
            throw exception;
        } catch (Exception exception) {
            if (copied) {
                tryRemoveMobileUploadArtifact(promoted);
            }
            throw new BusinessException(
                "FIELD_UPLOAD_PROMOTION_FAILED",
                "隔离文件转存失败，新增文件未登记",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    public boolean tryRemoveMobileUploadArtifact(
        MobileUploadArtifactReference artifact
    ) {
        if (!validMobileUploadArtifact(artifact, artifact == null ? null : artifact.role())) {
            return false;
        }
        try {
            ObjectStorageProvider provider = providerFor(artifact.provider());
            provider.client().removeObject(RemoveObjectArgs.builder()
                .bucket(artifact.bucket())
                .object(artifact.objectKey())
                .build());
            return true;
        } catch (Exception exception) {
            return false;
        }
    }

    private MobileUploadArtifactReference mobileUploadArtifact(
        String role,
        String provider,
        String bucket,
        String objectKey
    ) {
        return new MobileUploadArtifactReference(
            role,
            provider,
            bucket,
            objectKey,
            mobileUploadArtifactDigest(role, provider, bucket, objectKey)
        );
    }

    private void requireMobileUploadPlan(MobileUploadObjectPlan plan) {
        if (plan == null) {
            throw invalidMobileUploadArtifact();
        }
        requireMobileUploadArtifact(plan.quarantine(), "QUARANTINE");
        requireMobileUploadArtifact(plan.promoted(), "PROMOTED");
        if (!plan.quarantine().provider().equals(plan.promoted().provider())
            || !plan.quarantine().bucket().equals(plan.promoted().bucket())
            || plan.quarantine().objectKey().equals(plan.promoted().objectKey())) {
            throw invalidMobileUploadArtifact();
        }
    }

    private void requireMobileUploadArtifact(
        MobileUploadArtifactReference artifact,
        String role
    ) {
        if (!validMobileUploadArtifact(artifact, role)) {
            throw invalidMobileUploadArtifact();
        }
    }

    private boolean validMobileUploadArtifact(
        MobileUploadArtifactReference artifact,
        String role
    ) {
        if (artifact == null
            || role == null
            || !role.equals(artifact.role())
            || !"MINIO".equals(artifact.provider())
            || !hasText(artifact.bucket())
            || !hasText(artifact.objectKey())
            || !hasText(artifact.objectKeyDigest())
            || !artifact.objectKeyDigest().matches("[0-9a-f]{64}")) {
            return false;
        }
        boolean keyMatches = switch (role) {
            case "QUARANTINE" -> artifact.objectKey()
                .matches("quarantine/mobile/[0-9a-f]{2}/[0-9a-f]{32}");
            case "PROMOTED" -> artifact.objectKey()
                .matches("objects/[0-9a-f]{2}/[0-9a-f]{32}");
            default -> false;
        };
        if (!keyMatches) {
            return false;
        }
        String expectedDigest = mobileUploadArtifactDigest(
            role,
            artifact.provider(),
            artifact.bucket(),
            artifact.objectKey()
        );
        return MessageDigest.isEqual(
            expectedDigest.getBytes(StandardCharsets.US_ASCII),
            artifact.objectKeyDigest().getBytes(StandardCharsets.US_ASCII)
        );
    }

    private String mobileUploadArtifactDigest(
        String role,
        String provider,
        String bucket,
        String objectKey
    ) {
        return sha256Text(
            MOBILE_UPLOAD_ARTIFACT_DIGEST_DOMAIN
                + role
                + "\u0000"
                + provider
                + "\u0000"
                + bucket
                + "\u0000"
                + objectKey
        );
    }

    private BusinessException invalidMobileUploadArtifact() {
        return new BusinessException(
            "FIELD_UPLOAD_ARTIFACT_REFERENCE_INVALID",
            "上传对象引用无效",
            HttpStatus.BAD_REQUEST
        );
    }

    private String requireMobileUploadContentType(String contentType) {
        String normalized = text(contentType);
        normalized = normalized == null ? null : normalized.toLowerCase(Locale.ROOT);
        if (normalized == null || !MOBILE_UPLOAD_CONTENT_TYPES.contains(normalized)) {
            throw new BusinessException(
                "FIELD_UPLOAD_TYPE_NOT_ALLOWED",
                "仅支持现场照片和 PDF",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    private long requireMobileUploadSize(Long sizeBytes) {
        if (sizeBytes == null || sizeBytes <= 0 || sizeBytes > MOBILE_UPLOAD_MAX_BYTES) {
            throw new BusinessException(
                "FIELD_UPLOAD_SIZE_INVALID",
                "上传文件大小无效",
                HttpStatus.PAYLOAD_TOO_LARGE
            );
        }
        return sizeBytes;
    }

    private String requireMobileUploadChecksum(String checksum) {
        String normalized = normalizedChecksum(checksum);
        if (normalized == null || !normalized.matches("[0-9a-f]{64}")) {
            throw new BusinessException(
                "FIELD_UPLOAD_CHECKSUM_INVALID",
                "上传文件校验值无效",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    public ObjectWriteResult writeDerivedObject(
        String checksum,
        String contentType,
        Long sizeBytes,
        InputStream inputStream,
        String targetProvider,
        String extension
    ) {
        String providerCode = normalizeTargetProvider(targetProvider);
        ObjectStorageProvider provider = providerFor(providerCode);
        String bucket = defaultBucket(providerCode);
        String opaqueId = UUID.randomUUID().toString().replace("-", "");
        String safeExtension = extension == null ? "bin" : extension.toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]", "");
        if (safeExtension.isBlank()) safeExtension = "bin";
        String objectKey = "derivatives/" + opaqueId.substring(0, 2) + "/" + opaqueId + "." + safeExtension;
        String safeContentType = hasText(contentType) ? contentType : "application/octet-stream";
        try (InputStream uploadStream = inputStream) {
            ensureBucket(provider.client(), bucket);
            provider.client().putObject(PutObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .contentType(safeContentType)
                .stream(uploadStream, sizeBytes == null ? -1 : sizeBytes, -1)
                .build());
            StatObjectResponse stat = provider.client().statObject(StatObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .build());
            if (sizeBytes != null && stat.size() != sizeBytes) {
                throw new BusinessException("DERIVATIVE_UPLOAD_VERIFY_FAILED",
                    "预览产物写入校验失败：文件大小不一致", HttpStatus.PRECONDITION_FAILED);
            }
            return new ObjectWriteResult(
                providerCode, bucket, objectKey, stat.etag(), checksum,
                safeContentType, stat.size(), sha256Text("DERIVATIVE:" + opaqueId), Instant.now());
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BusinessException("DERIVATIVE_UPLOAD_FAILED",
                "预览产物写入对象存储失败", HttpStatus.PRECONDITION_FAILED);
        }
    }

    public void removeDerivedObject(ObjectWriteResult result) {
        if (result == null || !isObjectProvider(result.provider())
            || !hasText(result.bucket()) || !hasText(result.objectKey())) {
            return;
        }
        try {
            ObjectStorageProvider provider = providerFor(result.provider());
            provider.client().removeObject(RemoveObjectArgs.builder()
                .bucket(result.bucket())
                .object(result.objectKey())
                .build());
        } catch (Exception ignored) {
            // Best effort only for newly generated derivatives; source objects are never removed here.
        }
    }

    public void removeUncommittedUploadObject(ObjectWriteResult result) {
        tryRemoveUncommittedUploadObject(result);
    }

    public boolean tryRemoveUncommittedUploadObject(ObjectWriteResult result) {
        if (result == null || !isObjectProvider(result.provider())
            || !hasText(result.bucket()) || !hasText(result.objectKey())
            || !result.objectKey().matches("objects/[0-9a-f]{2}/[0-9a-f]{32}")) {
            return false;
        }
        try {
            ObjectStorageProvider provider = providerFor(result.provider());
            provider.client().removeObject(RemoveObjectArgs.builder()
                .bucket(result.bucket())
                .object(result.objectKey())
                .build());
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public List<StorageProviderHealthResponse> providerHealth() {
        return List.of(
            new StorageProviderHealthResponse("NAS", "NAS 文件源", true, true, true, false, null),
            providerHealth("MINIO", "MinIO 对象存储", storageProperties.getMinio()),
            providerHealth("S3_COMPATIBLE", "S3-compatible 对象存储", storageProperties.getS3Compatible())
        );
    }

    public StorageProviderReadinessResponse minioReadiness() {
        return providerReadiness("MINIO", storageProperties.getMinio());
    }

    public String defaultBucketFor(String providerCode) {
        return defaultBucket(normalizeProvider(providerCode, null, null));
    }

    public ObjectProbeResult probeObject(String providerCode, String bucket, String objectKey, Long expectedSizeBytes) {
        ObjectStorageProvider provider = providerFor(normalizeProvider(providerCode, null, null));
        try {
            StatObjectResponse stat = provider.client().statObject(StatObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .build());
            if (expectedSizeBytes != null && expectedSizeBytes >= 0 && stat.size() != expectedSizeBytes) {
                return new ObjectProbeResult(false, true, false, stat.size(), stat.etag(), "SIZE_MISMATCH");
            }
            verifyMinimalRange(provider.client(), bucket, objectKey, stat.size());
            return new ObjectProbeResult(true, true, false, stat.size(), stat.etag(), null);
        } catch (ErrorResponseException exception) {
            String responseCode = exception.errorResponse() == null
                ? null
                : exception.errorResponse().code();
            boolean missing = "NoSuchKey".equals(responseCode)
                || "NoSuchObject".equals(responseCode)
                || "NoSuchBucket".equals(responseCode);
            return new ObjectProbeResult(
                false,
                false,
                missing,
                null,
                null,
                missing ? "OBJECT_MISSING" : "OBJECT_NOT_READABLE");
        } catch (Exception exception) {
            return new ObjectProbeResult(false, false, false, null, null, "OBJECT_NOT_READABLE");
        }
    }

    public FileStorageStatusResponse fileStorageStatus(FileAssetResponse file) {
        StoredObjectStatus objectStatus = activeObjectStatus(file.fileId());
        String objectStorageState = objectStatus == null ? null : safeStorageState(objectStatus.storageState(), "OBJECT_STORED");
        if (objectStatus != null && "OBJECT_STORED".equals(objectStorageState)) {
            StorageReference activeReference = activeObjectReference(file.fileId());
            boolean objectReadable = activeReference != null && isObjectReadable(activeReference, objectStatus.sizeBytes());
            if (!objectReadable) {
                markObjectRepairRequired(objectStatus.objectVersionId());
            }
            String storageState = objectReadable ? "OBJECT_STORED" : "OBJECT_REPAIR_REQUIRED";
            String storageHealth = objectReadable ? "OBJECT_READABLE" : "OBJECT_REPAIR_REQUIRED";
            String userMessage = objectReadable
                ? "文件已有对象存储版本，默认从对象存储读取；平台不暴露底层对象定位信息。"
                : "对象存储副本不可读，平台不会静默回退 NAS；请先修复对象副本。";
            return new FileStorageStatusResponse(
                file.fileId(),
                file.assetUuid(),
                file.projectId(),
                storageState,
                normalizeProvider(objectStatus.provider(), file.storageProvider(), file.storagePath()),
                objectReadable,
                hasText(objectStatus.checksum()) || hasText(file.checksum()),
                objectStatus.lastVerifiedAt(),
                objectReadable ? safeMigrationStatus(objectStatus.migrationStatus(), "COMPLETED") : "REPAIR_REQUIRED",
                objectReadable ? "OBJECT_STORAGE" : "NONE",
                false,
                "fallback_disabled",
                storageHealth,
                objectReadable,
                userMessage,
                userMessage
            );
        }
        if (objectStatus != null) {
            if (!"OBJECT_REPAIR_REQUIRED".equals(objectStorageState)) {
                markObjectRepairRequired(objectStatus.objectVersionId());
            }
            String userMessage = "对象本体不可读，已进入对象修复状态；平台不会回退读取 NAS。";
            return new FileStorageStatusResponse(
                file.fileId(),
                file.assetUuid(),
                file.projectId(),
                "OBJECT_REPAIR_REQUIRED",
                normalizeProvider(objectStatus.provider(), file.storageProvider(), file.storagePath()),
                false,
                hasText(objectStatus.checksum()) || hasText(file.checksum()),
                objectStatus.lastVerifiedAt(),
                "REPAIR_REQUIRED",
                "NONE",
                false,
                "fallback_disabled",
                "OBJECT_REPAIR_REQUIRED",
                false,
                userMessage,
                userMessage
            );
        }
        MigrationStatus migrationStatus = latestMigrationStatus(file.fileId());
        if (migrationStatus != null && "FAILED".equalsIgnoreCase(migrationStatus.migrationStatus())) {
            return new FileStorageStatusResponse(
                file.fileId(),
                file.assetUuid(),
                file.projectId(),
                "MIGRATION_FAILED",
                normalizeProvider(file.storageProvider(), null, file.storagePath()),
                false,
                hasText(file.checksum()),
                migrationStatus.lastVerifiedAt(),
                "FAILED",
                "NONE",
                false,
                "migration_failed",
                "MIGRATION_FAILED",
                false,
                "对象存储迁移失败，读取前需要处理失败任务；不会返回底层路径。",
                "对象存储迁移失败，请查看受控任务记录；不会返回底层路径。"
            );
        }
        if (migrationStatus != null) {
            return new FileStorageStatusResponse(
                file.fileId(),
                file.assetUuid(),
                file.projectId(),
                "MIGRATION_PENDING",
                normalizeProvider(file.storageProvider(), null, file.storagePath()),
                false,
                hasText(file.checksum()),
                migrationStatus.lastVerifiedAt(),
                safeMigrationStatus(migrationStatus.migrationStatus(), "PENDING"),
                "NONE",
                false,
                "migration_pending",
                "MIGRATION_PENDING",
                false,
                "对象化迁移尚未完成，当前不伪装为对象存储读取。",
                "对象存储迁移尚未完成；当前仍按受控存储访问策略处理。"
            );
        }
        String activeProvider = normalizeProvider(file.storageProvider(), null, file.storagePath());
        String userMessage = "文件尚未对象化，用户侧打开、预览、下载和转换均不可用。";
        return new FileStorageStatusResponse(
            file.fileId(),
            file.assetUuid(),
            file.projectId(),
            "NAS_ONLY",
            activeProvider,
            false,
            hasText(file.checksum()),
            file.lastSeenAt(),
            "NOT_STARTED",
            "NONE",
            false,
            "not_objectified",
            "NOT_OBJECTIFIED",
            false,
            userMessage,
            userMessage
        );
    }

    private StorageProviderHealthResponse providerHealth(
        String code,
        String displayName,
        StorageProperties.ObjectStorageProvider config
    ) {
        boolean configured = config != null
            && config.isEnabled()
            && hasText(config.getEndpoint())
            && hasText(config.getAccessKey())
            && hasText(config.getSecretKey());
        if (!configured) {
            return new StorageProviderHealthResponse(code, displayName, false, false, true, false,
                "对象存储未配置或未启用");
        }
        try {
            minioClient(config).listBuckets();
            return new StorageProviderHealthResponse(code, displayName, true, true, true, false, null);
        } catch (Exception exception) {
            return new StorageProviderHealthResponse(code, displayName, true, false, true, false,
                "对象存储当前不可用或凭证不可用");
        }
    }

    private StorageProviderReadinessResponse providerReadiness(
        String providerCode,
        StorageProperties.ObjectStorageProvider config
    ) {
        String endpointType = endpointType(config == null ? null : config.getEndpoint());
        boolean configured = config != null
            && config.isEnabled()
            && hasText(config.getEndpoint())
            && hasText(config.getAccessKey())
            && hasText(config.getSecretKey())
            && hasText(config.getDefaultBucket());
        if (!configured) {
            return new StorageProviderReadinessResponse(
                providerCode,
                false,
                false,
                false,
                false,
                endpointType,
                "NOT_CONFIGURED",
                "对象存储未完整配置，不能启动真实项目对象化。"
            );
        }
        boolean reachable = false;
        boolean readable = false;
        boolean writable = false;
        try {
            MinioClient client = minioClient(config);
            String bucket = defaultBucket(providerCode);
            ensureBucket(client, bucket);
            reachable = true;
            readable = true;

            String smokeObjectKey = "smoke/readiness/" + UUID.randomUUID() + ".txt";
            byte[] payload = ("readiness:" + Instant.now()).getBytes(StandardCharsets.UTF_8);
            client.putObject(PutObjectArgs.builder()
                .bucket(bucket)
                .object(smokeObjectKey)
                .contentType("text/plain")
                .stream(new ByteArrayInputStream(payload), payload.length, -1)
                .build());
            StatObjectResponse stat = client.statObject(StatObjectArgs.builder()
                .bucket(bucket)
                .object(smokeObjectKey)
                .build());
            writable = stat.size() == payload.length;
            client.removeObject(RemoveObjectArgs.builder()
                .bucket(bucket)
                .object(smokeObjectKey)
                .build());
        } catch (Exception exception) {
            if (!reachable) {
                return new StorageProviderReadinessResponse(
                    providerCode,
                    true,
                    false,
                    false,
                    false,
                    endpointType,
                    "UNREACHABLE",
                    "对象存储当前不可达或凭证不可用。"
                );
            }
        }
        String readinessStatus;
        String message;
        if ("LOCAL_DEV_MINIO".equals(endpointType)) {
            readinessStatus = "LOCAL_DEV_ONLY";
            message = "本机开发对象存储可用，但尚未确认 NAS 侧 MinIO，不能启动真实全项目对象化。";
        } else if (!writable) {
            readinessStatus = "WRITE_UNAVAILABLE";
            message = "对象存储可访问，但写入探测未通过。";
        } else if ("NAS_SIDE_MINIO".equals(endpointType)) {
            readinessStatus = "READY";
            message = "NAS 侧 MinIO 已通过只读/写入探测，可用于 M3G 后续受控对象化。";
        } else {
            readinessStatus = "READY";
            message = "对象存储已通过探测，但 endpoint 类型未能自动归类，请运维确认后再启动真实对象化。";
        }
        return new StorageProviderReadinessResponse(
            providerCode,
            true,
            reachable,
            readable,
            writable,
            endpointType,
            readinessStatus,
            message
        );
    }

    private StorageReference referenceFor(FileAssetResponse file) {
        StorageReference activeObjectReference = activeObjectReference(file.fileId());
        if (activeObjectReference != null) {
            return activeObjectReference;
        }
        return sourceReferenceForMigration(file);
    }

    private StorageReference sourceReferenceForMigration(FileAssetResponse file) {
        NasSourceSnapshot binding = sourceSnapshot(file.fileId());
        if (binding != null) {
            return new StorageReference("NAS", null, null, binding.sourceLocator());
        }
        String storagePath = text(file.storagePath());
        if (storagePath == null) {
            throw new BusinessException("ASSET_FILE_PATH_INVALID", "文件缺少存储引用", HttpStatus.PRECONDITION_FAILED);
        }
        String lower = storagePath.toLowerCase(Locale.ROOT);
        if (lower.startsWith("minio://")) {
            ObjectLocation location = parseObjectLocation(storagePath.substring("minio://".length()));
            return new StorageReference("MINIO", location.bucket(), location.objectKey(), storagePath);
        }
        if (lower.startsWith("s3://") || lower.startsWith("oss://")) {
            String value = lower.startsWith("s3://")
                ? storagePath.substring("s3://".length())
                : storagePath.substring("oss://".length());
            ObjectLocation location = parseObjectLocation(value);
            return new StorageReference("S3_COMPATIBLE", location.bucket(), location.objectKey(), storagePath);
        }
        if (lower.startsWith("nas://") || storagePath.startsWith("/")) {
            return new StorageReference("NAS", null, null, storagePath);
        }
        throw new BusinessException("ASSET_FILE_PATH_INVALID", "存储引用格式不受支持", HttpStatus.PRECONDITION_FAILED);
    }

    private StorageReference activeObjectReference(Long fileId) {
        List<StorageReference> rows = jdbcTemplate.query("""
            SELECT so.provider, so.bucket, so.object_key
            FROM data_file_object_versions fov
            JOIN data_storage_objects so ON so.id = fov.storage_object_id AND so.deleted = 0
            WHERE fov.file_id = :fileId
              AND fov.active = 1
              AND fov.deleted = 0
              AND fov.storage_state = 'OBJECT_STORED'
            ORDER BY fov.id DESC
            LIMIT 1
            """, new MapSqlParameterSource("fileId", fileId), (rs, rowNum) -> new StorageReference(
            normalizeProvider(rs.getString("provider"), null, null),
            rs.getString("bucket"),
            rs.getString("object_key"),
            null
        ));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private ObjectLocation parseObjectLocation(String value) {
        String normalized = text(value);
        if (normalized == null || normalized.startsWith("/") || normalized.contains("..")) {
            throw new BusinessException("ASSET_FILE_PATH_INVALID", "对象存储引用格式不受支持", HttpStatus.PRECONDITION_FAILED);
        }
        int slash = normalized.indexOf('/');
        if (slash <= 0 || slash == normalized.length() - 1) {
            throw new BusinessException("ASSET_FILE_PATH_INVALID", "对象存储引用格式不受支持", HttpStatus.PRECONDITION_FAILED);
        }
        return new ObjectLocation(normalized.substring(0, slash), normalized.substring(slash + 1));
    }

    private ObjectStorageProvider providerFor(String providerCode) {
        StorageProperties.ObjectStorageProvider config = switch (providerCode) {
            case "MINIO" -> storageProperties.getMinio();
            case "S3_COMPATIBLE" -> storageProperties.getS3Compatible();
            default -> null;
        };
        if (config == null || !config.isEnabled() || !hasText(config.getEndpoint())
            || !hasText(config.getAccessKey()) || !hasText(config.getSecretKey())) {
            throw new BusinessException("STORAGE_PROVIDER_UNAVAILABLE",
                "对象存储提供方未配置或未启用", HttpStatus.PRECONDITION_FAILED);
        }
        return new ObjectStorageProvider(providerCode, minioClient(config));
    }

    private String defaultBucket(String providerCode) {
        StorageProperties.ObjectStorageProvider config = switch (providerCode) {
            case "MINIO" -> storageProperties.getMinio();
            case "S3_COMPATIBLE" -> storageProperties.getS3Compatible();
            default -> null;
        };
        String bucket = config == null ? null : text(config.getDefaultBucket());
        if (bucket == null) {
            throw new BusinessException("STORAGE_PROVIDER_BUCKET_REQUIRED",
                "对象存储默认空间未配置", HttpStatus.PRECONDITION_FAILED);
        }
        return bucket;
    }

    private void ensureBucket(MinioClient client, String bucket) throws Exception {
        boolean exists = client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
        if (!exists) {
            client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        }
    }

    MinioClient minioClient(StorageProperties.ObjectStorageProvider config) {
        return MinioClient.builder()
            .endpoint(config.getEndpoint())
            .credentials(config.getAccessKey(), config.getSecretKey())
            .httpClient(new OkHttpClient.Builder()
                .connectTimeout(Duration.ofSeconds(3))
                .readTimeout(Duration.ofMinutes(5))
                .writeTimeout(Duration.ofMinutes(10))
                .callTimeout(Duration.ofMinutes(15))
                .build())
            .build();
    }

    private String endpointType(String endpoint) {
        String value = text(endpoint);
        if (value == null) {
            return "UNKNOWN";
        }
        try {
            String host = URI.create(value).getHost();
            if (host == null || host.isBlank()) {
                return "UNKNOWN";
            }
            String normalized = host.toLowerCase(Locale.ROOT);
            if ("localhost".equals(normalized)
                || "0.0.0.0".equals(normalized)
                || "host.docker.internal".equals(normalized)
                || "127.0.0.1".equals(normalized)
                || normalized.startsWith("127.")
                || "::1".equals(normalized)) {
                return "LOCAL_DEV_MINIO";
            }
            if (normalized.startsWith("192.168.")
                || normalized.startsWith("10.")
                || private172(normalized)) {
                return "NAS_SIDE_MINIO";
            }
            return "UNKNOWN";
        } catch (IllegalArgumentException exception) {
            return "UNKNOWN";
        }
    }

    private boolean private172(String host) {
        if (!host.startsWith("172.")) {
            return false;
        }
        String[] parts = host.split("\\.");
        if (parts.length < 2) {
            return false;
        }
        try {
            int second = Integer.parseInt(parts[1]);
            return second >= 16 && second <= 31;
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    private NasSourceSnapshot requireObjectificationSourceSnapshot(Long fileId) {
        NasSourceSnapshot binding = sourceSnapshot(fileId);
        if (binding == null) {
            throw new BusinessException(
                "STORAGE_SOURCE_BINDING_NOT_FOUND",
                "文件缺少可治理的 NAS 来源绑定。",
                HttpStatus.PRECONDITION_FAILED);
        }
        if (!"SOURCE_ACTIVE".equalsIgnoreCase(binding.sourceState())) {
            throw new BusinessException(
                "SOURCE_UNREADABLE",
                "NAS 来源当前不可用，不能进入对象化。",
                HttpStatus.PRECONDITION_FAILED);
        }
        if (!"NAS_SOURCE".equalsIgnoreCase(binding.authorityMode())) {
            throw new BusinessException(
                "LEDGER_GOVERNANCE_REQUIRED",
                "平台主版本存在，NAS 变化只能进入外部版本治理。",
                HttpStatus.PRECONDITION_FAILED);
        }
        if (binding.stableObservationCount() < 2) {
            throw new BusinessException(
                "STORAGE_SOURCE_NOT_STABLE",
                "NAS 来源尚未通过两次 size 和 mtime 稳定观察。",
                HttpStatus.PRECONDITION_FAILED);
        }
        boolean repairRequired = activeObjectRepairRequired(fileId);
        if (!repairRequired
            && !List.of("NEW_CONTENT_READY", "CONTENT_CHANGE_READY")
                .contains(binding.contentState())) {
            throw new BusinessException(
                "STORAGE_SOURCE_NOT_READY",
                "NAS 来源当前没有可发布的稳定内容版本。",
                HttpStatus.PRECONDITION_FAILED);
        }
        return binding;
    }

    private NasSourceSnapshot sourceSnapshot(Long fileId) {
        List<NasSourceSnapshot> rows = jdbcTemplate.query("""
            SELECT binding.id, binding.source_locator, binding.source_path_digest,
                   binding.size_bytes, binding.source_mtime_millis,
                   binding.source_state, binding.authority_mode,
                   binding.content_state, binding.stable_observation_count,
                   binding.row_version
            FROM data_file_source_bindings binding
            JOIN data_asset_project_path_mappings mapping
              ON mapping.id = binding.mapping_id
             AND mapping.project_id = binding.project_id
             AND mapping.deleted = 0
             AND mapping.enabled = 1
            WHERE binding.file_id = :fileId
              AND binding.deleted = 0
            ORDER BY binding.id DESC
            LIMIT 1
            """, new MapSqlParameterSource("fileId", fileId), (rs, rowNum) -> new NasSourceSnapshot(
            rs.getLong("id"),
            rs.getString("source_locator"),
            rs.getString("source_path_digest"),
            rs.getLong("size_bytes"),
            rs.getLong("source_mtime_millis"),
            rs.getString("source_state"),
            rs.getString("authority_mode"),
            rs.getString("content_state"),
            rs.getInt("stable_observation_count"),
            rs.getLong("row_version")
        ));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Optional<NasSourceSnapshot> findPinnedLegacyNasSource(Long projectId, Long fileId) {
        List<NasSourceSnapshot> rows = jdbcTemplate.query("""
            SELECT binding.id, binding.source_locator, '' AS source_path_digest,
                   binding.size_bytes, binding.source_mtime_millis,
                   binding.source_state, binding.authority_mode,
                   '' AS content_state, 0 AS stable_observation_count,
                   binding.row_version
            FROM data_file_source_bindings binding
            JOIN data_asset_project_path_mappings mapping
              ON mapping.id = binding.mapping_id
             AND mapping.project_id = binding.project_id
             AND mapping.enabled = 1
             AND mapping.deleted = 0
            JOIN data_project_storage_workspaces workspace
              ON workspace.project_id = binding.project_id
             AND workspace.legacy_readonly_enabled = 1
             AND workspace.deleted = 0
            WHERE binding.project_id = :projectId
              AND binding.file_id = :fileId
              AND binding.source_state = 'SOURCE_ACTIVE'
              AND binding.authority_mode = 'NAS_SOURCE'
              AND binding.deleted = 0
              AND binding.delete_token = 0
              AND NOT EXISTS (
                  SELECT 1
                  FROM data_file_object_versions object_version
                  WHERE object_version.file_id = binding.file_id
                    AND object_version.active = 1
                    AND object_version.deleted = 0
              )
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId), StorageService::mapLegacyNasSourceSnapshot);
        return rows.stream().findFirst();
    }

    private Optional<NasSourceSnapshot> findPinnedLegacyNasSource(
        Long projectId,
        Long fileId,
        Long sourceBindingId,
        Long sourceBindingRowVersion,
        Long expectedSizeBytes,
        Long expectedSourceMtimeMillis
    ) {
        List<NasSourceSnapshot> rows = jdbcTemplate.query("""
            SELECT binding.id, binding.source_locator, '' AS source_path_digest,
                   binding.size_bytes, binding.source_mtime_millis,
                   binding.source_state, binding.authority_mode,
                   '' AS content_state, 0 AS stable_observation_count,
                   binding.row_version
            FROM data_file_source_bindings binding
            JOIN data_asset_project_path_mappings mapping
              ON mapping.id = binding.mapping_id
             AND mapping.project_id = binding.project_id
             AND mapping.enabled = 1
             AND mapping.deleted = 0
            JOIN data_project_storage_workspaces workspace
              ON workspace.project_id = binding.project_id
             AND workspace.legacy_readonly_enabled = 1
             AND workspace.deleted = 0
            WHERE binding.id = :sourceBindingId
              AND binding.project_id = :projectId
              AND binding.file_id = :fileId
              AND binding.row_version = :sourceBindingRowVersion
              AND binding.size_bytes = :expectedSizeBytes
              AND binding.source_mtime_millis = :expectedSourceMtimeMillis
              AND binding.source_state = 'SOURCE_ACTIVE'
              AND binding.authority_mode = 'NAS_SOURCE'
              AND binding.deleted = 0
              AND binding.delete_token = 0
              AND NOT EXISTS (
                  SELECT 1
                  FROM data_file_object_versions object_version
                  WHERE object_version.file_id = binding.file_id
                    AND object_version.active = 1
                    AND object_version.deleted = 0
              )
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("sourceBindingId", sourceBindingId)
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("sourceBindingRowVersion", sourceBindingRowVersion)
            .addValue("expectedSizeBytes", expectedSizeBytes)
            .addValue("expectedSourceMtimeMillis", expectedSourceMtimeMillis),
            StorageService::mapLegacyNasSourceSnapshot);
        return rows.stream().findFirst();
    }

    private static NasSourceSnapshot mapLegacyNasSourceSnapshot(
        java.sql.ResultSet rs,
        int rowNum
    ) throws java.sql.SQLException {
        return new NasSourceSnapshot(
            rs.getLong("id"),
            rs.getString("source_locator"),
            rs.getString("source_path_digest"),
            rs.getLong("size_bytes"),
            rs.getLong("source_mtime_millis"),
            rs.getString("source_state"),
            rs.getString("authority_mode"),
            rs.getString("content_state"),
            rs.getInt("stable_observation_count"),
            rs.getLong("row_version")
        );
    }

    private boolean activeObjectRepairRequired(Long fileId) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_file_object_versions
            WHERE file_id = :fileId
              AND active = 1
              AND deleted = 0
              AND storage_state = 'OBJECT_REPAIR_REQUIRED'
            """, new MapSqlParameterSource("fileId", fileId), Integer.class);
        return count != null && count > 0;
    }

    private Path resolveNasPath(StorageReference reference) {
        String rawPath = reference.rawReference();
        if (rawPath == null) {
            throw new BusinessException("ASSET_FILE_PATH_INVALID", "文件缺少存储引用", HttpStatus.PRECONDITION_FAILED);
        }
        if (rawPath.startsWith("nas://")) {
            rawPath = rawPath.substring("nas://".length());
            if (!rawPath.startsWith("/")) {
                rawPath = "/" + rawPath;
            }
        }
        if (!rawPath.startsWith("/")) {
            throw new BusinessException("ASSET_FILE_PATH_INVALID", "NAS 存储引用格式不受支持", HttpStatus.PRECONDITION_FAILED);
        }
        Path path = Paths.get(rawPath).normalize().toAbsolutePath();
        if (!Files.exists(path) || !Files.isRegularFile(path) || !Files.isReadable(path)) {
            throw new BusinessException("ASSET_FILE_NOT_READABLE", "文件不存在或不可读取", HttpStatus.PRECONDITION_FAILED);
        }
        return path;
    }

    private SourceFileSnapshot sourceFileSnapshot(Path path) {
        try {
            return new SourceFileSnapshot(
                Files.size(path),
                Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis());
        } catch (IOException exception) {
            throw new BusinessException(
                "ASSET_FILE_NOT_READABLE",
                "NAS 来源快照读取失败。",
                HttpStatus.PRECONDITION_FAILED);
        }
    }

    private VerifiedPinnedObject verifyPinnedObject(
        long projectId,
        long fileId,
        long sourceObjectVersionId,
        String expectedChecksum
    ) {
        if (projectId <= 0 || fileId <= 0 || sourceObjectVersionId <= 0) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_TARGET_REQUIRED",
                "对象化源文件读取目标不完整。",
                HttpStatus.BAD_REQUEST);
        }
        String normalizedExpectedChecksum = normalizedChecksum(expectedChecksum);
        if (!isSha256(normalizedExpectedChecksum)) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_CHECKSUM_REQUIRED",
                "对象化源文件必须绑定有效的 SHA-256。",
                HttpStatus.BAD_REQUEST);
        }

        List<PinnedObjectVersion> rows = jdbcTemplate.query("""
            SELECT file.project_id,
                   file.id AS file_id,
                   file.original_name,
                   file.deleted AS file_deleted,
                   project.deleted AS project_deleted,
                   object_version.id AS object_version_id,
                   object_version.active AS object_version_active,
                   object_version.storage_state AS version_storage_state,
                   object_version.migration_status AS version_migration_status,
                   object_version.deleted AS version_deleted,
                   storage_object.provider,
                   storage_object.bucket,
                   storage_object.object_key,
                   storage_object.storage_state AS object_storage_state,
                   storage_object.migration_status AS object_migration_status,
                   storage_object.deleted AS object_deleted,
                   COALESCE(object_version.checksum, storage_object.checksum) AS checksum,
                   COALESCE(object_version.size_bytes, storage_object.size_bytes) AS size_bytes,
                   COALESCE(object_version.content_type, storage_object.content_type) AS content_type,
                   COALESCE(object_version.last_verified_at, storage_object.last_verified_at)
                       AS last_verified_at
            FROM data_file_resources file
            JOIN core_projects project
              ON project.id = file.project_id
            JOIN data_file_object_versions object_version
              ON object_version.file_id = file.id
            JOIN data_storage_objects storage_object
              ON storage_object.id = object_version.storage_object_id
            WHERE file.project_id = :projectId
              AND file.id = :fileId
              AND object_version.id = :objectVersionId
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("objectVersionId", sourceObjectVersionId), (rs, rowNum) -> {
                Timestamp verifiedAt = rs.getTimestamp("last_verified_at");
                return new PinnedObjectVersion(
                    rs.getLong("project_id"),
                    rs.getLong("file_id"),
                    rs.getString("original_name"),
                    rs.getLong("object_version_id"),
                    rs.getBoolean("object_version_active"),
                    rs.getString("version_storage_state"),
                    rs.getString("version_migration_status"),
                    rs.getBoolean("project_deleted"),
                    rs.getBoolean("file_deleted"),
                    rs.getBoolean("version_deleted"),
                    rs.getBoolean("object_deleted"),
                    normalizeProvider(rs.getString("provider"), null, null),
                    rs.getString("bucket"),
                    rs.getString("object_key"),
                    rs.getString("object_storage_state"),
                    rs.getString("object_migration_status"),
                    normalizedChecksum(rs.getString("checksum")),
                    rs.getObject("size_bytes", Long.class),
                    rs.getString("content_type"),
                    verifiedAt == null ? null : verifiedAt.toInstant()
                );
            });

        PinnedObjectVersion pinned = rows.stream().findFirst()
            .orElseThrow(() -> new BusinessException(
                "OBJECTIFIED_SOURCE_NOT_FOUND",
                "对象化源文件版本不存在或不属于当前项目。",
                HttpStatus.NOT_FOUND));
        validatePinnedObject(pinned, normalizedExpectedChecksum);

        ObjectStorageProvider provider = providerFor(pinned.provider());
        try {
            StatObjectResponse stat = provider.client().statObject(StatObjectArgs.builder()
                .bucket(pinned.bucket())
                .object(pinned.objectKey())
                .build());
            if (stat.size() != pinned.sizeBytes()) {
                throw new BusinessException(
                    "OBJECTIFIED_SOURCE_SIZE_MISMATCH",
                    "对象化源文件大小校验失败。",
                    HttpStatus.CONFLICT);
            }
            String contentType = hasText(stat.contentType())
                ? stat.contentType()
                : hasText(pinned.contentType())
                    ? pinned.contentType()
                    : "application/octet-stream";
            return new VerifiedPinnedObject(pinned, provider.client(), contentType);
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_UNAVAILABLE",
                "对象化源文件不存在或不可读取。",
                HttpStatus.PRECONDITION_FAILED);
        }
    }

    private void validatePinnedObject(
        PinnedObjectVersion pinned,
        String normalizedExpectedChecksum
    ) {
        if (pinned.projectDeleted() || pinned.fileDeleted()
            || pinned.versionDeleted() || pinned.objectDeleted()) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_LIFECYCLE_BLOCKED",
                "对象化源文件当前不可读取。",
                HttpStatus.CONFLICT);
        }
        if (!pinned.objectVersionActive()) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_NOT_ACTIVE",
                "对象化源文件不是当前 active 对象版本。",
                HttpStatus.CONFLICT);
        }
        if (!"OBJECT_STORED".equalsIgnoreCase(pinned.versionStorageState())
            || !"OBJECT_STORED".equalsIgnoreCase(pinned.objectStorageState())
            || !completedMigrationState(pinned.versionMigrationStatus())
            || !completedMigrationState(pinned.objectMigrationStatus())) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_NOT_READY",
                "对象化源文件尚未完成或需要修复。",
                HttpStatus.PRECONDITION_FAILED);
        }
        if (!"MINIO".equalsIgnoreCase(pinned.provider())) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_PROVIDER_UNSUPPORTED",
                "当前对象化源文件不在受控 MinIO 主存。",
                HttpStatus.PRECONDITION_FAILED);
        }
        if (!hasText(pinned.bucket()) || !hasText(pinned.objectKey())) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_UNAVAILABLE",
                "对象化源文件定位不完整。",
                HttpStatus.PRECONDITION_FAILED);
        }
        if (!isSha256(pinned.checksum())
            || !normalizedExpectedChecksum.equals(pinned.checksum())) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_CHECKSUM_MISMATCH",
                "对象化源文件 SHA-256 校验失败。",
                HttpStatus.CONFLICT);
        }
        if (pinned.sizeBytes() == null || pinned.sizeBytes() <= 0) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_SIZE_INVALID",
                "对象化源文件大小无效。",
                HttpStatus.CONFLICT);
        }
    }

    private void validateObjectRange(long offset, long length, long totalSizeBytes) {
        if (offset < 0 || length <= 0) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_RANGE_INVALID",
                "对象化源文件分段范围无效。",
                HttpStatus.BAD_REQUEST);
        }
        if (length > ObjectificationReadPort.MAX_RANGE_BYTES) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_RANGE_TOO_LARGE",
                "单次对象化源文件分段读取超过安全上限。",
                HttpStatus.PAYLOAD_TOO_LARGE);
        }
        if (offset >= totalSizeBytes || length > totalSizeBytes - offset) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_RANGE_NOT_SATISFIABLE",
                "对象化源文件分段范围超出文件边界。",
                HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE);
        }
    }

    private boolean completedMigrationState(String state) {
        String normalized = text(state);
        return normalized != null
            && List.of("COMPLETED", "NOT_REQUIRED").contains(normalized.toUpperCase(Locale.ROOT));
    }

    private boolean isSha256(String checksum) {
        return checksum != null && checksum.matches("[0-9a-f]{64}");
    }

    private String sourceFormat(String originalName) {
        String name = text(originalName);
        if (name == null) {
            return "UNKNOWN";
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "UNKNOWN";
        }
        String extension = name.substring(dot + 1).trim();
        if (extension.length() > 16 || !extension.matches("[A-Za-z0-9]+")) {
            return "UNKNOWN";
        }
        return extension.toUpperCase(Locale.ROOT);
    }

    private void assertSourceSnapshotMatches(
        NasSourceSnapshot binding,
        SourceFileSnapshot actual
    ) {
        if (binding.sizeBytes() != actual.sizeBytes()
            || binding.sourceMtimeMillis() != actual.sourceMtimeMillis()) {
            throw sourceSnapshotChanged();
        }
    }

    private void assertSourceSnapshotUnchanged(
        Path path,
        SourceFileSnapshot expected
    ) {
        SourceFileSnapshot current = sourceFileSnapshot(path);
        if (!expected.equals(current)) {
            throw sourceSnapshotChanged();
        }
    }

    private BusinessException sourceSnapshotChanged() {
        return new BusinessException(
            "STORAGE_SOURCE_SNAPSHOT_CHANGED",
            "NAS 来源在对象化期间发生变化，本次结果不会发布。",
            HttpStatus.CONFLICT);
    }

    private void verifyMinimalRange(
        MinioClient client,
        String bucket,
        String objectKey,
        long sizeBytes
    ) throws Exception {
        GetObjectArgs.Builder builder = GetObjectArgs.builder()
            .bucket(bucket)
            .object(objectKey);
        if (sizeBytes > 0) {
            builder.offset(0L).length(1L);
        }
        try (InputStream inputStream = client.getObject(builder.build())) {
            if (sizeBytes > 0 && inputStream.read() < 0) {
                throw new IOException("Object range returned no bytes");
            }
        }
    }

    private void markObjectRepairRequired(Long objectVersionId) {
        if (objectVersionId == null) {
            return;
        }
        jdbcTemplate.update("""
            UPDATE data_file_object_versions
            SET storage_state = 'OBJECT_REPAIR_REQUIRED',
                migration_status = 'FAILED'
            WHERE id = :objectVersionId
              AND deleted = 0
            """, new MapSqlParameterSource("objectVersionId", objectVersionId));
    }

    private BusinessException fileNotObjectified() {
        return new BusinessException(
            "FILE_NOT_OBJECTIFIED",
            "文件尚未对象化，当前不能打开、预览、下载或转换。",
            HttpStatus.PRECONDITION_FAILED);
    }

    private BusinessException objectBodyUnavailable() {
        return new BusinessException(
            "OBJECT_BODY_UNAVAILABLE",
            "对象本体不存在或不可读取，已进入修复状态；平台不会回退读取 NAS。",
            HttpStatus.PRECONDITION_FAILED);
    }

    private String detectNasContentType(Path path, FileAssetResponse file) {
        try {
            String probed = Files.probeContentType(path);
            if (hasText(probed)) {
                return probed;
            }
        } catch (IOException ignored) {
            // Fall back by extension below.
        }
        return contentTypeFrom(null, file);
    }

    private String detectLegacyNasContentType(Path path, String fileName) {
        try {
            String probed = Files.probeContentType(path);
            if (hasText(probed)) {
                return probed;
            }
        } catch (IOException ignored) {
            // Fall back to the ledger file name below.
        }
        return contentTypeFromFileName(fileName);
    }

    private static BusinessException legacyNasDownloadNotAllowed() {
        return new BusinessException(
            "LEGACY_NAS_DOWNLOAD_NOT_ALLOWED",
            "当前文件不能通过遗留 NAS 来源下载。",
            HttpStatus.PRECONDITION_FAILED
        );
    }

    private static BusinessException legacyNasSourceSnapshotChanged() {
        return new BusinessException(
            "LEGACY_NAS_SOURCE_SNAPSHOT_CHANGED",
            "NAS 来源已变化，请刷新文件状态后重试。",
            HttpStatus.CONFLICT
        );
    }

    private Long readableSize(Path path) {
        try {
            return Files.size(path);
        } catch (IOException exception) {
            throw new BusinessException("ASSET_FILE_NOT_READABLE", "文件大小读取失败", HttpStatus.PRECONDITION_FAILED);
        }
    }

    private String contentTypeFrom(String contentType, FileAssetResponse file) {
        if (hasText(contentType)) {
            return contentType;
        }
        return contentTypeFromFileName(file.fileName());
    }

    private String contentTypeFromFileName(String fileName) {
        return switch (extensionOf(fileName)) {
            case ".pdf" -> "application/pdf";
            case ".png" -> "image/png";
            case ".jpg", ".jpeg" -> "image/jpeg";
            case ".webp" -> "image/webp";
            case ".gif" -> "image/gif";
            case ".bmp" -> "image/bmp";
            case ".svg" -> "image/svg+xml";
            default -> "application/octet-stream";
        };
    }

    private StoredObjectStatus activeObjectStatus(Long fileId) {
        List<StoredObjectStatus> rows = jdbcTemplate.query("""
            SELECT fov.id AS object_version_id, so.provider,
                   fov.storage_state, fov.migration_status,
                   COALESCE(fov.checksum, so.checksum) AS checksum,
                   COALESCE(fov.size_bytes, so.size_bytes) AS size_bytes,
                   COALESCE(fov.last_verified_at, so.last_verified_at) AS last_verified_at
            FROM data_file_object_versions fov
            JOIN data_storage_objects so ON so.id = fov.storage_object_id AND so.deleted = 0
            WHERE fov.file_id = :fileId
              AND fov.active = 1
              AND fov.deleted = 0
            ORDER BY fov.id DESC
            LIMIT 1
            """, new MapSqlParameterSource("fileId", fileId), (rs, rowNum) -> {
            Timestamp verifiedAt = rs.getTimestamp("last_verified_at");
            return new StoredObjectStatus(
                rs.getLong("object_version_id"),
                rs.getString("provider"),
                rs.getString("storage_state"),
                rs.getString("migration_status"),
                rs.getString("checksum"),
                rs.getObject("size_bytes") == null ? null : rs.getLong("size_bytes"),
                verifiedAt == null ? null : verifiedAt.toInstant()
            );
        });
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private boolean isObjectReadable(StorageReference reference, Long expectedSizeBytes) {
        if (reference == null || "NAS".equals(reference.provider())) {
            return false;
        }
        try {
            ObjectProbeResult probe = probeObject(reference.provider(), reference.bucket(), reference.objectKey(), expectedSizeBytes);
            return probe.verified();
        } catch (BusinessException exception) {
            return false;
        }
    }

    private ReusableProjectObject reusableProjectObject(
        Long projectId,
        Long sourceFileId,
        ObjectStorageProvider provider,
        String checksum,
        Long sizeBytes
    ) {
        if (projectId == null || sourceFileId == null || normalizeSha256(checksum) == null
            || sizeBytes == null || sizeBytes < 0) {
            return null;
        }
        List<ReusableProjectObject> candidates = jdbcTemplate.query("""
            SELECT DISTINCT object.id, object.provider, object.bucket, object.object_key,
                   object.etag, object.content_type, object.last_verified_at
            FROM data_storage_objects object
            JOIN data_file_object_versions version
              ON version.storage_object_id = object.id
             AND version.active = 1
             AND version.deleted = 0
             AND version.storage_state = 'OBJECT_STORED'
            JOIN data_file_resources file
              ON file.id = version.file_id
             AND file.project_id = :projectId
             AND file.id <> :sourceFileId
             AND file.deleted = 0
            WHERE object.provider = :provider
              AND object.deleted = 0
              AND object.storage_state = 'OBJECT_STORED'
              AND object.checksum REGEXP '^[0-9a-fA-F]{64}$'
              AND LOWER(object.checksum) = :checksum
              AND object.size_bytes = :sizeBytes
              AND NOT EXISTS (
                  SELECT 1
                  FROM data_file_object_versions foreign_version
                  JOIN data_file_resources foreign_file
                    ON foreign_file.id = foreign_version.file_id
                  WHERE foreign_version.storage_object_id = object.id
                    AND foreign_version.deleted = 0
                    AND foreign_file.project_id <> :projectId
              )
            ORDER BY object.last_verified_at DESC, object.id
            LIMIT 3
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("sourceFileId", sourceFileId)
            .addValue("provider", provider.providerCode())
            .addValue("checksum", checksum.toLowerCase(Locale.ROOT))
            .addValue("sizeBytes", sizeBytes), (rs, rowNum) -> new ReusableProjectObject(
            rs.getLong("id"),
            rs.getString("provider"),
            rs.getString("bucket"),
            rs.getString("object_key"),
            rs.getString("etag"),
            rs.getString("content_type")));
        for (ReusableProjectObject candidate : candidates) {
            try {
                StatObjectResponse stat = provider.client().statObject(StatObjectArgs.builder()
                    .bucket(candidate.bucket())
                    .object(candidate.objectKey())
                    .build());
                if (stat.size() != sizeBytes) {
                    continue;
                }
                verifyMinimalRange(
                    provider.client(), candidate.bucket(), candidate.objectKey(), stat.size());
                String objectChecksum = sha256Object(
                    provider.client(), candidate.bucket(), candidate.objectKey());
                if (checksum.equalsIgnoreCase(objectChecksum)) {
                    return new ReusableProjectObject(
                        candidate.storageObjectId(),
                        candidate.provider(),
                        candidate.bucket(),
                        candidate.objectKey(),
                        stat.etag(),
                        hasText(stat.contentType())
                            ? stat.contentType() : candidate.contentType());
                }
            } catch (Exception ignored) {
                // A stale candidate is skipped; upload remains the safe fallback.
            }
        }
        return null;
    }

    private String normalizeSha256(String checksum) {
        if (checksum == null || !checksum.matches("^[0-9a-fA-F]{64}$")) {
            return null;
        }
        return checksum.toLowerCase(Locale.ROOT);
    }

    private MigrationStatus latestMigrationStatus(Long fileId) {
        List<MigrationStatus> rows = jdbcTemplate.query("""
            SELECT migration_status, last_verified_at
            FROM data_object_migration_tasks
            WHERE file_id = :fileId
              AND deleted = 0
            ORDER BY id DESC
            LIMIT 1
            """, new MapSqlParameterSource("fileId", fileId), (rs, rowNum) -> {
            Timestamp verifiedAt = rs.getTimestamp("last_verified_at");
            return new MigrationStatus(
                rs.getString("migration_status"),
                verifiedAt == null ? null : verifiedAt.toInstant()
            );
        });
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private String normalizeProvider(String primary, String fallback, String storagePath) {
        String lower = storagePath == null ? "" : storagePath.toLowerCase(Locale.ROOT);
        if (lower.startsWith("minio://")) return "MINIO";
        if (lower.startsWith("s3://") || lower.startsWith("oss://")) return "S3_COMPATIBLE";
        String provider = text(primary);
        if (provider == null) provider = text(fallback);
        if (provider != null) {
            String normalized = provider.toUpperCase(Locale.ROOT);
            if ("S3".equals(normalized) || "OSS".equals(normalized)) return "S3_COMPATIBLE";
            if ("MINIO".equals(normalized) || "S3_COMPATIBLE".equals(normalized) || "NAS".equals(normalized)) return normalized;
        }
        return "NAS";
    }

    private String normalizeTargetProvider(String value) {
        String normalized = text(value);
        if (normalized == null) return "MINIO";
        normalized = normalized.toUpperCase(Locale.ROOT);
        if ("S3".equals(normalized) || "OSS".equals(normalized)) return "S3_COMPATIBLE";
        if (!List.of("MINIO", "S3_COMPATIBLE").contains(normalized)) {
            throw new BusinessException("STORAGE_MIGRATION_TARGET_PROVIDER_INVALID",
                "对象存储目标只能是 MINIO 或 S3_COMPATIBLE", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private String safeStorageState(String value, String fallback) {
        String normalized = text(value);
        if (normalized == null) return fallback;
        return switch (normalized.toUpperCase(Locale.ROOT)) {
            case "NAS_ONLY", "MIGRATION_PENDING", "OBJECT_STORED", "MIGRATION_FAILED",
                 "OBJECT_UNREADABLE", "OBJECT_REPAIR_REQUIRED" -> normalized.toUpperCase(Locale.ROOT);
            case "MIGRATION_PARTIAL" -> "MIGRATION_PENDING";
            default -> fallback;
        };
    }

    private String safeMigrationStatus(String value, String fallback) {
        String normalized = text(value);
        if (normalized == null) return fallback;
        return normalized.toUpperCase(Locale.ROOT);
    }

    private boolean isObjectProvider(String provider) {
        return "MINIO".equals(provider) || "S3_COMPATIBLE".equals(provider);
    }

    private String extensionOf(String fileName) {
        if (fileName == null) return "";
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot).toLowerCase(Locale.ROOT);
    }

    private String stableObjectKey(FileAssetResponse file, String checksum) {
        String safeName = file.fileName() == null || file.fileName().isBlank()
            ? "file-" + file.fileId()
            : file.fileName().replaceAll("[\\\\/\\p{Cntrl}]+", "_");
        return "projects/" + file.projectId() + "/files/" + file.fileId() + "/" + checksum + "/" + safeName;
    }

    private void removeObjectQuietly(MinioClient client, String bucket, String objectKey) {
        try {
            client.removeObject(RemoveObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .build());
        } catch (Exception ignored) {
            // A failed, uncommitted write is never made visible by database metadata.
        }
    }

    private String sha256File(Path path) {
        try (InputStream inputStream = Files.newInputStream(path)) {
            return sha256Stream(inputStream);
        } catch (IOException exception) {
            throw new BusinessException("ASSET_FILE_NOT_READABLE", "文件不存在或不可读取", HttpStatus.PRECONDITION_FAILED);
        }
    }

    private String sha256Object(MinioClient client, String bucket, String objectKey) {
        try (InputStream inputStream = client.getObject(GetObjectArgs.builder()
            .bucket(bucket)
            .object(objectKey)
            .build())) {
            return sha256Stream(inputStream);
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BusinessException("STORAGE_MIGRATION_CHECKSUM_FAILED",
                "对象存储校验值读取失败", HttpStatus.PRECONDITION_FAILED);
        }
    }

    private String sha256Stream(InputStream inputStream) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = inputStream.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
            return hex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new BusinessException("STORAGE_MIGRATION_CHECKSUM_FAILED",
                "文件校验值计算失败", HttpStatus.PRECONDITION_FAILED);
        }
    }

    private String sha256Text(String value) {
        if (value == null) return null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return hex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new BusinessException("STORAGE_MIGRATION_CHECKSUM_FAILED",
                "文件校验值计算失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private String hex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            builder.append(String.format("%02x", b));
        }
        return builder.toString();
    }

    private String text(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String normalizedChecksum(String value) {
        String normalized = text(value);
        if (normalized == null) {
            return null;
        }
        normalized = normalized.toLowerCase(Locale.ROOT);
        return normalized.startsWith("sha256:") ? normalized.substring("sha256:".length()) : normalized;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    public boolean objectFirstReadEnabled() {
        StorageProperties.ReadPolicy policy = storageProperties.getReadPolicy();
        return policy == null || policy.isObjectFirstEnabled();
    }

    public boolean nasFallbackEnabled() {
        return false;
    }

    public record ReadDecision(
        String storageStatus,
        String readSource,
        Boolean fallbackUsed,
        String fallbackReason,
        String storageHealth,
        Boolean objectReadable,
        String userMessage,
        Long objectVersionId,
        String objectChecksum
    ) {
    }

    public record StoredResource(
        Resource resource,
        String contentType,
        Long contentLength,
        String provider,
        String storageStatus,
        String readSource,
        Boolean fallbackUsed,
        String fallbackReason,
        String storageHealth,
        Boolean objectReadable,
        String userMessage
    ) {
    }

    public record StoredRangeResource(
        Resource resource,
        String contentType,
        long totalLength,
        long offset,
        long contentLength
    ) {
    }

    public record LegacyNasDownloadSnapshot(
        Long sourceBindingId,
        Long sourceBindingRowVersion,
        Long sizeBytes,
        Long sourceMtimeMillis,
        ReadDecision readDecision
    ) {
    }

    public record ObjectMirrorResult(
        String provider,
        String bucket,
        String objectKey,
        String etag,
        String checksum,
        String contentType,
        Long sizeBytes,
        String sourceProvider,
        String sourceUriDigest,
        String sourcePathDigest,
        Instant verifiedAt,
        Long sourceBindingId,
        Long sourceMtimeMillis,
        Long sourceBindingRowVersion,
        Long reusedStorageObjectId
    ) {
        public ObjectMirrorResult(
            String provider,
            String bucket,
            String objectKey,
            String etag,
            String checksum,
            String contentType,
            Long sizeBytes,
            String sourceProvider,
            String sourceUriDigest,
            String sourcePathDigest,
            Instant verifiedAt
        ) {
            this(
                provider, bucket, objectKey, etag, checksum, contentType, sizeBytes,
                sourceProvider, sourceUriDigest, sourcePathDigest, verifiedAt,
                null, null, null, null);
        }
    }

    public record ObjectProbeResult(
        boolean verified,
        boolean readable,
        boolean missing,
        Long actualSizeBytes,
        String etag,
        String failureReason
    ) {
    }

    public record ObjectWriteResult(
        String provider,
        String bucket,
        String objectKey,
        String etag,
        String checksum,
        String contentType,
        Long sizeBytes,
        String sourceUriDigest,
        Instant verifiedAt
    ) {
    }

    public record MobileUploadObjectPlan(
        MobileUploadArtifactReference quarantine,
        MobileUploadArtifactReference promoted
    ) {
    }

    public record MobileUploadArtifactReference(
        String role,
        String provider,
        String bucket,
        String objectKey,
        String objectKeyDigest
    ) {
    }

    private record StorageReference(String provider, String bucket, String objectKey, String rawReference) {
    }

    private record ReusableProjectObject(
        Long storageObjectId,
        String provider,
        String bucket,
        String objectKey,
        String etag,
        String contentType
    ) {
    }

    private record ObjectLocation(String bucket, String objectKey) {
    }

    private record ObjectStorageProvider(String providerCode, MinioClient client) {
    }

    private record StoredObjectStatus(
        Long objectVersionId,
        String provider,
        String storageState,
        String migrationStatus,
        String checksum,
        Long sizeBytes,
        Instant lastVerifiedAt
    ) {
    }

    private record ExactObjectVersion(
        Long objectVersionId,
        Long storageObjectId,
        String checksum,
        String contentType,
        Long sizeBytes,
        String storageState,
        boolean versionDeleted,
        boolean objectDeleted
    ) {
    }

    private record PinnedObjectVersion(
        long projectId,
        long fileId,
        String originalName,
        long objectVersionId,
        boolean objectVersionActive,
        String versionStorageState,
        String versionMigrationStatus,
        boolean projectDeleted,
        boolean fileDeleted,
        boolean versionDeleted,
        boolean objectDeleted,
        String provider,
        String bucket,
        String objectKey,
        String objectStorageState,
        String objectMigrationStatus,
        String checksum,
        Long sizeBytes,
        String contentType,
        Instant lastVerifiedAt
    ) {
    }

    private record VerifiedPinnedObject(
        PinnedObjectVersion pinned,
        MinioClient client,
        String contentType
    ) {
    }

    private record NasSourceSnapshot(
        Long id,
        String sourceLocator,
        String sourcePathDigest,
        long sizeBytes,
        long sourceMtimeMillis,
        String sourceState,
        String authorityMode,
        String contentState,
        int stableObservationCount,
        long rowVersion
    ) {
    }

    private record SourceFileSnapshot(long sizeBytes, long sourceMtimeMillis) {
    }

    private record MigrationStatus(String migrationStatus, Instant lastVerifiedAt) {
    }
}
