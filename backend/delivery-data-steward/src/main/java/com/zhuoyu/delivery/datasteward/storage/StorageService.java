package com.zhuoyu.delivery.datasteward.storage;

import com.zhuoyu.delivery.datasteward.maintenance.FileWork;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileStorageStatusResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageProviderHealthResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageProviderReadinessResponse;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantRejectedException;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantValidator;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceRangePermit;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import io.minio.BucketExistsArgs;
import io.minio.CopyObjectArgs;
import io.minio.CopySource;
import io.minio.Directive;
import io.minio.ComposeObjectArgs;
import io.minio.ComposeSource;
import io.minio.GetBucketVersioningArgs;
import io.minio.GetObjectArgs;
import io.minio.ListObjectsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.ObjectWriteResponse;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.Result;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.Item;
import io.minio.messages.VersioningConfiguration;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import okhttp3.OkHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceBinding;

@Service
@FileWork(FileWorkGate.Kind.SOURCE_IO)
public class StorageService implements ObjectificationReadPort {

    private static final String EXACT_SOURCE_ETAG_PREFIX = "etag:";

    private static final String MOBILE_UPLOAD_ARTIFACT_DIGEST_DOMAIN =
        "zhuoyu:mobile-upload-artifact:v1\u0000";
    private static final long MOBILE_UPLOAD_MAX_BYTES = 100L * 1024 * 1024;
    private static final Set<String> MOBILE_UPLOAD_CONTENT_TYPES = Set.of(
        "image/jpeg",
        "image/png",
        "image/heic",
        "image/heif",
        "application/pdf",
        "application/octet-stream",
        "text/plain",
        "application/zip",
        "application/ifc",
        "application/msword",
        "application/vnd.ms-excel",
        "application/vnd.ms-powerpoint",
        "application/vnd.autodesk.revit",
        "application/vnd.microsoft.portable-executable",
        "application/vnd.android.package-archive",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/x-7z-compressed",
        "application/vnd.rar",
        "application/x-ole-storage",
        "image/vnd.dwg"
    );
    private static final Logger LOGGER =
        LoggerFactory.getLogger(StorageService.class);
    private static final Set<String> VERIFIED_BIM_ARTIFACT_MIME_TYPES = Set.of(
        "application/vnd.zhuoyu.bim.fragments",
        "application/json",
        "image/png"
    );
    private static final List<String> VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER = List.of(
        "FRAGMENTS_MODEL",
        "PROPERTIES",
        "RELATIONS",
        "COMPONENT_INDEX",
        "MODEL_METADATA",
        "QUALITY_REPORT",
        "THUMBNAIL_IMAGE",
        "PREVIEW_IMAGE",
        "MANIFEST"
    );
    private static final Set<String> VERIFIED_BIM_ARTIFACT_V2_SLOTS = Set.copyOf(
        VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER
    );
    private static final String BIM_ARTIFACT_BUCKET_SUFFIX = "-bim-lw";
    private static final int BIM_ARTIFACT_VERSION_RECOVERY_LIMIT = 32;
    private static final int BIM_ARTIFACT_RECOVERY_BATCH_SIZE = 25;
    private static final Duration BIM_ARTIFACT_REMOTE_CALL_TIMEOUT =
        Duration.ofMinutes(15);
    private static final Duration BIM_ARTIFACT_WRITE_INTENT_MIN_CUTOFF =
        BIM_ARTIFACT_REMOTE_CALL_TIMEOUT.multipliedBy(8);
    private static final Duration BIM_ARTIFACT_STAGED_MIN_CUTOFF =
        Duration.ofHours(24);

    private final OkHttpClient objectStorageTransport = new OkHttpClient.Builder()
        .connectTimeout(Duration.ofSeconds(3))
        .readTimeout(Duration.ofMinutes(5))
        .writeTimeout(Duration.ofMinutes(10))
        .build();
    private final StorageProperties storageProperties;
    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final TransactionTemplate durableLedgerTransaction;
    private final ExactSourceGrantValidator exactSourceGrantValidator;
    private com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupKeyRetirementPort keyRetirement =
        (provider,bucket,key) -> false;

    @Autowired(required = false)
    public void setNasCopyCleanupKeyRetirementPort(
        com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupKeyRetirementPort keyRetirement
    ) {
        this.keyRetirement = Objects.requireNonNull(keyRetirement);
    }

    private final StorageMultipartUploadPolicy multipartUploadPolicy = new StorageMultipartUploadPolicy();

    public StorageService(StorageProperties storageProperties, NamedParameterJdbcTemplate jdbcTemplate) {
        this(storageProperties, jdbcTemplate, (TransactionTemplate) null);
    }

    public StorageService(
        StorageProperties storageProperties,
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager
    ) {
        this(
            storageProperties,
            jdbcTemplate,
            transactionManager,
            Optional.empty()
        );
    }

    @Autowired
    StorageService(
        StorageProperties storageProperties,
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager,
        Optional<ExactSourceGrantValidator> exactSourceGrantValidator
    ) {
        this(
            storageProperties,
            jdbcTemplate,
            requiresNewTemplate(transactionManager),
            exactSourceGrantValidator.orElseGet(
                ExactSourceGrantValidator::failClosed
            )
        );
    }

    private StorageService(
        StorageProperties storageProperties,
        NamedParameterJdbcTemplate jdbcTemplate,
        TransactionTemplate durableLedgerTransaction
    ) {
        this(
            storageProperties,
            jdbcTemplate,
            durableLedgerTransaction,
            ExactSourceGrantValidator.failClosed()
        );
    }

    StorageService(
        StorageProperties storageProperties,
        NamedParameterJdbcTemplate jdbcTemplate,
        TransactionTemplate durableLedgerTransaction,
        ExactSourceGrantValidator exactSourceGrantValidator
    ) {
        this.storageProperties = storageProperties;
        this.jdbcTemplate = jdbcTemplate;
        this.durableLedgerTransaction = durableLedgerTransaction;
        this.exactSourceGrantValidator = Objects.requireNonNull(
            exactSourceGrantValidator,
            "exactSourceGrantValidator"
        );
    }

