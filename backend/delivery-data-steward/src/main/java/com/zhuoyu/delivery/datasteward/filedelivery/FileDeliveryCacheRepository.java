package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.AttemptClaim;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.CacheSnapshot;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.PartSnapshot;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.SourceIdentity;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class FileDeliveryCacheRepository implements FileDeliveryCacheStore {

    private static final String SOURCE_SELECT = """
        SELECT file.project_id,
               file.id AS file_id,
               file.asset_uuid,
               revision.id AS revision_id,
               binding.id AS source_revision_object_id,
               object_version.id AS source_object_version_id,
               object_version.checksum AS source_checksum,
               object_version.size_bytes AS source_size_bytes,
               COALESCE(revision.mime_type, object_version.content_type,
                        storage_object.content_type, file.mime_type) AS source_mime_type,
               COALESCE(revision.original_name, file.original_name) AS source_file_name
          FROM data_file_resources file
          JOIN core_projects project
            ON project.id = file.project_id
          JOIN data_file_revisions revision
            ON revision.project_id = file.project_id
           AND revision.file_id = file.id
           AND revision.id = file.current_revision_id
          JOIN data_file_revision_objects binding
            ON binding.project_id = file.project_id
           AND binding.file_id = file.id
           AND binding.revision_id = revision.id
           AND binding.current_read = 1
           AND binding.retired_at IS NULL
          JOIN data_file_object_versions object_version
            ON object_version.file_id = file.id
           AND object_version.id = binding.object_version_id
          JOIN data_storage_objects storage_object
            ON storage_object.id = object_version.storage_object_id
         WHERE file.project_id = :projectId
           %s
           AND project.deleted = 0
           AND project.status = 'ACTIVE'
           AND project.asset_status = 'ACTIVE'
           AND file.deleted = 0
           AND file.delete_token = 0
           AND file.logical_quarantine_record_id IS NULL
           AND file.source_state = 'SOURCE_ACTIVE'
           AND file.process_status NOT IN (
               'ARCHIVED', 'QUARANTINED', 'DELETED',
               'DELETE_REQUESTED', 'PENDING_DELETE'
           )
           AND revision.status = 'READY'
           AND object_version.active = 1
           AND object_version.deleted = 0
           AND object_version.delete_token = 0
           AND object_version.storage_state = 'OBJECT_STORED'
           AND object_version.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
           AND object_version.checksum REGEXP '^[0-9a-f]{64}$'
           AND object_version.size_bytes > 0
           AND storage_object.deleted = 0
           AND storage_object.delete_token = 0
           AND storage_object.provider = 'MINIO'
           AND storage_object.storage_state = 'OBJECT_STORED'
           AND (storage_object.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
                OR (storage_object.migration_status = 'STAGED'
                    AND storage_object.source_provider = 'RESUMABLE_UPLOAD'))
           AND storage_object.checksum = object_version.checksum
           AND storage_object.size_bytes = object_version.size_bytes
           AND storage_object.exact_source_pin IS NOT NULL
           AND storage_object.exact_source_pin <> ''
        """;

    private static final String REVISION_SOURCE_SELECT = SOURCE_SELECT
        .replace("   AND revision.id = file.current_revision_id\n", "")
        .replace("   AND object_version.active = 1\n", "");

    private static final String CACHE_SELECT = """
        SELECT cache.id,
               cache.cache_uuid,
               cache.project_id,
               cache.file_id,
               file.asset_uuid,
               cache.revision_id,
               cache.source_revision_object_id,
               cache.source_object_version_id,
               cache.source_checksum,
               cache.source_size_bytes,
               cache.source_mime_type,
               file.original_name AS source_file_name,
               cache.provider_object_ref,
               cache.state,
               cache.uploaded_bytes,
               cache.failure_code,
               cache.created_at,
               cache.updated_at
          FROM data_file_delivery_cache_entries cache
          JOIN data_file_resources file
            ON file.project_id = cache.project_id
           AND file.id = cache.file_id
        """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    FileDeliveryCacheRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
    }

    @Override
    public SourceIdentity resolveCurrentSource(long projectId, String assetUuid) {
        String safeAssetUuid = UUID.fromString(assetUuid).toString();
        List<SourceIdentity> rows = jdbcTemplate.query(
            SOURCE_SELECT.formatted("AND file.asset_uuid = :assetUuid") + " LIMIT 2",
            new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("assetUuid", safeAssetUuid),
            FileDeliveryCacheRepository::mapSource
        );
        if (rows.size() != 1) {
            throw sourceNotObjectified();
        }
        return rows.getFirst();
    }

    @Override
    public SourceIdentity resolveCurrentSource(long projectId, long fileId, long revisionId) {
        if (fileId <= 0L || revisionId <= 0L) {
            throw sourceNotObjectified();
        }
        List<SourceIdentity> rows = jdbcTemplate.query(
            SOURCE_SELECT.formatted(
                "AND file.id = :fileId AND revision.id = :revisionId"
            ) + " LIMIT 2",
            new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("fileId", fileId)
                .addValue("revisionId", revisionId),
            FileDeliveryCacheRepository::mapSource
        );
        if (rows.size() != 1) {
            throw sourceNotObjectified();
        }
        return rows.getFirst();
    }

    @Override
    public SourceIdentity resolveRevisionSource(long projectId, long fileId, long revisionId) {
        if (fileId <= 0L || revisionId <= 0L) {
            throw sourceNotObjectified();
        }
        List<SourceIdentity> rows = jdbcTemplate.query(
            REVISION_SOURCE_SELECT.formatted(
                "AND file.id = :fileId AND revision.id = :revisionId"
            ) + " LIMIT 2",
            new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("fileId", fileId)
                .addValue("revisionId", revisionId),
            FileDeliveryCacheRepository::mapSource
        );
        if (rows.size() != 1) {
            throw sourceNotObjectified();
        }
        return rows.getFirst();
    }

    @Override
    @Transactional
    public CacheSnapshot reserve(
        SourceIdentity source,
        long requestedBy,
        UUID proposedCacheUuid,
        String proposedProviderObjectRef,
        FileDeliveryQuotaPolicy quotaPolicy
    ) {
        lockQuotaControl();
        Optional<CacheSnapshot> existing = findBySource(source);
        if (existing.isPresent()) {
            return existing.get();
        }
        long committed = jdbcTemplate.queryForObject("""
            SELECT COALESCE(SUM(cache_object.size_bytes), 0)
              FROM (
                    SELECT provider_object_ref, MAX(source_size_bytes) AS size_bytes
                      FROM data_file_delivery_cache_entries
                     WHERE deleted = 0
                       AND state IN ('QUEUED', 'UPLOADING', 'VERIFYING', 'READY', 'EVICTABLE')
                       AND provider_object_ref IS NOT NULL
                     GROUP BY provider_object_ref
                   ) cache_object
            """, new MapSqlParameterSource(), Long.class);
        FileDeliveryQuotaPolicy.Decision decision = quotaPolicy.assess(
            committed,
            source.sizeBytes()
        );
        boolean queued = decision != FileDeliveryQuotaPolicy.Decision.WAIT;
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_delivery_cache_entries (
                cache_uuid, project_id, file_id, revision_id,
                source_revision_object_id, source_object_version_id,
                source_checksum, source_size_bytes, source_mime_type,
                requested_by, provider_object_ref, state, failure_code
            ) VALUES (
                :cacheUuid, :projectId, :fileId, :revisionId,
                :revisionObjectId, :objectVersionId,
                :checksum, :sizeBytes, :mimeType,
                :requestedBy, :providerObjectRef, :state, :failureCode
            )
            """, sourceParameters(source)
            .addValue("cacheUuid", proposedCacheUuid.toString())
            .addValue("requestedBy", requestedBy)
            .addValue("providerObjectRef", proposedProviderObjectRef)
            .addValue("state", queued ? "QUEUED" : "NOT_CACHED")
            .addValue("failureCode", queued ? null : "CACHE_QUOTA_WAITING"),
            keyHolder,
            new String[] {"id"});
        long cacheEntryId = Objects.requireNonNull(keyHolder.getKey(), "cache entry id")
            .longValue();
        if (queued) {
            jdbcTemplate.update("""
                INSERT INTO data_file_delivery_cache_attempts (
                    cache_entry_id, attempt_no, state
                ) VALUES (:cacheEntryId, 1, 'PENDING')
                """, new MapSqlParameterSource("cacheEntryId", cacheEntryId));
        }
        jdbcTemplate.update("""
            UPDATE data_file_delivery_cache_control
               SET row_version = row_version + 1
             WHERE id = 1
            """, new MapSqlParameterSource());
        return findById(cacheEntryId).orElseThrow();
    }

    @Override
    public Optional<CacheSnapshot> find(long projectId, UUID cacheUuid) {
        return oneCache(
            CACHE_SELECT + " WHERE cache.project_id = :projectId"
                + " AND cache.cache_uuid = :cacheUuid AND cache.deleted = 0 LIMIT 2",
            new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("cacheUuid", cacheUuid.toString())
        );
    }

    @Override
    public Optional<CacheSnapshot> findReady(SourceIdentity source) {
        return oneCache(
            CACHE_SELECT + " WHERE cache.project_id = :projectId"
                + " AND cache.file_id = :fileId AND cache.revision_id = :revisionId"
                + " AND cache.source_revision_object_id = :revisionObjectId"
                + " AND cache.source_object_version_id = :objectVersionId"
                + " AND cache.source_checksum = :checksum"
                + " AND cache.source_size_bytes = :sizeBytes"
                + " AND cache.state IN ('READY', 'EVICTABLE')"
                + " AND cache.provider_object_ref IS NOT NULL"
                + " AND cache.deleted = 0 LIMIT 2",
            sourceParameters(source)
        );
    }

    @Override
    @Transactional
    public Optional<AttemptClaim> claimNext(
        String leaseOwner,
        Instant now,
        Instant leaseUntil,
        String fencingToken
    ) {
        List<Long> ids = jdbcTemplate.query("""
            SELECT attempt.id
              FROM data_file_delivery_cache_attempts attempt
              JOIN data_file_delivery_cache_entries cache
                ON cache.id = attempt.cache_entry_id
             WHERE attempt.deleted = 0
               AND attempt.state IN ('PENDING', 'RETRYING', 'UPLOADING', 'VERIFYING')
               AND (attempt.next_attempt_at IS NULL OR attempt.next_attempt_at <= :now)
               AND (attempt.lease_until IS NULL OR attempt.lease_until < :now)
               AND cache.deleted = 0
               AND cache.state IN ('QUEUED', 'UPLOADING', 'VERIFYING')
             ORDER BY attempt.created_at, attempt.id
             LIMIT 1
             FOR UPDATE SKIP LOCKED
            """, new MapSqlParameterSource("now", Timestamp.from(now)),
            (row, rowNumber) -> row.getLong(1));
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        long attemptId = ids.getFirst();
        int updated = jdbcTemplate.update("""
            UPDATE data_file_delivery_cache_attempts
               SET state = 'UPLOADING',
                   lease_owner = :leaseOwner,
                   lease_until = :leaseUntil,
                   lease_epoch = lease_epoch + 1,
                   fencing_token = :fencingToken,
                   next_attempt_at = NULL,
                   started_at = COALESCE(started_at, :now),
                   failure_code = NULL,
                   row_version = row_version + 1
             WHERE id = :attemptId
               AND state IN ('PENDING', 'RETRYING', 'UPLOADING', 'VERIFYING')
               AND (lease_until IS NULL OR lease_until < :now)
            """, new MapSqlParameterSource()
            .addValue("leaseOwner", leaseOwner)
            .addValue("leaseUntil", Timestamp.from(leaseUntil))
            .addValue("fencingToken", fencingToken)
            .addValue("now", Timestamp.from(now))
            .addValue("attemptId", attemptId));
        if (updated != 1) {
            return Optional.empty();
        }
        jdbcTemplate.update("""
            UPDATE data_file_delivery_cache_entries cache
              JOIN data_file_delivery_cache_attempts attempt
                ON attempt.cache_entry_id = cache.id
               SET cache.state = 'UPLOADING', cache.failure_code = NULL,
                   cache.row_version = cache.row_version + 1
             WHERE attempt.id = :attemptId
            """, new MapSqlParameterSource("attemptId", attemptId));
        return findAttempt(attemptId);
    }

    @Override
    @Transactional
    public AttemptClaim saveProviderUploadId(AttemptClaim claim, String providerUploadId) {
        requireFencedUpdate("""
            UPDATE data_file_delivery_cache_attempts
               SET provider_upload_id = :providerUploadId,
                   row_version = row_version + 1
             WHERE id = :attemptId
               AND lease_epoch = :leaseEpoch
               AND fencing_token = :fencingToken
               AND lease_until > CURRENT_TIMESTAMP
               AND state = 'UPLOADING'
            """, claimParameters(claim).addValue("providerUploadId", providerUploadId));
        return findAttempt(claim.attemptId()).orElseThrow();
    }

    @Override
    public void renewLease(AttemptClaim claim, Instant leaseUntil) {
        requireFencedUpdate("""
            UPDATE data_file_delivery_cache_attempts
               SET lease_until = :leaseUntil, row_version = row_version + 1
             WHERE id = :attemptId AND lease_epoch = :leaseEpoch
               AND fencing_token = :fencingToken
               AND lease_until > CURRENT_TIMESTAMP
               AND state IN ('UPLOADING', 'VERIFYING')
            """, claimParameters(claim).addValue("leaseUntil", Timestamp.from(leaseUntil)));
    }

    @Override
    public List<PartSnapshot> parts(long attemptId) {
        return jdbcTemplate.query("""
            SELECT part_number, source_offset, size_bytes, provider_etag
              FROM data_file_delivery_cache_parts
             WHERE attempt_id = :attemptId
               AND deleted = 0
               AND state IN ('UPLOADED', 'VERIFIED')
             ORDER BY part_number
            """, new MapSqlParameterSource("attemptId", attemptId),
            (row, rowNumber) -> new PartSnapshot(
                row.getInt("part_number"),
                row.getLong("source_offset"),
                row.getLong("size_bytes"),
                row.getString("provider_etag")
            ));
    }

    @Override
    @Transactional
    public void savePart(
        AttemptClaim claim,
        CloudCacheGateway.UploadedPart part,
        long sourceOffset
    ) {
        assertFence(claim, "UPLOADING");
        jdbcTemplate.update("""
            INSERT INTO data_file_delivery_cache_parts (
                attempt_id, part_number, source_offset, size_bytes,
                provider_etag, state
            ) VALUES (
                :attemptId, :partNumber, :sourceOffset, :sizeBytes,
                :providerEtag, 'UPLOADED'
            )
            ON DUPLICATE KEY UPDATE
                source_offset = VALUES(source_offset),
                size_bytes = VALUES(size_bytes),
                provider_etag = VALUES(provider_etag),
                state = 'UPLOADED', deleted = 0, deleted_at = NULL
            """, claimParameters(claim)
            .addValue("partNumber", part.partNumber())
            .addValue("sourceOffset", sourceOffset)
            .addValue("sizeBytes", part.sizeBytes())
            .addValue("providerEtag", part.etag()));
        long uploaded = jdbcTemplate.queryForObject("""
            SELECT COALESCE(SUM(size_bytes), 0)
              FROM data_file_delivery_cache_parts
             WHERE attempt_id = :attemptId AND deleted = 0
               AND state IN ('UPLOADED', 'VERIFIED')
            """, new MapSqlParameterSource("attemptId", claim.attemptId()), Long.class);
        requireFencedUpdate("""
            UPDATE data_file_delivery_cache_attempts
               SET uploaded_bytes = :uploadedBytes, row_version = row_version + 1
             WHERE id = :attemptId AND lease_epoch = :leaseEpoch
               AND fencing_token = :fencingToken
               AND lease_until > CURRENT_TIMESTAMP AND state = 'UPLOADING'
            """, claimParameters(claim).addValue("uploadedBytes", uploaded));
        int cacheUpdated = jdbcTemplate.update("""
            UPDATE data_file_delivery_cache_entries
               SET uploaded_bytes = :uploadedBytes, last_progress_at = CURRENT_TIMESTAMP,
                   row_version = row_version + 1
             WHERE id = :cacheEntryId AND state = 'UPLOADING'
            """, new MapSqlParameterSource()
            .addValue("cacheEntryId", claim.cacheEntryId())
            .addValue("uploadedBytes", uploaded));
        if (cacheUpdated != 1) {
            throw staleLease();
        }
    }

    @Override
    @Transactional
    public void markVerifying(AttemptClaim claim) {
        requireFencedUpdate("""
            UPDATE data_file_delivery_cache_attempts
               SET state = 'VERIFYING', row_version = row_version + 1
             WHERE id = :attemptId AND lease_epoch = :leaseEpoch
               AND fencing_token = :fencingToken
               AND lease_until > CURRENT_TIMESTAMP AND state = 'UPLOADING'
            """, claimParameters(claim));
        requireCacheState(claim.cacheEntryId(), "UPLOADING", "VERIFYING");
    }

    @Override
    @Transactional
    public void markReady(AttemptClaim claim) {
        assertFence(claim, "VERIFYING");
        SourceIdentity current = resolveCurrentSourceForUpdate(
            claim.cache().source().projectId(),
            claim.cache().source().assetUuid()
        );
        if (!current.equals(claim.cache().source())) {
            throw sourceVersionChanged();
        }
        requireFencedUpdate("""
            UPDATE data_file_delivery_cache_attempts
               SET state = 'SUCCEEDED', lease_owner = NULL, lease_until = NULL,
                   fencing_token = NULL, completed_at = CURRENT_TIMESTAMP,
                   row_version = row_version + 1
             WHERE id = :attemptId AND lease_epoch = :leaseEpoch
               AND fencing_token = :fencingToken
               AND lease_until > CURRENT_TIMESTAMP AND state = 'VERIFYING'
            """, claimParameters(claim));
        int updated = jdbcTemplate.update("""
            UPDATE data_file_delivery_cache_entries
               SET state = 'READY', uploaded_bytes = source_size_bytes,
                   failure_code = NULL, row_version = row_version + 1
             WHERE id = :cacheEntryId AND state = 'VERIFYING'
            """, new MapSqlParameterSource("cacheEntryId", claim.cacheEntryId()));
        if (updated != 1) {
            throw staleLease();
        }
    }

    @Override
    @Transactional
    public void retry(AttemptClaim claim, String errorCode, Instant retryAt) {
        requireFencedUpdate("""
            UPDATE data_file_delivery_cache_attempts
               SET state = 'RETRYING', retry_count = retry_count + 1,
                   next_attempt_at = :retryAt, failure_code = :errorCode,
                   lease_owner = NULL, lease_until = NULL, fencing_token = NULL,
                   row_version = row_version + 1
             WHERE id = :attemptId AND lease_epoch = :leaseEpoch
               AND fencing_token = :fencingToken
               AND lease_until > CURRENT_TIMESTAMP
               AND state IN ('UPLOADING', 'VERIFYING')
            """, claimParameters(claim)
            .addValue("retryAt", Timestamp.from(retryAt))
            .addValue("errorCode", errorCode));
        int cacheUpdated = jdbcTemplate.update("""
            UPDATE data_file_delivery_cache_entries
               SET state = 'UPLOADING', failure_code = :errorCode,
                   row_version = row_version + 1
             WHERE id = :cacheEntryId
               AND state IN ('UPLOADING', 'VERIFYING')
            """, new MapSqlParameterSource()
            .addValue("cacheEntryId", claim.cacheEntryId())
            .addValue("errorCode", errorCode));
        if (cacheUpdated != 1) {
            throw staleLease();
        }
    }

    @Override
    @Transactional
    public void fail(AttemptClaim claim, String errorCode) {
        requireFencedUpdate("""
            UPDATE data_file_delivery_cache_attempts
               SET state = 'FAILED', failure_code = :errorCode,
                   lease_owner = NULL, lease_until = NULL, fencing_token = NULL,
                   completed_at = CURRENT_TIMESTAMP, row_version = row_version + 1
             WHERE id = :attemptId AND lease_epoch = :leaseEpoch
               AND fencing_token = :fencingToken
               AND lease_until > CURRENT_TIMESTAMP
               AND state IN ('UPLOADING', 'VERIFYING')
            """, claimParameters(claim).addValue("errorCode", errorCode));
        int cacheUpdated = jdbcTemplate.update("""
            UPDATE data_file_delivery_cache_entries
               SET state = 'FAILED', failure_code = :errorCode,
                   row_version = row_version + 1
             WHERE id = :cacheEntryId
               AND state IN ('UPLOADING', 'VERIFYING')
            """, new MapSqlParameterSource()
            .addValue("cacheEntryId", claim.cacheEntryId())
            .addValue("errorCode", errorCode));
        if (cacheUpdated != 1) {
            throw staleLease();
        }
    }

    private void lockQuotaControl() {
        jdbcTemplate.queryForObject("""
            SELECT id FROM data_file_delivery_cache_control WHERE id = 1 FOR UPDATE
            """, new MapSqlParameterSource(), Integer.class);
    }

    private Optional<CacheSnapshot> findBySource(SourceIdentity source) {
        return oneCache(
            CACHE_SELECT + " WHERE cache.project_id = :projectId"
                + " AND cache.file_id = :fileId AND cache.revision_id = :revisionId"
                + " AND cache.source_checksum = :checksum AND cache.deleted = 0 LIMIT 2",
            sourceParameters(source)
        );
    }

    private Optional<CacheSnapshot> findById(long id) {
        return oneCache(
            CACHE_SELECT + " WHERE cache.id = :id AND cache.deleted = 0 LIMIT 2",
            new MapSqlParameterSource("id", id)
        );
    }

    private Optional<CacheSnapshot> oneCache(String sql, MapSqlParameterSource parameters) {
        List<CacheSnapshot> rows = jdbcTemplate.query(sql, parameters, this::mapCache);
        return rows.size() == 1 ? Optional.of(rows.getFirst()) : Optional.empty();
    }

    private Optional<AttemptClaim> findAttempt(long attemptId) {
        List<AttemptClaim> rows = jdbcTemplate.query("""
            SELECT attempt.id AS attempt_id, attempt.cache_entry_id,
                   attempt.attempt_no, attempt.lease_epoch, attempt.fencing_token,
                   attempt.lease_owner, attempt.provider_upload_id, attempt.retry_count
              FROM data_file_delivery_cache_attempts attempt
             WHERE attempt.id = :attemptId AND attempt.deleted = 0
            """, new MapSqlParameterSource("attemptId", attemptId),
            (row, rowNumber) -> {
                CacheSnapshot cache = findById(row.getLong("cache_entry_id")).orElseThrow();
                return new AttemptClaim(
                    row.getLong("attempt_id"),
                    row.getLong("cache_entry_id"),
                    row.getInt("attempt_no"),
                    row.getLong("lease_epoch"),
                    row.getString("fencing_token"),
                    row.getString("lease_owner"),
                    row.getString("provider_upload_id"),
                    row.getInt("retry_count"),
                    cache
                );
            });
        return rows.size() == 1 ? Optional.of(rows.getFirst()) : Optional.empty();
    }

    private SourceIdentity resolveCurrentSourceForUpdate(long projectId, String assetUuid) {
        List<SourceIdentity> rows = jdbcTemplate.query(
            SOURCE_SELECT.formatted("AND file.asset_uuid = :assetUuid") + " FOR UPDATE",
            new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("assetUuid", assetUuid),
            FileDeliveryCacheRepository::mapSource
        );
        if (rows.size() != 1) {
            throw sourceVersionChanged();
        }
        return rows.getFirst();
    }

    private CacheSnapshot mapCache(ResultSet row, int rowNumber) throws SQLException {
        SourceIdentity source = new SourceIdentity(
            row.getLong("project_id"),
            row.getLong("file_id"),
            row.getString("asset_uuid"),
            row.getLong("revision_id"),
            row.getLong("source_revision_object_id"),
            row.getLong("source_object_version_id"),
            row.getString("source_checksum"),
            row.getLong("source_size_bytes"),
            row.getString("source_mime_type"),
            row.getString("source_file_name")
        );
        String state = row.getString("state");
        return new CacheSnapshot(
            row.getLong("id"),
            UUID.fromString(row.getString("cache_uuid")),
            source,
            row.getString("provider_object_ref"),
            state,
            row.getLong("uploaded_bytes"),
            row.getString("failure_code"),
            "READY".equals(state),
            row.getTimestamp("created_at").toInstant(),
            row.getTimestamp("updated_at").toInstant()
        );
    }

    private static SourceIdentity mapSource(ResultSet row, int rowNumber) throws SQLException {
        return new SourceIdentity(
            row.getLong("project_id"),
            row.getLong("file_id"),
            row.getString("asset_uuid"),
            row.getLong("revision_id"),
            row.getLong("source_revision_object_id"),
            row.getLong("source_object_version_id"),
            row.getString("source_checksum"),
            row.getLong("source_size_bytes"),
            row.getString("source_mime_type"),
            row.getString("source_file_name")
        );
    }

    private static MapSqlParameterSource sourceParameters(SourceIdentity source) {
        return new MapSqlParameterSource()
            .addValue("projectId", source.projectId())
            .addValue("fileId", source.fileId())
            .addValue("assetUuid", source.assetUuid())
            .addValue("revisionId", source.revisionId())
            .addValue("revisionObjectId", source.revisionObjectId())
            .addValue("objectVersionId", source.objectVersionId())
            .addValue("checksum", source.checksum())
            .addValue("sizeBytes", source.sizeBytes())
            .addValue("mimeType", source.mimeType());
    }

    private static MapSqlParameterSource claimParameters(AttemptClaim claim) {
        return new MapSqlParameterSource()
            .addValue("attemptId", claim.attemptId())
            .addValue("cacheEntryId", claim.cacheEntryId())
            .addValue("leaseEpoch", claim.leaseEpoch())
            .addValue("fencingToken", claim.fencingToken());
    }

    private void assertFence(AttemptClaim claim, String state) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM data_file_delivery_cache_attempts
             WHERE id = :attemptId AND lease_epoch = :leaseEpoch
               AND fencing_token = :fencingToken AND state = :state
               AND lease_until > CURRENT_TIMESTAMP
            """, claimParameters(claim).addValue("state", state), Integer.class);
        if (count == null || count != 1) {
            throw staleLease();
        }
    }

    private void requireFencedUpdate(String sql, MapSqlParameterSource parameters) {
        if (jdbcTemplate.update(sql, parameters) != 1) {
            throw staleLease();
        }
    }

    private void requireCacheState(long cacheEntryId, String from, String to) {
        int updated = jdbcTemplate.update("""
            UPDATE data_file_delivery_cache_entries
               SET state = :toState, row_version = row_version + 1
             WHERE id = :cacheEntryId AND state = :fromState
            """, new MapSqlParameterSource()
            .addValue("cacheEntryId", cacheEntryId)
            .addValue("fromState", from)
            .addValue("toState", to));
        if (updated != 1) {
            throw staleLease();
        }
    }

    private static BusinessException sourceNotObjectified() {
        return new BusinessException(
            "SOURCE_NOT_OBJECTIFIED",
            "该版本尚未对象化，不能准备高速缓存。",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException sourceVersionChanged() {
        return new BusinessException(
            "SOURCE_VERSION_CHANGED",
            "源版本已变化，本次缓存任务已安全停止。",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException staleLease() {
        return new BusinessException(
            "FILE_DELIVERY_STALE_LEASE",
            "缓存任务租约已失效。",
            HttpStatus.CONFLICT
        );
    }
}
