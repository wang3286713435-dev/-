package com.zhuoyu.delivery.datasteward.storage;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageProviderHealthResponse;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class StorageObjectIntegritySweepService {

    private static final Logger log = LoggerFactory.getLogger(StorageObjectIntegritySweepService.class);
    private static final String TARGET_PROVIDER = "MINIO";
    private static final int MAX_BATCH_SIZE = 500;
    private static final Duration OBSERVATION_TTL = Duration.ofHours(6);

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final StorageService storageService;
    private final boolean automaticEnabled;
    private final int batchSize;
    private final int requiredConfirmations;
    private final StorageObjectIntegritySweepPolicy policy = new StorageObjectIntegritySweepPolicy();
    private final Map<Long, FailureObservation> pendingFailures = new ConcurrentHashMap<>();

    public StorageObjectIntegritySweepService(
        NamedParameterJdbcTemplate jdbcTemplate,
        StorageService storageService,
        @Value("${delivery.storage.objectification.integrity-sweep.enabled:true}")
        boolean automaticEnabled,
        @Value("${delivery.storage.objectification.integrity-sweep.batch-size:100}")
        int batchSize,
        @Value("${delivery.storage.objectification.integrity-sweep.required-confirmations:2}")
        int requiredConfirmations
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.storageService = storageService;
        this.automaticEnabled = automaticEnabled;
        this.batchSize = Math.max(1, Math.min(MAX_BATCH_SIZE, batchSize));
        this.requiredConfirmations = Math.max(2, requiredConfirmations);
    }

    public SweepResult runAutomaticBatch() {
        if (!automaticEnabled) {
            return SweepResult.disabled();
        }
        Long operatorUserId = activeAutopilotOperator();
        if (operatorUserId == null) {
            return SweepResult.idle();
        }
        if (!objectStoreReadable()) {
            return SweepResult.blocked();
        }

        String targetBucket = storageService.defaultBucketFor(TARGET_PROVIDER);
        List<IntegrityCandidate> candidates = loadCandidates(targetBucket);
        int verified = 0;
        int observedAgain = 0;
        int markedRepairRequired = 0;
        int skipped = 0;
        Instant now = Instant.now();

        for (IntegrityCandidate candidate : candidates) {
            StorageService.ObjectProbeResult probe = storageService.probeObject(
                candidate.provider(),
                candidate.bucket(),
                candidate.objectKey(),
                candidate.expectedSizeBytes());
            int failureCount = probe != null && !probe.verified()
                ? recordFailure(candidate.objectVersionId(), probe.failureReason(), now)
                : 0;
            StorageObjectIntegritySweepPolicy.Decision decision = policy.evaluate(
                probe, failureCount, requiredConfirmations);

            switch (decision) {
                case VERIFIED -> {
                    pendingFailures.remove(candidate.objectVersionId());
                    if (markVerified(candidate, now) > 0) {
                        verified++;
                    } else {
                        skipped++;
                    }
                }
                case OBSERVE_AGAIN -> observedAgain++;
                case MARK_REPAIR_REQUIRED -> {
                    pendingFailures.remove(candidate.objectVersionId());
                    if (markRepairRequired(candidate, operatorUserId) > 0) {
                        markedRepairRequired++;
                    } else {
                        skipped++;
                    }
                }
                case SKIP -> skipped++;
            }
        }
        pruneFailureObservations(now);
        if (markedRepairRequired > 0 || observedAgain > 0) {
            log.info(
                "Object integrity sweep completed (checked={}, verified={}, pendingConfirmation={}, repairRequired={})",
                candidates.size(), verified, observedAgain, markedRepairRequired);
        }
        return new SweepResult(
            "COMPLETED",
            candidates.size(),
            verified,
            observedAgain,
            markedRepairRequired,
            skipped);
    }

    private Long activeAutopilotOperator() {
        List<Long> rows = jdbcTemplate.query("""
            SELECT operator_user_id
            FROM data_objectification_autopilot
            WHERE id = 1
              AND autopilot_status = 'RUNNING'
              AND operator_user_id IS NOT NULL
            LIMIT 1
            """, new MapSqlParameterSource(),
            (rs, rowNum) -> rs.getLong("operator_user_id"));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private boolean objectStoreReadable() {
        return storageService.providerHealth().stream()
            .filter(row -> TARGET_PROVIDER.equals(row.providerCode()))
            .findFirst()
            .map(StorageProviderHealthResponse::available)
            .orElse(false);
    }

    private List<IntegrityCandidate> loadCandidates(String targetBucket) {
        return jdbcTemplate.query("""
            SELECT version.id AS object_version_id,
                   version.file_id,
                   file.project_id,
                   version.storage_object_id,
                   storage_object.provider,
                   storage_object.bucket,
                   storage_object.object_key,
                   COALESCE(version.size_bytes, storage_object.size_bytes, file.size_bytes)
                       AS expected_size_bytes
            FROM data_file_object_versions version
            JOIN data_storage_objects storage_object
              ON storage_object.id = version.storage_object_id
             AND storage_object.deleted = 0
            JOIN data_file_resources file
              ON file.id = version.file_id
             AND file.deleted = 0
            JOIN core_projects project
              ON project.id = file.project_id
             AND project.deleted = 0
            WHERE version.active = 1
              AND version.deleted = 0
              AND version.storage_state = 'OBJECT_STORED'
              AND COALESCE(UPPER(project.status), 'ACTIVE') NOT IN ('ARCHIVED', 'DELETED')
              AND COALESCE(UPPER(project.asset_status), 'ACTIVE') NOT IN ('ARCHIVED', 'DELETED')
            ORDER BY
              CASE
                WHEN storage_object.provider <> :targetProvider
                  OR COALESCE(storage_object.bucket, '') <> COALESCE(:targetBucket, '') THEN 0
                ELSE 1
              END,
              COALESCE(version.last_verified_at, storage_object.last_verified_at, version.created_at),
              version.id
            LIMIT :limit
            """, new MapSqlParameterSource()
            .addValue("targetProvider", TARGET_PROVIDER)
            .addValue("targetBucket", targetBucket)
            .addValue("limit", batchSize),
            (rs, rowNum) -> new IntegrityCandidate(
                rs.getLong("object_version_id"),
                rs.getLong("file_id"),
                rs.getLong("project_id"),
                rs.getLong("storage_object_id"),
                rs.getString("provider"),
                rs.getString("bucket"),
                rs.getString("object_key"),
                rs.getObject("expected_size_bytes", Long.class)));
    }

    private int markVerified(IntegrityCandidate candidate, Instant verifiedAt) {
        int changed = jdbcTemplate.update("""
            UPDATE data_file_object_versions
            SET last_verified_at = :verifiedAt
            WHERE id = :objectVersionId
              AND file_id = :fileId
              AND storage_object_id = :storageObjectId
              AND active = 1
              AND deleted = 0
              AND storage_state = 'OBJECT_STORED'
            """, new MapSqlParameterSource()
            .addValue("verifiedAt", Timestamp.from(verifiedAt))
            .addValue("objectVersionId", candidate.objectVersionId())
            .addValue("fileId", candidate.fileId())
            .addValue("storageObjectId", candidate.storageObjectId()));
        if (changed > 0) {
            jdbcTemplate.update("""
                UPDATE data_storage_objects
                SET last_verified_at = :verifiedAt
                WHERE id = :storageObjectId
                  AND deleted = 0
                """, new MapSqlParameterSource()
                .addValue("verifiedAt", Timestamp.from(verifiedAt))
                .addValue("storageObjectId", candidate.storageObjectId()));
        }
        return changed;
    }

    private int markRepairRequired(IntegrityCandidate candidate, Long operatorUserId) {
        return jdbcTemplate.update("""
            UPDATE data_file_object_versions
            SET storage_state = 'OBJECT_REPAIR_REQUIRED',
                migration_status = 'FAILED',
                updated_by = :operatorUserId
            WHERE id = :objectVersionId
              AND file_id = :fileId
              AND storage_object_id = :storageObjectId
              AND active = 1
              AND deleted = 0
              AND storage_state = 'OBJECT_STORED'
            """, new MapSqlParameterSource()
            .addValue("operatorUserId", operatorUserId)
            .addValue("objectVersionId", candidate.objectVersionId())
            .addValue("fileId", candidate.fileId())
            .addValue("storageObjectId", candidate.storageObjectId()));
    }

    private int recordFailure(Long objectVersionId, String reason, Instant observedAt) {
        FailureObservation observation = pendingFailures.compute(objectVersionId, (ignored, previous) -> {
            String normalizedReason = reason == null ? "OBJECT_NOT_READABLE" : reason;
            int count = previous != null && Objects.equals(previous.reason(), normalizedReason)
                ? previous.count() + 1
                : 1;
            return new FailureObservation(normalizedReason, count, observedAt);
        });
        return observation.count();
    }

    private void pruneFailureObservations(Instant now) {
        pendingFailures.entrySet().removeIf(entry ->
            entry.getValue().lastObservedAt().isBefore(now.minus(OBSERVATION_TTL)));
    }

    record SweepResult(
        String status,
        int checkedCount,
        int verifiedCount,
        int pendingConfirmationCount,
        int repairRequiredCount,
        int skippedCount
    ) {
        private static SweepResult disabled() {
            return new SweepResult("DISABLED", 0, 0, 0, 0, 0);
        }

        private static SweepResult idle() {
            return new SweepResult("IDLE", 0, 0, 0, 0, 0);
        }

        private static SweepResult blocked() {
            return new SweepResult("OBJECT_STORE_UNAVAILABLE", 0, 0, 0, 0, 0);
        }
    }

    private record IntegrityCandidate(
        Long objectVersionId,
        Long fileId,
        Long projectId,
        Long storageObjectId,
        String provider,
        String bucket,
        String objectKey,
        Long expectedSizeBytes
    ) {
    }

    private record FailureObservation(String reason, int count, Instant lastObservedAt) {
    }
}