    private static TransactionTemplate requiresNewTemplate(
        PlatformTransactionManager transactionManager
    ) {
        TransactionTemplate transaction = new TransactionTemplate(
            Objects.requireNonNull(transactionManager, "transactionManager")
        );
        transaction.setPropagationBehavior(
            TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
        return transaction;
    }

    @Override
    public ObjectifiedSource describe(ExactSourceGrant grant) {
        ExactSourceGrant safe = validateGrantDescription(grant);
        try {
            VerifiedPinnedObject verified = verifyPinnedObject(safe);
            PinnedObjectVersion pinned = verified.pinned();
            return new ObjectifiedSource(
                pinned.projectId(),
                pinned.fileId(),
                pinned.revisionId(),
                pinned.sourceRevisionObjectId(),
                pinned.objectVersionId(),
                pinned.storageObjectId(),
                pinned.physicalObjectVersionId(),
                pinned.checksum(),
                pinned.sizeBytes(),
                verified.contentType(),
                sourceFormat(pinned.originalName()),
                pinned.lastVerifiedAt()
            );
        } catch (RuntimeException failure) {
            try {
                exactSourceGrantValidator.invalidate(safe);
            } catch (RuntimeException invalidationFailure) {
                failure.addSuppressed(invalidationFailure);
            }
            throw failure;
        }
    }

    @Override
    public ObjectRange openRange(
        ExactSourceGrant grant,
        long offset,
        long length
    ) {
        ExactSourceGrant safe = Objects.requireNonNull(grant, "grant");
        ExactSourceRangePermit permit = authorizeGrantRange(
            safe,
            offset,
            length
        );
        try {
            VerifiedPinnedObject verified = verifyPinnedObject(safe);
            PinnedObjectVersion pinned = verified.pinned();
            validateObjectRange(offset, length, pinned.sizeBytes());
            InputStream stream = verified.client().getObject(
                exactSourceGetObjectArgs(verified.pinned(), offset, length)
            );
            return new ObjectRange(
                new GrantRangeInputStream(stream, length, permit),
                pinned.projectId(),
                pinned.fileId(),
                pinned.revisionId(),
                pinned.sourceRevisionObjectId(),
                pinned.objectVersionId(),
                pinned.storageObjectId(),
                pinned.physicalObjectVersionId(),
                pinned.sizeBytes(),
                offset,
                length,
                verified.contentType(),
                sourceFormat(pinned.originalName()),
                pinned.checksum()
            );
        } catch (Exception exception) {
            permit.close();
            if (exception instanceof BusinessException businessException) {
                throw businessException;
            }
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
        return openStoredObject(storageObjectId, fallbackContentType, null);
    }

    private StoredResource openStoredObject(Long storageObjectId, String fallbackContentType,
                                            ExactObjectVersion fixedVersion) {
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
            if (fixedVersion != null && fixedVersion.sizeBytes() != null && fixedVersion.sizeBytes() >= 0
                && stat.size() != fixedVersion.sizeBytes()) {
                if (stat.size() < 0 || !hasText(stat.etag()) || !hasText(stat.headers().get("x-amz-request-id"))) {
                    throw fixedVersionReadUnavailable();
                }
                throw recordFixedVersionRepair(fixedVersion);
            }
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
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            if (fixedVersion != null) {
                if (confirmedMissingObject(exception)) {
                    throw recordFixedVersionRepair(fixedVersion);
                }
                throw fixedVersionReadUnavailable();
            }
            throw new BusinessException("ASSET_OBJECT_NOT_READABLE",
                "预览产物不存在或不可读取。", HttpStatus.PRECONDITION_FAILED);
        }
    }

    public StoredRangeResource openExactStoredObjectRange(
        Long storageObjectId,
        String fallbackContentType,
        Long expectedTotalLength,
        String expectedChecksum,
        Long requestedOffset,
        Long requestedLength
    ) {
        return openExactStoredObjectRange(
            storageObjectId, fallbackContentType, expectedTotalLength, expectedChecksum,
            requestedOffset, requestedLength, null, false
        );
    }

    public StoredRangeResource openExactFileTaskZipObjectRange(
        Long storageObjectId,
        String fallbackContentType,
        Long expectedTotalLength,
        String expectedChecksum,
        Long requestedOffset,
        Long requestedLength
    ) {
        return openExactStoredObjectRange(
            storageObjectId, fallbackContentType, expectedTotalLength, expectedChecksum,
            requestedOffset, requestedLength, "FILE_TASK_ZIP", true
        );
    }

    private StoredRangeResource openExactStoredObjectRange(
        Long storageObjectId,
        String fallbackContentType,
        Long expectedTotalLength,
        String expectedChecksum,
        Long requestedOffset,
        Long requestedLength,
        String requiredSourceProvider,
        boolean allowNonVersionedObject
    ) {
        ExactStoredObjectReference reference = jdbcTemplate.query("""
            SELECT provider, bucket, object_key, object_version, checksum, etag,
                   source_provider
            FROM data_storage_objects
            WHERE id = :storageObjectId
              AND deleted = 0
              AND storage_state = 'OBJECT_STORED'
            """, new MapSqlParameterSource("storageObjectId", storageObjectId), (rs, rowNum) ->
            new ExactStoredObjectReference(
                rs.getString("provider"), rs.getString("bucket"),
                rs.getString("object_key"), rs.getString("object_version"),
                rs.getString("checksum"), rs.getString("etag"),
                rs.getString("source_provider")
            )).stream().findFirst()
            .orElseThrow(() -> new BusinessException("ASSET_OBJECT_NOT_READABLE",
                "预览产物不存在或不可读取。", HttpStatus.PRECONDITION_FAILED));
        ObjectStorageProvider provider = providerFor(reference.provider());
        try {
            if (requiredSourceProvider != null
                && !requiredSourceProvider.equals(reference.sourceProvider())) {
                throw new BusinessException("ASSET_OBJECT_NOT_READABLE",
                    "预览产物不存在或不可读取。", HttpStatus.PRECONDITION_FAILED);
            }
            String versionId = text(reference.objectVersionId());
            if (versionId == null && !allowNonVersionedObject) {
                throw new BusinessException("ASSET_OBJECT_NOT_READABLE",
                    "预览产物不存在或不可读取。", HttpStatus.PRECONDITION_FAILED);
            }
            String checksum = normalizedChecksum(expectedChecksum);
            String ledgerEtag = normalizeEtag(reference.etag());
            if (!isSha256(checksum) || !checksum.equals(normalizedChecksum(reference.checksum()))) {
                throw new BusinessException("ASSET_OBJECT_NOT_READABLE",
                    "预览产物不存在或不可读取。", HttpStatus.PRECONDITION_FAILED);
            }
            if (ledgerEtag == null) {
                throw new BusinessException("ASSET_OBJECT_NOT_READABLE",
                    "预览产物不存在或不可读取。", HttpStatus.PRECONDITION_FAILED);
            }
            StatObjectResponse stat = provider.client().statObject(statObjectArgs(
                reference.bucket(), reference.objectKey(), versionId
            ));
            requireExpectedTotalLength(expectedTotalLength, stat.size());
            if (!Objects.equals(versionId, text(stat.versionId()))
                || !ledgerEtag.equals(normalizeEtag(stat.etag()))) {
                throw new BusinessException("ASSET_OBJECT_NOT_READABLE",
                    "预览产物不存在或不可读取。", HttpStatus.PRECONDITION_FAILED);
            }
            long offset = requestedOffset == null ? 0L : requestedOffset;
            long length = requestedLength == null ? stat.size() : requestedLength;
            if (offset < 0 || length <= 0 || offset >= stat.size() || length > stat.size() - offset) {
                throw new BusinessException("ASSET_OBJECT_RANGE_NOT_SATISFIABLE",
                    "预览产物分段范围无效。", HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE);
            }
            String contentType = hasText(stat.contentType()) ? stat.contentType()
                : hasText(fallbackContentType) ? fallbackContentType : "application/octet-stream";
            GetObjectArgs.Builder get = GetObjectArgs.builder()
                .bucket(reference.bucket()).object(reference.objectKey())
                .offset(offset).length(length);
            if (versionId != null) {
                get.versionId(versionId);
            }
            return new StoredRangeResource(
                new InputStreamResource(provider.client().getObject(get.build())),
                contentType, stat.size(), offset, length
            );
        } catch (BusinessException exception) {
            throw exception;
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
        return openStoredObject(version.storageObjectId(),
            hasText(version.contentType()) ? version.contentType() : fallbackContentType, version);
    }

    private boolean confirmedMissingObject(Exception failure) {
        if (!(failure instanceof ErrorResponseException response)
            || response.response() == null || response.response().code() != 404
            || response.errorResponse() == null) {
            return false;
        }
        var error = response.errorResponse();
        // A generic gateway 404 can be translated to NoSuchKey by the S3 client.
        if (!hasText(error.requestId()) && !hasText(response.response().header("x-amz-request-id"))) {
            return false;
        }
        return "NoSuchKey".equals(error.code()) || "NoSuchObject".equals(error.code())
            || "NoSuchVersion".equals(error.code());
    }

    private BusinessException recordFixedVersionRepair(ExactObjectVersion version) {
        int changed = jdbcTemplate.update("""
            UPDATE data_file_object_versions
            SET storage_state = 'OBJECT_REPAIR_REQUIRED', migration_status = 'FAILED'
            WHERE id = :objectVersionId AND storage_object_id = :storageObjectId
              AND deleted = 0 AND storage_state = 'OBJECT_STORED'
            """, new MapSqlParameterSource("objectVersionId", version.objectVersionId())
            .addValue("storageObjectId", version.storageObjectId()));
        if (changed == 0) {
            return new BusinessException("STORAGE_OBJECT_VERSION_NOT_READABLE",
                "固定对象版本状态已变更，请刷新后重试。", HttpStatus.CONFLICT);
        }
        return objectBodyUnavailable();
    }

    private static BusinessException fixedVersionReadUnavailable() {
        return new BusinessException("STORAGE_OBJECT_READ_TEMPORARILY_UNAVAILABLE",
            "暂时无法从对象存储读取文件，请稍后重试。", HttpStatus.SERVICE_UNAVAILABLE);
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
        return mirrorNasFileToObject(file,targetProvider,null);
    }

    public NasDirectoryManifest storeNasDirectoryManifest(long project,String run,long generation,
                                                         java.nio.file.Path payload,long size,String checksum) {
        if(project<1 || generation<1 || run==null || !run.matches("nsr_[a-f0-9-]{36}")
            || size<1 || size>128L*1024*1024 || checksum==null || !checksum.matches("[a-f0-9]{64}"))
            throw new BusinessException("NAS_INTAKE_MANIFEST_INVALID","目录清单无效",HttpStatus.CONFLICT);
        var provider=providerFor("MINIO");
        String bucket=defaultBucket("MINIO");
        String key="nas-directory-manifests/"+project+"/"+generation+"/"+run+"/"+checksum+".jsonl";
        try {
            ensureBucket(provider.client(),bucket);
            var existing=probeObject("MINIO",bucket,key,size);
            if(!existing.verified()) {
                if(!existing.missing()) throw new BusinessException("NAS_INTAKE_MANIFEST_CONFLICT","目录清单对象不一致",HttpStatus.CONFLICT);
                try(var input=java.nio.file.Files.newInputStream(payload)) {
                    multipartUploadPolicy.upload(provider.client(),bucket,key,"application/x-ndjson",input,size);
                }
            }
            var stat=provider.client().statObject(StatObjectArgs.builder().bucket(bucket).object(key).build());
            if(stat.size()!=size || !checksum.equals(sha256Object(provider.client(),bucket,key)))
                throw new BusinessException("NAS_INTAKE_MANIFEST_CONFLICT","目录清单对象验证失败",HttpStatus.CONFLICT);
            verifyMinimalRange(provider.client(),bucket,key,size);
            return new NasDirectoryManifest(bucket,key,checksum,size);
        } catch(BusinessException failure) {throw failure;}
        catch(Exception failure) {throw new BusinessException("NAS_INTAKE_MANIFEST_UNAVAILABLE","目录清单保存暂时不可用",HttpStatus.SERVICE_UNAVAILABLE);}
    }

    public record NasDirectoryManifest(String bucket,String objectKey,String checksum,long sizeBytes) {
        @Override public String toString(){return "NasDirectoryManifest[private]";}
    }

    public ObjectMirrorResult mirrorNasFileToObject(FileAssetResponse file, String targetProvider,
        com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.VerifiedContent verified) {
        if (verified == null) {
            throw new BusinessException("STORAGE_CONTENT_SCANNER_UNAVAILABLE",
                "缺少源内容安全证明，本次不会建立对象镜像。", HttpStatus.PRECONDITION_FAILED);
        }
        String providerCode = normalizeTargetProvider(targetProvider);
        ObjectStorageProvider provider = verified.projectIntake() && "NOT_SCANNED".equals(verified.scanState())
            ? providerFor(providerCode,nasIntakeRemoteCallTimeout(verified.proof().sizeBytes()))
            : providerFor(providerCode);
        String bucket = defaultBucket(providerCode);
        NasSourceSnapshot binding = requireObjectificationSourceSnapshot(file.fileId(),verified.allowsInSync());
        StorageReference sourceReference = new StorageReference(
            "NAS", null, null, binding.sourceLocator());
        Path sourcePath = resolveNasPath(sourceReference);
        SourceFileSnapshot before = sourceFileSnapshot(sourcePath);
        assertSourceSnapshotMatches(binding, before);
        verified.requireTarget(file.projectId(),file.fileId(),binding.id(),binding.rowVersion(),
            binding.sizeBytes(),binding.sourceMtimeMillis());
        if("IN_SYNC".equals(binding.contentState()) && verified.allowsInSync()
            && (file.sizeBytes()==null || file.sizeBytes()!=verified.proof().sizeBytes()
                || !verified.proof().checksum().equalsIgnoreCase(file.checksum()))) {
            throw new BusinessException("STORAGE_CONTENT_SOURCE_CHANGED",
                "修复源与当前文件内容不一致，本次不会建立对象镜像。",HttpStatus.PRECONDITION_FAILED);
        }
        verified.requireCurrentSource();
        String checksum = verified.proof().checksum();
        assertSourceSnapshotUnchanged(sourcePath, before);
        Long sizeBytes = before.sizeBytes();
        String contentType = verified.contentType();
        boolean[] retiredCandidate = { false };
        ReusableProjectObject reusable = reusableProjectObject(
            file.projectId(), file.fileId(), provider, checksum, sizeBytes, retiredCandidate);
        if (reusable != null) {
            assertSourceSnapshotUnchanged(sourcePath, before);
            verified.requireCurrentSource();
            return new ObjectMirrorResult(
                providerCode,
                reusable.bucket(),
                reusable.objectKey(),
                reusable.etag(),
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
                reusable.storageObjectId()
            );
        }
        String objectKey = unretiredMirrorKey(providerCode, bucket,
            retiredCandidate[0] ? ObjectPrimaryObjectKey.create() : stableObjectKey(file, checksum));
        boolean uploaded = false;
        try {
            ensureBucket(provider.client(), bucket);
            objectKey = unretiredMirrorKey(providerCode, bucket, objectKey);
            ObjectProbeResult existing = probeObject(
                providerCode, bucket, objectKey, sizeBytes);
            if (mirrorKeyRetired(providerCode, bucket, objectKey)) {
                objectKey = unretiredMirrorKey(providerCode, bucket, ObjectPrimaryObjectKey.create());
                existing = new ObjectProbeResult(false, false, true, null, null, "MISSING");
            }
            if (existing.verified()) {
                String existingChecksum = sha256Object(
                    provider.client(), bucket, objectKey);
                assertSourceSnapshotUnchanged(sourcePath, before);
                if (checksum.equalsIgnoreCase(existingChecksum)
                    && !mirrorKeyRetired(providerCode, bucket, objectKey)) {
                    verified.requireCurrentSource();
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
            if (mirrorKeyRetired(providerCode, bucket, objectKey)) {
                objectKey = unretiredMirrorKey(providerCode, bucket, ObjectPrimaryObjectKey.create());
                existing = new ObjectProbeResult(false, false, true, null, null, "MISSING");
            }
            if(!existing.missing()) {
                throw new BusinessException("STORAGE_MIGRATION_VERIFY_FAILED",
                    "目标对象已存在但未通过校验，本次不会覆盖或删除。",HttpStatus.PRECONDITION_FAILED);
            }
            try (InputStream inputStream = verified.openUploadStream()) {
                objectKey = unretiredMirrorKey(providerCode, bucket, objectKey);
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
            verified.requireCurrentSource();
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

    public ObjectWriteResult writeResumableUploadPart(
        String sessionId,
        Long entryId,
        int partNumber,
        String checksum,
        String contentType,
        long sizeBytes,
        InputStream inputStream
    ) {
        if (sessionId == null || !sessionId.matches("[0-9a-fA-F-]{36}")
            || entryId == null || entryId <= 0 || partNumber <= 0 || sizeBytes <= 0) {
            throw new BusinessException("UPLOAD_PART_STORAGE_REQUEST_INVALID",
                "上传分片存储请求不完整", HttpStatus.BAD_REQUEST);
        }
        String providerCode = "MINIO";
        ObjectStorageProvider provider = providerFor(providerCode);
        String bucket = defaultBucket(providerCode);
        String objectKey = "staging/resumable/" + sha256Text(sessionId) + "/"
            + entryId + "/" + partNumber + "/" + UUID.randomUUID().toString().replace("-", "");
        String safeContentType = hasText(contentType) ? contentType : "application/octet-stream";
        boolean uploaded = false;
        try (InputStream uploadStream = inputStream) {
            ensureBucket(provider.client(), bucket);
            provider.client().putObject(PutObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .contentType(safeContentType)
                .stream(uploadStream, sizeBytes, -1)
                .build());
            uploaded = true;
            StatObjectResponse stat = provider.client().statObject(StatObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .build());
            if (stat.size() != sizeBytes) {
                throw new BusinessException("UPLOAD_PART_SIZE_MISMATCH",
                    "上传分片存储校验失败", HttpStatus.PRECONDITION_FAILED);
            }
            String verifiedChecksum = sha256Object(provider.client(), bucket, objectKey);
            if (!checksum.equalsIgnoreCase(verifiedChecksum)) {
                throw new BusinessException("UPLOAD_PART_CHECKSUM_MISMATCH",
                    "上传分片校验失败", HttpStatus.PRECONDITION_FAILED);
            }
            verifyMinimalRange(provider.client(), bucket, objectKey, stat.size());
            return new ObjectWriteResult(
                providerCode, bucket, objectKey, stat.etag(), verifiedChecksum, safeContentType,
                stat.size(), sha256Text("RESUMABLE_UPLOAD_PART:" + sessionId + ":" + entryId + ":" + partNumber),
                Instant.now()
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
            throw new BusinessException("UPLOAD_PART_STORAGE_UNAVAILABLE",
                "对象存储暂不可用，上传分片未保留", HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    public ObjectWriteResult composeResumableUploadObject(
        List<ResumableUploadPartReference> parts,
        String fileName,
        String contentType,
        long expectedSizeBytes,
        String expectedChecksum
    ) {
        if (parts == null || parts.isEmpty() || expectedSizeBytes <= 0) {
            throw new BusinessException("UPLOAD_FINALIZATION_REQUIRED",
                "上传分片尚未完整，不能合并文件", HttpStatus.CONFLICT);
        }
        String normalizedChecksum = normalizeResumableChecksum(expectedChecksum);
        List<ResumableUploadPartReference> orderedParts = new ArrayList<>(parts);
        orderedParts.sort(java.util.Comparator.comparingInt(ResumableUploadPartReference::partNumber));
        String bucket = orderedParts.getFirst().bucket();
        for (int index = 0; index < orderedParts.size(); index++) {
            ResumableUploadPartReference part = orderedParts.get(index);
            if (part == null || part.partNumber() != index + 1 || part.sizeBytes() <= 0
                || !"MINIO".equals(part.provider()) || !Objects.equals(bucket, part.bucket())
                || !hasText(part.objectKey())
                || !part.objectKey().matches("staging/resumable/[0-9a-f]{64}/[0-9]+/[0-9]+/[0-9a-f]{32}")) {
                throw new BusinessException("UPLOAD_PARTS_INVALID",
                    "上传分片不完整或状态无效", HttpStatus.CONFLICT);
            }
        }
        ObjectStorageProvider provider = providerFor("MINIO");
        String objectKey = ObjectPrimaryObjectKey.create();
        String safeContentType = hasText(contentType) ? contentType : contentTypeFromFileName(fileName);
        boolean composed = false;
        try {
            ensureBucket(provider.client(), bucket);
            ObjectWriteResponse response = provider.client().composeObject(ComposeObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .headers(Map.of("Content-Type", safeContentType))
                .sources(orderedParts.stream().map(part -> ComposeSource.builder()
                    .bucket(part.bucket())
                    .object(part.objectKey())
                    .build()).toList())
                .build());
            composed = true;
            StatObjectResponse stat = provider.client().statObject(StatObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .build());
            if (stat.size() != expectedSizeBytes) {
                throw new BusinessException("UPLOAD_FINAL_SIZE_MISMATCH",
                    "合并后的文件大小校验失败", HttpStatus.PRECONDITION_FAILED);
            }
            String checksum = sha256Object(provider.client(), bucket, objectKey);
            if (!normalizedChecksum.equalsIgnoreCase(checksum)) {
                throw new BusinessException("UPLOAD_FINAL_CHECKSUM_MISMATCH",
                    "合并后的文件校验失败", HttpStatus.PRECONDITION_FAILED);
            }
            verifyMinimalRange(provider.client(), bucket, objectKey, stat.size());
            return new ObjectWriteResult(
                "MINIO", bucket, objectKey, response.etag(), checksum, safeContentType,
                stat.size(), sha256Text("RESUMABLE_UPLOAD_FINAL:" + checksum), Instant.now()
            );
        } catch (BusinessException exception) {
            if (composed) {
                removeObjectQuietly(provider.client(), bucket, objectKey);
            }
            throw exception;
        } catch (Exception exception) {
            if (composed) {
                removeObjectQuietly(provider.client(), bucket, objectKey);
            }
            throw new BusinessException("UPLOAD_FINAL_STORAGE_UNAVAILABLE",
                "对象存储暂不可用，文件尚未完成", HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    public InputStream openResumableUploadObject(ObjectWriteResult object) {
        if (object == null || !"MINIO".equals(object.provider()) || !hasText(object.bucket())
            || !hasText(object.objectKey()) || !object.objectKey().matches("objects/[0-9a-f]{2}/[0-9a-f]{32}")) {
            throw new BusinessException("UPLOAD_FINAL_OBJECT_INVALID",
                "待扫描对象状态无效", HttpStatus.CONFLICT);
        }
        try {
            return providerFor("MINIO").client().getObject(GetObjectArgs.builder()
                .bucket(object.bucket())
                .object(object.objectKey())
                .build());
        } catch (Exception exception) {
            throw new BusinessException("UPLOAD_FINAL_STORAGE_UNAVAILABLE",
                "对象存储暂不可用，文件尚未完成", HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    public InputStream openPinnedResumableUploadObject(ObjectWriteResult object) {
        if (object == null || !"MINIO".equals(object.provider()) || !hasText(object.bucket())
            || !hasText(object.objectKey()) || !object.objectKey().matches("objects/[0-9a-f]{2}/[0-9a-f]{32}")) {
            throw new BusinessException("UPLOAD_FINAL_OBJECT_INVALID", "待扫描对象状态无效", HttpStatus.CONFLICT);
        }
        GetObjectArgs.Builder request = GetObjectArgs.builder().bucket(object.bucket()).object(object.objectKey());
        if (hasText(object.objectVersionId())) {
            request.versionId(object.objectVersionId());
        } else {
            String etag = normalizeEtag(object.etag());
            if (etag == null || !etag.matches("[0-9a-f]{32}(?:-[1-9][0-9]*)?")) {
                throw new BusinessException("UPLOAD_FINAL_OBJECT_INVALID", "待扫描对象缺少可核验版本", HttpStatus.CONFLICT);
            }
            request.matchETag(etag);
        }
        try {
            return providerFor("MINIO").client().getObject(request.build());
        } catch (Exception exception) {
            throw new BusinessException("UPLOAD_FINAL_STORAGE_UNAVAILABLE", "固定版本的待扫描对象暂不可用",
                HttpStatus.SERVICE_UNAVAILABLE);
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
                .metadataDirective(Directive.REPLACE)
                .headers(Map.of("Content-Type", canonicalContentType))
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
                "移动上传文件类型不受支持",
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

    /** The caller commits the exact key to its attempt ledger before any object write. */
    public String officePreviewBucket() { return defaultBucket("MINIO"); }

    public ObjectWriteResult writeOfficePreview(String bucket, String key, byte[] pdf, String checksum) {
        if (!officePreviewBucket().equals(bucket) || !key.matches("office-preview/[0-9a-f]{64}/[1-9][0-9]*\\.pdf")
            || pdf.length < 8 || pdf.length > 100_000_000 || !isSha256(checksum)
            || !checksum.equals(sha256Bytes(pdf))) {
            throw new IllegalArgumentException("Invalid planned Office artifact");
        }
        var provider = providerFor("MINIO");
        VersioningConfiguration versioning;
        try {
            versioning = provider.client().getBucketVersioning(GetBucketVersioningArgs.builder().bucket(bucket).build());
        } catch (Exception failure) {
            throw new BusinessException("OFFICE_BUCKET_VERSIONING_UNAVAILABLE",
                "无法查询预览存储桶的版本状态，请管理员检查存储连接与查询权限。", HttpStatus.PRECONDITION_FAILED);
        }
        if (versioning == null || versioning.status() == null)
            throw new BusinessException("OFFICE_BUCKET_VERSIONING_UNAVAILABLE",
                "无法查询预览存储桶的版本状态，请管理员检查存储连接与查询权限。", HttpStatus.PRECONDITION_FAILED);
        if (versioning.status() != VersioningConfiguration.Status.ENABLED)
            throw new BusinessException("OFFICE_BUCKET_VERSIONING_REQUIRED",
                "预览存储桶未启用版本控制，请管理员检查存储配置。", HttpStatus.PRECONDITION_FAILED);
        try (var input = new java.io.ByteArrayInputStream(pdf)) {
            var write = provider.client().putObject(PutObjectArgs.builder().bucket(bucket).object(key)
                .contentType("application/pdf").stream(input, pdf.length, -1).build());
            String version = text(write.versionId());
            if (version == null) throw new IllegalStateException("Office artifact bucket requires versioning");
            var stat = provider.client().statObject(statObjectArgs(bucket, key, version));
            if (stat.size() != pdf.length || !version.equals(text(stat.versionId())))
                throw new IllegalStateException("Office artifact version mismatch");
            // Read back the exact version, not the mutable current object key.
            try (var stored = provider.client().getObject(GetObjectArgs.builder().bucket(bucket).object(key).versionId(version).build())) {
                if (!checksum.equals(sha256Bytes(stored.readNBytes(pdf.length + 1))))
                    throw new IllegalStateException("Office artifact checksum mismatch");
            }
            return new ObjectWriteResult("MINIO", bucket, key, stat.etag(), checksum, "application/pdf",
                (long) pdf.length, checksum, Instant.now(), version);
        } catch (Exception failure) {
            throw new BusinessException("OFFICE_ARTIFACT_WRITE_FAILED", "Office预览写入失败。", HttpStatus.PRECONDITION_FAILED);
        }
    }

    public StoredResource openOfficePreview(String bucket, String key, String version, String checksum, long size) {
        if (!officePreviewBucket().equals(bucket) || key == null
            || !key.matches("office-preview/[0-9a-f]{64}/[1-9][0-9]*\\.pdf")
            || text(version) == null || !isSha256(checksum) || size < 8 || size > 100_000_000)
            throw new BusinessException("OFFICE_ARTIFACT_UNAVAILABLE", "Office预览暂不可用。", HttpStatus.CONFLICT);
        try {
            var client = providerFor("MINIO").client();
            var stat = client.statObject(statObjectArgs(bucket, key, version));
            if (stat.size() != size || !version.equals(text(stat.versionId()))) throw new IllegalStateException();
            byte[] bytes;
            try (var input = client.getObject(GetObjectArgs.builder().bucket(bucket).object(key).versionId(version).build())) {
                bytes = input.readNBytes(Math.toIntExact(size + 1));
            }
            if (bytes.length != size || !checksum.equals(sha256Bytes(bytes))) throw new IllegalStateException();
            return new StoredResource(new org.springframework.core.io.ByteArrayResource(bytes), "application/pdf", size,
                "MINIO", "OBJECT_STORED", "OFFICE_PDF", false, null, "HEALTHY", true, null);
        } catch (Exception failure) {
            throw new BusinessException("OFFICE_ARTIFACT_UNAVAILABLE", "Office预览暂不可用。", HttpStatus.CONFLICT);
        }
    }

    private static String sha256Bytes(byte[] bytes) {
        try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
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
            ObjectWriteResponse writeResponse = provider.client().putObject(PutObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .contentType(safeContentType)
                .stream(uploadStream, sizeBytes == null ? -1 : sizeBytes, -1)
                .build());
            String objectVersionId = text(
                writeResponse == null ? null : writeResponse.versionId()
            );
            StatObjectResponse stat = provider.client().statObject(
                statObjectArgs(bucket, objectKey, objectVersionId)
            );
            if (sizeBytes != null && stat.size() != sizeBytes) {
                throw new BusinessException("DERIVATIVE_UPLOAD_VERIFY_FAILED",
                    "预览产物写入校验失败：文件大小不一致", HttpStatus.PRECONDITION_FAILED);
            }
            if (objectVersionId != null
                && !objectVersionId.equals(text(stat.versionId()))) {
                throw new BusinessException("DERIVATIVE_UPLOAD_VERIFY_FAILED",
                    "预览产物写入校验失败：对象版本不一致", HttpStatus.PRECONDITION_FAILED);
            }
            return new ObjectWriteResult(
                providerCode, bucket, objectKey, stat.etag(), checksum,
                safeContentType, stat.size(), sha256Text("DERIVATIVE:" + opaqueId),
                Instant.now(), objectVersionId);
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BusinessException("DERIVATIVE_UPLOAD_FAILED",
                "预览产物写入对象存储失败", HttpStatus.PRECONDITION_FAILED);
        }
    }

    public VerifiedBimArtifactObject writeVerifiedBimArtifact(
        String checksum,
        String contentType,
        long sizeBytes,
        InputStream inputStream
    ) {
        return writeVerifiedBimArtifactAt(
            checksum,
            contentType,
            sizeBytes,
            inputStream,
            null,
            null,
            null
        );
    }

    private VerifiedBimArtifactObject writeVerifiedBimArtifactAt(
        String checksum,
        String contentType,
        long sizeBytes,
        InputStream inputStream,
        String fixedObjectKey,
        String fixedBatchDigest,
        String fixedOperationDigest
    ) {
        String normalizedChecksum = normalizedChecksum(checksum);
        String normalizedContentType = text(contentType);
        Objects.requireNonNull(inputStream, "inputStream");
        if (!isSha256(normalizedChecksum)) {
            throw new BusinessException(
                "BIM_ARTIFACT_CHECKSUM_REQUIRED",
                "BIM 产物必须声明有效的 SHA-256。",
                HttpStatus.BAD_REQUEST
            );
        }
        if (
            normalizedContentType == null
            || !VERIFIED_BIM_ARTIFACT_MIME_TYPES.contains(normalizedContentType)
        ) {
            throw new BusinessException(
                "BIM_ARTIFACT_MIME_UNSUPPORTED",
                "BIM 产物 MIME 不在允许清单中。",
                HttpStatus.BAD_REQUEST
            );
        }
        if (sizeBytes < 1) {
            throw new BusinessException(
                "BIM_ARTIFACT_SIZE_REQUIRED",
                "BIM 产物必须声明有效大小。",
                HttpStatus.BAD_REQUEST
            );
        }

        ObjectStorageProvider provider = providerFor("MINIO");
        String bucket = dedicatedBimArtifactBucket();
        String opaqueId = UUID.randomUUID().toString().replace("-", "");
        String objectKey = fixedObjectKey == null
            ? "bim-lw/isolation/"
                + opaqueId.substring(0, 2)
                + "/"
                + opaqueId
            : fixedObjectKey;
        String sourceUriDigest = fixedBatchDigest == null
            ? sha256Text("BIM_ARTIFACT:" + opaqueId)
            : fixedBatchDigest;
        Long storageObjectId = null;
        boolean uploadAttempted = false;
        String objectVersionId = null;
        VersioningConfiguration.Status versioning = null;
        try (InputStream uploadStream = inputStream) {
            requireDedicatedBimArtifactBucket(provider.client(), bucket);
            versioning = requireBimArtifactVersioningMode(
                provider.client(),
                bucket
            );
            storageObjectId = registerBimArtifactWriteIntent(
                bucket,
                objectKey,
                normalizedChecksum,
                normalizedContentType,
                sizeBytes,
                sourceUriDigest,
                fixedOperationDigest
            );
            uploadAttempted = true;
            ObjectWriteResponse writeResponse =
                provider.client().putObject(PutObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .contentType(normalizedContentType)
                .stream(uploadStream, sizeBytes, -1)
                .build());
            objectVersionId = text(
                writeResponse == null ? null : writeResponse.versionId()
            );
            if (objectVersionId == null) {
                throw new BusinessException(
                    "BIM_ARTIFACT_VERSION_REQUIRED",
                    "版本化 MinIO 未返回本次 BIM 产物版本号。",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            persistBimArtifactVersion(
                storageObjectId,
                bucket,
                objectKey,
                objectVersionId,
                sourceUriDigest
            );
            VersioningConfiguration.Status postWriteVersioning =
                requireBimArtifactVersioningMode(provider.client(), bucket);
            if (postWriteVersioning != versioning) {
                throw new BusinessException(
                    "BIM_ARTIFACT_BUCKET_VERSIONING_CHANGED",
                    "BIM 产物写入期间 bucket 版本控制状态发生变化。",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            StatObjectResponse stat = provider.client().statObject(
                statObjectArgs(bucket, objectKey, objectVersionId)
            );
            if (
                objectVersionId != null
                && !objectVersionId.equals(text(stat.versionId()))
            ) {
                throw new BusinessException(
                    "BIM_ARTIFACT_VERSION_MISMATCH",
                    "BIM 产物写入后版本校验失败。",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            if (stat.size() != sizeBytes) {
                throw new BusinessException(
                    "BIM_ARTIFACT_SIZE_MISMATCH",
                    "BIM 产物写入后大小校验失败。",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            if (!normalizedContentType.equals(text(stat.contentType()))) {
                throw new BusinessException(
                    "BIM_ARTIFACT_MIME_MISMATCH",
                    "BIM 产物写入后 MIME 校验失败。",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            String remoteChecksum;
            try {
                remoteChecksum = sha256Object(
                    provider.client(),
                    bucket,
                    objectKey,
                    objectVersionId
                );
            } catch (BusinessException error) {
                throw new BusinessException(
                    "BIM_ARTIFACT_REMOTE_VERIFY_FAILED",
                    "BIM 产物写入后无法重新读取校验。",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            if (!normalizedChecksum.equals(remoteChecksum)) {
                throw new BusinessException(
                    "BIM_ARTIFACT_CHECKSUM_MISMATCH",
                    "BIM 产物写入后 SHA-256 校验失败。",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            VersioningConfiguration.Status verifiedVersioning =
                requireBimArtifactVersioningMode(provider.client(), bucket);
            if (verifiedVersioning != postWriteVersioning) {
                throw new BusinessException(
                    "BIM_ARTIFACT_BUCKET_VERSIONING_CHANGED",
                    "BIM 产物远端校验期间 bucket 版本控制状态发生变化。",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            ObjectWriteResult result = new ObjectWriteResult(
                "MINIO",
                bucket,
                objectKey,
                stat.etag(),
                remoteChecksum,
                normalizedContentType,
                stat.size(),
                sourceUriDigest,
                Instant.now()
            );
            finalizeStagedBimArtifact(
                storageObjectId,
                result,
                objectVersionId
            );
            return new VerifiedBimArtifactObject(
                storageObjectId,
                result,
                objectVersionId
            );
        } catch (BusinessException exception) {
            if (uploadAttempted) {
                removeFailedBimArtifactOrThrow(
                    provider.client(),
                    storageObjectId,
                    bucket,
                    objectKey,
                    objectVersionId,
                    sourceUriDigest,
                    exception
                );
            }
            throw exception;
        } catch (Exception exception) {
            if (uploadAttempted) {
                removeFailedBimArtifactOrThrow(
                    provider.client(),
                    storageObjectId,
                    bucket,
                    objectKey,
                    objectVersionId,
                    sourceUriDigest,
                    exception
                );
            }
            throw new BusinessException(
                "BIM_ARTIFACT_UPLOAD_FAILED",
                "BIM 产物写入对象存储失败。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
    }

    public VerifiedBimArtifactV2Object stageVerifiedBimArtifactV2(
        String batchHandle,
        String attemptHandle,
        String idempotencyKey,
        String slotCode,
        String checksum,
        String contentType,
        long sizeBytes,
        InputStream inputStream
    ) {
        return stageVerifiedBimArtifactV2Internal(
            batchHandle,
            attemptHandle,
            idempotencyKey,
            slotCode,
            checksum,
            contentType,
            sizeBytes,
            inputStream,
            false
        );
    }

    /**
     * Resolves the exact sealed BIM-LW V2 8+1 set while participating in the
     * caller's publication transaction. Physical object coordinates remain
     * private to the storage boundary.
     */
    public List<ResolvedVerifiedBimArtifactV2PublicationObject>
        resolveVerifiedBimArtifactPublicationV2(
            String batchHandle,
            String attemptHandle,
            String idempotencyKey,
            List<VerifiedBimArtifactV2PublicationEvidence> expectedArtifacts
        ) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new BusinessException(
                "BIM_ARTIFACT_V2_PUBLICATION_TRANSACTION_REQUIRED",
                "BIM-LW V2 发布产物解析必须在发布事务内执行。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        VerifiedBimArtifactV2Identity identity;
        List<VerifiedBimArtifactV2PublicationEvidence> expected;
        try {
            identity = requireVerifiedBimArtifactV2Identity(
                batchHandle,
                attemptHandle,
                idempotencyKey
            );
            expected = requireExactV2PublicationEvidence(
                identity,
                expectedArtifacts
            );
        } catch (BusinessException failure) {
            throw failure;
        } catch (RuntimeException ignored) {
            throw invalidV2PublicationEvidence();
        }

        List<VerifiedBimArtifactV2PublicationRow> rows;
        try {
            rows = jdbcTemplate.query("""
                SELECT id, provider, source_provider,
                       bucket, object_key, object_version,
                       checksum, content_type, size_bytes,
                       source_uri_digest, source_path_digest,
                       storage_state, migration_status, deleted,
                       last_verified_at
                FROM data_storage_objects
                WHERE source_uri_digest = :batchDigest
                ORDER BY id
                FOR UPDATE
                """, new MapSqlParameterSource(
                    "batchDigest",
                    identity.batchDigest()
                ), (rs, rowNum) -> {
                    Timestamp verifiedAt = rs.getTimestamp(
                        "last_verified_at"
                    );
                    return new VerifiedBimArtifactV2PublicationRow(
                        rs.getLong("id"),
                        rs.getString("provider"),
                        rs.getString("source_provider"),
                        rs.getString("bucket"),
                        rs.getString("object_key"),
                        rs.getString("object_version"),
                        rs.getString("checksum"),
                        rs.getString("content_type"),
                        rs.getObject("size_bytes", Long.class),
                        rs.getString("source_uri_digest"),
                        rs.getString("source_path_digest"),
                        rs.getString("storage_state"),
                        rs.getString("migration_status"),
                        rs.getBoolean("deleted"),
                        verifiedAt == null ? null : verifiedAt.toInstant()
                    );
                }
            );
        } catch (RuntimeException ignored) {
            throw new BusinessException(
                "BIM_ARTIFACT_V2_PUBLICATION_RESOLUTION_FAILED",
                "BIM-LW V2 发布产物台账暂时无法解析。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        return resolveExactV2PublicationRows(identity, expected, rows);
    }

    private List<VerifiedBimArtifactV2PublicationEvidence>
        requireExactV2PublicationEvidence(
            VerifiedBimArtifactV2Identity identity,
            List<VerifiedBimArtifactV2PublicationEvidence> artifacts
        ) {
        List<VerifiedBimArtifactV2PublicationEvidence> safe = List.copyOf(
            Objects.requireNonNull(artifacts, "expectedArtifacts")
        );
        if (safe.size() != VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER.size()) {
            throw invalidV2PublicationEvidence();
        }
        HashSet<String> slots = new HashSet<>();
        HashSet<String> handles = new HashSet<>();
        HashSet<String> operationDigests = new HashSet<>();
        ArrayList<VerifiedBimArtifactV2PublicationEvidence> ordered =
            new ArrayList<>(VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER.size());
        for (String slot : VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER) {
            List<VerifiedBimArtifactV2PublicationEvidence> matches = safe
                .stream()
                .filter(candidate ->
                    slot.equals(candidate.slotCode())
                )
                .toList();
            if (matches.size() != 1) {
                throw invalidV2PublicationEvidence();
            }
            VerifiedBimArtifactV2PublicationEvidence artifact =
                matches.getFirst();
            String operationDigest = v2OperationDigest(identity, slot);
            String expectedHandle = "bimart_" + operationDigest;
            if (
                !slots.add(artifact.slotCode())
                || !handles.add(artifact.artifactHandle())
                || !operationDigests.add(operationDigest)
                || !expectedHandle.equals(artifact.artifactHandle())
                || !isSha256(artifact.checksum())
                || !v2MimeType(slot).equals(artifact.contentType())
                || artifact.sizeBytes() < 1
            ) {
                throw invalidV2PublicationEvidence();
            }
            ordered.add(artifact);
        }
        if (
            slots.size() != VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER.size()
            || !slots.equals(VERIFIED_BIM_ARTIFACT_V2_SLOTS)
        ) {
            throw invalidV2PublicationEvidence();
        }
        return List.copyOf(ordered);
    }

    private List<ResolvedVerifiedBimArtifactV2PublicationObject>
        resolveExactV2PublicationRows(
            VerifiedBimArtifactV2Identity identity,
            List<VerifiedBimArtifactV2PublicationEvidence> expected,
            List<VerifiedBimArtifactV2PublicationRow> rows
        ) {
        if (rows.size() != VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER.size()) {
            throw invalidV2PublicationEvidence();
        }
        String bucket = dedicatedBimArtifactBucket();
        HashSet<Long> storageObjectIds = new HashSet<>();
        HashSet<String> operationDigests = new HashSet<>();
        HashSet<String> handles = new HashSet<>();
        ArrayList<ResolvedVerifiedBimArtifactV2PublicationObject> resolved =
            new ArrayList<>(VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER.size());
        for (VerifiedBimArtifactV2PublicationEvidence artifact : expected) {
            String slot = artifact.slotCode();
            String operationDigest = v2OperationDigest(identity, slot);
            List<VerifiedBimArtifactV2PublicationRow> matches = rows.stream()
                .filter(candidate -> operationDigest.equals(
                    candidate.operationDigest()
                ))
                .toList();
            if (matches.size() != 1) {
                throw invalidV2PublicationEvidence();
            }
            VerifiedBimArtifactV2PublicationRow row = matches.getFirst();
            String slotPath = slot.toLowerCase(Locale.ROOT)
                .replace('_', '-');
            String expectedObjectKey = "bim-lw/v2/isolation/"
                + identity.batchDigest().substring(0, 2)
                + "/"
                + identity.batchDigest()
                + "/"
                + slotPath
                + "/"
                + operationDigest;
            String handle = "bimart_" + row.operationDigest();
            if (
                row.storageObjectId() < 1
                || !storageObjectIds.add(row.storageObjectId())
                || !operationDigests.add(row.operationDigest())
                || !handles.add(handle)
                || !artifact.artifactHandle().equals(handle)
                || !"MINIO".equals(row.provider())
                || !"BIM_LW_ARTIFACT".equals(row.sourceProvider())
                || !bucket.equals(row.bucket())
                || !expectedObjectKey.equals(row.objectKey())
                || text(row.objectVersionId()) == null
                || !identity.batchDigest().equals(row.batchDigest())
                || !operationDigest.equals(row.operationDigest())
                || !"OBJECT_STORED".equals(row.storageState())
                || !"STAGED".equals(row.migrationStatus())
                || row.deleted()
                || row.lastVerifiedAt() == null
                || !artifact.checksum().equals(row.checksum())
                || !artifact.contentType().equals(row.contentType())
                || row.sizeBytes() == null
                || artifact.sizeBytes() != row.sizeBytes()
            ) {
                throw invalidV2PublicationEvidence();
            }
            resolved.add(
                new ResolvedVerifiedBimArtifactV2PublicationObject(
                    slot,
                    handle,
                    row.storageObjectId(),
                    row.checksum(),
                    row.contentType(),
                    row.sizeBytes()
                )
            );
        }
        if (
            storageObjectIds.size()
                != VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER.size()
            || operationDigests.size()
                != VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER.size()
            || handles.size() != VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER.size()
        ) {
            throw invalidV2PublicationEvidence();
        }
        return List.copyOf(resolved);
    }

    private String v2OperationDigest(
        VerifiedBimArtifactV2Identity identity,
        String slot
    ) {
        return sha256Text(
            "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                + identity.batchHandle()
                + "\u0000"
                + identity.attemptHandle()
                + "\u0000"
                + slot
                + "\u0000"
                + identity.idempotencyKey()
        );
    }

    private static String v2MimeType(String slot) {
        return switch (slot) {
            case "FRAGMENTS_MODEL" ->
                "application/vnd.zhuoyu.bim.fragments";
            case "THUMBNAIL_IMAGE", "PREVIEW_IMAGE" -> "image/png";
            default -> "application/json";
        };
    }

    private static BusinessException invalidV2PublicationEvidence() {
        return new BusinessException(
            "BIM_ARTIFACT_V2_PUBLICATION_EVIDENCE_INVALID",
            "BIM-LW V2 发布产物证据不完整。",
            HttpStatus.CONFLICT
        );
    }

    /**
     * Opens one unpublished BIM-LW V2 payload through its complete opaque
     * identity. Physical storage coordinates remain confined to this service.
     */
    public VerifiedBimArtifactV2PayloadContent openStagedVerifiedBimArtifactV2Payload(
        String batchHandle,
        String attemptHandle,
        String idempotencyKey,
        String slotCode,
        String artifactHandle,
        String checksum,
        String contentType,
        long sizeBytes
    ) {
        VerifiedBimArtifactV2Identity identity =
            requireVerifiedBimArtifactV2Identity(
                batchHandle,
                attemptHandle,
                idempotencyKey
            );
        String safeSlot = requireText(slotCode, "slotCode")
            .toUpperCase(Locale.ROOT);
        if (
            !VERIFIED_BIM_ARTIFACT_V2_SLOTS.contains(safeSlot)
                || "MANIFEST".equals(safeSlot)
        ) {
            throw invalidStagedPayloadEvidence();
        }
        String operationDigest = sha256Text(
            "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                + identity.batchHandle()
                + "\u0000"
                + identity.attemptHandle()
                + "\u0000"
                + safeSlot
                + "\u0000"
                + identity.idempotencyKey()
        );
        String expectedArtifactHandle = "bimart_" + operationDigest;
        if (!Objects.equals(
            requireOpaqueBimHandle(
                artifactHandle,
                "bimart_",
                "artifactHandle"
            ),
            expectedArtifactHandle
        )) {
            throw invalidStagedPayloadEvidence();
        }
        String safeChecksum = normalizedChecksum(checksum);
        String safeContentType = text(contentType);
        if (
            !isSha256(safeChecksum)
                || safeContentType == null
                || !VERIFIED_BIM_ARTIFACT_MIME_TYPES.contains(safeContentType)
                || sizeBytes < 1
        ) {
            throw invalidStagedPayloadEvidence();
        }

        List<ExistingVerifiedBimArtifactV2> rows = jdbcTemplate.query("""
            SELECT id, bucket, object_key, object_version,
                   checksum, content_type, size_bytes,
                   source_uri_digest, source_path_digest,
                   storage_state, migration_status, deleted
            FROM data_storage_objects
            WHERE provider = 'MINIO'
              AND source_provider = 'BIM_LW_ARTIFACT'
              AND source_uri_digest = :batchDigest
              AND source_path_digest = :operationDigest
              AND storage_state = 'OBJECT_STORED'
              AND migration_status = 'STAGED'
              AND deleted = 0
            ORDER BY id
            """, new MapSqlParameterSource()
            .addValue("batchDigest", identity.batchDigest())
            .addValue("operationDigest", operationDigest), (rs, rowNum) ->
            new ExistingVerifiedBimArtifactV2(
                rs.getLong("id"),
                rs.getString("bucket"),
                rs.getString("object_key"),
                rs.getString("object_version"),
                rs.getString("checksum"),
                rs.getString("content_type"),
                rs.getObject("size_bytes", Long.class),
                rs.getString("source_uri_digest"),
                rs.getString("source_path_digest"),
                rs.getString("storage_state"),
                rs.getString("migration_status"),
                rs.getBoolean("deleted")
            ));
        if (rows.size() != 1) {
            throw invalidStagedPayloadEvidence();
        }
        ExistingVerifiedBimArtifactV2 row = rows.getFirst();
        String slotPath = safeSlot.toLowerCase(Locale.ROOT)
            .replace('_', '-');
        String expectedObjectKey = "bim-lw/v2/isolation/"
            + identity.batchDigest().substring(0, 2)
            + "/"
            + identity.batchDigest()
            + "/"
            + slotPath
            + "/"
            + operationDigest;
        if (
            row.deleted()
                || !Objects.equals(dedicatedBimArtifactBucket(), row.bucket())
                || !Objects.equals(expectedObjectKey, row.objectKey())
                || !Objects.equals(identity.batchDigest(), row.batchDigest())
                || !Objects.equals(operationDigest, row.operationDigest())
                || !Objects.equals("OBJECT_STORED", row.storageState())
                || !Objects.equals("STAGED", row.migrationStatus())
                || !Objects.equals(safeChecksum, row.checksum())
                || !Objects.equals(safeContentType, row.contentType())
                || row.sizeBytes() == null
                || row.sizeBytes() != sizeBytes
                || text(row.objectVersionId()) == null
        ) {
            throw invalidStagedPayloadEvidence();
        }

        try {
            MinioClient client = providerFor("MINIO").client();
            StatObjectResponse stat = client.statObject(statObjectArgs(
                row.bucket(),
                row.objectKey(),
                row.objectVersionId()
            ));
            if (
                stat.size() != sizeBytes
                    || !Objects.equals(
                        text(stat.contentType()),
                        safeContentType
                    )
                    || !Objects.equals(
                        text(stat.versionId()),
                        row.objectVersionId()
                    )
            ) {
                throw invalidStagedPayloadEvidence();
            }
            InputStream stream = client.getObject(getObjectArgs(
                row.bucket(),
                row.objectKey(),
                row.objectVersionId()
            ));
            return new VerifiedBimArtifactV2PayloadContent(
                stream,
                safeChecksum,
                safeContentType,
                sizeBytes
            );
        } catch (BusinessException failure) {
            throw failure;
        } catch (Exception ignored) {
            throw new BusinessException(
                "BIM_ARTIFACT_V2_PAYLOAD_UNAVAILABLE",
                "BIM-LW V2 暂存产物暂时无法读取。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
    }

    private static BusinessException invalidStagedPayloadEvidence() {
        return new BusinessException(
            "BIM_ARTIFACT_V2_PAYLOAD_EVIDENCE_INVALID",
            "BIM-LW V2 暂存产物证据不完整。",
            HttpStatus.CONFLICT
        );
    }

    private VerifiedBimArtifactV2Object stageVerifiedBimArtifactV2Internal(
        String batchHandle,
        String attemptHandle,
        String idempotencyKey,
        String slotCode,
        String checksum,
        String contentType,
        long sizeBytes,
        InputStream inputStream,
        boolean manifestSeal
    ) {
        String safeBatch = requireOpaqueBimHandle(
            batchHandle,
            "bimbatch_",
            "batchHandle"
        );
        String safeAttempt = requireOpaqueBimHandle(
            attemptHandle,
            "bimattempt_",
            "attemptHandle"
        );
        String safeCommand = requireOpaqueBimHandle(
            idempotencyKey,
            "bimcmd_",
            "idempotencyKey"
        );
        String safeSlot = requireText(slotCode, "slotCode")
            .toUpperCase(Locale.ROOT);
        if (!VERIFIED_BIM_ARTIFACT_V2_SLOTS.contains(safeSlot)) {
            throw new IllegalArgumentException(
                "slotCode is not part of the BIM-LW V2 8+1 contract"
            );
        }
        if ("MANIFEST".equals(safeSlot) != manifestSeal) {
            closeQuietly(inputStream);
            throw new BusinessException(
                "BIM_ARTIFACT_V2_MANIFEST_SEAL_REQUIRED",
                "BIM-LW V2 manifest 必须在 8 个业务产物绑定后单独 seal。",
                HttpStatus.CONFLICT
            );
        }
        String batchDigest = sha256Text(
            "BIM_LW_ARTIFACT_V2_BATCH\u0000"
                + safeBatch
                + "\u0000"
                + safeAttempt
        );
        String operationDigest = sha256Text(
            "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                + safeBatch
                + "\u0000"
                + safeAttempt
                + "\u0000"
                + safeSlot
                + "\u0000"
                + safeCommand
        );
        String slotPath = safeSlot.toLowerCase(Locale.ROOT)
            .replace('_', '-');
        String objectKey = "bim-lw/v2/isolation/"
            + batchDigest.substring(0, 2)
            + "/"
            + batchDigest
            + "/"
            + slotPath
            + "/"
            + operationDigest;
        ExistingVerifiedBimArtifactV2 existing =
            findVerifiedBimArtifactV2(
                batchDigest,
                slotPath,
                objectKey
            );
        if (existing != null) {
            return reuseVerifiedBimArtifactV2(
                existing,
                batchDigest,
                operationDigest,
                safeSlot,
                checksum,
                contentType,
                sizeBytes,
                inputStream
            );
        }
        VerifiedBimArtifactObject stored = writeVerifiedBimArtifactAt(
            checksum,
            contentType,
            sizeBytes,
            inputStream,
            objectKey,
            batchDigest,
            operationDigest
        );
        return new VerifiedBimArtifactV2Object(
            safeSlot,
            "bimart_" + operationDigest,
            stored.object().checksum(),
            stored.object().contentType(),
            Objects.requireNonNull(stored.object().sizeBytes()).longValue(),
            true
        );
    }

    private ExistingVerifiedBimArtifactV2 findVerifiedBimArtifactV2(
        String batchDigest,
        String slotPath,
        String expectedObjectKey
    ) {
        String slotPrefix = "bim-lw/v2/isolation/"
            + batchDigest.substring(0, 2)
            + "/"
            + batchDigest
            + "/"
            + slotPath
            + "/%";
        List<ExistingVerifiedBimArtifactV2> rows = jdbcTemplate.query("""
            SELECT id, bucket, object_key, object_version,
                   checksum, content_type, size_bytes,
                   source_uri_digest, source_path_digest,
                   storage_state, migration_status, deleted
            FROM data_storage_objects
            WHERE provider = 'MINIO'
              AND source_provider = 'BIM_LW_ARTIFACT'
              AND source_uri_digest = :batchDigest
              AND object_key LIKE :slotPrefix
            ORDER BY id
            """, new MapSqlParameterSource()
            .addValue("batchDigest", batchDigest)
            .addValue("slotPrefix", slotPrefix), (rs, rowNum) ->
            new ExistingVerifiedBimArtifactV2(
                rs.getLong("id"),
                rs.getString("bucket"),
                rs.getString("object_key"),
                rs.getString("object_version"),
                rs.getString("checksum"),
                rs.getString("content_type"),
                rs.getObject("size_bytes", Long.class),
                rs.getString("source_uri_digest"),
                rs.getString("source_path_digest"),
                rs.getString("storage_state"),
                rs.getString("migration_status"),
                rs.getBoolean("deleted")
            ));
        if (rows.size() > 1) {
            throw new BusinessException(
                "BIM_ARTIFACT_V2_SLOT_CONFLICT",
                "BIM-LW V2 批次的槽位台账不唯一。",
                HttpStatus.CONFLICT
            );
        }
        ExistingVerifiedBimArtifactV2 existing = rows.isEmpty()
            ? null
            : rows.getFirst();
        if (
            existing != null
            && !Objects.equals(expectedObjectKey, existing.objectKey())
        ) {
            throw new BusinessException(
                "BIM_ARTIFACT_V2_IDEMPOTENCY_CONFLICT",
                "BIM-LW V2 槽位已绑定另一个幂等操作。",
                HttpStatus.CONFLICT
            );
        }
        return existing;
    }

    private VerifiedBimArtifactV2Object reuseVerifiedBimArtifactV2(
        ExistingVerifiedBimArtifactV2 existing,
        String batchDigest,
        String operationDigest,
        String slotCode,
        String checksum,
        String contentType,
        long sizeBytes,
        InputStream inputStream
    ) {
        String normalizedChecksum = normalizedChecksum(checksum);
        String normalizedContentType = text(contentType);
        boolean exactLedger =
            !existing.deleted()
                && "OBJECT_STORED".equals(existing.storageState())
                && Set.of("STAGED", "COMPLETED")
                    .contains(existing.migrationStatus())
                && Objects.equals(batchDigest, existing.batchDigest())
                && Objects.equals(operationDigest, existing.operationDigest())
                && Objects.equals(normalizedChecksum, existing.checksum())
                && Objects.equals(normalizedContentType, existing.contentType())
                && existing.sizeBytes() != null
                && existing.sizeBytes() == sizeBytes
                && text(existing.objectVersionId()) != null;
        if (!exactLedger) {
            closeQuietly(inputStream);
            throw new BusinessException(
                "BIM_ARTIFACT_V2_REPLAY_CONFLICT",
                "BIM-LW V2 重试与已有精确对象版本不一致。",
                HttpStatus.CONFLICT
            );
        }
        String localChecksum;
        try (InputStream local = inputStream) {
            localChecksum = sha256Stream(local);
        } catch (IOException impossible) {
            throw new BusinessException(
                "BIM_ARTIFACT_V2_REPLAY_VERIFY_FAILED",
                "BIM-LW V2 重试内容无法校验。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        if (!normalizedChecksum.equals(localChecksum)) {
            throw new BusinessException(
                "BIM_ARTIFACT_V2_REPLAY_CHECKSUM_MISMATCH",
                "BIM-LW V2 重试内容校验失败。",
                HttpStatus.CONFLICT
            );
        }
        try {
            ObjectStorageProvider provider = providerFor("MINIO");
            StatObjectResponse stat = provider.client().statObject(
                statObjectArgs(
                    existing.bucket(),
                    existing.objectKey(),
                    existing.objectVersionId()
                )
            );
            String remoteChecksum = sha256Object(
                provider.client(),
                existing.bucket(),
                existing.objectKey(),
                existing.objectVersionId()
            );
            if (
                stat.size() != sizeBytes
                || !Objects.equals(text(stat.contentType()), normalizedContentType)
                || !Objects.equals(
                    text(stat.versionId()),
                    existing.objectVersionId()
                )
                || !normalizedChecksum.equals(remoteChecksum)
            ) {
                throw new BusinessException(
                    "BIM_ARTIFACT_V2_REMOTE_EVIDENCE_MISMATCH",
                    "BIM-LW V2 精确对象版本校验失败。",
                    HttpStatus.CONFLICT
                );
            }
        } catch (BusinessException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new BusinessException(
                "BIM_ARTIFACT_V2_REMOTE_VERIFY_FAILED",
                "BIM-LW V2 精确对象版本暂时无法校验。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        return new VerifiedBimArtifactV2Object(
            slotCode,
            "bimart_" + operationDigest,
            normalizedChecksum,
            normalizedContentType,
            sizeBytes,
            false
        );
    }

    public VerifiedBimArtifactV2BatchResult sealVerifiedBimArtifactBatchV2(
        String batchHandle,
        String attemptHandle,
        String idempotencyKey,
        String manifestSchemaVersion,
        List<String> payloadArtifactHandles,
        String checksum,
        long sizeBytes,
        InputStream inputStream
    ) {
        if (!Set.of(
            "bim-lw-artifact-set/2",
            "bim-lw-artifact-set/3"
        ).contains(manifestSchemaVersion)) {
            closeQuietly(inputStream);
            throw new BusinessException(
                "BIM_ARTIFACT_V2_MANIFEST_SCHEMA_INVALID",
                "仅允许 seal 已绑定的 BIM-LW V2/V3 manifest。",
                HttpStatus.CONFLICT
            );
        }
        List<String> safePayloadHandles = List.copyOf(
            Objects.requireNonNull(
                payloadArtifactHandles,
                "payloadArtifactHandles"
            )
        );
        if (
            safePayloadHandles.size() != 8
            || safePayloadHandles.stream().anyMatch(handle ->
                handle == null || !handle.matches("bimart_[0-9a-f]{64}")
            )
            || new HashSet<>(safePayloadHandles).size() != 8
        ) {
            closeQuietly(inputStream);
            throw new BusinessException(
                "BIM_ARTIFACT_V2_MANIFEST_PAYLOADS_INVALID",
                "BIM-LW manifest 必须精确绑定 8 个权威产物引用。",
                HttpStatus.CONFLICT
            );
        }
        VerifiedBimArtifactV2Identity identity =
            requireVerifiedBimArtifactV2Identity(
                batchHandle,
                attemptHandle,
                idempotencyKey
            );
        VerifiedBimArtifactV2BatchSnapshot snapshot =
            loadVerifiedBimArtifactV2Batch(identity, false);
        if (
            snapshot.state()
                == VerifiedBimArtifactV2BatchState.CLEANUP_PENDING
            || snapshot.state() == VerifiedBimArtifactV2BatchState.CLEANED
        ) {
            closeQuietly(inputStream);
            throw new BusinessException(
                "BIM_ARTIFACT_V2_SEAL_FORBIDDEN",
                "BIM-LW V2 批次已进入清理流程，不得 seal。",
                HttpStatus.CONFLICT
            );
        }
        if (
            snapshot.state() != VerifiedBimArtifactV2BatchState.STAGED
            && snapshot.state() != VerifiedBimArtifactV2BatchState.COMPLETED
        ) {
            closeQuietly(inputStream);
            throw new BusinessException(
                "BIM_ARTIFACT_V2_SEAL_NOT_READY",
                "BIM-LW V2 业务产物尚未完整写入，不得 seal。",
                HttpStatus.CONFLICT
            );
        }
        List<String> stagedBusinessHandles = snapshot.artifacts().stream()
            .filter(artifact -> !"MANIFEST".equals(artifact.slotCode()))
            .map(VerifiedBimArtifactV2Object::artifactHandle)
            .toList();
        if (
            stagedBusinessHandles.size() != 8
            || !new HashSet<>(stagedBusinessHandles).equals(
                new HashSet<>(safePayloadHandles)
            )
            || (snapshot.artifacts().size() != 8
                && snapshot.artifacts().size() != 9)
            || (snapshot.state()
                == VerifiedBimArtifactV2BatchState.COMPLETED
                && snapshot.artifacts().size() != 9)
        ) {
            closeQuietly(inputStream);
            throw new BusinessException(
                "BIM_ARTIFACT_V2_SEAL_BINDING_MISMATCH",
                "V2 manifest 与当前 batch/attempt 的 8 个产物不一致。",
                HttpStatus.CONFLICT
            );
        }
        VerifiedBimArtifactV2Object sealedManifest =
            stageVerifiedBimArtifactV2Internal(
            batchHandle,
            attemptHandle,
            idempotencyKey,
            "MANIFEST",
            checksum,
            "application/json",
            sizeBytes,
            inputStream,
            true
        );
        VerifiedBimArtifactV2BatchResult reconciled =
            reconcileVerifiedBimArtifactBatchV2(
            batchHandle,
            attemptHandle,
            idempotencyKey
        );
        return new VerifiedBimArtifactV2BatchResult(
            reconciled.state(),
            sealedManifest.changed() || reconciled.changed(),
            reconciled.artifacts()
        );
    }

    public VerifiedBimArtifactV2BatchResult publishVerifiedBimArtifactBatchV2(
        String batchHandle,
        String attemptHandle,
        String idempotencyKey
    ) {
        VerifiedBimArtifactV2Identity identity =
            requireVerifiedBimArtifactV2Identity(
                batchHandle,
                attemptHandle,
                idempotencyKey
            );
        VerifiedBimArtifactV2BatchSnapshot observed =
            loadVerifiedBimArtifactV2Batch(identity, false);
        requireV2Publishable(observed);
        verifyVerifiedBimArtifactV2Objects(observed);
        return inDurableLedgerTransaction(() -> {
            VerifiedBimArtifactV2BatchSnapshot locked =
                loadVerifiedBimArtifactV2Batch(identity, true);
            requireV2Publishable(locked);
            if (
                locked.state()
                    == VerifiedBimArtifactV2BatchState.COMPLETED
            ) {
                return new VerifiedBimArtifactV2BatchResult(
                    locked.state(),
                    false,
                    locked.artifacts()
                );
            }
            List<Long> storageObjectIds = locked.rows().stream()
                .map(ExistingVerifiedBimArtifactV2::storageObjectId)
                .toList();
            int updated = jdbcTemplate.update("""
                UPDATE data_storage_objects
                SET migration_status = 'COMPLETED',
                    updated_at = CURRENT_TIMESTAMP
                WHERE id IN (:storageObjectIds)
                  AND provider = 'MINIO'
                  AND source_provider = 'BIM_LW_ARTIFACT'
                  AND source_uri_digest = :batchDigest
                  AND storage_state = 'OBJECT_STORED'
                  AND migration_status = 'STAGED'
                  AND deleted = 0
                """, new MapSqlParameterSource()
                .addValue("storageObjectIds", storageObjectIds)
                .addValue("batchDigest", identity.batchDigest()));
            if (updated != VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER.size()) {
                throw new BusinessException(
                    "BIM_ARTIFACT_V2_PUBLISH_CONFLICT",
                    "BIM-LW V2 批次已发生并发变化，未发布任何产物。",
                    HttpStatus.CONFLICT
                );
            }
            return new VerifiedBimArtifactV2BatchResult(
                VerifiedBimArtifactV2BatchState.COMPLETED,
                true,
                locked.artifacts()
            );
        });
    }

    public VerifiedBimArtifactV2BatchResult cleanupVerifiedBimArtifactBatchV2(
        String batchHandle,
        String attemptHandle,
        String idempotencyKey
    ) {
        VerifiedBimArtifactV2Identity identity =
            requireVerifiedBimArtifactV2Identity(
                batchHandle,
                attemptHandle,
                idempotencyKey
            );
        VerifiedBimArtifactV2CleanupClaim claim =
            inDurableLedgerTransaction(() -> {
                VerifiedBimArtifactV2BatchSnapshot locked =
                    loadVerifiedBimArtifactV2Batch(identity, true);
                if (locked.rows().isEmpty()) {
                    return new VerifiedBimArtifactV2CleanupClaim(
                        List.of(),
                        false,
                        true
                    );
                }
                if (
                    locked.state()
                        == VerifiedBimArtifactV2BatchState.COMPLETED
                ) {
                    throw new BusinessException(
                        "BIM_ARTIFACT_V2_CLEANUP_FORBIDDEN",
                        "BIM-LW V2 已发布批次不得清理。",
                        HttpStatus.CONFLICT
                    );
                }
                if (
                    locked.state()
                        == VerifiedBimArtifactV2BatchState.CLEANED
                ) {
                    return new VerifiedBimArtifactV2CleanupClaim(
                        List.of(),
                        false,
                        true
                    );
                }
                List<ExistingVerifiedBimArtifactV2> liveRows =
                    locked.rows().stream()
                        .filter(row -> !row.deleted())
                        .toList();
                List<Long> claimableIds = liveRows.stream()
                    .filter(row -> Set.of(
                        "WRITE_INTENT",
                        "STAGED",
                        "OUTCOME_UNKNOWN",
                        "ORPHANED"
                    ).contains(row.migrationStatus()))
                    .map(ExistingVerifiedBimArtifactV2::storageObjectId)
                    .toList();
                if (!claimableIds.isEmpty()) {
                    int updated = jdbcTemplate.update("""
                        UPDATE data_storage_objects
                        SET migration_status = 'CLEANUP_PENDING',
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id IN (:storageObjectIds)
                          AND provider = 'MINIO'
                          AND source_provider = 'BIM_LW_ARTIFACT'
                          AND source_uri_digest = :batchDigest
                          AND storage_state IN ('PENDING', 'OBJECT_STORED')
                          AND migration_status IN (
                            'WRITE_INTENT', 'STAGED',
                            'OUTCOME_UNKNOWN', 'ORPHANED'
                          )
                          AND deleted = 0
                        """, new MapSqlParameterSource()
                        .addValue("storageObjectIds", claimableIds)
                        .addValue("batchDigest", identity.batchDigest()));
                    if (updated != claimableIds.size()) {
                        throw new BusinessException(
                            "BIM_ARTIFACT_V2_CLEANUP_CONFLICT",
                            "BIM-LW V2 批次清理锁定失败，未删除任何产物。",
                            HttpStatus.CONFLICT
                        );
                    }
                }
                return new VerifiedBimArtifactV2CleanupClaim(
                    liveRows,
                    !claimableIds.isEmpty(),
                    false
                );
            });
        if (claim.alreadyCleaned()) {
            return new VerifiedBimArtifactV2BatchResult(
                VerifiedBimArtifactV2BatchState.CLEANED,
                false,
                List.of()
            );
        }
        MinioClient client = providerFor("MINIO").client();
        ArrayList<ExistingVerifiedBimArtifactV2> exactRows = new ArrayList<>(
            claim.rows().size()
        );
        try {
            for (ExistingVerifiedBimArtifactV2 row : claim.rows()) {
                ExistingVerifiedBimArtifactV2 exactRow = row;
                if (text(row.objectVersionId()) == null) {
                    String recoveredVersion = recoverSingleBimArtifactVersion(
                        client,
                        row.bucket(),
                        row.objectKey()
                    );
                    if (recoveredVersion == null) {
                        throw new BusinessException(
                            "BIM_ARTIFACT_V2_VERSION_RECOVERY_EMPTY",
                            "BIM-LW V2 写入结果尚未出现精确版本。",
                            HttpStatus.PRECONDITION_FAILED
                        );
                    }
                    persistRecoveredV2CleanupVersion(
                        identity,
                        row,
                        recoveredVersion
                    );
                    exactRow = row.withObjectVersion(recoveredVersion);
                }
                requireExactBimArtifactVersionForRemoval(
                    exactRow.objectVersionId(),
                    null
                );
                client.removeObject(removeObjectArgs(
                    exactRow.bucket(),
                    exactRow.objectKey(),
                    exactRow.objectVersionId()
                ));
                exactRows.add(exactRow);
            }
        } catch (Exception failure) {
            BusinessException sanitized = new BusinessException(
                "BIM_ARTIFACT_V2_CLEANUP_DEFERRED",
                "BIM-LW V2 批次已锁定清理，尚未完成物理删除。",
                HttpStatus.PRECONDITION_FAILED
            );
            sanitized.addSuppressed(failure);
            throw sanitized;
        }
        inDurableLedgerTransaction(() -> {
            List<Long> ids = exactRows.stream()
                .map(ExistingVerifiedBimArtifactV2::storageObjectId)
                .toList();
            int cleaned = jdbcTemplate.update("""
                UPDATE data_storage_objects
                SET deleted = 1,
                    delete_token = id,
                    storage_state = 'DELETED',
                    migration_status = 'CLEANED',
                    updated_at = CURRENT_TIMESTAMP
                WHERE id IN (:storageObjectIds)
                  AND provider = 'MINIO'
                  AND source_provider = 'BIM_LW_ARTIFACT'
                  AND source_uri_digest = :batchDigest
                  AND migration_status = 'CLEANUP_PENDING'
                  AND deleted = 0
                """, new MapSqlParameterSource()
                .addValue("storageObjectIds", ids)
                .addValue("batchDigest", identity.batchDigest()));
            if (cleaned != ids.size()) {
                throw new BusinessException(
                    "BIM_ARTIFACT_V2_CLEANUP_LEDGER_FAILED",
                    "BIM-LW V2 物理产物已清理，但台账尚未收口。",
                    HttpStatus.INTERNAL_SERVER_ERROR
                );
            }
            return null;
        });
        return new VerifiedBimArtifactV2BatchResult(
            VerifiedBimArtifactV2BatchState.CLEANED,
            true,
            List.of()
        );
    }

    private void persistRecoveredV2CleanupVersion(
        VerifiedBimArtifactV2Identity identity,
        ExistingVerifiedBimArtifactV2 row,
        String objectVersionId
    ) {
        inDurableLedgerTransaction(() -> {
            int updated = jdbcTemplate.update("""
                UPDATE data_storage_objects
                SET object_version = :objectVersionId,
                    storage_state = 'OBJECT_STORED',
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = :storageObjectId
                  AND provider = 'MINIO'
                  AND source_provider = 'BIM_LW_ARTIFACT'
                  AND source_uri_digest = :batchDigest
                  AND source_path_digest = :operationDigest
                  AND bucket = :bucket
                  AND object_key = :objectKey
                  AND object_version IS NULL
                  AND storage_state = 'PENDING'
                  AND migration_status = 'CLEANUP_PENDING'
                  AND deleted = 0
                """, new MapSqlParameterSource()
                .addValue("objectVersionId", objectVersionId)
                .addValue("storageObjectId", row.storageObjectId())
                .addValue("batchDigest", identity.batchDigest())
                .addValue("operationDigest", row.operationDigest())
                .addValue("bucket", row.bucket())
                .addValue("objectKey", row.objectKey()));
            if (updated != 1) {
                throw new BusinessException(
                    "BIM_ARTIFACT_V2_VERSION_RECOVERY_CONFLICT",
                    "BIM-LW V2 精确版本恢复遇到并发变化。",
                    HttpStatus.CONFLICT
                );
            }
            return null;
        });
    }

    public VerifiedBimArtifactV2BatchResult reconcileVerifiedBimArtifactBatchV2(
        String batchHandle,
        String attemptHandle,
        String idempotencyKey
    ) {
        VerifiedBimArtifactV2Identity identity =
            requireVerifiedBimArtifactV2Identity(
                batchHandle,
                attemptHandle,
                idempotencyKey
            );
        VerifiedBimArtifactV2BatchSnapshot snapshot =
            loadVerifiedBimArtifactV2Batch(identity, false);
        if (
            snapshot.state()
                == VerifiedBimArtifactV2BatchState.CLEANUP_PENDING
            || snapshot.state()
                == VerifiedBimArtifactV2BatchState.WRITE_INTENT
            || snapshot.state()
                == VerifiedBimArtifactV2BatchState.OUTCOME_UNKNOWN
        ) {
            return cleanupVerifiedBimArtifactBatchV2(
                batchHandle,
                attemptHandle,
                idempotencyKey
            );
        }
        if (
            snapshot.state() == VerifiedBimArtifactV2BatchState.CLEANED
        ) {
            return new VerifiedBimArtifactV2BatchResult(
                VerifiedBimArtifactV2BatchState.CLEANED,
                false,
                List.of()
            );
        }
        if (
            snapshot.state() == VerifiedBimArtifactV2BatchState.STAGED
            || snapshot.state()
                == VerifiedBimArtifactV2BatchState.COMPLETED
        ) {
            if (
                snapshot.artifacts().size()
                    != VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER.size()
            ) {
                if (
                    snapshot.state()
                        == VerifiedBimArtifactV2BatchState.STAGED
                ) {
                    return cleanupVerifiedBimArtifactBatchV2(
                        batchHandle,
                        attemptHandle,
                        idempotencyKey
                    );
                }
                return new VerifiedBimArtifactV2BatchResult(
                    VerifiedBimArtifactV2BatchState.OUTCOME_UNKNOWN,
                    false,
                    List.of()
                );
            }
            verifyVerifiedBimArtifactV2Objects(snapshot);
            return new VerifiedBimArtifactV2BatchResult(
                snapshot.state(),
                false,
                snapshot.artifacts()
            );
        }
        return new VerifiedBimArtifactV2BatchResult(
            VerifiedBimArtifactV2BatchState.OUTCOME_UNKNOWN,
            false,
            List.of()
        );
    }

    private VerifiedBimArtifactV2Identity requireVerifiedBimArtifactV2Identity(
        String batchHandle,
        String attemptHandle,
        String idempotencyKey
    ) {
        String safeBatch = requireOpaqueBimHandle(
            batchHandle,
            "bimbatch_",
            "batchHandle"
        );
        String safeAttempt = requireOpaqueBimHandle(
            attemptHandle,
            "bimattempt_",
            "attemptHandle"
        );
        String safeCommand = requireOpaqueBimHandle(
            idempotencyKey,
            "bimcmd_",
            "idempotencyKey"
        );
        return new VerifiedBimArtifactV2Identity(
            safeBatch,
            safeAttempt,
            safeCommand,
            sha256Text(
                "BIM_LW_ARTIFACT_V2_BATCH\u0000"
                    + safeBatch
                    + "\u0000"
                    + safeAttempt
            )
        );
    }

    private VerifiedBimArtifactV2BatchSnapshot loadVerifiedBimArtifactV2Batch(
        VerifiedBimArtifactV2Identity identity,
        boolean forUpdate
    ) {
        String sql = """
            SELECT id, bucket, object_key, object_version,
                   checksum, content_type, size_bytes,
                   source_uri_digest, source_path_digest,
                   storage_state, migration_status, deleted
            FROM data_storage_objects
            WHERE provider = 'MINIO'
              AND source_provider = 'BIM_LW_ARTIFACT'
              AND source_uri_digest = :batchDigest
            ORDER BY id
            """ + (forUpdate ? " FOR UPDATE" : "");
        List<ExistingVerifiedBimArtifactV2> rows = jdbcTemplate.query(
            sql,
            new MapSqlParameterSource(
                "batchDigest",
                identity.batchDigest()
            ),
            (rs, rowNum) -> new ExistingVerifiedBimArtifactV2(
                rs.getLong("id"),
                rs.getString("bucket"),
                rs.getString("object_key"),
                rs.getString("object_version"),
                rs.getString("checksum"),
                rs.getString("content_type"),
                rs.getObject("size_bytes", Long.class),
                rs.getString("source_uri_digest"),
                rs.getString("source_path_digest"),
                rs.getString("storage_state"),
                rs.getString("migration_status"),
                rs.getBoolean("deleted")
            )
        );
        return validateVerifiedBimArtifactV2Batch(identity, rows);
    }

    private VerifiedBimArtifactV2BatchSnapshot validateVerifiedBimArtifactV2Batch(
        VerifiedBimArtifactV2Identity identity,
        List<ExistingVerifiedBimArtifactV2> rows
    ) {
        if (rows.size() > VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER.size()) {
            throw new BusinessException(
                "BIM_ARTIFACT_V2_BATCH_EVIDENCE_INVALID",
                "BIM-LW V2 批次精确对象证据超出 8+1 契约。",
                HttpStatus.CONFLICT
            );
        }
        String bucket = dedicatedBimArtifactBucket();
        HashSet<Long> ids = new HashSet<>();
        HashSet<String> operationDigests = new HashSet<>();
        HashSet<String> objectVersions = new HashSet<>();
        ArrayList<VerifiedBimArtifactV2Object> artifacts = new ArrayList<>(9);
        for (String slot : VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER) {
            String operationDigest = sha256Text(
                "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                    + identity.batchHandle()
                    + "\u0000"
                    + identity.attemptHandle()
                    + "\u0000"
                    + slot
                    + "\u0000"
                    + identity.idempotencyKey()
            );
            String slotPath = slot.toLowerCase(Locale.ROOT).replace('_', '-');
            String expectedObjectKey = "bim-lw/v2/isolation/"
                + identity.batchDigest().substring(0, 2)
                + "/"
                + identity.batchDigest()
                + "/"
                + slotPath
                + "/"
                + operationDigest;
            ExistingVerifiedBimArtifactV2 row = rows.stream()
                .filter(candidate ->
                    expectedObjectKey.equals(candidate.objectKey())
                )
                .findFirst()
                .orElse(null);
            if (row == null) {
                continue;
            }
            String objectVersionId = text(row.objectVersionId());
            boolean cleanedRow = row.deleted()
                && "DELETED".equals(row.storageState())
                && "CLEANED".equals(row.migrationStatus());
            boolean unresolvedWrite = !row.deleted()
                && objectVersionId == null
                && "PENDING".equals(row.storageState())
                && Set.of("WRITE_INTENT", "CLEANUP_PENDING")
                    .contains(row.migrationStatus());
            boolean exactStoredObject = !row.deleted()
                && objectVersionId != null
                && "OBJECT_STORED".equals(row.storageState());
            if (
                !ids.add(row.storageObjectId())
                || !operationDigests.add(row.operationDigest())
                || (objectVersionId != null
                    && !objectVersions.add(objectVersionId))
                || !Objects.equals(bucket, row.bucket())
                || !Objects.equals(identity.batchDigest(), row.batchDigest())
                || !Objects.equals(operationDigest, row.operationDigest())
                || (!cleanedRow && !unresolvedWrite && !exactStoredObject)
                || row.sizeBytes() == null
                || row.sizeBytes() < 1
                || !isSha256(row.checksum())
                || !VERIFIED_BIM_ARTIFACT_MIME_TYPES.contains(
                    text(row.contentType())
                )
            ) {
                throw new BusinessException(
                    "BIM_ARTIFACT_V2_BATCH_EVIDENCE_INVALID",
                    "BIM-LW V2 批次精确对象证据不完整。",
                    HttpStatus.CONFLICT
                );
            }
            artifacts.add(new VerifiedBimArtifactV2Object(
                slot,
                "bimart_" + operationDigest,
                row.checksum(),
                row.contentType(),
                row.sizeBytes(),
                false
            ));
        }
        if (artifacts.size() != rows.size()) {
            throw new BusinessException(
                "BIM_ARTIFACT_V2_BATCH_IDENTITY_MISMATCH",
                "BIM-LW V2 批次产物身份校验失败。",
                HttpStatus.CONFLICT
            );
        }
        VerifiedBimArtifactV2BatchState state = v2BatchState(rows);
        return new VerifiedBimArtifactV2BatchSnapshot(
            state,
            List.copyOf(rows),
            List.copyOf(artifacts)
        );
    }

    private VerifiedBimArtifactV2BatchState v2BatchState(
        List<ExistingVerifiedBimArtifactV2> rows
    ) {
        if (rows.isEmpty()) {
            return VerifiedBimArtifactV2BatchState.OUTCOME_UNKNOWN;
        }
        if (rows.stream().allMatch(row -> row.deleted()
            && "CLEANED".equals(row.migrationStatus()))) {
            return VerifiedBimArtifactV2BatchState.CLEANED;
        }
        if (rows.stream().anyMatch(row -> row.deleted()
            || Set.of("CLEANUP_PENDING", "CLEANED")
                .contains(row.migrationStatus()))) {
            return VerifiedBimArtifactV2BatchState.CLEANUP_PENDING;
        }
        if (rows.stream().allMatch(row ->
            "COMPLETED".equals(row.migrationStatus()))) {
            return VerifiedBimArtifactV2BatchState.COMPLETED;
        }
        if (rows.stream().allMatch(row ->
            "STAGED".equals(row.migrationStatus()))) {
            return VerifiedBimArtifactV2BatchState.STAGED;
        }
        if (rows.stream().anyMatch(row ->
            "WRITE_INTENT".equals(row.migrationStatus()))) {
            return VerifiedBimArtifactV2BatchState.WRITE_INTENT;
        }
        return VerifiedBimArtifactV2BatchState.OUTCOME_UNKNOWN;
    }

    private void requireV2Publishable(
        VerifiedBimArtifactV2BatchSnapshot snapshot
    ) {
        if (
            snapshot.state() == VerifiedBimArtifactV2BatchState.CLEANUP_PENDING
            || snapshot.state() == VerifiedBimArtifactV2BatchState.CLEANED
        ) {
            throw new BusinessException(
                "BIM_ARTIFACT_V2_PUBLISH_FORBIDDEN",
                "BIM-LW V2 批次已进入清理流程，不得再发布。",
                HttpStatus.CONFLICT
            );
        }
        if (
            snapshot.state() != VerifiedBimArtifactV2BatchState.STAGED
            && snapshot.state() != VerifiedBimArtifactV2BatchState.COMPLETED
        ) {
            throw new BusinessException(
                "BIM_ARTIFACT_V2_BATCH_NOT_STAGED",
                "BIM-LW V2 批次尚未具备发布条件。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        if (
            snapshot.artifacts().size()
                != VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER.size()
        ) {
            throw new BusinessException(
                "BIM_ARTIFACT_V2_BATCH_INCOMPLETE",
                "BIM-LW V2 批次尚未形成完整的 8+1 产物集。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
    }

    private void verifyVerifiedBimArtifactV2Objects(
        VerifiedBimArtifactV2BatchSnapshot snapshot
    ) {
        ObjectStorageProvider provider = providerFor("MINIO");
        String bucket = dedicatedBimArtifactBucket();
        for (VerifiedBimArtifactV2Object artifact : snapshot.artifacts()) {
            String operationDigest = artifact.artifactHandle()
                .substring("bimart_".length());
            ExistingVerifiedBimArtifactV2 row = snapshot.rows().stream()
                .filter(candidate -> operationDigest.equals(
                    candidate.operationDigest()
                ))
                .findFirst()
                .orElseThrow(() -> new BusinessException(
                    "BIM_ARTIFACT_V2_BATCH_EVIDENCE_INVALID",
                    "BIM-LW V2 精确对象证据不唯一。",
                    HttpStatus.CONFLICT
                ));
            try {
                StatObjectResponse stat = provider.client().statObject(
                    statObjectArgs(
                        bucket,
                        row.objectKey(),
                        row.objectVersionId()
                    )
                );
                String remoteChecksum = sha256Object(
                    provider.client(),
                    bucket,
                    row.objectKey(),
                    row.objectVersionId()
                );
                if (
                    stat.size() != artifact.sizeBytes()
                    || !Objects.equals(
                        text(stat.contentType()),
                        artifact.contentType()
                    )
                    || !Objects.equals(
                        text(stat.versionId()),
                        row.objectVersionId()
                    )
                    || !Objects.equals(remoteChecksum, artifact.checksum())
                ) {
                    throw new BusinessException(
                        "BIM_ARTIFACT_V2_REMOTE_EVIDENCE_MISMATCH",
                        "BIM-LW V2 精确对象版本校验失败。",
                        HttpStatus.CONFLICT
                    );
                }
            } catch (BusinessException failure) {
                throw failure;
            } catch (Exception failure) {
                throw new BusinessException(
                    "BIM_ARTIFACT_V2_REMOTE_VERIFY_FAILED",
                    "BIM-LW V2 精确对象版本暂时无法校验。",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
        }
    }

    private static void closeQuietly(InputStream inputStream) {
        try {
            inputStream.close();
        } catch (IOException ignored) {
            // The durable ledger remains authoritative when request cleanup fails.
        }
    }

    private static String requireText(String value, String name) {
        String safe = Objects.requireNonNull(value, name).trim();
        if (safe.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return safe;
    }

    private static String requireOpaqueBimHandle(
        String value,
        String prefix,
        String name
    ) {
        String safe = requireText(value, name);
        if (!safe.matches(Pattern.quote(prefix) + "[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
                name + " must be an opaque BIM-LW V2 handle"
            );
        }
        return safe;
    }

    private long registerBimArtifactWriteIntent(
        String bucket,
        String objectKey,
        String checksum,
        String contentType,
        long sizeBytes,
        String sourceUriDigest,
        String sourcePathDigest
    ) {
        return inDurableLedgerTransaction(() ->
            registerBimArtifactWriteIntentNow(
                bucket,
                objectKey,
                checksum,
                contentType,
                sizeBytes,
                sourceUriDigest,
                sourcePathDigest
            )
        );
    }

    private long registerBimArtifactWriteIntentNow(
        String bucket,
        String objectKey,
        String checksum,
        String contentType,
        long sizeBytes,
        String sourceUriDigest,
        String sourcePathDigest
    ) {
        try {
            KeyHolder keyHolder = new GeneratedKeyHolder();
            int inserted = jdbcTemplate.update("""
                INSERT INTO data_storage_objects (
                    provider, bucket, object_key, object_version, etag,
                    checksum, content_type,
                    size_bytes, source_provider, source_uri_digest,
                    source_path_digest,
                    storage_state, migration_status, last_verified_at
                ) VALUES (
                    'MINIO', :bucket, :objectKey, NULL, NULL,
                    :checksum, :contentType,
                    :sizeBytes, 'BIM_LW_ARTIFACT', :sourceUriDigest,
                    :sourcePathDigest,
                    'PENDING', 'WRITE_INTENT', NULL
                )
                """, new MapSqlParameterSource()
                .addValue("bucket", bucket)
                .addValue("objectKey", objectKey)
                .addValue("checksum", checksum)
                .addValue("contentType", contentType)
                .addValue("sizeBytes", sizeBytes)
                .addValue("sourceUriDigest", sourceUriDigest)
                .addValue("sourcePathDigest", sourcePathDigest),
                keyHolder);
            Number generatedKey = keyHolder.getKey();
            if (inserted != 1 || generatedKey == null) {
                throw new BusinessException(
                    "BIM_ARTIFACT_WRITE_INTENT_FAILED",
                    "BIM 产物写入意图登记失败。",
                    HttpStatus.INTERNAL_SERVER_ERROR
                );
            }
            return generatedKey.longValue();
        } catch (BusinessException failure) {
            throw failure;
        } catch (RuntimeException cause) {
            BusinessException failure = new BusinessException(
                "BIM_ARTIFACT_WRITE_INTENT_FAILED",
                "BIM 产物写入意图登记失败。",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
            failure.addSuppressed(cause);
            throw failure;
        }
    }

    private void finalizeStagedBimArtifact(
        long storageObjectId,
        ObjectWriteResult object,
        String objectVersionId
    ) {
        inDurableLedgerTransaction(() -> {
            finalizeStagedBimArtifactNow(
                storageObjectId,
                object,
                objectVersionId
            );
            return null;
        });
    }

    private void persistBimArtifactVersion(
        long storageObjectId,
        String bucket,
        String objectKey,
        String objectVersionId,
        String sourceUriDigest
    ) {
        inDurableLedgerTransaction(() -> {
            int updated = jdbcTemplate.update("""
                UPDATE data_storage_objects
                SET object_version = :objectVersionId,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = :storageObjectId
                  AND provider = 'MINIO'
                  AND bucket = :bucket
                  AND object_key = :objectKey
                  AND object_version IS NULL
                  AND source_provider = 'BIM_LW_ARTIFACT'
                  AND source_uri_digest = :sourceUriDigest
                  AND storage_state = 'PENDING'
                  AND migration_status = 'WRITE_INTENT'
                  AND deleted = 0
                """, new MapSqlParameterSource()
                .addValue("storageObjectId", storageObjectId)
                .addValue("bucket", bucket)
                .addValue("objectKey", objectKey)
                .addValue("objectVersionId", objectVersionId)
                .addValue("sourceUriDigest", sourceUriDigest));
            if (updated != 1) {
                throw new BusinessException(
                    "BIM_ARTIFACT_VERSION_LEDGER_FAILED",
                    "BIM 产物精确版本号持久化失败。",
                    HttpStatus.INTERNAL_SERVER_ERROR
                );
            }
            return null;
        });
    }

    private void finalizeStagedBimArtifactNow(
        long storageObjectId,
        ObjectWriteResult object,
        String objectVersionId
    ) {
        try {
            int updated = jdbcTemplate.update("""
                UPDATE data_storage_objects
                SET object_version = :objectVersionId,
                    etag = :etag,
                    storage_state = 'OBJECT_STORED',
                    migration_status = 'STAGED',
                    last_verified_at = :verifiedAt,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = :storageObjectId
                  AND provider = :provider
                  AND bucket = :bucket
                  AND object_key = :objectKey
                  AND object_version = :objectVersionId
                  AND checksum = :checksum
                  AND content_type = :contentType
                  AND size_bytes = :sizeBytes
                  AND source_provider = 'BIM_LW_ARTIFACT'
                  AND source_uri_digest = :sourceUriDigest
                  AND storage_state = 'PENDING'
                  AND migration_status = 'WRITE_INTENT'
                  AND deleted = 0
                """, new MapSqlParameterSource()
                .addValue("storageObjectId", storageObjectId)
                .addValue("provider", object.provider())
                .addValue("bucket", object.bucket())
                .addValue("objectKey", object.objectKey())
                .addValue("objectVersionId", objectVersionId)
                .addValue("etag", object.etag())
                .addValue("checksum", object.checksum())
                .addValue("contentType", object.contentType())
                .addValue("sizeBytes", object.sizeBytes())
                .addValue("sourceUriDigest", object.sourceUriDigest())
                .addValue("verifiedAt", Timestamp.from(object.verifiedAt())));
            if (updated != 1) {
                throw new BusinessException(
                    "BIM_ARTIFACT_LEDGER_WRITE_FAILED",
                    "BIM 产物对象台账转为 STAGED 失败。",
                    HttpStatus.INTERNAL_SERVER_ERROR
                );
            }
        } catch (BusinessException failure) {
            throw failure;
        } catch (RuntimeException cause) {
            BusinessException failure = new BusinessException(
                "BIM_ARTIFACT_LEDGER_WRITE_FAILED",
                "BIM 产物对象台账登记失败。",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
            failure.addSuppressed(cause);
            throw failure;
        }
    }

    private <T> T inDurableLedgerTransaction(Supplier<T> action) {
        if (durableLedgerTransaction == null) {
            return action.get();
        }
        return durableLedgerTransaction.execute(status -> action.get());
    }

    private void removeFailedBimArtifactOrThrow(
        MinioClient client,
        Long storageObjectId,
        String bucket,
        String objectKey,
        String objectVersionId,
        String sourceUriDigest,
        Throwable writeFailure
    ) {
        if (objectVersionId == null) {
            try {
                objectVersionId = recoverSingleBimArtifactVersion(
                    client,
                    bucket,
                    objectKey
                );
                if (objectVersionId == null) {
                    throw new BusinessException(
                        "BIM_ARTIFACT_VERSION_RECOVERY_EMPTY",
                        "BIM 产物写入结果尚未出现精确版本，已保留写入意图等待恢复。",
                        HttpStatus.PRECONDITION_FAILED
                    );
                }
                recordRecoveredBimArtifactVersion(
                    storageObjectId,
                    bucket,
                    objectKey,
                    objectVersionId,
                    sourceUriDigest
                );
            } catch (RuntimeException recoveryFailure) {
                if (
                    recoveryFailure instanceof BusinessException business
                    && "BIM_ARTIFACT_VERSION_RECOVERY_AMBIGUOUS".equals(
                        business.getCode()
                    )
                ) {
                    recordRecoveredBimArtifactVersion(
                        storageObjectId,
                        bucket,
                        objectKey,
                        null,
                        sourceUriDigest
                    );
                }
                BusinessException failure = new BusinessException(
                    "BIM_ARTIFACT_COMPENSATION_FAILED",
                    "BIM 产物缺少可唯一确认的精确版本，已保留恢复台账。",
                    HttpStatus.INTERNAL_SERVER_ERROR
                );
                failure.addSuppressed(writeFailure);
                failure.addSuppressed(recoveryFailure);
                throw failure;
            }
        }
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("storageObjectId", storageObjectId)
            .addValue("bucket", bucket)
            .addValue("objectKey", objectKey)
            .addValue("objectVersionId", objectVersionId)
            .addValue("sourceUriDigest", sourceUriDigest);
        try {
            inDurableLedgerTransaction(() -> {
                claimBimArtifactWriteIntentCleanup(parameters);
                return null;
            });
        } catch (RuntimeException ledgerFailure) {
            BusinessException failure = new BusinessException(
                "BIM_ARTIFACT_COMPENSATION_FAILED",
                "BIM 产物写入失败，且无法锁定写入意图进行清理。",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
            failure.addSuppressed(writeFailure);
            failure.addSuppressed(ledgerFailure);
            throw failure;
        }
        requireExactBimArtifactVersionForRemoval(
            objectVersionId,
            writeFailure
        );
        try {
            client.removeObject(
                removeObjectArgs(bucket, objectKey, objectVersionId)
            );
        } catch (Exception cleanupFailure) {
            BusinessException failure = new BusinessException(
                "BIM_ARTIFACT_COMPENSATION_FAILED",
                "BIM 产物写入失败，隔离对象清理也失败。",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
            failure.addSuppressed(writeFailure);
            failure.addSuppressed(cleanupFailure);
            throw failure;
        }
        try {
            inDurableLedgerTransaction(() -> {
                finalizeBimArtifactWriteIntentCleanup(parameters);
                return null;
            });
        } catch (RuntimeException ledgerFailure) {
            BusinessException failure = new BusinessException(
                "BIM_ARTIFACT_COMPENSATION_FAILED",
                "BIM 产物物理对象已清理，但写入意图台账未能完成。",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
            failure.addSuppressed(writeFailure);
            failure.addSuppressed(ledgerFailure);
            throw failure;
        }
    }

    private String recoverSingleBimArtifactVersion(
        MinioClient client,
        String bucket,
        String objectKey
    ) {
        List<String> exactVersions = new ArrayList<>(2);
        int scanned = 0;
        try {
            Iterable<Result<Item>> results = client.listObjects(
                ListObjectsArgs.builder()
                    .bucket(bucket)
                    .prefix(objectKey)
                    .recursive(true)
                    .includeVersions(true)
                    .maxKeys(BIM_ARTIFACT_VERSION_RECOVERY_LIMIT + 1)
                    .build()
            );
            if (results == null) {
                throw new IllegalStateException(
                    "MinIO version listing returned no iterable"
                );
            }
            for (Result<Item> result : results) {
                scanned++;
                if (scanned > BIM_ARTIFACT_VERSION_RECOVERY_LIMIT) {
                    throw ambiguousBimArtifactVersionRecovery();
                }
                Item item = result.get();
                if (
                    item == null
                    || !objectKey.equals(item.objectName())
                    || item.isDeleteMarker()
                ) {
                    continue;
                }
                String versionId = text(item.versionId());
                if (versionId == null) {
                    throw ambiguousBimArtifactVersionRecovery();
                }
                if (!exactVersions.contains(versionId)) {
                    exactVersions.add(versionId);
                }
                if (exactVersions.size() > 1) {
                    throw ambiguousBimArtifactVersionRecovery();
                }
            }
        } catch (BusinessException failure) {
            throw failure;
        } catch (Exception cause) {
            BusinessException failure = new BusinessException(
                "BIM_ARTIFACT_VERSION_RECOVERY_FAILED",
                "无法按精确对象键恢复 BIM 产物版本。",
                HttpStatus.PRECONDITION_FAILED
            );
            failure.addSuppressed(cause);
            throw failure;
        }
        return exactVersions.isEmpty() ? null : exactVersions.getFirst();
    }

    private BusinessException ambiguousBimArtifactVersionRecovery() {
        return new BusinessException(
            "BIM_ARTIFACT_VERSION_RECOVERY_AMBIGUOUS",
            "BIM 产物精确对象键存在多个候选版本，已拒绝自动清理。",
            HttpStatus.CONFLICT
        );
    }

    private void recordRecoveredBimArtifactVersion(
        long storageObjectId,
        String bucket,
        String objectKey,
        String objectVersionId,
        String sourceUriDigest
    ) {
        inDurableLedgerTransaction(() -> {
            int updated = jdbcTemplate.update("""
                UPDATE data_storage_objects
                SET object_version = :objectVersionId,
                    storage_state = 'OBJECT_STORED',
                    migration_status = 'ORPHANED',
                    last_verified_at = NULL,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = :storageObjectId
                  AND provider = 'MINIO'
                  AND bucket = :bucket
                  AND object_key = :objectKey
                  AND source_provider = 'BIM_LW_ARTIFACT'
                  AND source_uri_digest = :sourceUriDigest
                  AND (
                        (
                          storage_state = 'PENDING'
                          AND migration_status = 'WRITE_INTENT'
                        )
                        OR (
                          storage_state = 'OBJECT_STORED'
                          AND migration_status = 'ORPHANED'
                        )
                      )
                  AND deleted = 0
                """, new MapSqlParameterSource()
                .addValue("storageObjectId", storageObjectId)
                .addValue("bucket", bucket)
                .addValue("objectKey", objectKey)
                .addValue("objectVersionId", objectVersionId)
                .addValue("sourceUriDigest", sourceUriDigest));
            if (updated != 1) {
                throw new BusinessException(
                    "BIM_ARTIFACT_VERSION_RECOVERY_LEDGER_FAILED",
                    "BIM 产物恢复版本无法写入孤儿台账。",
                    HttpStatus.INTERNAL_SERVER_ERROR
                );
            }
            return null;
        });
    }

    public void reconcileStaleVerifiedBimArtifactWrites() {
        try {
            reconcileStaleVerifiedBimArtifactWrites(
                BIM_ARTIFACT_RECOVERY_BATCH_SIZE
            );
        } catch (RuntimeException failure) {
            LOGGER.warn(
                "BIM artifact write recovery batch failed: {}",
                failure.getClass().getSimpleName()
            );
        }
    }

    public int reconcileStaleVerifiedBimArtifactWrites(int limit) {
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException(
                "BIM artifact recovery limit must be between 1 and 100"
            );
        }
        StorageProperties.BimArtifactRecovery recovery =
            requireBimArtifactRecoveryConfiguration();
        Instant recoveryStartedAt = Instant.now();
        MapSqlParameterSource recoveryParameters =
            new MapSqlParameterSource()
                .addValue(
                    "writeIntentBefore",
                    Timestamp.from(
                        recoveryStartedAt.minus(
                            recovery.getWriteIntentCutoff()
                        )
                    )
                )
                .addValue(
                    "stagedBefore",
                    Timestamp.from(
                        recoveryStartedAt.minus(
                            recovery.getStagedCutoff()
                        )
                    )
                )
                .addValue(
                    "retryBefore",
                    Timestamp.from(
                        recoveryStartedAt.minus(
                            recovery.getRetryCutoff()
                        )
                    )
                )
                .addValue("limit", limit);
        List<PendingBimArtifactWrite> candidates = jdbcTemplate.query("""
            SELECT id, bucket, object_key, object_version,
                   source_uri_digest, migration_status, updated_at
            FROM data_storage_objects
            WHERE provider = 'MINIO'
              AND source_provider = 'BIM_LW_ARTIFACT'
              AND source_path_digest IS NULL
              AND (
                    (
                      migration_status = 'WRITE_INTENT'
                      AND updated_at < :writeIntentBefore
                    )
                    OR (
                      migration_status = 'STAGED'
                      AND updated_at < :stagedBefore
                    )
                    OR (
                      migration_status IN ('ORPHANED', 'CLEANUP_PENDING')
                      AND updated_at < :retryBefore
                    )
                  )
              AND deleted = 0
            ORDER BY id
            LIMIT :limit
            """, recoveryParameters, (rs, rowNum) ->
            new PendingBimArtifactWrite(
                rs.getLong("id"),
                rs.getString("bucket"),
                rs.getString("object_key"),
                rs.getString("object_version"),
                rs.getString("source_uri_digest"),
                rs.getString("migration_status"),
                rs.getTimestamp("updated_at")
            )
        );
        int recovered = 0;
        for (PendingBimArtifactWrite candidate : candidates) {
            try {
                if (reconcileStaleBimArtifactWrite(candidate)) {
                    recovered++;
                }
            } catch (RuntimeException failure) {
                LOGGER.warn(
                    "BIM artifact write recovery deferred for ledger id {}: {}",
                    candidate.storageObjectId(),
                    failure.getClass().getSimpleName()
                );
            }
        }
        return recovered;
    }

    private StorageProperties.BimArtifactRecovery
    requireBimArtifactRecoveryConfiguration() {
        StorageProperties.BimArtifactRecovery recovery =
            storageProperties.getBimArtifactRecovery();
        Duration writeIntentCutoff = recovery == null
            ? null
            : recovery.getWriteIntentCutoff();
        if (
            writeIntentCutoff == null
            || writeIntentCutoff.compareTo(
                BIM_ARTIFACT_WRITE_INTENT_MIN_CUTOFF
            ) < 0
        ) {
            throw new IllegalStateException(
                "delivery.storage.bim-artifact-recovery."
                    + "write-intent-cutoff must be at least "
                    + BIM_ARTIFACT_WRITE_INTENT_MIN_CUTOFF
            );
        }
        Duration stagedCutoff = recovery.getStagedCutoff();
        if (
            stagedCutoff == null
            || stagedCutoff.compareTo(
                BIM_ARTIFACT_STAGED_MIN_CUTOFF
            ) < 0
        ) {
            throw new IllegalStateException(
                "delivery.storage.bim-artifact-recovery."
                    + "staged-cutoff must be at least "
                    + BIM_ARTIFACT_STAGED_MIN_CUTOFF
            );
        }
        Duration retryCutoff = recovery.getRetryCutoff();
        if (
            retryCutoff == null
            || retryCutoff.isZero()
            || retryCutoff.isNegative()
        ) {
            throw new IllegalStateException(
                "delivery.storage.bim-artifact-recovery."
                    + "retry-cutoff must be positive"
            );
        }
        return recovery;
    }

    private boolean reconcileStaleBimArtifactWrite(
        PendingBimArtifactWrite candidate
    ) {
        String expectedBucket = dedicatedBimArtifactBucket();
        if (
            candidate.storageObjectId() < 1
            || !expectedBucket.equals(text(candidate.bucket()))
            || !hasText(candidate.objectKey())
            || !candidate.objectKey().matches(
                "bim-lw/isolation/[0-9a-f]{2}/[0-9a-f]{32}"
            )
            || !isSha256(candidate.sourceUriDigest())
        ) {
            throw new BusinessException(
                "BIM_ARTIFACT_RECOVERY_SCOPE_INVALID",
                "BIM 产物恢复台账不属于专用存储范围。",
                HttpStatus.CONFLICT
            );
        }
        MinioClient client = providerFor("MINIO").client();
        requireBimArtifactVersioningMode(client, expectedBucket);
        String objectVersionId = text(candidate.objectVersionId());
        if (
            "STAGED".equals(candidate.migrationStatus())
            && (
                objectVersionId == null
                || candidate.observedUpdatedAt() == null
            )
        ) {
            throw new BusinessException(
                "BIM_ARTIFACT_STAGED_OBJECT_INVALID",
                "待恢复 BIM 产物缺少精确版本或恢复租约。",
                HttpStatus.CONFLICT
            );
        }
        if (objectVersionId == null) {
            try {
                objectVersionId = recoverSingleBimArtifactVersion(
                    client,
                    expectedBucket,
                    candidate.objectKey()
                );
            } catch (BusinessException recoveryFailure) {
                if (
                    "BIM_ARTIFACT_VERSION_RECOVERY_AMBIGUOUS".equals(
                        recoveryFailure.getCode()
                    )
                    && "WRITE_INTENT".equals(candidate.migrationStatus())
                ) {
                    recordAmbiguousStaleBimArtifactWrite(candidate);
                }
                throw recoveryFailure;
            }
            if (objectVersionId == null) {
                return false;
            }
        }
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("storageObjectId", candidate.storageObjectId())
            .addValue("bucket", expectedBucket)
            .addValue("objectKey", candidate.objectKey())
            .addValue("objectVersionId", objectVersionId)
            .addValue("sourceUriDigest", candidate.sourceUriDigest())
            .addValue(
                "observedUpdatedAt",
                candidate.observedUpdatedAt()
            );
        boolean claimed = inDurableLedgerTransaction(() ->
            claimStaleBimArtifactCleanup(candidate, parameters)
        );
        if (!claimed) {
            return false;
        }
        try {
            client.removeObject(
                removeObjectArgs(
                    expectedBucket,
                    candidate.objectKey(),
                    objectVersionId
                )
            );
        } catch (Exception cause) {
            BusinessException failure = new BusinessException(
                "BIM_ARTIFACT_COMPENSATION_FAILED",
                "BIM 产物恢复已锁定精确版本，但物理清理失败。",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
            failure.addSuppressed(cause);
            throw failure;
        }
        inDurableLedgerTransaction(() -> {
            finalizeBimArtifactWriteIntentCleanup(parameters);
            return null;
        });
        return true;
    }

    private void recordAmbiguousStaleBimArtifactWrite(
        PendingBimArtifactWrite candidate
    ) {
        inDurableLedgerTransaction(() -> {
            jdbcTemplate.update("""
                UPDATE data_storage_objects
                SET object_version = NULL,
                    storage_state = 'OBJECT_STORED',
                    migration_status = 'ORPHANED',
                    last_verified_at = NULL,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = :storageObjectId
                  AND provider = 'MINIO'
                  AND bucket = :bucket
                  AND object_key = :objectKey
                  AND source_provider = 'BIM_LW_ARTIFACT'
                  AND source_uri_digest = :sourceUriDigest
                  AND storage_state = 'PENDING'
                  AND migration_status = 'WRITE_INTENT'
                  AND updated_at = :observedUpdatedAt
                  AND deleted = 0
                """, new MapSqlParameterSource()
                .addValue(
                    "storageObjectId",
                    candidate.storageObjectId()
                )
                .addValue("bucket", candidate.bucket())
                .addValue("objectKey", candidate.objectKey())
                .addValue("objectVersionId", null)
                .addValue(
                    "sourceUriDigest",
                    candidate.sourceUriDigest()
                )
                .addValue(
                    "observedUpdatedAt",
                    candidate.observedUpdatedAt()
                ));
            return null;
        });
    }

    private boolean claimStaleBimArtifactCleanup(
        PendingBimArtifactWrite candidate,
        MapSqlParameterSource parameters
    ) {
        return switch (candidate.migrationStatus()) {
            case "STAGED" ->
                claimStaleStagedBimArtifactCleanup(parameters);
            case "CLEANUP_PENDING" ->
                claimStaleCleanupPendingLease(parameters);
            case "WRITE_INTENT", "ORPHANED" ->
                claimStaleWriteIntentOrOrphanCleanup(parameters);
            default -> false;
        };
    }

    private boolean claimStaleWriteIntentOrOrphanCleanup(
        MapSqlParameterSource parameters
    ) {
        return jdbcTemplate.update("""
            UPDATE data_storage_objects
            SET object_version = :objectVersionId,
                storage_state = 'OBJECT_STORED',
                migration_status = 'CLEANUP_PENDING',
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :storageObjectId
              AND provider = 'MINIO'
              AND bucket = :bucket
              AND object_key = :objectKey
              AND (
                    object_version IS NULL
                    OR object_version = :objectVersionId
                  )
              AND source_provider = 'BIM_LW_ARTIFACT'
              AND source_uri_digest = :sourceUriDigest
              AND (
                    (
                      storage_state = 'PENDING'
                      AND migration_status = 'WRITE_INTENT'
                    )
                    OR (
                      storage_state = 'OBJECT_STORED'
                      AND migration_status = 'ORPHANED'
                    )
                  )
              AND updated_at = :observedUpdatedAt
              AND deleted = 0
            """, parameters) == 1;
    }

    private boolean claimStaleStagedBimArtifactCleanup(
        MapSqlParameterSource parameters
    ) {
        return jdbcTemplate.update("""
            UPDATE data_storage_objects
            SET migration_status = 'CLEANUP_PENDING',
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :storageObjectId
              AND provider = 'MINIO'
              AND bucket = :bucket
              AND object_key = :objectKey
              AND object_version = :objectVersionId
              AND source_provider = 'BIM_LW_ARTIFACT'
              AND source_uri_digest = :sourceUriDigest
              AND storage_state = 'OBJECT_STORED'
              AND migration_status = 'STAGED'
              AND updated_at = :observedUpdatedAt
              AND deleted = 0
            """, parameters) == 1;
    }

    private boolean claimStaleCleanupPendingLease(
        MapSqlParameterSource parameters
    ) {
        return jdbcTemplate.update("""
            UPDATE data_storage_objects
            SET object_version = :objectVersionId,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :storageObjectId
              AND provider = 'MINIO'
              AND bucket = :bucket
              AND object_key = :objectKey
              AND (
                    object_version IS NULL
                    OR object_version = :objectVersionId
                  )
              AND source_provider = 'BIM_LW_ARTIFACT'
              AND source_uri_digest = :sourceUriDigest
              AND storage_state = 'OBJECT_STORED'
              AND migration_status = 'CLEANUP_PENDING'
              AND updated_at = :observedUpdatedAt
              AND deleted = 0
            """, parameters) == 1;
    }

    private void claimBimArtifactWriteIntentCleanup(
        MapSqlParameterSource parameters
    ) {
        int claimed = jdbcTemplate.update("""
            UPDATE data_storage_objects
            SET object_version = :objectVersionId,
                storage_state = 'OBJECT_STORED',
                migration_status = 'CLEANUP_PENDING',
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :storageObjectId
              AND provider = 'MINIO'
              AND bucket = :bucket
              AND object_key = :objectKey
              AND object_version = :objectVersionId
              AND source_provider = 'BIM_LW_ARTIFACT'
              AND source_uri_digest = :sourceUriDigest
              AND (
                    (
                      storage_state = 'PENDING'
                      AND migration_status = 'WRITE_INTENT'
                    )
                    OR (
                      storage_state = 'OBJECT_STORED'
                      AND migration_status = 'ORPHANED'
                    )
                  )
              AND deleted = 0
            """, parameters);
        if (claimed != 1) {
            throw new BusinessException(
                "BIM_ARTIFACT_WRITE_INTENT_CONFLICT",
                "BIM 产物写入意图已不处于可补偿状态。",
                HttpStatus.CONFLICT
            );
        }
    }

    private void finalizeBimArtifactWriteIntentCleanup(
        MapSqlParameterSource parameters
    ) {
        int cleaned = jdbcTemplate.update("""
            UPDATE data_storage_objects
            SET deleted = 1,
                delete_token = id,
                storage_state = 'DELETED',
                migration_status = 'CLEANED',
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :storageObjectId
              AND provider = 'MINIO'
              AND bucket = :bucket
              AND object_key = :objectKey
              AND object_version = :objectVersionId
              AND source_provider = 'BIM_LW_ARTIFACT'
              AND source_uri_digest = :sourceUriDigest
              AND storage_state = 'OBJECT_STORED'
              AND migration_status = 'CLEANUP_PENDING'
              AND deleted = 0
            """, parameters);
        if (cleaned != 1) {
            throw new BusinessException(
                "BIM_ARTIFACT_LEDGER_CLEANUP_FAILED",
                "BIM 产物写入意图物理对象已清理，但台账更新失败。",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
        }
    }

    public void removeStagedVerifiedBimArtifactObject(
        VerifiedBimArtifactObject staged
    ) {
        VerifiedBimArtifactObject safe = requireStagedBimArtifactObject(staged);
        ObjectWriteResult object = safe.object();
        MinioClient client = providerFor("MINIO").client();
        MapSqlParameterSource parameters = stagedBimArtifactParameters(safe);
        inDurableLedgerTransaction(() -> {
            claimStagedBimArtifactCleanup(parameters);
            return null;
        });
        requireExactBimArtifactVersionForRemoval(
            safe.objectVersionId(),
            null
        );
        try {
            client.removeObject(removeObjectArgs(
                object.bucket(),
                object.objectKey(),
                safe.objectVersionId()
            ));
        } catch (Exception cause) {
            BusinessException failure = new BusinessException(
                "BIM_ARTIFACT_COMPENSATION_FAILED",
                "BIM 产物隔离对象清理失败，已保留待清理台账。",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
            failure.addSuppressed(cause);
            throw failure;
        }
        inDurableLedgerTransaction(() -> {
            finalizeStagedBimArtifactCleanup(parameters);
            return null;
        });
    }

    private void claimStagedBimArtifactCleanup(
        MapSqlParameterSource parameters
    ) {
        int claimed = jdbcTemplate.update("""
            UPDATE data_storage_objects
            SET migration_status = 'CLEANUP_PENDING',
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :storageObjectId
              AND provider = 'MINIO'
              AND bucket = :bucket
              AND object_key = :objectKey
              AND object_version = :objectVersionId
              AND source_provider = 'BIM_LW_ARTIFACT'
              AND source_uri_digest = :sourceUriDigest
              AND storage_state = 'OBJECT_STORED'
              AND migration_status = 'STAGED'
              AND deleted = 0
            """, parameters);
        if (claimed != 1) {
            Integer pending = jdbcTemplate.queryForObject("""
                SELECT COUNT(1)
                FROM data_storage_objects
                WHERE id = :storageObjectId
                  AND provider = 'MINIO'
                  AND bucket = :bucket
                  AND object_key = :objectKey
                  AND object_version = :objectVersionId
                  AND source_provider = 'BIM_LW_ARTIFACT'
                  AND source_uri_digest = :sourceUriDigest
                  AND storage_state = 'OBJECT_STORED'
                  AND migration_status = 'CLEANUP_PENDING'
                  AND deleted = 0
                """, parameters, Integer.class);
            if (pending == null || pending != 1) {
                throw new BusinessException(
                    "BIM_ARTIFACT_NOT_STAGED",
                    "BIM 产物对象已不处于可补偿状态。",
                    HttpStatus.CONFLICT
                );
            }
        }
    }

    private void finalizeStagedBimArtifactCleanup(
        MapSqlParameterSource parameters
    ) {
        int cleaned = jdbcTemplate.update("""
            UPDATE data_storage_objects
            SET deleted = 1,
                delete_token = id,
                storage_state = 'DELETED',
                migration_status = 'CLEANED',
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :storageObjectId
              AND provider = 'MINIO'
              AND bucket = :bucket
              AND object_key = :objectKey
              AND object_version = :objectVersionId
              AND source_provider = 'BIM_LW_ARTIFACT'
              AND source_uri_digest = :sourceUriDigest
              AND storage_state = 'OBJECT_STORED'
              AND migration_status = 'CLEANUP_PENDING'
              AND deleted = 0
            """, parameters);
        if (cleaned != 1) {
            throw new BusinessException(
                "BIM_ARTIFACT_LEDGER_CLEANUP_FAILED",
                "BIM 产物物理对象已清理，但待清理台账更新失败。",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
        }
    }

    private void requireExactBimArtifactVersionForRemoval(
        String objectVersionId,
        Throwable originalFailure
    ) {
        if (objectVersionId != null) {
            return;
        }
        BusinessException failure = new BusinessException(
            "BIM_ARTIFACT_COMPENSATION_FAILED",
            "BIM 产物没有精确版本号，无法确认物理清理不会生成删除标记。",
            HttpStatus.INTERNAL_SERVER_ERROR
        );
        if (originalFailure != null) {
            failure.addSuppressed(originalFailure);
        }
        throw failure;
    }

    @Transactional
    public void markVerifiedBimArtifactsPublished(
        List<VerifiedBimArtifactObject> stagedObjects
    ) {
        if (stagedObjects == null || stagedObjects.isEmpty()) {
            throw new BusinessException(
                "BIM_ARTIFACT_PUBLISH_BATCH_REQUIRED",
                "BIM 产物发布批次不能为空。",
                HttpStatus.BAD_REQUEST
            );
        }
        if (stagedObjects.size() != 9) {
            throw new BusinessException(
                "BIM_ARTIFACT_PUBLISH_BATCH_SIZE",
                "BIM_VIEW 发布必须包含八个业务产物和一个清单。",
                HttpStatus.BAD_REQUEST
            );
        }
        List<VerifiedBimArtifactObject> safeObjects = stagedObjects.stream()
            .map(this::requireStagedBimArtifactObject)
            .toList();
        List<Long> storageObjectIds = safeObjects.stream()
            .map(VerifiedBimArtifactObject::storageObjectId)
            .distinct()
            .toList();
        if (storageObjectIds.size() != stagedObjects.size()) {
            throw new BusinessException(
                "BIM_ARTIFACT_PUBLISH_BATCH_DUPLICATE",
                "BIM 产物发布批次包含重复对象。",
                HttpStatus.BAD_REQUEST
            );
        }
        for (VerifiedBimArtifactObject safe : safeObjects) {
            Long lockedId;
            try {
                lockedId = jdbcTemplate.queryForObject("""
                    SELECT id
                    FROM data_storage_objects
                    WHERE id = :storageObjectId
                      AND provider = 'MINIO'
                      AND bucket = :bucket
                      AND object_key = :objectKey
                      AND object_version = :objectVersionId
                      AND source_provider = 'BIM_LW_ARTIFACT'
                      AND source_uri_digest = :sourceUriDigest
                      AND storage_state = 'OBJECT_STORED'
                      AND migration_status = 'STAGED'
                      AND deleted = 0
                    FOR UPDATE
                    """,
                    stagedBimArtifactParameters(safe),
                    Long.class);
            } catch (EmptyResultDataAccessException missing) {
                lockedId = null;
            }
            if (
                lockedId == null
                || lockedId.longValue() != safe.storageObjectId()
            ) {
                throw new BusinessException(
                    "BIM_ARTIFACT_PUBLISH_LEDGER_CONFLICT",
                    "BIM 产物发布台账状态不完整，已保留对象供恢复。",
                    HttpStatus.CONFLICT
                );
            }
        }
        int published;
        try {
            published = jdbcTemplate.update("""
                UPDATE data_storage_objects
                SET migration_status = 'COMPLETED',
                    updated_at = CURRENT_TIMESTAMP
                WHERE id IN (:storageObjectIds)
                  AND source_provider = 'BIM_LW_ARTIFACT'
                  AND storage_state = 'OBJECT_STORED'
                  AND migration_status = 'STAGED'
                  AND deleted = 0
                """, new MapSqlParameterSource(
                "storageObjectIds",
                storageObjectIds
            ));
        } catch (RuntimeException cause) {
            BusinessException failure = new BusinessException(
                "BIM_ARTIFACT_PUBLISH_LEDGER_FAILED",
                "BIM 产物发布台账更新失败，已保留对象供恢复。",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
            failure.addSuppressed(cause);
            throw failure;
        }
        if (published != storageObjectIds.size()) {
            throw new BusinessException(
                "BIM_ARTIFACT_PUBLISH_LEDGER_CONFLICT",
                "BIM 产物发布台账状态不完整，已保留对象供恢复。",
                HttpStatus.CONFLICT
            );
        }
    }

    private MapSqlParameterSource stagedBimArtifactParameters(
        VerifiedBimArtifactObject staged
    ) {
        ObjectWriteResult object = staged.object();
        return new MapSqlParameterSource()
            .addValue("storageObjectId", staged.storageObjectId())
            .addValue("bucket", object.bucket())
            .addValue("objectKey", object.objectKey())
            .addValue("objectVersionId", staged.objectVersionId())
            .addValue("sourceUriDigest", object.sourceUriDigest());
    }

    private VerifiedBimArtifactObject requireStagedBimArtifactObject(
        VerifiedBimArtifactObject staged
    ) {
        if (staged == null) {
            throw new BusinessException(
                "BIM_ARTIFACT_STAGED_OBJECT_REQUIRED",
                "BIM 产物补偿目标不能为空。",
                HttpStatus.BAD_REQUEST
            );
        }
        ObjectWriteResult object = staged.object();
        String expectedBucket = dedicatedBimArtifactBucket();
        if (
            !"MINIO".equals(object.provider())
            || !Objects.equals(expectedBucket, object.bucket())
            || !hasText(object.sourceUriDigest())
            || !isSha256(object.sourceUriDigest())
            || !hasText(object.objectKey())
            || !object.objectKey().matches(
                "bim-lw/isolation/[0-9a-f]{2}/[0-9a-f]{32}"
            )
            || staged.objectVersionId() == null
            || staged.objectVersionId().isBlank()
            || staged.objectVersionId().length() > 128
            || staged.objectVersionId().chars()
                .anyMatch(Character::isISOControl)
        ) {
            throw new BusinessException(
                "BIM_ARTIFACT_STAGED_OBJECT_INVALID",
                "BIM 产物补偿目标不符合隔离对象契约。",
                HttpStatus.BAD_REQUEST
            );
        }
        return staged;
    }

    public void removeDerivedObject(ObjectWriteResult result) {
        if (result == null || !isObjectProvider(result.provider())
            || !hasText(result.bucket()) || !hasText(result.objectKey())) {
            return;
        }
        try {
            ObjectStorageProvider provider = providerFor(result.provider());
            provider.client().removeObject(removeObjectArgs(
                result.bucket(), result.objectKey(), text(result.objectVersionId())
            ));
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
            || !isRemovableUncommittedUploadKey(result.objectKey())) {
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

    private static boolean isRemovableUncommittedUploadKey(String objectKey) {
        return objectKey.matches("objects/[0-9a-f]{2}/[0-9a-f]{32}")
            || objectKey.matches("staging/resumable/[0-9a-f]{64}/[0-9]+/[0-9]+/[0-9a-f]{32}");
    }

    private static String normalizeResumableChecksum(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException("UPLOAD_FINAL_CHECKSUM_REQUIRED",
                "上传文件完整校验值不能为空", HttpStatus.BAD_REQUEST);
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT).replaceFirst("^sha256:", "");
        if (!normalized.matches("[0-9a-f]{64}")) {
            throw new BusinessException("UPLOAD_FINAL_CHECKSUM_INVALID",
                "上传文件完整校验值格式不正确", HttpStatus.BAD_REQUEST);
        }
        return normalized;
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
                null,
                endpointType,
                "NOT_CONFIGURED",
                "对象存储未完整配置，不能启动真实项目对象化。"
            );
        }
        try {
            MinioClient client = minioClient(config);
            String bucket = defaultBucket(providerCode);
            // A status request must not create object versions or deletion markers.
            // Bucket access does not establish write permission; keep it unknown.
            if (!client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
                return new StorageProviderReadinessResponse(
                    providerCode, true, true, false, null, endpointType,
                    "BUCKET_MISSING", "对象存储桶尚未创建；健康检查不会自动创建，写入能力未验证。"
                );
            }
        } catch (Exception exception) {
            return new StorageProviderReadinessResponse(
                providerCode, true, false, false, null, endpointType,
                "UNREACHABLE", "对象存储当前不可达或凭证不可用，写入能力未验证。"
            );
        }
        String readinessStatus;
        String message;
        if ("LOCAL_DEV_MINIO".equals(endpointType)) {
            readinessStatus = "LOCAL_DEV_ONLY";
            message = "本机开发对象存储可用，但尚未确认 NAS 侧 MinIO，不能启动真实全项目对象化。";
        } else {
            readinessStatus = "READ_ONLY_READY";
            message = "对象存储桶可访问；健康检查仅查询桶状态，文件读写能力未验证。";
        }
        return new StorageProviderReadinessResponse(
            providerCode,
            true,
            true,
            true,
            null,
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
        return providerFor(providerCode,null);
    }

    private ObjectStorageProvider providerFor(String providerCode,Duration callTimeout) {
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
        return new ObjectStorageProvider(providerCode,callTimeout==null?minioClient(config):minioClient(config,callTimeout));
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

    private String dedicatedBimArtifactBucket() {
        String base = defaultBucket("MINIO");
        if (base.endsWith(BIM_ARTIFACT_BUCKET_SUFFIX)) {
            return base;
        }
        String candidate = base + BIM_ARTIFACT_BUCKET_SUFFIX;
        if (candidate.length() <= 63) {
            return candidate;
        }
        return "bim-lw-" + sha256Text(base).substring(0, 40);
    }

    private void requireDedicatedBimArtifactBucket(
        MinioClient client,
        String bucket
    ) throws Exception {
        if (!client.bucketExists(
            BucketExistsArgs.builder().bucket(bucket).build()
        )) {
            throw new BusinessException(
                "BIM_ARTIFACT_BUCKET_REQUIRED",
                "BIM 产物专用 MinIO bucket 尚未创建。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
    }

    private void ensureBucket(MinioClient client, String bucket) throws Exception {
        boolean exists = client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
        if (!exists) {
            client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        }
    }

    MinioClient minioClient(StorageProperties.ObjectStorageProvider config) {
        return minioClient(config, BIM_ARTIFACT_REMOTE_CALL_TIMEOUT);
    }

    static Duration nasIntakeRemoteCallTimeout(long sizeBytes) {
        if(sizeBytes<0)throw new IllegalArgumentException("Invalid NAS intake size");
        long seconds=60+sizeBytes/(1024*1024)+(sizeBytes%(1024*1024)==0?0:1);
        return Duration.ofSeconds(Math.max(15*60,Math.min(6*60*60,seconds)));
    }

    MinioClient minioClient(StorageProperties.ObjectStorageProvider config, Duration callTimeout) {
        return MinioClient.builder()
            .endpoint(config.getEndpoint())
            .credentials(config.getAccessKey(), config.getSecretKey())
            .httpClient(objectStorageTransport.newBuilder()
                .callTimeout(callTimeout)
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

    private NasSourceSnapshot requireObjectificationSourceSnapshot(Long fileId,boolean explicitRepair) {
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
        boolean inSyncRepair=explicitRepair && "IN_SYNC".equals(binding.contentState());
        if (!repairRequired && !inSyncRepair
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

    private ExactSourceGrant validateGrantDescription(ExactSourceGrant grant) {
        ExactSourceGrant safe = Objects.requireNonNull(grant, "grant");
        try {
            exactSourceGrantValidator.validateDescribe(safe);
            return safe;
        } catch (ExactSourceGrantRejectedException rejection) {
            throw sourceGrantRejected(rejection);
        }
    }

    private ExactSourceRangePermit authorizeGrantRange(
        ExactSourceGrant grant,
        long offset,
        long length
    ) {
        try {
            return exactSourceGrantValidator.authorizeRange(
                grant,
                offset,
                length
            );
        } catch (ExactSourceGrantRejectedException rejection) {
            throw sourceGrantRejected(rejection);
        }
    }

    private BusinessException sourceGrantRejected(
        ExactSourceGrantRejectedException rejection
    ) {
        HttpStatus status = switch (rejection.code()) {
            case "OBJECTIFIED_SOURCE_RANGE_NOT_SATISFIABLE" ->
                HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE;
            case "OBJECTIFIED_SOURCE_GRANT_RANGE_INVALID" ->
                HttpStatus.BAD_REQUEST;
            default -> HttpStatus.PRECONDITION_FAILED;
        };
        return new BusinessException(
            rejection.code(),
            rejection.getMessage(),
            status
        );
    }

    /**
     * Bounded internal preflight. The application caller must first authorize the explicit
     * employee request and then recheck the same binding before making any write.
     */
    public LegacyIfcPrefix readPinnedLegacyIfcPrefix(ExactSourceBinding binding) {
        if (!"IFC".equals(binding.sourceFormat())
            || !("text/plain".equals(binding.mimeType()) || "application/ifc".equals(binding.mimeType()))) {
            throw new IllegalArgumentException("A fixed legacy IFC binding is required");
        }
        PinnedObjectVersion pinned = loadPinnedObject(binding, true);
        var verified = statPinnedObject(binding, pinned, true, null);
        int length = (int) Math.min(binding.sizeBytes(), 16 * 1024L);
        try (var response = verified.client().getObject(exactSourceGetObjectArgs(pinned, 0, length))) {
            byte[] prefix = response.readNBytes(length);
            if (prefix.length == length) {
                return new LegacyIfcPrefix(prefix, verified.contentType());
            }
        } catch (Exception exception) {
            // The provider exception contains internal storage coordinates.
        }
        throw new BusinessException("OBJECTIFIED_SOURCE_UNAVAILABLE",
            "对象化源文件头不存在或不可读取。", HttpStatus.PRECONDITION_FAILED);
    }

    public record LegacyIfcPrefix(byte[] bytes, String physicalMime) {
        public LegacyIfcPrefix { bytes = bytes.clone(); }
        @Override public byte[] bytes() { return bytes.clone(); }
    }

    private VerifiedPinnedObject verifyPinnedObject(ExactSourceGrant grant) {
        var binding = new ExactSourceBinding(grant.projectId(), grant.fileId(), grant.revisionId(),
            grant.sourceRevisionObjectId(), grant.sourceObjectVersionId(), grant.storageObjectId(),
            grant.physicalObjectVersionId(), grant.checksum(), grant.sizeBytes(), grant.mimeType(), grant.sourceFormat());
        return statPinnedObject(binding, loadPinnedObject(binding, false), false, grant);
    }

    private PinnedObjectVersion loadPinnedObject(ExactSourceBinding binding, boolean legacyHead) {
        String scope = legacyHead ? """
              AND project.status = 'ACTIVE' AND project.asset_status = 'ACTIVE'
              AND file.delete_token = 0 AND file.file_kind IN ('MODEL','DOCUMENT')
              AND LOWER(COALESCE(NULLIF(revision.original_name,''),file.original_name)) LIKE '%.ifc'
              AND file.process_status = 'PROCESSED' AND file.source_state = 'SOURCE_ACTIVE'
              AND file.logical_quarantine_record_id IS NULL
              AND object_version.delete_token = 0 AND storage_object.delete_token = 0
              AND file.mime_type=:preflightMime AND revision.mime_type=:preflightMime
              AND object_version.content_type=:preflightMime AND storage_object.content_type=:preflightMime
              AND (:preflightMime='text/plain' OR file.file_kind='DOCUMENT')
              AND (SELECT COUNT(*) FROM data_file_object_versions reference_version
                   WHERE reference_version.storage_object_id = storage_object.id) = 1
            """ : "";
        List<PinnedObjectVersion> rows = jdbcTemplate.query("""
            SELECT file.project_id,
                   file.id AS file_id,
                   file.original_name,
                   file.current_revision_id,
                   file.deleted AS file_deleted,
                   project.deleted AS project_deleted,
                   revision.id AS revision_id,
                   revision.status AS revision_status,
                   revision.checksum AS revision_checksum,
                   revision.size_bytes AS revision_size_bytes,
                   revision.mime_type AS revision_mime_type,
                   source_binding.id AS source_revision_object_id,
                   source_binding.current_read AS source_binding_current_read,
                   source_binding.retired_at AS source_binding_retired_at,
                   object_version.id AS object_version_id,
                   object_version.active AS object_version_active,
                   object_version.storage_state AS version_storage_state,
                   object_version.migration_status AS version_migration_status,
                   object_version.deleted AS version_deleted,
                   object_version.checksum AS version_checksum,
                   object_version.size_bytes AS version_size_bytes,
                   object_version.content_type AS version_content_type,
                   storage_object.id AS storage_object_id,
                   storage_object.provider,
                   storage_object.bucket,
                   storage_object.object_key,
                   storage_object.exact_source_pin AS physical_object_version_id,
                   storage_object.storage_state AS object_storage_state,
                   storage_object.migration_status AS object_migration_status,
                   storage_object.deleted AS object_deleted,
                   storage_object.checksum AS object_checksum,
                   storage_object.size_bytes AS object_size_bytes,
                   storage_object.content_type AS object_content_type,
                   COALESCE(object_version.checksum, storage_object.checksum) AS checksum,
                   COALESCE(object_version.size_bytes, storage_object.size_bytes) AS size_bytes,
                   COALESCE(object_version.content_type, storage_object.content_type) AS content_type,
                   COALESCE(object_version.last_verified_at, storage_object.last_verified_at)
                       AS last_verified_at
            FROM data_file_resources file
            JOIN core_projects project
              ON project.id = file.project_id
            JOIN data_file_revisions revision
              ON revision.project_id = file.project_id
             AND revision.file_id = file.id
            JOIN data_file_revision_objects source_binding
              ON source_binding.project_id = file.project_id
             AND source_binding.file_id = file.id
             AND source_binding.revision_id = revision.id
            JOIN data_file_object_versions object_version
              ON object_version.file_id = file.id
             AND object_version.id = source_binding.object_version_id
            JOIN data_storage_objects storage_object
              ON storage_object.id = object_version.storage_object_id
            WHERE file.project_id = :projectId
              AND file.id = :fileId
              AND revision.id = :revisionId
              AND source_binding.id = :sourceRevisionObjectId
              AND object_version.id = :objectVersionId
              AND storage_object.id = :storageObjectId
              AND storage_object.exact_source_pin = :physicalObjectVersionId
            """ + scope + """
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", binding.projectId())
            .addValue("preflightMime", binding.mimeType())
            .addValue("fileId", binding.fileId())
            .addValue("revisionId", binding.revisionId())
            .addValue(
                "sourceRevisionObjectId",
                binding.sourceRevisionObjectId()
            )
            .addValue("objectVersionId", binding.sourceObjectVersionId())
            .addValue("storageObjectId", binding.storageObjectId())
            .addValue(
                "physicalObjectVersionId",
                binding.physicalObjectVersionId()
            ), (rs, rowNum) -> {
                Timestamp verifiedAt = rs.getTimestamp("last_verified_at");
                Timestamp retiredAt = rs.getTimestamp(
                    "source_binding_retired_at"
                );
                return new PinnedObjectVersion(
                    rs.getLong("project_id"),
                    rs.getLong("file_id"),
                    rs.getString("original_name"),
                    rs.getObject("current_revision_id", Long.class),
                    rs.getLong("revision_id"),
                    rs.getString("revision_status"),
                    normalizedChecksum(rs.getString("revision_checksum")),
                    rs.getObject("revision_size_bytes", Long.class),
                    rs.getString("revision_mime_type"),
                    rs.getLong("source_revision_object_id"),
                    rs.getBoolean("source_binding_current_read"),
                    retiredAt == null ? null : retiredAt.toInstant(),
                    rs.getLong("object_version_id"),
                    rs.getBoolean("object_version_active"),
                    rs.getString("version_storage_state"),
                    rs.getString("version_migration_status"),
                    normalizedChecksum(rs.getString("version_checksum")),
                    rs.getObject("version_size_bytes", Long.class),
                    rs.getString("version_content_type"),
                    rs.getLong("storage_object_id"),
                    rs.getBoolean("project_deleted"),
                    rs.getBoolean("file_deleted"),
                    rs.getBoolean("version_deleted"),
                    rs.getBoolean("object_deleted"),
                    normalizeProvider(rs.getString("provider"), null, null),
                    rs.getString("bucket"),
                    rs.getString("object_key"),
                    rs.getString("physical_object_version_id"),
                    rs.getString("object_storage_state"),
                    rs.getString("object_migration_status"),
                    normalizedChecksum(rs.getString("object_checksum")),
                    rs.getObject("object_size_bytes", Long.class),
                    rs.getString("object_content_type"),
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
        validatePinnedObject(pinned, binding);
        return pinned;
    }

    private VerifiedPinnedObject statPinnedObject(ExactSourceBinding binding, PinnedObjectVersion pinned,
        boolean legacyHead, ExactSourceGrant grant) {
        ObjectStorageProvider provider = providerFor(pinned.provider());
        try {
            StatObjectResponse stat = provider.client().statObject(
                exactSourceStatObjectArgs(pinned)
            );
            if (!matchesExactSourcePhysicalPin(
                pinned.physicalObjectVersionId(),
                stat
            )) {
                throw new BusinessException(
                    "OBJECTIFIED_SOURCE_PHYSICAL_VERSION_MISMATCH",
                    "对象化源文件物理版本校验失败。",
                    HttpStatus.CONFLICT
                );
            }
            if (stat.size() != pinned.sizeBytes()) {
                throw new BusinessException(
                    "OBJECTIFIED_SOURCE_SIZE_MISMATCH",
                    "对象化源文件大小校验失败。",
                    HttpStatus.CONFLICT);
            }
            String contentType = normalizeSourceMimeType(stat.contentType());
            if (!legacyHead && (legacyIfcPhysicalMime(binding, pinned, contentType)
                || attestedLegacyTextIfc(grant, binding, contentType))) {
                contentType = normalizeSourceMimeType(binding.mimeType());
            } else if (legacyHead && "text/plain".equals(binding.mimeType())
                ? !("text/plain".equals(contentType) || isGenericSourceMimeType(contentType))
                : !matchesMimeType(binding.mimeType(), contentType)) {
                throw new BusinessException(
                    "OBJECTIFIED_SOURCE_MIME_MISMATCH",
                    "对象化源文件 MIME 校验失败。",
                    HttpStatus.CONFLICT
                );
            }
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

    private boolean attestedLegacyTextIfc(ExactSourceGrant grant, ExactSourceBinding binding, String physicalMime) {
        if (!"text/plain".equals(physicalMime) || grant == null
            || !"bim-lw-v2-source-materialization".equals(grant.audience())
            || !"application/ifc".equals(binding.mimeType()) || !"IFC".equals(binding.sourceFormat())) return false;
        var args = new MapSqlParameterSource("binding", binding.sourceRevisionObjectId())
            .addValue("project", binding.projectId()).addValue("file", binding.fileId())
            .addValue("revision", binding.revisionId()).addValue("version", binding.sourceObjectVersionId())
            .addValue("object", binding.storageObjectId()).addValue("pin", binding.physicalObjectVersionId())
            .addValue("checksum", binding.checksum()).addValue("size", binding.sizeBytes())
            .addValue("job", grant.jobId()).addValue("attempt", grant.attemptId())
            .addValue("epoch", grant.leaseEpoch()).addValue("fence", grant.fencingTokenDigest());
        return jdbcTemplate.queryForList("""
            SELECT e.revision_object_id
            FROM visualization_bim_lw_mac_legacy_ifc_evidence e
            JOIN visualization_bim_lw_jobs j ON j.id=:job AND j.project_id=e.project_id AND j.file_id=e.file_id
                AND j.revision_id=e.revision_id AND j.source_revision_object_id=e.revision_object_id
                AND j.source_object_version_id=e.object_version_id AND j.source_storage_object_id=e.storage_object_id
                AND j.source_checksum=e.source_checksum AND j.source_size_bytes=e.source_size
                AND BINARY j.source_physical_object_version_id=BINARY :pin
            JOIN visualization_bim_lw_attempts a ON a.job_id=j.id AND a.id=:attempt AND a.active_job_id=j.id
                AND a.lease_epoch=:epoch AND SHA2(a.fencing_token,256)=:fence AND a.lease_expires_at>UTC_TIMESTAMP(6)
            WHERE j.status='RUNNING' AND j.request_origin='MANUAL' AND j.priority_class='MANUAL_HIGH'
              AND NOT EXISTS (SELECT 1 FROM visualization_bim_worker_attempt_bindings b WHERE b.attempt_id=a.id)
              AND e.revision_object_id=:binding AND e.project_id=:project AND e.file_id=:file AND e.revision_id=:revision
              AND e.object_version_id=:version AND e.storage_object_id=:object AND e.source_checksum=:checksum
              AND e.source_size=:size AND e.physical_pin_digest=SHA2(:pin,256) AND e.physical_mime='text/plain'
            """, args, Long.class).size() == 1;
    }

    private static GetObjectArgs exactSourceGetObjectArgs(
        PinnedObjectVersion pinned,
        long offset,
        long length
    ) {
        GetObjectArgs.Builder builder = GetObjectArgs.builder()
            .bucket(pinned.bucket())
            .object(pinned.objectKey())
            .offset(offset)
            .length(length);
        String etag = etagFromExactSourcePin(pinned.physicalObjectVersionId());
        if (etag == null) {
            builder.versionId(pinned.physicalObjectVersionId());
        } else {
            builder.matchETag(etag);
        }
        return builder.build();
    }

    private static StatObjectArgs exactSourceStatObjectArgs(
        PinnedObjectVersion pinned
    ) {
        StatObjectArgs.Builder builder = StatObjectArgs.builder()
            .bucket(pinned.bucket())
            .object(pinned.objectKey());
        String etag = etagFromExactSourcePin(pinned.physicalObjectVersionId());
        if (etag == null) {
            builder.versionId(pinned.physicalObjectVersionId());
        } else {
            builder.matchETag(etag);
        }
        return builder.build();
    }

    private static boolean matchesExactSourcePhysicalPin(
        String expectedPin,
        StatObjectResponse stat
    ) {
        String expectedEtag = etagFromExactSourcePin(expectedPin);
        if (expectedEtag != null) {
            return expectedEtag.equals(normalizeEtag(stat.etag()));
        }
        String actualVersion = stat.versionId();
        return actualVersion != null && expectedPin.equals(actualVersion.trim());
    }

    private static String etagFromExactSourcePin(String value) {
        if (value == null || !value.startsWith(EXACT_SOURCE_ETAG_PREFIX)) {
            return null;
        }
        String etag = normalizeEtag(value.substring(EXACT_SOURCE_ETAG_PREFIX.length()));
        if (etag == null || etag.length() > 200 || etag.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_PHYSICAL_VERSION_INVALID",
                "对象化源文件物理版本标识无效。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        return etag;
    }

    private static String normalizeEtag(String value) {
        if (value == null || value.isBlank()) return null;
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() >= 2
            && normalized.startsWith("\"")
            && normalized.endsWith("\"")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return normalized.isBlank() ? null : normalized;
    }

    private void validatePinnedObject(
        PinnedObjectVersion pinned,
        ExactSourceBinding grant
    ) {
        if (pinned.projectId() != grant.projectId()
            || pinned.fileId() != grant.fileId()
            || pinned.revisionId() != grant.revisionId()
            || pinned.sourceRevisionObjectId()
                != grant.sourceRevisionObjectId()
            || pinned.objectVersionId() != grant.sourceObjectVersionId()
            || pinned.storageObjectId() != grant.storageObjectId()
            || pinned.currentRevisionId() == null
            || pinned.currentRevisionId() != grant.revisionId()) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_BINDING_MISMATCH",
                "对象化源文件版本绑定已变化。",
                HttpStatus.CONFLICT
            );
        }
        if (!"READY".equalsIgnoreCase(pinned.revisionStatus())
            || !pinned.sourceBindingCurrentRead()
            || pinned.sourceBindingRetiredAt() != null) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_REVISION_NOT_CURRENT",
                "对象化源文件业务版本已变化。",
                HttpStatus.CONFLICT
            );
        }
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
        if (!hasText(pinned.physicalObjectVersionId())) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_PHYSICAL_VERSION_REQUIRED",
                "对象化源文件缺少不可变物理版本。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        if (!pinned.physicalObjectVersionId().equals(
            grant.physicalObjectVersionId()
        )) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_PHYSICAL_VERSION_MISMATCH",
                "对象化源文件物理版本校验失败。",
                HttpStatus.CONFLICT
            );
        }
        if (!matchesChecksum(grant.checksum(), pinned.revisionChecksum())
            || !matchesChecksum(grant.checksum(), pinned.versionChecksum())
            || !matchesChecksum(grant.checksum(), pinned.objectChecksum())
            || !matchesChecksum(grant.checksum(), pinned.checksum())) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_CHECKSUM_MISMATCH",
                "对象化源文件 SHA-256 校验失败。",
                HttpStatus.CONFLICT);
        }
        if (!matchesSize(grant.sizeBytes(), pinned.revisionSizeBytes())
            || !matchesSize(grant.sizeBytes(), pinned.versionSizeBytes())
            || !matchesSize(grant.sizeBytes(), pinned.objectSizeBytes())
            || !matchesSize(grant.sizeBytes(), pinned.sizeBytes())) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_SIZE_MISMATCH",
                "对象化源文件大小校验失败。",
                HttpStatus.CONFLICT);
        }
        if (!matchesMimeType(grant.mimeType(), pinned.revisionMimeType())
            || !matchesMimeType(grant.mimeType(), pinned.versionContentType())
            || !matchesMimeType(grant.mimeType(), pinned.objectContentType())
            || !matchesMimeType(grant.mimeType(), pinned.contentType())) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_MIME_MISMATCH",
                "对象化源文件 MIME 校验失败。",
                HttpStatus.CONFLICT
            );
        }
        if (!grant.sourceFormat().equals(sourceFormat(pinned.originalName()))) {
            throw new BusinessException(
                "OBJECTIFIED_SOURCE_FORMAT_MISMATCH",
                "对象化源文件格式校验失败。",
                HttpStatus.CONFLICT
            );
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

    private boolean matchesChecksum(String expected, String actual) {
        return isSha256(actual) && expected.equals(actual);
    }

    private boolean matchesSize(long expected, Long actual) {
        return actual != null && actual == expected;
    }

    private boolean matchesMimeType(String expected, String actual) {
        if (!hasText(actual)) {
            return true;
        }
        String normalizedExpected = normalizeSourceMimeType(expected);
        String normalizedActual = normalizeSourceMimeType(actual);
        return Objects.equals(normalizedExpected, normalizedActual)
            || isGenericSourceMimeType(normalizedExpected);
    }

    private boolean legacyIfcPhysicalMime(
        ExactSourceBinding grant,
        PinnedObjectVersion pinned,
        String physicalContentType
    ) {
        return "IFC".equals(grant.sourceFormat())
            && "IFC".equals(sourceFormat(pinned.originalName()))
            && "application/ifc".equals(
                normalizeSourceMimeType(grant.mimeType())
            )
            && "application/ifc".equals(
                normalizeSourceMimeType(pinned.revisionMimeType())
            )
            && "application/ifc".equals(
                normalizeSourceMimeType(pinned.versionContentType())
            )
            && "application/ifc".equals(
                normalizeSourceMimeType(pinned.objectContentType())
            )
            && "application/ifc".equals(
                normalizeSourceMimeType(pinned.contentType())
            )
            && isGenericSourceMimeType(physicalContentType);
    }

    private boolean isGenericSourceMimeType(String value) {
        return "application/octet-stream".equals(value)
            || "binary/octet-stream".equals(value);
    }

    private String normalizeSourceMimeType(String value) {
        String normalized = text(value);
        if (normalized == null) {
            return null;
        }
        normalized = normalized.toLowerCase(Locale.ROOT);
        int parameters = normalized.indexOf(';');
        return parameters < 0
            ? normalized
            : normalized.substring(0, parameters).trim();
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
        Long sizeBytes,
        boolean[] retiredCandidate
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
            // Resolver failures propagate before I/O; a missing retirement ledger is not permission.
            if (mirrorKeyRetired(provider.providerCode(), candidate.bucket(), candidate.objectKey())) {
                retiredCandidate[0] = true;
                return null;
            }
            ReusableProjectObject verifiedCandidate = null;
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
                    verifiedCandidate = new ReusableProjectObject(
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
            if (verifiedCandidate != null) {
                if (mirrorKeyRetired(provider.providerCode(), candidate.bucket(), candidate.objectKey())) {
                    retiredCandidate[0] = true;
                    return null;
                }
                return verifiedCandidate;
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

    private boolean mirrorKeyRetired(String provider, String bucket, String key) {
        return "MINIO".equals(provider) && keyRetirement.retired(provider, bucket, key);
    }

    private String unretiredMirrorKey(String provider, String bucket, String candidate) {
        for (int attempt = 0; attempt < 3; attempt++) {
            if (!mirrorKeyRetired(provider, bucket, candidate)) return candidate;
            candidate = ObjectPrimaryObjectKey.create();
        }
        throw new BusinessException("NAS_COPY_REPLACEMENT_KEY_UNAVAILABLE",
            "对象键已退休，暂时无法安全分配新对象键。", HttpStatus.CONFLICT);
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

    private String sha256Object(MinioClient client, String bucket, String objectKey) {
        return sha256Object(client, bucket, objectKey, null);
    }

    private String sha256Object(
        MinioClient client,
        String bucket,
        String objectKey,
        String objectVersionId
    ) {
        try (InputStream inputStream = client.getObject(
            getObjectArgs(bucket, objectKey, objectVersionId)
        )) {
            return sha256Stream(inputStream);
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BusinessException("STORAGE_MIGRATION_CHECKSUM_FAILED",
                "对象存储校验值读取失败", HttpStatus.PRECONDITION_FAILED);
        }
    }

    private VersioningConfiguration.Status requireBimArtifactVersioningMode(
        MinioClient client,
        String bucket
    ) {
        try {
            VersioningConfiguration configuration =
                client.getBucketVersioning(
                    GetBucketVersioningArgs.builder().bucket(bucket).build()
                );
            VersioningConfiguration.Status status = configuration == null
                ? null
                : configuration.status();
            if (status != VersioningConfiguration.Status.ENABLED) {
                throw new BusinessException(
                    "BIM_ARTIFACT_BUCKET_VERSIONING_REQUIRED",
                    "BIM 产物专用 bucket 必须完整启用版本控制。",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            return status;
        } catch (BusinessException error) {
            throw error;
        } catch (Exception cause) {
            BusinessException failure = new BusinessException(
                "BIM_ARTIFACT_BUCKET_VERSIONING_UNKNOWN",
                "无法确认 BIM 产物 bucket 的版本控制状态。",
                HttpStatus.PRECONDITION_FAILED
            );
            failure.addSuppressed(cause);
            throw failure;
        }
    }

    private StatObjectArgs statObjectArgs(
        String bucket,
        String objectKey,
        String objectVersionId
    ) {
        if (objectVersionId == null) {
            return StatObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .build();
        }
        return StatObjectArgs.builder()
            .bucket(bucket)
            .object(objectKey)
            .versionId(objectVersionId)
            .build();
    }

    private GetObjectArgs getObjectArgs(
        String bucket,
        String objectKey,
        String objectVersionId
    ) {
        if (objectVersionId == null) {
            return GetObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .build();
        }
        return GetObjectArgs.builder()
            .bucket(bucket)
            .object(objectKey)
            .versionId(objectVersionId)
            .build();
    }

    private RemoveObjectArgs removeObjectArgs(
        String bucket,
        String objectKey,
        String objectVersionId
    ) {
        if (objectVersionId == null) {
            return RemoveObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .build();
        }
        return RemoveObjectArgs.builder()
            .bucket(bucket)
            .object(objectKey)
            .versionId(objectVersionId)
            .build();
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
        Instant verifiedAt,
        String objectVersionId
    ) {
        public ObjectWriteResult(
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
            this(
                provider, bucket, objectKey, etag, checksum, contentType, sizeBytes,
                sourceUriDigest, verifiedAt, null
            );
        }
    }

    public record ResumableUploadPartReference(
        int partNumber,
        String provider,
        String bucket,
        String objectKey,
        String checksum,
        long sizeBytes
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

    public record VerifiedBimArtifactObject(
        long storageObjectId,
        ObjectWriteResult object,
        String objectVersionId
    ) {

        public VerifiedBimArtifactObject {
            if (storageObjectId < 1) {
                throw new IllegalArgumentException(
                    "storageObjectId must be positive"
                );
            }
            object = Objects.requireNonNull(object, "object");
            if (
                objectVersionId != null
                && (
                    objectVersionId.isBlank()
                    || objectVersionId.length() > 128
                    || objectVersionId.chars().anyMatch(Character::isISOControl)
                )
            ) {
                throw new IllegalArgumentException(
                    "objectVersionId must be a safe MinIO version id"
                );
            }
        }

        public VerifiedBimArtifactObject(
            long storageObjectId,
            ObjectWriteResult object
        ) {
            this(storageObjectId, object, null);
        }
    }

    public record VerifiedBimArtifactV2Object(
        String slotCode,
        String artifactHandle,
        String checksum,
        String contentType,
        long sizeBytes,
        boolean changed
    ) {

        public VerifiedBimArtifactV2Object {
            slotCode = requireText(slotCode, "slotCode");
            artifactHandle = requireText(artifactHandle, "artifactHandle");
            checksum = requireText(checksum, "checksum");
            contentType = requireText(contentType, "contentType");
            if (sizeBytes < 1) {
                throw new IllegalArgumentException(
                    "sizeBytes must be positive"
                );
            }
        }
    }

    public record VerifiedBimArtifactV2PublicationEvidence(
        String slotCode,
        String artifactHandle,
        String checksum,
        String contentType,
        long sizeBytes
    ) {

        public VerifiedBimArtifactV2PublicationEvidence {
            slotCode = requireText(slotCode, "slotCode");
            artifactHandle = requireText(artifactHandle, "artifactHandle");
            checksum = requireText(checksum, "checksum");
            contentType = requireText(contentType, "contentType");
            if (sizeBytes < 1) {
                throw new IllegalArgumentException(
                    "sizeBytes must be positive"
                );
            }
        }
    }

    public record ResolvedVerifiedBimArtifactV2PublicationObject(
        String slotCode,
        String artifactHandle,
        long storageObjectId,
        String checksum,
        String contentType,
        long sizeBytes
    ) {

        public ResolvedVerifiedBimArtifactV2PublicationObject {
            slotCode = requireText(slotCode, "slotCode");
            artifactHandle = requireText(artifactHandle, "artifactHandle");
            if (storageObjectId < 1) {
                throw new IllegalArgumentException(
                    "storageObjectId must be positive"
                );
            }
            checksum = requireText(checksum, "checksum");
            contentType = requireText(contentType, "contentType");
            if (sizeBytes < 1) {
                throw new IllegalArgumentException(
                    "sizeBytes must be positive"
                );
            }
        }

        @Override
        public String toString() {
            return "ResolvedVerifiedBimArtifactV2PublicationObject[slotCode="
                + slotCode
                + ", artifactHandle="
                + artifactHandle
                + ", checksum="
                + checksum
                + ", contentType="
                + contentType
                + ", sizeBytes="
                + sizeBytes
                + "]";
        }
    }

    public record VerifiedBimArtifactV2PayloadContent(
        InputStream inputStream,
        String checksum,
        String contentType,
        long sizeBytes
    ) {

        public VerifiedBimArtifactV2PayloadContent {
            inputStream = Objects.requireNonNull(inputStream, "inputStream");
            checksum = requireText(checksum, "checksum");
            contentType = requireText(contentType, "contentType");
            if (sizeBytes < 1) {
                throw new IllegalArgumentException(
                    "sizeBytes must be positive"
                );
            }
        }

        @Override
        public String toString() {
            return "VerifiedBimArtifactV2PayloadContent[checksum="
                + checksum
                + ", contentType="
                + contentType
                + ", sizeBytes="
                + sizeBytes
                + "]";
        }
    }

    public enum VerifiedBimArtifactV2BatchState {
        WRITE_INTENT,
        STAGED,
        COMPLETED,
        CLEANUP_PENDING,
        CLEANED,
        OUTCOME_UNKNOWN
    }

    public record VerifiedBimArtifactV2BatchResult(
        VerifiedBimArtifactV2BatchState state,
        boolean changed,
        List<VerifiedBimArtifactV2Object> artifacts
    ) {

        public VerifiedBimArtifactV2BatchResult {
            state = Objects.requireNonNull(state, "state");
            artifacts = List.copyOf(
                Objects.requireNonNull(artifacts, "artifacts")
            );
            if (
                (state == VerifiedBimArtifactV2BatchState.STAGED
                    || state == VerifiedBimArtifactV2BatchState.COMPLETED)
                && artifacts.size()
                    != VERIFIED_BIM_ARTIFACT_V2_SLOT_ORDER.size()
            ) {
                throw new IllegalArgumentException(
                    "staged or completed V2 batch requires exact 8+1 artifacts"
                );
            }
            if (
                (state == VerifiedBimArtifactV2BatchState.CLEANED
                    || state
                        == VerifiedBimArtifactV2BatchState.CLEANUP_PENDING)
                && !artifacts.isEmpty()
            ) {
                throw new IllegalArgumentException(
                    "cleanup V2 result must not expose artifact handles"
                );
            }
        }
    }

    private record VerifiedBimArtifactV2Identity(
        String batchHandle,
        String attemptHandle,
        String idempotencyKey,
        String batchDigest
    ) {
    }

    private record VerifiedBimArtifactV2BatchSnapshot(
        VerifiedBimArtifactV2BatchState state,
        List<ExistingVerifiedBimArtifactV2> rows,
        List<VerifiedBimArtifactV2Object> artifacts
    ) {
    }

    private record VerifiedBimArtifactV2CleanupClaim(
        List<ExistingVerifiedBimArtifactV2> rows,
        boolean changed,
        boolean alreadyCleaned
    ) {
    }

    private record ExistingVerifiedBimArtifactV2(
        long storageObjectId,
        String bucket,
        String objectKey,
        String objectVersionId,
        String checksum,
        String contentType,
        Long sizeBytes,
        String batchDigest,
        String operationDigest,
        String storageState,
        String migrationStatus,
        boolean deleted
    ) {

        private ExistingVerifiedBimArtifactV2 withObjectVersion(
            String recoveredVersion
        ) {
            return new ExistingVerifiedBimArtifactV2(
                storageObjectId,
                bucket,
                objectKey,
                recoveredVersion,
                checksum,
                contentType,
                sizeBytes,
                batchDigest,
                operationDigest,
                "OBJECT_STORED",
                migrationStatus,
                deleted
            );
        }
    }

    private record VerifiedBimArtifactV2PublicationRow(
        long storageObjectId,
        String provider,
        String sourceProvider,
        String bucket,
        String objectKey,
        String objectVersionId,
        String checksum,
        String contentType,
        Long sizeBytes,
        String batchDigest,
        String operationDigest,
        String storageState,
        String migrationStatus,
        boolean deleted,
        Instant lastVerifiedAt
    ) {
    }

    private record StorageReference(String provider, String bucket, String objectKey, String rawReference) {
    }

    private record ExactStoredObjectReference(
        String provider,
        String bucket,
        String objectKey,
        String objectVersionId,
        String checksum,
        String etag,
        String sourceProvider
    ) {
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

    private record PendingBimArtifactWrite(
        long storageObjectId,
        String bucket,
        String objectKey,
        String objectVersionId,
        String sourceUriDigest,
        String migrationStatus,
        Timestamp observedUpdatedAt
    ) {
    }

    private static final class GrantRangeInputStream extends FilterInputStream {

        private static final int MAX_STAGING_BYTES = 64 * 1024;
        private final long expectedLength;
        private final ExactSourceRangePermit permit;
        private long bytesRead;
        private boolean failed;
        private boolean closed;

        private GrantRangeInputStream(
            InputStream delegate,
            long expectedLength,
            ExactSourceRangePermit permit
        ) {
            super(Objects.requireNonNull(delegate, "delegate"));
            this.expectedLength = expectedLength;
            this.permit = Objects.requireNonNull(permit, "permit");
        }

        @Override
        public int read() throws IOException {
            if (bytesRead >= expectedLength) {
                return -1;
            }
            try {
                int value = super.read();
                if (value < -1 || value > 255) {
                    throw new IOException(
                        "objectified source delegate returned an invalid byte"
                    );
                }
                if (value >= 0) {
                    bytesRead++;
                }
                return value;
            } catch (IOException failure) {
                throw rejectDelegate(failure);
            } catch (RuntimeException failure) {
                throw rejectDelegate(failure);
            }
        }

        @Override
        public int read(byte[] buffer, int offset, int length)
            throws IOException {
            Objects.checkFromIndexSize(offset, length, buffer.length);
            if (length == 0) {
                return 0;
            }
            if (bytesRead >= expectedLength) {
                return -1;
            }
            int authorizedLength = (int) Math.min(
                Math.min(length, MAX_STAGING_BYTES),
                expectedLength - bytesRead
            );
            byte[] staging = new byte[authorizedLength];
            try {
                int read = super.read(staging, 0, authorizedLength);
                if (read < -1 || read > authorizedLength) {
                    throw new IOException(
                        "objectified source delegate exceeded the authorized range"
                    );
                }
                if (read == 0) {
                    throw new IOException(
                        "objectified source delegate made no progress"
                    );
                }
                if (read > 0) {
                    System.arraycopy(staging, 0, buffer, offset, read);
                    bytesRead += read;
                }
                return read;
            } catch (IOException failure) {
                throw rejectDelegate(failure);
            } catch (RuntimeException failure) {
                throw rejectDelegate(failure);
            }
        }

        private IOException rejectDelegate(Throwable failure) {
            failed = true;
            permit.close();
            if (failure instanceof IOException ioFailure) {
                return ioFailure;
            }
            return new IOException(
                "objectified source delegate violated the authorized range",
                failure
            );
        }

        @Override
        public long skip(long bytesToSkip) throws IOException {
            failed = true;
            permit.close();
            throw new IOException(
                "objectified source range does not support skip"
            );
        }

        @Override
        public int available() throws IOException {
            try {
                return (int) Math.min(
                    super.available(),
                    expectedLength - bytesRead
                );
            } catch (IOException failure) {
                throw rejectDelegate(failure);
            } catch (RuntimeException failure) {
                throw rejectDelegate(failure);
            }
        }

        @Override
        public boolean markSupported() {
            return false;
        }

        @Override
        public synchronized void mark(int readLimit) {
            // Deliberately unsupported: no delegate mark state is retained.
        }

        @Override
        public synchronized void reset() throws IOException {
            failed = true;
            permit.close();
            throw new IOException(
                "objectified source range does not support reset"
            );
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            IOException closeFailure = null;
            try {
                super.close();
            } catch (IOException failure) {
                failed = true;
                closeFailure = failure;
            } catch (RuntimeException failure) {
                failed = true;
                closeFailure = new IOException(
                    "objectified source delegate failed during close",
                    failure
                );
            }
            try {
                if (!failed && bytesRead == expectedLength) {
                    permit.complete();
                } else {
                    permit.close();
                }
            } catch (RuntimeException terminalFailure) {
                failed = true;
                try {
                    permit.close();
                } catch (RuntimeException invalidationFailure) {
                    terminalFailure.addSuppressed(invalidationFailure);
                }
                IOException wrapped = new IOException(
                    "objectified source permit failed during close",
                    terminalFailure
                );
                if (closeFailure == null) {
                    closeFailure = wrapped;
                } else {
                    closeFailure.addSuppressed(wrapped);
                }
            }
            if (closeFailure != null) {
                throw closeFailure;
            }
        }
    }

    private record PinnedObjectVersion(
        long projectId,
        long fileId,
        String originalName,
        Long currentRevisionId,
        long revisionId,
        String revisionStatus,
        String revisionChecksum,
        Long revisionSizeBytes,
        String revisionMimeType,
        long sourceRevisionObjectId,
        boolean sourceBindingCurrentRead,
        Instant sourceBindingRetiredAt,
        long objectVersionId,
        boolean objectVersionActive,
        String versionStorageState,
        String versionMigrationStatus,
        String versionChecksum,
        Long versionSizeBytes,
        String versionContentType,
        long storageObjectId,
        boolean projectDeleted,
        boolean fileDeleted,
        boolean versionDeleted,
        boolean objectDeleted,
        String provider,
        String bucket,
        String objectKey,
        String physicalObjectVersionId,
        String objectStorageState,
        String objectMigrationStatus,
        String objectChecksum,
        Long objectSizeBytes,
        String objectContentType,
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
