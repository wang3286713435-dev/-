package com.zhuoyu.delivery.datasteward.filetask;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(
    prefix = "delivery.file-task",
    name = "worker-enabled",
    havingValue = "true",
    matchIfMissing = false
)
class JdbcFileTaskZipObjectLedger implements FileTaskZipObjectLedger {

    private static final String SOURCE_PROVIDER = "FILE_TASK_ZIP";

    private final NamedParameterJdbcTemplate jdbcTemplate;

    JdbcFileTaskZipObjectLedger(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
    }

    @Override
    @Transactional
    public long register(
        FileTaskExecutionControl.Fence fence,
        long requestedBy,
        StorageService.ObjectWriteResult object,
        Instant registeredAt
    ) {
        requireZipFence(fence);
        if (requestedBy <= 0L) {
            throw new IllegalArgumentException("requestedBy must be positive");
        }
        Objects.requireNonNull(object, "object");
        Objects.requireNonNull(registeredAt, "registeredAt");
        KeyHolder keyHolder = new GeneratedKeyHolder();
        int inserted = jdbcTemplate.update("""
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, object_version, etag, checksum,
                content_type, size_bytes,
                source_provider, source_uri_digest, source_path_digest,
                storage_state, migration_status, last_verified_at,
                created_by, updated_by, created_at, updated_at
            ) VALUES (
                :provider, :bucket, :objectKey, :objectVersionId, :etag, :checksum,
                :contentType, :sizeBytes,
                :sourceProvider, :taskDigest, :writeDigest,
                'OBJECT_STORED', 'STAGED', :verifiedAt,
                :requestedBy, :requestedBy, :registeredAt, :registeredAt
            )
            """, objectParameters(fence, object)
            .addValue("sourceProvider", SOURCE_PROVIDER)
            .addValue("requestedBy", requestedBy)
            .addValue("registeredAt", Timestamp.from(registeredAt)), keyHolder);
        if (inserted != 1 || keyHolder.getKey() == null) {
            throw new IllegalStateException("ZIP storage ledger registration failed");
        }
        return keyHolder.getKey().longValue();
    }

    @Override
    @Transactional
    public List<CleanupObject> claimCleanup(
        FileTaskExecutionControl.Fence fence,
        Instant claimedAt
    ) {
        requireZipFence(fence);
        Objects.requireNonNull(claimedAt, "claimedAt");
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("sourceProvider", SOURCE_PROVIDER)
            .addValue("taskDigest", taskDigest(fence))
            .addValue("claimedAt", Timestamp.from(claimedAt));
        List<CleanupObject> objects = jdbcTemplate.query("""
            SELECT id, provider, bucket, object_key, object_version, etag, checksum, content_type,
                   size_bytes, source_uri_digest, last_verified_at
              FROM data_storage_objects
             WHERE source_provider = :sourceProvider
               AND source_uri_digest = :taskDigest
               AND storage_state = 'OBJECT_STORED'
               AND migration_status IN ('STAGED', 'CLEANUP_PENDING')
               AND deleted = 0
             ORDER BY id
             FOR UPDATE
            """, parameters, (row, rowNumber) -> new CleanupObject(
                row.getLong("id"),
                new StorageService.ObjectWriteResult(
                    row.getString("provider"),
                    row.getString("bucket"),
                    row.getString("object_key"),
                    row.getString("etag"),
                    row.getString("checksum"),
                    row.getString("content_type"),
                    row.getObject("size_bytes", Long.class),
                    row.getString("source_uri_digest"),
                    row.getTimestamp("last_verified_at") == null
                        ? null : row.getTimestamp("last_verified_at").toInstant(),
                    row.getString("object_version")
                )
            ));
        if (!objects.isEmpty()) {
            jdbcTemplate.update("""
                UPDATE data_storage_objects
                   SET migration_status = 'CLEANUP_PENDING',
                       updated_at = :claimedAt
                 WHERE id IN (:storageObjectIds)
                   AND source_provider = :sourceProvider
                   AND source_uri_digest = :taskDigest
                   AND storage_state = 'OBJECT_STORED'
                   AND migration_status IN ('STAGED', 'CLEANUP_PENDING')
                   AND deleted = 0
                """, parameters.addValue(
                    "storageObjectIds",
                    objects.stream().map(CleanupObject::storageObjectId).toList()
                ));
        }
        return List.copyOf(objects);
    }

