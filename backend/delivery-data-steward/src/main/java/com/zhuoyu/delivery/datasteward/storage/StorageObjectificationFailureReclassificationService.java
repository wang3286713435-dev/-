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
    private static final int MAX_AUTOMATIC_ITEMS = 100;
    private static final int MAX_AUTOMATIC_RETRIES = 3;
    private static final long MAX_SYNCHRONOUS_HASH_BYTES = 64L * 1024L * 1024L;
    private static final String FULL_SHA256 = "^[0-9a-fA-F]{64}$";
    private static final String GOVERNANCE_RULE_VERSION = "M3Y5A2-D1-R1";

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final AuditLogApplicationService auditLogApplicationService;
    private final boolean automaticEnabled;
    private final StorageObjectificationFailureReclassificationPolicy policy =
        new StorageObjectificationFailureReclassificationPolicy();

    public StorageObjectificationFailureReclassificationService(
        NamedParameterJdbcTemplate jdbcTemplate,
        AuditLogApplicationService auditLogApplicationService,
        @org.springframework.beans.factory.annotation.Value(
            "${delivery.storage.high-confidence-governance.auto-apply-enabled:false}")
        boolean automaticEnabled
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditLogApplicationService = auditLogApplicationService;
        this.automaticEnabled = automaticEnabled;
    }

    public ReclassificationResponse dryRun(
        Long userId,
        ReclassificationDryRunRequest request
    ) {
        requireSuperAdmin(userId);
        List<Long> itemIds = normalizeItemIds(request == null ? null : request.itemIds(), false);
        List<ClassifiedItem> classified = classify(loadRows(itemIds, false));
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
        List<ClassifiedItem> classified = classify(loadRows(itemIds, false));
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
            int changed = updateItem(item, schedule, false);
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

    @Transactional
    public AutomaticBatchResult runAutomaticBatch() {
        if (!automaticEnabled) {
            return AutomaticBatchResult.empty();
        }
        List<Long> operators = jdbcTemplate.query("""
            SELECT operator_user_id
            FROM data_objectification_autopilot
            WHERE id = 1
              AND autopilot_status = 'RUNNING'
              AND operator_user_id IS NOT NULL
            LIMIT 1
            """, new MapSqlParameterSource(),
            (rs, rowNum) -> rs.getLong("operator_user_id"));
        if (operators.isEmpty()) {
            return AutomaticBatchResult.empty();
        }

        Long operatorId = operators.getFirst();
        List<ClassifiedItem> classified = classify(loadRows(List.of(), true));
        int updated = 0;
        int scheduled = 0;
        int governanceItems = 0;
        Set<Long> retryJobIds = new LinkedHashSet<>();
        Set<Long> affectedProjects = new LinkedHashSet<>();
        for (ClassifiedItem original : classified) {
            boolean evidenceRecovery = isOneTimeEvidenceRecovery(original);
            if (isRetryExhaustedRevisit(original)) {
                boolean sourceUnreadable = "SOURCE_UNREADABLE".equals(
                    original.decision().failureCategory());
                if (!sourceUnreadable && !evidenceRecovery) {
                    continue;
                }
            }
            ClassifiedItem item = evidenceRecovery
                ? original
                : enforceAutomaticRetryLimit(original);
            item = enforceAutomaticWaitingLimit(item);
            boolean schedule = item.decision().retryEligible();
            int changed = updateItem(item, schedule, schedule);
            if (changed != 1) {
                continue;
            }
            updated++;
            affectedProjects.add(item.row().projectId());
            if (schedule) {
                scheduled++;
                retryJobIds.add(item.row().jobId());
            } else if ("GOVERNANCE_REQUIRED".equals(item.decision().disposition())) {
                governanceItems += materializeGovernanceItem(item, operatorId);
            }
        }
        MissingGovernanceResult missingGovernance =
            materializeUntrackedMissingSources(operatorId);
        governanceItems += missingGovernance.materializedCount();
        affectedProjects.addAll(missingGovernance.affectedProjectIds());
        queueExistingJobs(retryJobIds, operatorId);
        if (updated > 0 || missingGovernance.materializedCount() > 0) {
            auditLogApplicationService.record(
                null,
                MODULE_CODE,
                "storage.objectification.failure-pool.auto-converge",
                "OBJECTIFICATION_ITEM_BATCH",
                sha256Text("M3Y5A2-D1:AUTO:" + operatorId + ":" + classified.size()),
                operatorId,
                Map.of(
                    "classifiedCount", classified.size(),
                    "updatedCount", updated,
                    "scheduledRetryCount", scheduled,
                    "governanceItemCount", governanceItems,
                    "missingSourceGovernanceCount",
                    missingGovernance.materializedCount()));
        }
        return new AutomaticBatchResult(
            classified.size(),
            updated,
            scheduled,
            governanceItems,
            List.copyOf(affectedProjects));
    }

    private MissingGovernanceResult materializeUntrackedMissingSources(Long operatorId) {
        List<MissingSourceBindingRow> rows = jdbcTemplate.query("""
            SELECT missing_binding.id AS binding_id,
                   missing_binding.file_id,
                   missing_binding.project_id,
                   missing_binding.mapping_id,
                   missing_binding.source_path_digest,
                   missing_binding.size_bytes,
                   missing_binding.source_mtime_millis,
                   missing_binding.checksum
            FROM data_file_source_bindings missing_binding
            JOIN core_projects project
              ON project.id = missing_binding.project_id
             AND project.deleted = 0
             AND project.status = 'ACTIVE'
             AND COALESCE(project.asset_status, 'ACTIVE') <> 'ARCHIVED'
            WHERE missing_binding.deleted = 0
              AND missing_binding.source_state = 'SOURCE_MISSING_CONFIRMED'
              AND NOT EXISTS (
                  SELECT 1
                  FROM data_file_object_versions version
                  WHERE version.file_id = missing_binding.file_id
                    AND version.active = 1
                    AND version.deleted = 0
                    AND version.storage_state = 'OBJECT_STORED'
              )
              AND NOT EXISTS (
                  SELECT 1
                  FROM data_storage_reconciliation_items reconciliation
                  WHERE reconciliation.project_id = missing_binding.project_id
                    AND reconciliation.source_file_id = missing_binding.file_id
                    AND reconciliation.deleted = 0
              )
              AND NOT EXISTS (
                  SELECT 1
                  FROM data_file_source_governance_items governance
                  WHERE governance.binding_id = missing_binding.id
                    AND governance.deleted = 0
                    AND governance.governance_status IN (
                        'PENDING', 'DEFERRED', 'WAITING_RESCAN'
                    )
              )
            ORDER BY missing_binding.project_id, missing_binding.id
            LIMIT :limit
            """, new MapSqlParameterSource("limit", MAX_AUTOMATIC_ITEMS),
            (rs, rowNum) -> new MissingSourceBindingRow(
                rs.getLong("binding_id"),
                rs.getLong("file_id"),
                rs.getLong("project_id"),
                rs.getObject("mapping_id", Long.class),
                rs.getString("source_path_digest"),
                rs.getLong("size_bytes"),
                rs.getLong("source_mtime_millis"),
                rs.getString("checksum")));
        int materialized = 0;
        Set<Long> affectedProjects = new LinkedHashSet<>();
        for (MissingSourceBindingRow row : rows) {
            String candidateIdentity = sha256Text(String.join("|",
                String.valueOf(row.projectId()),
                String.valueOf(row.bindingId()),
                String.valueOf(row.sizeBytes()),
                String.valueOf(row.sourceMtimeMillis()),
                row.sourcePathDigest(),
                Objects.toString(normalizeFullSha(row.checksum()), ""),
                GOVERNANCE_RULE_VERSION));
            String evidenceHash = sha256Text(String.join("|",
                String.valueOf(row.projectId()),
                String.valueOf(row.fileId()),
                "SOURCE_MISSING",
                candidateIdentity,
                GOVERNANCE_RULE_VERSION));
            String aggregationKey = sha256Text(String.join("|",
                String.valueOf(row.projectId()),
                "SOURCE_MISSING",
                "GOVERNANCE_REQUIRED",
                GOVERNANCE_RULE_VERSION));
            int changed = jdbcTemplate.update("""
                INSERT INTO data_file_source_governance_items (
                    project_id, mapping_id, binding_id, observed_path_digest,
                    candidate_identity_hash, evidence_kind,
                    candidate_binding_ids_json, observed_size_bytes,
                    observed_mtime_millis, observed_checksum,
                    governance_status, evidence_hash, rule_version, aggregation_key,
                    disposition, confidence, last_evidence_at, created_by, updated_by
                ) VALUES (
                    :projectId, :mappingId, :bindingId, :pathDigest,
                    :candidateIdentity, 'SOURCE_MISSING',
                    JSON_ARRAY(), :sizeBytes,
                    :mtimeMillis, :checksum,
                    'PENDING', :evidenceHash, :ruleVersion, :aggregationKey,
                    'GOVERNANCE_REQUIRED', 'UNVERIFIED', CURRENT_TIMESTAMP,
                    :operatorId, :operatorId
                )
                ON DUPLICATE KEY UPDATE id = id
                """, new MapSqlParameterSource()
                .addValue("projectId", row.projectId())
                .addValue("mappingId", row.mappingId())
                .addValue("bindingId", row.bindingId())
                .addValue("pathDigest", row.sourcePathDigest())
                .addValue("candidateIdentity", candidateIdentity)
                .addValue("sizeBytes", row.sizeBytes())
                .addValue("mtimeMillis", row.sourceMtimeMillis())
                .addValue("checksum", normalizeFullSha(row.checksum()))
                .addValue("evidenceHash", evidenceHash)
                .addValue("ruleVersion", GOVERNANCE_RULE_VERSION)
                .addValue("aggregationKey", aggregationKey)
                .addValue("operatorId", operatorId));
            if (changed > 0) {
                materialized += changed;
                affectedProjects.add(row.projectId());
            }
        }
        return new MissingGovernanceResult(
            materialized,
            List.copyOf(affectedProjects));
    }

    private boolean isRetryExhaustedRevisit(ClassifiedItem item) {
        return "GOVERNANCE_REQUIRED".equals(item.row().retryDisposition())
            && "RETRY_EXHAUSTED".equals(item.row().failureCategory());
    }

    private boolean isOneTimeEvidenceRecovery(ClassifiedItem item) {
        return isRetryExhaustedRevisit(item)
            && item.decision().retryEligible()
            && item.row().retryCount() == 0;
    }

    private ClassifiedItem enforceAutomaticRetryLimit(ClassifiedItem item) {
        if (!item.decision().retryEligible()
            || (item.row().retryCount() < MAX_AUTOMATIC_RETRIES
                && item.row().autoRetryCount() < MAX_AUTOMATIC_RETRIES)) {
            return item;
        }
        return new ClassifiedItem(
            item.row(),
            new StorageObjectificationFailureReclassificationPolicy.Decision(
                "RETRY_EXHAUSTED",
                "GOVERNANCE_REQUIRED",
                false,
                "安全自动重试次数已达上限。",
                "由项目管理员核对来源和对象存储状态后再处理。"));
    }

    private ClassifiedItem enforceAutomaticWaitingLimit(ClassifiedItem item) {
        if (!"WAIT_SOURCE_STABILITY".equals(item.decision().disposition())
            || (item.row().retryCount() < MAX_AUTOMATIC_RETRIES
                && item.row().autoRetryCount() < MAX_AUTOMATIC_RETRIES)) {
            return item;
        }
        return new ClassifiedItem(
            item.row(),
            new StorageObjectificationFailureReclassificationPolicy.Decision(
                "SOURCE_CHANGED",
                "GOVERNANCE_REQUIRED",
                false,
                "来源文件在多次处理期间持续变化。",
                "由项目管理员确认文件已停止编辑后重新巡检。"));
    }

    private int materializeGovernanceItem(ClassifiedItem item, Long operatorId) {
        FailureRow row = item.row();
        String pathDigest = row.sourcePathDigest() == null
            ? sha256Text("M3Y5A2-D1:MISSING-PATH:" + row.projectId() + ":" + row.fileId())
            : row.sourcePathDigest();
        String evidenceKind = switch (item.decision().failureCategory()) {
            case "SOURCE_UNREADABLE" -> "OBJECTIFICATION_SOURCE_UNREADABLE";
            case "SOURCE_CHANGED" -> "OBJECTIFICATION_SOURCE_CHANGED";
            case "CHECKSUM_CONFLICT" -> "OBJECTIFICATION_CHECKSUM_CONFLICT";
            case "RETRY_EXHAUSTED" -> "OBJECTIFICATION_RETRY_EXHAUSTED";
            default -> "OBJECTIFICATION_LEDGER_CONFLICT";
        };
        String candidateIdentity = sha256Text(String.join("|",
            String.valueOf(row.projectId()),
            String.valueOf(row.sourceBindingId()),
            String.valueOf(row.bindingSizeBytes()),
            String.valueOf(row.sourceMtimeMillis()),
            pathDigest,
            Objects.toString(normalizeFullSha(row.bindingChecksum()), ""),
            GOVERNANCE_RULE_VERSION));
        String evidenceHash = sha256Text(String.join("|",
            String.valueOf(row.projectId()),
            String.valueOf(row.fileId()),
            Objects.toString(row.failureCode(), ""),
            item.decision().failureCategory(),
            candidateIdentity,
            GOVERNANCE_RULE_VERSION));
        String aggregationKey = sha256Text(String.join("|",
            String.valueOf(row.projectId()),
            evidenceKind,
            item.decision().failureCategory(),
            item.decision().suggestedAction(),
            GOVERNANCE_RULE_VERSION));
        int materialized = jdbcTemplate.update("""
            INSERT INTO data_file_source_governance_items (
                project_id, mapping_id, binding_id, observed_path_digest,
                candidate_identity_hash, evidence_kind,
                candidate_binding_ids_json, observed_size_bytes,
                observed_mtime_millis, observed_checksum,
                governance_status, evidence_hash, rule_version, aggregation_key,
                disposition, confidence, last_evidence_at, created_by, updated_by
            ) VALUES (
                :projectId, :mappingId, :bindingId, :pathDigest,
                :candidateIdentity, :evidenceKind,
                JSON_ARRAY(),
                :sizeBytes, :mtimeMillis, :checksum,
                'PENDING', :evidenceHash, :ruleVersion, :aggregationKey,
                'GOVERNANCE_REQUIRED', 'UNVERIFIED', CURRENT_TIMESTAMP,
                :operatorId, :operatorId
            )
            ON DUPLICATE KEY UPDATE id = id
            """, new MapSqlParameterSource()
            .addValue("projectId", row.projectId())
            .addValue("mappingId", row.bindingMappingId())
            .addValue("bindingId", row.sourceBindingId())
            .addValue("pathDigest", pathDigest)
            .addValue("candidateIdentity", candidateIdentity)
            .addValue("evidenceKind", evidenceKind)
            .addValue("sizeBytes", firstNonNull(
                row.bindingSizeBytes(), row.sourceSnapshotSizeBytes()))
            .addValue("mtimeMillis", firstNonNull(
                row.sourceMtimeMillis(), row.sourceSnapshotMtimeMillis()))
            .addValue("checksum", normalizeFullSha(row.bindingChecksum()))
            .addValue("evidenceHash", evidenceHash)
            .addValue("ruleVersion", GOVERNANCE_RULE_VERSION)
            .addValue("aggregationKey", aggregationKey)
            .addValue("operatorId", operatorId));
        resolveSupersededGovernanceItems(row.sourceBindingId(), evidenceKind, operatorId);
        return materialized;
    }

    private void resolveSupersededGovernanceItems(
        Long bindingId,
        String currentEvidenceKind,
        Long operatorId
    ) {
        if (bindingId == null) {
            return;
        }
        jdbcTemplate.update("""
            UPDATE data_file_source_governance_items
            SET governance_status = 'RESOLVED',
                review_note = '已由更新的对象化失败证据替代。',
                reviewed_by = :operatorId,
                reviewed_at = CURRENT_TIMESTAMP,
                applied_action = 'SUPERSEDED',
                applied_by = :operatorId,
                applied_at = CURRENT_TIMESTAMP,
                updated_by = :operatorId,
                row_version = row_version + 1
            WHERE binding_id = :bindingId
              AND deleted = 0
              AND governance_status IN ('PENDING', 'DEFERRED', 'WAITING_RESCAN')
              AND evidence_kind IN (
                  'OBJECTIFICATION_SOURCE_UNREADABLE',
                  'OBJECTIFICATION_SOURCE_CHANGED',
                  'OBJECTIFICATION_CHECKSUM_CONFLICT',
                  'OBJECTIFICATION_RETRY_EXHAUSTED',
                  'OBJECTIFICATION_LEDGER_CONFLICT'
              )
              AND evidence_kind <> :currentEvidenceKind
            """, new MapSqlParameterSource()
            .addValue("bindingId", bindingId)
            .addValue("currentEvidenceKind", currentEvidenceKind)
            .addValue("operatorId", operatorId));
    }

    private long firstNonNull(Long preferred, Long fallback) {
        if (preferred != null) {
            return preferred;
        }
        return fallback == null ? 0L : fallback;
    }

    private List<FailureRow> loadRows(List<Long> itemIds, boolean automaticOnly) {
        String itemFilter = itemIds.isEmpty() ? "" : " AND i.id IN (:itemIds)\n";
        String automaticFilter = automaticOnly ? """
              AND (
                  COALESCE(i.failure_category, '') IN ('', 'UNKNOWN', 'UNCLASSIFIED', 'UNSET')
                  OR COALESCE(i.retry_disposition, '') IN (
                      '', 'UNSET', 'MANUAL_RETRY', 'AUTO_RETRY',
                      'RECLASSIFY_AND_RETRY', 'WAIT_SOURCE_STABILITY'
                  )
                  OR (
                      i.retry_disposition = 'GOVERNANCE_REQUIRED'
                      AND i.failure_category = 'CHECKSUM_CONFLICT'
                      AND COALESCE(i.checksum, '') = ''
                      AND COALESCE(binding.checksum, '') = ''
                  )
                  OR (
                      i.retry_disposition = 'GOVERNANCE_REQUIRED'
                      AND i.failure_category = 'RETRY_EXHAUSTED'
                  )
                  OR (
                      i.retry_disposition = 'GOVERNANCE_REQUIRED'
                      AND i.failure_category = 'SOURCE_UNREADABLE'
                      AND i.source_binding_id IS NOT NULL
                      AND NOT EXISTS (
                          SELECT 1
                          FROM data_file_source_governance_items existing_governance
                          WHERE existing_governance.binding_id = i.source_binding_id
                            AND existing_governance.deleted = 0
                            AND existing_governance.governance_status IN (
                                'PENDING', 'DEFERRED', 'WAITING_RESCAN'
                            )
                            AND existing_governance.evidence_kind =
                                'OBJECTIFICATION_SOURCE_UNREADABLE'
                      )
                  )
              )
            """ : "";
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("limit", automaticOnly ? MAX_AUTOMATIC_ITEMS : MAX_ITEMS);
        if (!itemIds.isEmpty()) {
            parameters.addValue("itemIds", itemIds);
        }
        return jdbcTemplate.query("""
            SELECT i.id, i.job_id, i.project_id, p.code AS project_code,
                   p.name AS project_name, i.file_id, f.original_name,
                   f.project_id AS file_project_id, f.process_status,
                   i.failure_code, i.failure_category, i.retry_disposition,
                   i.retry_count, i.auto_retry_count,
                   i.size_bytes AS item_size_bytes, i.checksum AS item_checksum,
                   i.source_binding_id, i.source_snapshot_size_bytes,
                   i.source_snapshot_mtime_millis, i.source_snapshot_path_digest,
                   i.source_snapshot_row_version, i.updated_at AS item_updated_at,
                   j.circuit_state, j.job_status,
                   binding.project_id AS binding_project_id,
                   binding.mapping_id AS binding_mapping_id,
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
            """ + automaticFilter + """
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
            rs.getInt("retry_count"),
            rs.getInt("auto_retry_count"),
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
            rs.getObject("binding_mapping_id", Long.class),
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
                    source.checksumBootstrapEligible(),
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
            boolean checksumBootstrapEligible = expectedChecksum == null
                && itemChecksum == null;
            boolean checksumCompatible = expectedChecksum != null
                && (itemChecksum == null || expectedChecksum.equals(itemChecksum));
            boolean fullShaMatches = checksumCompatible
                && expectedChecksum.equals(scanChecksum);
            if (!fullShaMatches
                && checksumCompatible
                && sizeMatches
                && mtimeMatches
                && hashBudget.reserve(attributes.size())) {
                String observedChecksum = sha256(path, attributes.size());
                BasicFileAttributes afterHash = Files.readAttributes(
                    path,
                    BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
                fullShaMatches = attributes.size() == afterHash.size()
                    && attributes.lastModifiedTime().equals(afterHash.lastModifiedTime())
                    && expectedChecksum.equals(observedChecksum);
            }
            return new SourceEvidence(
                true,
                sizeMatches,
                mtimeMatches,
                checksumBootstrapEligible,
                fullShaMatches);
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
        if (Files.isSymbolicLink(mappingRoot)
            || !source.startsWith(mappingRoot)
            || Files.isSymbolicLink(source)) {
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
        Path realRoot = mappingRoot.toRealPath(LinkOption.NOFOLLOW_LINKS);
        Path realSource = source.toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (!realSource.startsWith(realRoot)) {
            return null;
        }
        return source;
    }

    private int updateItem(
        ClassifiedItem item,
        boolean scheduleRetry,
        boolean automaticRetry
    ) {
        FailureRow row = item.row();
        StorageObjectificationFailureReclassificationPolicy.Decision decision = item.decision();
        return jdbcTemplate.update("""
            UPDATE data_objectification_job_items
            SET failure_category = :failureCategory,
                retry_disposition = :disposition,
                failure_reason = :failureReason,
                item_status = :itemStatus,
                size_bytes = CASE WHEN :scheduleRetry = 1
                    THEN :snapshotSizeBytes ELSE size_bytes END,
                checksum = CASE WHEN :scheduleRetry = 1
                    THEN :snapshotChecksum ELSE checksum END,
                source_snapshot_size_bytes = CASE WHEN :scheduleRetry = 1
                    THEN :snapshotSizeBytes ELSE source_snapshot_size_bytes END,
                source_snapshot_mtime_millis = CASE WHEN :scheduleRetry = 1
                    THEN :snapshotMtimeMillis ELSE source_snapshot_mtime_millis END,
                source_snapshot_path_digest = CASE WHEN :scheduleRetry = 1
                    THEN :snapshotPathDigest ELSE source_snapshot_path_digest END,
                source_snapshot_row_version = CASE WHEN :scheduleRetry = 1
                    THEN :observedBindingRowVersion ELSE source_snapshot_row_version END,
                retry_count = retry_count + :retryIncrement,
                auto_retry_count = auto_retry_count + :autoRetryIncrement,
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
              AND (
                  :scheduleRetry = 0
                  OR EXISTS (
                  SELECT 1
                  FROM data_objectification_jobs job
                  JOIN data_file_source_bindings current_binding
                    ON current_binding.id = :sourceBindingId
                   AND current_binding.file_id = data_objectification_job_items.file_id
                   AND current_binding.project_id = data_objectification_job_items.project_id
                   AND current_binding.deleted = 0
                   AND current_binding.source_state = 'SOURCE_ACTIVE'
                   AND current_binding.stable_observation_count >= 2
                   AND current_binding.size_bytes = :snapshotSizeBytes
                   AND current_binding.source_mtime_millis = :snapshotMtimeMillis
                   AND current_binding.source_path_digest = :snapshotPathDigest
                   AND (
                       (:snapshotChecksum IS NULL
                           AND (current_binding.checksum IS NULL
                               OR current_binding.checksum = ''))
                       OR (
                           :snapshotChecksum IS NOT NULL
                           AND current_binding.checksum REGEXP '^[0-9a-fA-F]{64}$'
                           AND LOWER(current_binding.checksum) = LOWER(:snapshotChecksum)
                       )
                   )
                  WHERE job.id = data_objectification_job_items.job_id
                    AND job.deleted = 0
                    AND job.circuit_state = 'CLOSED'
                  )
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
            .addValue("autoRetryIncrement", automaticRetry ? 1 : 0)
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
        List<Long> administrators = userId == null ? List.of() : jdbcTemplate.query("""
            SELECT employee.id
            FROM core_users employee
            JOIN core_user_system_roles assignment
              ON assignment.user_id = employee.id
             AND assignment.deleted = 0
            JOIN core_system_roles role
              ON role.id = assignment.system_role_id
             AND role.code = 'SUPER_ADMIN'
             AND role.deleted = 0
            WHERE employee.id = :userId
              AND employee.status = 'ACTIVE'
              AND employee.deleted = 0
            """, new MapSqlParameterSource("userId", userId),
            (rs, rowNum) -> rs.getLong("id"));
        if (administrators.isEmpty()) {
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

    private String sha256(Path path, long expectedSize) throws IOException {
        Set<OpenOption> options = Set.of(
            StandardOpenOption.READ,
            LinkOption.NOFOLLOW_LINKS);
        try (SeekableByteChannel channel = Files.newByteChannel(path, options);
             InputStream inputStream = Channels.newInputStream(channel)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            long remaining = expectedSize;
            while (remaining > 0) {
                int read = inputStream.read(
                    buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read < 0) {
                    throw new IOException("Source became shorter while hashing");
                }
                if (read > 0) {
                    digest.update(buffer, 0, read);
                    remaining -= read;
                }
            }
            if (inputStream.read() >= 0) {
                throw new IOException("Source grew while hashing");
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private String sha256Text(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static Instant instant(Timestamp value) {
        return value == null ? Instant.EPOCH : value.toInstant();
    }

    public record AutomaticBatchResult(
        int classifiedCount,
        int updatedCount,
        int scheduledRetryCount,
        int governanceItemCount,
        List<Long> affectedProjectIds
    ) {
        static AutomaticBatchResult empty() {
            return new AutomaticBatchResult(0, 0, 0, 0, List.of());
        }
    }

    private record SourceEvidence(
        boolean readable,
        boolean sizeMatches,
        boolean mtimeMatches,
        boolean checksumBootstrapEligible,
        boolean fullShaMatches
    ) {
        static SourceEvidence unreadable() {
            return new SourceEvidence(false, false, false, false, false);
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

    private record MissingGovernanceResult(
        int materializedCount,
        List<Long> affectedProjectIds
    ) {
    }

    private record MissingSourceBindingRow(
        Long bindingId,
        Long fileId,
        Long projectId,
        Long mappingId,
        String sourcePathDigest,
        long sizeBytes,
        long sourceMtimeMillis,
        String checksum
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
        int retryCount,
        int autoRetryCount,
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
        Long bindingMappingId,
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
