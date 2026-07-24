package com.zhuoyu.delivery.datasteward.storage;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageObjectificationFailureGovernanceDtos.ReclassificationDryRunRequest;
import com.zhuoyu.delivery.datasteward.storage.StorageObjectificationFailureGovernanceDtos.ReclassificationExecuteRequest;
import com.zhuoyu.delivery.datasteward.storage.StorageObjectificationFailureGovernanceDtos.ReclassificationItem;
import com.zhuoyu.delivery.datasteward.storage.StorageObjectificationFailureGovernanceDtos.ReclassificationResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StorageObjectificationFailureReclassificationService {

    private static final String MODULE_CODE = "data-steward";
    private static final int MAX_ITEMS = 10;
    private static final long MAX_SYNCHRONOUS_HASH_BYTES = 64L * 1024L * 1024L;
    private static final String FULL_SHA256 = "^[0-9a-fA-F]{64}$";

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final AuditLogApplicationService auditLogApplicationService;
    private final StorageObjectificationFailureReclassificationPolicy policy =
        new StorageObjectificationFailureReclassificationPolicy();

    public StorageObjectificationFailureReclassificationService(
        NamedParameterJdbcTemplate jdbcTemplate,
        AuditLogApplicationService auditLogApplicationService
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditLogApplicationService = auditLogApplicationService;
    }

    public ReclassificationResponse dryRun(
        Long userId,
        ReclassificationDryRunRequest request
    ) {
        requireSuperAdmin(userId);
        List<Long> itemIds = normalizeItemIds(request == null ? null : request.itemIds(), false);
        List<ClassifiedItem> classified = classify(loadRows(itemIds));
        return response(true, classified, 0, 0);
    }

    @Transactional
    public ReclassificationResponse execute(
        Long userId,
        ReclassificationExecuteRequest request
    ) {
        requireSuperAdmin(userId);
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException(
                "STORAGE_FAILURE_RECLASSIFICATION_CONFIRM_REQUIRED",
                "执行失败池重分类必须 confirmed=true。",
                HttpStatus.BAD_REQUEST);
        }
        List<Long> itemIds = normalizeItemIds(request.itemIds(), true);
        boolean scheduleRetry = Boolean.TRUE.equals(request.scheduleRetry());
        List<ClassifiedItem> classified = classify(loadRows(itemIds));
        if (classified.size() != itemIds.size()) {
            throw new BusinessException(
                "STORAGE_FAILURE_RECLASSIFICATION_STALE",
                "部分失败项已变化，请重新执行 dry-run。",
                HttpStatus.CONFLICT);
        }

        int updated = 0;
        int scheduled = 0;
        Set<Long> retryJobIds = new LinkedHashSet<>();
        for (ClassifiedItem item : classified) {
            boolean schedule = scheduleRetry && item.decision().retryEligible();
            int changed = updateItem(item, schedule);
            if (changed != 1) {
                throw new BusinessException(
                    "STORAGE_FAILURE_RECLASSIFICATION_STALE",
                    "失败项证据已变化，请重新执行 dry-run。",
                    HttpStatus.CONFLICT);
            }
            updated++;
            if (schedule) {
                scheduled++;
                retryJobIds.add(item.row().jobId());
            }
        }
        queueExistingJobs(retryJobIds, userId);
        auditLogApplicationService.record(
            null,
            MODULE_CODE,
            "storage.objectification.failure-pool.reclassify",
            "OBJECTIFICATION_ITEM_SET",
            String.valueOf(itemIds.size()),
            userId,
            Map.of(
                "requestedCount", itemIds.size(),
                "updatedCount", updated,
                "scheduledRetryCount", scheduled,
                "scheduleRetry", scheduleRetry));
        return response(false, classified, updated, scheduled);
    }

    private List<FailureRow> loadRows(List<Long> itemIds) {
        String itemFilter = itemIds.isEmpty() ? "" : " AND i.id IN (:itemIds)\n";
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("limit", MAX_ITEMS);
        if (!itemIds.isEmpty()) {
            parameters.addValue("itemIds", itemIds);
        }
        return jdbcTemplate.query("""
            SELECT i.id, i.job_id, i.project_id, p.code AS project_code,
                   p.name AS project_name, i.file_id, f.original_name,
                   f.project_id AS file_project_id, f.process_status,
                   i.failure_code, i.failure_category, i.retry_disposition,
                   i.size_bytes AS item_size_bytes, i.checksum AS item_checksum,
                   i.source_binding_id, i.source_snapshot_size_bytes,
                   i.source_snapshot_mtime_millis, i.source_snapshot_path_digest,
                   i.source_snapshot_row_version, i.updated_at AS item_updated_at,
                   j.circuit_state, j.job_status,
                   binding.project_id AS binding_project_id,
                   binding.source_locator, binding.source_path_digest,
                   binding.size_bytes AS binding_size_bytes,
                   binding.source_mtime_millis, binding.checksum AS binding_checksum,
                   binding.source_state, binding.authority_mode,
                   binding.stable_observation_count, binding.row_version AS binding_row_version,
                   mapping.nas_path AS mapping_root,
                   (
                       SELECT LOWER(observation.full_checksum)
                       FROM data_file_source_governance_observations observation
                       JOIN data_file_source_governance_items governance
                         ON governance.id = observation.governance_item_id
                        AND governance.deleted = 0
                        AND governance.binding_id = binding.id
                       WHERE observation.project_id = i.project_id
                         AND observation.complete_recursive_scan = 1
                         AND observation.successful_scan = 1
                         AND observation.observed_size_bytes = binding.size_bytes
                         AND observation.observed_mtime_millis = binding.source_mtime_millis
                         AND observation.full_checksum REGEXP '^[0-9a-f]{64}$'
                       GROUP BY observation.candidate_identity_hash,
                                observation.observed_size_bytes,
                                observation.observed_mtime_millis,
                                LOWER(observation.full_checksum)
                       HAVING COUNT(DISTINCT observation.scan_task_id) >= 2
                       ORDER BY MAX(observation.observed_at) DESC
                       LIMIT 1
                   ) AS verified_scan_checksum,
                   COALESCE(autopilot.autopilot_status, 'STOPPED') AS autopilot_status,
                   autopilot.pause_reason,
                   (
                       SELECT COUNT(1)
                       FROM data_file_source_bindings active_binding
                       WHERE active_binding.file_id = i.file_id
                         AND active_binding.project_id = i.project_id
                         AND active_binding.deleted = 0
                   ) AS active_binding_count,
                   CASE WHEN EXISTS (
                       SELECT 1
                       FROM data_file_object_versions version
                       WHERE version.file_id = i.file_id
                         AND version.active = 1
                         AND version.deleted = 0
                         AND version.storage_state = 'OBJECT_REPAIR_REQUIRED'
                   ) THEN 1 ELSE 0 END AS object_repair_required
            FROM data_objectification_job_items i
            JOIN data_objectification_jobs j ON j.id = i.job_id AND j.deleted = 0
            JOIN core_projects p ON p.id = i.project_id
              AND p.deleted = 0
              AND p.status = 'ACTIVE'
              AND COALESCE(p.asset_status, 'ACTIVE') <> 'ARCHIVED'
            JOIN data_file_resources f ON f.id = i.file_id AND f.deleted = 0
            LEFT JOIN data_file_source_bindings binding
              ON binding.id = i.source_binding_id
             AND binding.file_id = i.file_id
             AND binding.deleted = 0
            LEFT JOIN data_asset_project_path_mappings mapping
              ON mapping.id = binding.mapping_id
             AND mapping.project_id = binding.project_id
             AND mapping.deleted = 0
             AND mapping.enabled = 1
            LEFT JOIN data_objectification_autopilot autopilot ON autopilot.id = 1
            WHERE i.deleted = 0
              AND i.item_status IN ('FAILED', 'RETRY_WAIT')
            """ + itemFilter + """
            ORDER BY i.id
            LIMIT :limit
            """, parameters, (rs, rowNum) -> new FailureRow(
            rs.getLong("id"),
            rs.getLong("job_id"),
            rs.getLong("project_id"),
            rs.getString("project_code"),
            rs.getString("project_name"),
            rs.getLong("file_id"),
            rs.getString("original_name"),
            rs.getLong("file_project_id"),
            rs.getString("process_status"),
            rs.getString("failure_code"),
            rs.getString("failure_category"),
            rs.getString("retry_disposition"),
            rs.getObject("item_size_bytes", Long.class),
            rs.getString("item_checksum"),
            rs.getObject("source_binding_id", Long.class),
            rs.getObject("source_snapshot_size_bytes", Long.class),
            rs.getObject("source_snapshot_mtime_millis", Long.class),
            rs.getString("source_snapshot_path_digest"),
            rs.getObject("source_snapshot_row_version", Long.class),
            instant(rs.getTimestamp("item_updated_at")),
            rs.getString("circuit_state"),
            rs.getString("job_status"),
            rs.getObject("binding_project_id", Long.class),
            rs.getString("source_locator"),
            rs.getString("source_path_digest"),
            rs.getObject("binding_size_bytes", Long.class),
            rs.getObject("source_mtime_millis", Long.class),
            rs.getString("binding_checksum"),
            rs.getString("source_state"),
            rs.getString("authority_mode"),
            rs.getInt("stable_observation_count"),
            rs.getObject("binding_row_version", Long.class),
            rs.getString("mapping_root"),
            rs.getString("verified_scan_checksum"),
            rs.getString("autopilot_status"),
            rs.getString("pause_reason"),
            rs.getInt("active_binding_count"),
            rs.getInt("object_repair_required") == 1
        ));
    }

    private List<ClassifiedItem> classify(List<FailureRow> rows) {
        List<ClassifiedItem> classified = new ArrayList<>(rows.size());
        HashBudget hashBudget = new HashBudget(MAX_SYNCHRONOUS_HASH_BYTES);
        for (FailureRow row : rows) {
            SourceEvidence source = sourceEvidence(row, hashBudget);
            StorageObjectificationFailureReclassificationPolicy.Evidence evidence =
                new StorageObjectificationFailureReclassificationPolicy.Evidence(
                    row.failureCode(),
                    globalPaused(row),
                    "OPEN".equalsIgnoreCase(row.circuitState()),
                    row.objectRepairRequired(),
                    Objects.equals(row.projectId(), row.fileProjectId())
                        && Objects.equals(row.projectId(), row.bindingProjectId()),
                    lifecycleActive(row.processStatus()),
                    row.activeBindingCount() == 1 && row.sourceBindingId() != null,
                    source.readable(),
                    source.sizeMatches(),
                    source.mtimeMatches(),
                    row.stableObservationCount() >= 2
                        && "SOURCE_ACTIVE".equals(row.sourceState())
                        && "NAS_SOURCE".equals(row.authorityMode()),
                    row.sourcePathDigest() != null
                        && row.sourcePathDigest().equals(row.sourceSnapshotPathDigest()),
                    source.fullShaMatches());
            classified.add(new ClassifiedItem(row, policy.classify(evidence)));
        }
        return List.copyOf(classified);
    }

    private SourceEvidence sourceEvidence(FailureRow row, HashBudget hashBudget) {
        try {
            Path path = validatedSourcePath(row);
            if (path == null
                || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                || !Files.isReadable(path)) {
                return SourceEvidence.unreadable();
            }
            BasicFileAttributes attributes = Files.readAttributes(
                path,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
            boolean sizeMatches = row.bindingSizeBytes() != null
                && row.sourceSnapshotSizeBytes() != null
                && attributes.size() == row.bindingSizeBytes()
                && attributes.size() == row.sourceSnapshotSizeBytes()
                && (row.itemSizeBytes() == null || attributes.size() == row.itemSizeBytes());
            boolean mtimeMatches = row.sourceMtimeMillis() != null
                && row.sourceSnapshotMtimeMillis() != null
                && attributes.lastModifiedTime().toMillis() == row.sourceMtimeMillis()
                && attributes.lastModifiedTime().toMillis() == row.sourceSnapshotMtimeMillis();
            String expectedChecksum = normalizeFullSha(row.bindingChecksum());
            String itemChecksum = normalizeFullSha(row.itemChecksum());
            String scanChecksum = normalizeFullSha(row.verifiedScanChecksum());
            boolean checksumCompatible = expectedChecksum != null
                && (itemChecksum == null || expectedChecksum.equals(itemChecksum));
            boolean fullShaMatches = checksumCompatible
                && expectedChecksum.equals(scanChecksum);
            if (!fullShaMatches
                && checksumCompatible
                && sizeMatches
                && mtimeMatches
                && hashBudget.reserve(attributes.size())) {
                String observedChecksum = sha256(path);
                BasicFileAttributes afterHash = Files.readAttributes(
                    path,
                    BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
                fullShaMatches = attributes.size() == afterHash.size()
                    && attributes.lastModifiedTime().equals(afterHash.lastModifiedTime())
                    && expectedChecksum.equals(observedChecksum);
            }
            return new SourceEvidence(true, sizeMatches, mtimeMatches, fullShaMatches);
        } catch (IOException | InvalidPathException exception) {
            return SourceEvidence.unreadable();
        }
    }

    private Path validatedSourcePath(FailureRow row) throws IOException {
        if (row.sourceLocator() == null
            || row.sourceLocator().isBlank()
            || row.mappingRoot() == null
            || row.mappingRoot().isBlank()) {
            return null;
        }
        Path mappingRoot = Path.of(row.mappingRoot()).toAbsolutePath().normalize();
        Path source = Path.of(row.sourceLocator()).toAbsolutePath().normalize();
        if (!source.startsWith(mappingRoot) || Files.isSymbolicLink(source)) {
            return null;
        }
        Path relative = mappingRoot.relativize(source);
        Path current = mappingRoot;
        for (Path component : relative) {
            current = current.resolve(component);
            if (Files.isSymbolicLink(current)) {
                return null;
            }
        }
        Path realRoot = mappingRoot.toRealPath();
        Path realSource = source.toRealPath();
        if (!realSource.startsWith(realRoot)) {
            return null;
        }
        return source;
    }

    private int updateItem(ClassifiedItem item, boolean scheduleRetry) {
        FailureRow row = item.row();
        StorageObjectificationFailureReclassificationPolicy.Decision decision = item.decision();
        return jdbcTemplate.update("""
            UPDATE data_objectification_job_items
            SET failure_category = :failureCategory,
                retry_disposition = :disposition,
                failure_reason = :failureReason,
                item_status = :itemStatus,
                size_bytes = :snapshotSizeBytes,
                checksum = :snapshotChecksum,
                source_snapshot_size_bytes = :snapshotSizeBytes,
                source_snapshot_mtime_millis = :snapshotMtimeMillis,
                source_snapshot_path_digest = :snapshotPathDigest,
                source_snapshot_row_version = :observedBindingRowVersion,
                retry_count = retry_count + :retryIncrement,
                next_retry_at = NULL,
                started_at = CASE WHEN :scheduleRetry = 1 THEN NULL ELSE started_at END,
                completed_at = CASE WHEN :scheduleRetry = 1 THEN NULL ELSE completed_at END,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :itemId
              AND job_id = :jobId
              AND project_id = :projectId
              AND deleted = 0
              AND item_status IN ('FAILED', 'RETRY_WAIT')
              AND updated_at = :expectedUpdatedAt
              AND COALESCE(failure_code, '') = COALESCE(:failureCode, '')
              AND EXISTS (
                  SELECT 1
                  FROM data_objectification_jobs job
                  JOIN data_file_source_bindings current_binding
                    ON current_binding.id = :sourceBindingId
                   AND current_binding.file_id = data_objectification_job_items.file_id
                   AND current_binding.project_id = data_objectification_job_items.project_id
                   AND current_binding.deleted = 0
                   AND current_binding.row_version = :observedBindingRowVersion
                   AND current_binding.source_state = 'SOURCE_ACTIVE'
                   AND current_binding.stable_observation_count >= 2
                   AND current_binding.size_bytes = :snapshotSizeBytes
                   AND current_binding.source_mtime_millis = :snapshotMtimeMillis
                   AND current_binding.source_path_digest = :snapshotPathDigest
                   AND LOWER(current_binding.checksum) = LOWER(:snapshotChecksum)
                  WHERE job.id = data_objectification_job_items.job_id
                    AND job.deleted = 0
                    AND (:scheduleRetry = 0 OR job.circuit_state = 'CLOSED')
              )
            """, new MapSqlParameterSource()
            .addValue("itemId", row.itemId())
            .addValue("jobId", row.jobId())
            .addValue("projectId", row.projectId())
            .addValue("failureCode", row.failureCode())
            .addValue("expectedUpdatedAt", Timestamp.from(row.itemUpdatedAt()))
            .addValue("sourceBindingId", row.sourceBindingId())
            .addValue("observedBindingRowVersion", row.bindingRowVersion())
            .addValue("snapshotSizeBytes", row.bindingSizeBytes())
            .addValue("snapshotMtimeMillis", row.sourceMtimeMillis())
            .addValue("snapshotPathDigest", row.sourcePathDigest())
            .addValue("snapshotChecksum", normalizeFullSha(row.bindingChecksum()))
            .addValue("failureCategory", decision.failureCategory())
            .addValue("disposition", decision.disposition())
            .addValue("failureReason", decision.failureCategory() + ":" + decision.reason() + " "
                + decision.suggestedAction())
            .addValue("itemStatus", scheduleRetry ? "PENDING" : "FAILED")
            .addValue("retryIncrement", scheduleRetry ? 1 : 0)
            .addValue("scheduleRetry", scheduleRetry ? 1 : 0));
    }

    private void queueExistingJobs(Set<Long> jobIds, Long userId) {
        if (jobIds.isEmpty()) {
            return;
        }
        jdbcTemplate.update("""
            UPDATE data_objectification_jobs
            SET job_status = 'QUEUED',
                finished_at = NULL,
                worker_lease_until = NULL,
                worker_lease_owner = NULL,
                worker_heartbeat_at = NULL,
                updated_by = :userId
            WHERE id IN (:jobIds)
              AND deleted = 0
              AND circuit_state = 'CLOSED'
            """, new MapSqlParameterSource()
            .addValue("jobIds", jobIds)
            .addValue("userId", userId));
    }

    private ReclassificationResponse response(
        boolean dryRun,
        List<ClassifiedItem> classified,
        int updated,
        int scheduled
    ) {
        Map<String, Long> counts = new LinkedHashMap<>();
        classified.forEach(item ->
            counts.merge(item.decision().disposition(), 1L, Long::sum));
        List<ReclassificationItem> items = classified.stream()
            .map(item -> new ReclassificationItem(
                item.row().itemId(),
                item.row().projectId(),
                item.row().projectCode(),
                item.row().projectName(),
                item.row().fileName(),
                item.row().failureCode(),
                item.decision().failureCategory(),
                item.decision().disposition(),
                item.decision().retryEligible(),
                item.decision().reason(),
                item.decision().suggestedAction(),
                item.row().itemUpdatedAt()))
            .toList();
        int retryCandidates = (int) classified.stream()
            .filter(item -> item.decision().retryEligible())
            .count();
        return new ReclassificationResponse(
            dryRun,
            classified.size(),
            updated,
            retryCandidates,
            scheduled,
            Map.copyOf(counts),
            items);
    }

    private List<Long> normalizeItemIds(List<Long> values, boolean required) {
        List<Long> itemIds = values == null
            ? List.of()
            : values.stream().filter(Objects::nonNull).distinct().toList();
        if ((required && itemIds.isEmpty()) || itemIds.size() > MAX_ITEMS) {
            throw new BusinessException(
                "STORAGE_FAILURE_RECLASSIFICATION_ITEM_LIMIT",
                "每次必须明确选择 1 至 10 个失败项；大文件应复用完整巡检证据。",
                HttpStatus.BAD_REQUEST);
        }
        return itemIds;
    }

    private void requireSuperAdmin(Long userId) {
        List<String> usernames = userId == null ? List.of() : jdbcTemplate.query("""
            SELECT username
            FROM core_users
            WHERE id = :userId
              AND status = 'ACTIVE'
              AND deleted = 0
              AND LOWER(username) IN ('admin', 'platform.admin')
            LIMIT 1
            """, new MapSqlParameterSource("userId", userId),
            (rs, rowNum) -> rs.getString("username"));
        if (usernames.isEmpty()) {
            throw new BusinessException(
                "STORAGE_FAILURE_RECLASSIFICATION_FORBIDDEN",
                "仅超级管理员可以重分类对象化失败池。",
                HttpStatus.FORBIDDEN);
        }
    }

    private boolean globalPaused(FailureRow row) {
        return "PAUSED".equalsIgnoreCase(row.autopilotStatus());
    }

    private boolean lifecycleActive(String processStatus) {
        String status = processStatus == null ? "" : processStatus.trim().toUpperCase(Locale.ROOT);
        return !Set.of("ARCHIVED", "DELETE_REQUESTED", "DELETED", "PENDING_DELETE")
            .contains(status);
    }

    private String normalizeFullSha(String checksum) {
        if (checksum == null || !checksum.matches(FULL_SHA256)) {
            return null;
        }
        return checksum.toLowerCase(Locale.ROOT);
    }

    private String sha256(Path path) throws IOException {
        Set<OpenOption> options = Set.of(
            StandardOpenOption.READ,
            LinkOption.NOFOLLOW_LINKS);
        try (SeekableByteChannel channel = Files.newByteChannel(path, options);
             InputStream inputStream = Channels.newInputStream(channel)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = inputStream.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static Instant instant(Timestamp value) {
        return value == null ? Instant.EPOCH : value.toInstant();
    }

    private record SourceEvidence(
        boolean readable,
        boolean sizeMatches,
        boolean mtimeMatches,
        boolean fullShaMatches
    ) {
        static SourceEvidence unreadable() {
            return new SourceEvidence(false, false, false, false);
        }
    }

    private static final class HashBudget {

        private long remainingBytes;

        private HashBudget(long remainingBytes) {
            this.remainingBytes = Math.max(0L, remainingBytes);
        }

        private boolean reserve(long sizeBytes) {
            if (sizeBytes < 0 || sizeBytes > remainingBytes) {
                return false;
            }
            remainingBytes -= sizeBytes;
            return true;
        }
    }

    private record ClassifiedItem(
        FailureRow row,
        StorageObjectificationFailureReclassificationPolicy.Decision decision
    ) {
    }

    private record FailureRow(
        Long itemId,
        Long jobId,
        Long projectId,
        String projectCode,
        String projectName,
        Long fileId,
        String fileName,
        Long fileProjectId,
        String processStatus,
        String failureCode,
        String failureCategory,
        String retryDisposition,
        Long itemSizeBytes,
        String itemChecksum,
        Long sourceBindingId,
        Long sourceSnapshotSizeBytes,
        Long sourceSnapshotMtimeMillis,
        String sourceSnapshotPathDigest,
        Long sourceSnapshotRowVersion,
        Instant itemUpdatedAt,
        String circuitState,
        String jobStatus,
        Long bindingProjectId,
        String sourceLocator,
        String sourcePathDigest,
        Long bindingSizeBytes,
        Long sourceMtimeMillis,
        String bindingChecksum,
        String sourceState,
        String authorityMode,
        int stableObservationCount,
        Long bindingRowVersion,
        String mappingRoot,
        String verifiedScanChecksum,
        String autopilotStatus,
        String pauseReason,
        int activeBindingCount,
        boolean objectRepairRequired
    ) {
    }
}