    @Override
    @Transactional
    public Optional<CleanupObject> claimCleanup(long storageObjectId, Instant claimedAt) {
        if (storageObjectId <= 0L) {
            throw new IllegalArgumentException("storageObjectId must be positive");
        }
        Objects.requireNonNull(claimedAt, "claimedAt");
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("storageObjectId", storageObjectId)
            .addValue("sourceProvider", SOURCE_PROVIDER)
            .addValue("claimedAt", Timestamp.from(claimedAt));
        List<CleanupObject> objects = jdbcTemplate.query("""
            SELECT id, provider, bucket, object_key, object_version, etag, checksum, content_type,
                   size_bytes, source_uri_digest, last_verified_at
              FROM data_storage_objects
             WHERE id = :storageObjectId
               AND source_provider = :sourceProvider
               AND storage_state = 'OBJECT_STORED'
               AND migration_status IN ('STAGED', 'CLEANUP_PENDING')
               AND deleted = 0
             FOR UPDATE
            """, parameters, (row, rowNumber) -> new CleanupObject(
                row.getLong("id"),
                new StorageService.ObjectWriteResult(
                    row.getString("provider"),
                    row.getString("bucket"),
                    row.getString("object_key"),
                    row.getString("etag"),
                    row.getString("checksum"),
                    row.getString("content_type"),
                    row.getObject("size_bytes", Long.class),
                    row.getString("source_uri_digest"),
                    row.getTimestamp("last_verified_at") == null
                        ? null : row.getTimestamp("last_verified_at").toInstant(),
                    row.getString("object_version")
                )
            ));
        if (objects.size() > 1) {
            throw new IllegalStateException("ZIP storage ledger identity is ambiguous");
        }
        if (!objects.isEmpty()) {
            int updated = jdbcTemplate.update("""
                UPDATE data_storage_objects
                   SET migration_status = 'CLEANUP_PENDING',
                       updated_at = :claimedAt
                 WHERE id = :storageObjectId
                   AND source_provider = :sourceProvider
                   AND storage_state = 'OBJECT_STORED'
                   AND migration_status IN ('STAGED', 'CLEANUP_PENDING')
                   AND deleted = 0
                """, parameters);
            if (updated != 1) {
                throw new IllegalStateException("ZIP storage ledger cleanup state changed");
            }
        }
        return objects.stream().findFirst();
    }

    @Override
    public boolean isCleaned(long storageObjectId) {
        if (storageObjectId <= 0L) {
            throw new IllegalArgumentException("storageObjectId must be positive");
        }
        List<Integer> rows = jdbcTemplate.query("""
            SELECT 1
              FROM data_storage_objects
             WHERE id = :storageObjectId
               AND source_provider = :sourceProvider
               AND storage_state = 'DELETED'
               AND migration_status = 'CLEANED'
               AND deleted = 0
             LIMIT 2
            """, new MapSqlParameterSource()
            .addValue("storageObjectId", storageObjectId)
            .addValue("sourceProvider", SOURCE_PROVIDER),
            (row, rowNumber) -> row.getInt(1));
        if (rows.size() > 1) {
            throw new IllegalStateException("ZIP storage ledger identity is ambiguous");
        }
        return rows.size() == 1;
    }

    @Override
    @Transactional
    public void markCleaned(CleanupObject object, Instant cleanedAt) {
        Objects.requireNonNull(object, "object");
        Objects.requireNonNull(cleanedAt, "cleanedAt");
        int updated = jdbcTemplate.update("""
            UPDATE data_storage_objects
               SET storage_state = 'DELETED',
                   migration_status = 'CLEANED',
                   updated_at = :cleanedAt
             WHERE id = :storageObjectId
               AND storage_state = 'OBJECT_STORED'
               AND migration_status = 'CLEANUP_PENDING'
               AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("storageObjectId", object.storageObjectId())
            .addValue("cleanedAt", Timestamp.from(cleanedAt)));
        if (updated != 1) {
            throw new IllegalStateException("ZIP storage ledger cleanup state changed");
        }
    }

    private static MapSqlParameterSource objectParameters(
        FileTaskExecutionControl.Fence fence,
        StorageService.ObjectWriteResult object
    ) {
        String objectVersionId = object.objectVersionId();
        if (objectVersionId != null && objectVersionId.isBlank()) {
            objectVersionId = null;
        }
        if (objectVersionId != null && (objectVersionId.length() > 128
            || objectVersionId.chars().anyMatch(Character::isISOControl))) {
            throw new IllegalArgumentException("ZIP object version id is invalid");
        }
        return new MapSqlParameterSource()
            .addValue("provider", object.provider())
            .addValue("bucket", object.bucket())
            .addValue("objectKey", object.objectKey())
            .addValue("objectVersionId", objectVersionId)
            .addValue("etag", object.etag())
            .addValue("checksum", object.checksum())
            .addValue("contentType", object.contentType())
            .addValue("sizeBytes", object.sizeBytes())
            .addValue("taskDigest", taskDigest(fence))
            .addValue("writeDigest", object.sourceUriDigest())
            .addValue("verifiedAt", object.verifiedAt() == null
                ? null : Timestamp.from(object.verifiedAt()));
    }

    static String taskDigest(FileTaskExecutionControl.Fence fence) {
        requireZipFence(fence);
        return sha256(
            "FILE_TASK_ZIP:v1:" + fence.projectId() + ":" + fence.taskUuid()
                + ":" + fence.leaseEpoch() + ":" + fence.leaseToken()
        );
    }

    private static void requireZipFence(FileTaskExecutionControl.Fence fence) {
        Objects.requireNonNull(fence, "fence");
        if (fence.taskType() != FileTaskStore.TaskType.ZIP) {
            throw new IllegalArgumentException("ZIP object ledger requires a ZIP task fence");
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
