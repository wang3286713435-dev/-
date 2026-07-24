package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.DynamicNasSourceBindingService;
import com.zhuoyu.delivery.datasteward.asset.application.NasScanCompletedEvent;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanCandidateRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.NasSourceStateRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class StorageHighConfidenceSourceGovernanceApplicationService {

    static final String RULE_VERSION = "M3Y5A2-D1-R1";
    private static final String MODULE_CODE = "data-steward";
    private static final String FULL_SHA256 = "^[0-9a-fA-F]{64}$";
    private static final int AUTO_APPLY_LIMIT = 10;
    private static final int POST_SCAN_HASH_LIMIT = 4;
    private static final int AUTOPILOT_HASH_LIMIT = 2;

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final AuditLogApplicationService auditLogApplicationService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final BimAssetRepository bimAssetRepository;
    private final AssetScanCandidateRepository scanCandidateRepository;
    private final DynamicNasSourceBindingService dynamicNasSourceBindingService;
    private final NasSourceStateRepository nasSourceStateRepository;
    private final boolean autoApplyEnabled;
    private final long listenerHashMaxFileBytes;
    private final long listenerHashBudgetBytes;
    private final long autopilotHashMaxFileBytes;
    private final long autopilotHashBudgetBytes;
    private final StorageHighConfidenceSourceGovernancePolicy policy =
        new StorageHighConfidenceSourceGovernancePolicy();

    public StorageHighConfidenceSourceGovernanceApplicationService(
        NamedParameterJdbcTemplate jdbcTemplate,
        AuditLogApplicationService auditLogApplicationService,
        ObjectMapper objectMapper,
        TransactionTemplate transactionTemplate,
        BimAssetRepository bimAssetRepository,
        AssetScanCandidateRepository scanCandidateRepository,
        DynamicNasSourceBindingService dynamicNasSourceBindingService,
        NasSourceStateRepository nasSourceStateRepository,
        @Value("${delivery.storage.high-confidence-governance.auto-apply-enabled:false}")
        boolean autoApplyEnabled,
        @Value("${delivery.storage.high-confidence-governance.listener-hash-max-file-bytes:134217728}")
        long listenerHashMaxFileBytes,
        @Value("${delivery.storage.high-confidence-governance.listener-hash-budget-bytes:268435456}")
        long listenerHashBudgetBytes,
        @Value("${delivery.storage.high-confidence-governance.autopilot-hash-max-file-bytes:268435456}")
        long autopilotHashMaxFileBytes,
        @Value("${delivery.storage.high-confidence-governance.autopilot-hash-budget-bytes:536870912}")
        long autopilotHashBudgetBytes
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditLogApplicationService = auditLogApplicationService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
        this.bimAssetRepository = bimAssetRepository;
        this.scanCandidateRepository = scanCandidateRepository;
        this.dynamicNasSourceBindingService = dynamicNasSourceBindingService;
        this.nasSourceStateRepository = nasSourceStateRepository;
        this.autoApplyEnabled = autoApplyEnabled;
        this.listenerHashMaxFileBytes = Math.max(0L, listenerHashMaxFileBytes);
        this.listenerHashBudgetBytes = Math.max(0L, listenerHashBudgetBytes);
        this.autopilotHashMaxFileBytes = Math.max(0L, autopilotHashMaxFileBytes);
        this.autopilotHashBudgetBytes = Math.max(0L, autopilotHashBudgetBytes);
    }

    @Transactional
    public EvidenceCaptureResult recordCompletedScanEvidence(NasScanCompletedEvent event) {
        ScanGate scan = scanGate(event);
        if (scan == null) {
            return new EvidenceCaptureResult(0, 0, 0);
        }
        int softRetirementCandidates = materializeSoftRetirementCandidates(scan);
        enrichFullChecksums(
            scan,
            POST_SCAN_HASH_LIMIT,
            listenerHashMaxFileBytes,
            listenerHashBudgetBytes);
        return captureEvidence(scan, softRetirementCandidates);
    }

    private EvidenceCaptureResult captureEvidence(
        ScanGate scan,
        int softRetirementCandidates
    ) {
        List<EvidenceSeed> seeds = evidenceSeeds(scan);
        int captured = 0;
        int highConfidence = 0;
        for (EvidenceSeed seed : seeds) {
            String fullChecksum = normalizeFullSha(seed.fullChecksum());
            if (fullChecksum == null) {
                markAwaitingFullChecksum(seed, scan);
                continue;
            }
            long referenceCount = businessReferenceCount(seed.sourceFileId());
            int activePathCount = activePathCount(seed.sourceFileId());
            String observationHash = sha256(String.join("|",
                String.valueOf(seed.itemId()),
                String.valueOf(scan.scanTaskId()),
                seed.candidateIdentityHash(),
                String.valueOf(seed.observedSizeBytes()),
                String.valueOf(seed.observedMtimeMillis()),
                fullChecksum,
                String.valueOf(referenceCount),
                String.valueOf(activePathCount),
                RULE_VERSION));
            jdbcTemplate.update("""
                INSERT INTO data_file_source_governance_observations (
                    governance_item_id, project_id, mapping_id, scan_task_id,
                    scan_candidate_id, candidate_identity_hash, observed_path_digest,
                    observed_size_bytes, observed_mtime_millis, full_checksum,
                    complete_recursive_scan, successful_scan, lifecycle_active,
                    business_reference_count, active_path_count,
                    source_binding_row_version, evidence_hash, observed_at, created_by
                ) VALUES (
                    :itemId, :projectId, :mappingId, :scanTaskId,
                    :scanCandidateId, :candidateIdentityHash, :observedPathDigest,
                    :sizeBytes, :mtimeMillis, :fullChecksum,
                    1, 1, :lifecycleActive, :referenceCount, :activePathCount,
                    :bindingRowVersion, :evidenceHash, :observedAt, :operatorId
                )
                ON DUPLICATE KEY UPDATE
                    scan_candidate_id = VALUES(scan_candidate_id),
                    candidate_identity_hash = VALUES(candidate_identity_hash),
                    observed_path_digest = VALUES(observed_path_digest),
                    observed_size_bytes = VALUES(observed_size_bytes),
                    observed_mtime_millis = VALUES(observed_mtime_millis),
                    full_checksum = VALUES(full_checksum),
                    complete_recursive_scan = 1,
                    successful_scan = 1,
                    lifecycle_active = VALUES(lifecycle_active),
                    business_reference_count = VALUES(business_reference_count),
                    active_path_count = VALUES(active_path_count),
                    source_binding_row_version = VALUES(source_binding_row_version),
                    evidence_hash = VALUES(evidence_hash),
                    observed_at = VALUES(observed_at),
                    created_by = VALUES(created_by)
                """, new MapSqlParameterSource()
                .addValue("itemId", seed.itemId())
                .addValue("projectId", seed.projectId())
                .addValue("mappingId", seed.mappingId())
                .addValue("scanTaskId", scan.scanTaskId())
                .addValue("scanCandidateId", seed.scanCandidateId())
                .addValue("candidateIdentityHash", seed.candidateIdentityHash())
                .addValue("observedPathDigest", seed.observedPathDigest())
                .addValue("sizeBytes", seed.observedSizeBytes())
                .addValue("mtimeMillis", seed.observedMtimeMillis())
                .addValue("fullChecksum", fullChecksum)
                .addValue("lifecycleActive", policy.lifecycleActive(seed.processStatus()) ? 1 : 0)
                .addValue("referenceCount", referenceCount)
                .addValue("activePathCount", activePathCount)
                .addValue("bindingRowVersion", seed.sourceBindingRowVersion())
                .addValue("evidenceHash", observationHash)
                .addValue("observedAt", Timestamp.from(scan.completedAt()))
                .addValue("operatorId", scan.operatorUserId()));

            int stableCount = stableObservationCount(seed, fullChecksum);
            boolean uniqueRelocation = isUniqueRelocation(seed.evidenceKind())
                && seed.candidateCount() == 1;
            boolean sourceChecksumMatches =
                fullChecksum.equals(normalizeFullSha(seed.sourceBindingChecksum()))
                    && seed.sourceBindingSizeBytes() != null
                    && seed.sourceBindingSizeBytes() == seed.observedSizeBytes();
            boolean oldSourceMissing = safelyMissing(
                seed.sourceLocator(), seed.sourceMappingRoot());
            boolean relocationEvidenceReady = stableCount >= 2
                && sourceChecksumMatches
                && policy.lifecycleActive(seed.processStatus())
                && activePathCount == 1
                && isManualRelocation(seed.evidenceKind())
                && oldSourceMissing;
            boolean softRetirementReady = stableCount >= 2
                && sourceChecksumMatches
                && policy.lifecycleActive(seed.processStatus())
                && activePathCount == 1
                && isSoftRetirement(seed.evidenceKind())
                && referenceCount == 0;
            boolean high = relocationEvidenceReady || softRetirementReady;
            String disposition;
            if (relocationEvidenceReady && uniqueRelocation) {
                disposition = "AUTO_APPLY_ELIGIBLE";
            } else if (relocationEvidenceReady) {
                disposition = "MANUAL_APPLY_ELIGIBLE";
            } else if (stableCount < 2 && uniqueRelocation) {
                disposition = "WAIT_SOURCE_STABILITY";
            } else {
                disposition = "GOVERNANCE_REQUIRED";
            }
            jdbcTemplate.update("""
                UPDATE data_file_source_governance_items
                SET stable_observation_count = :stableCount,
                    latest_scan_task_id = :scanTaskId,
                    latest_scan_candidate_id = :scanCandidateId,
                    last_evidence_at = :observedAt,
                    disposition = :disposition,
                    confidence = :confidence,
                    updated_by = :operatorId,
                    row_version = row_version + 1
                WHERE id = :itemId
                  AND project_id = :projectId
                  AND candidate_identity_hash = :candidateIdentityHash
                  AND deleted = 0
                  AND governance_status IN ('PENDING', 'DEFERRED', 'WAITING_RESCAN')
                """, new MapSqlParameterSource()
                .addValue("stableCount", stableCount)
                .addValue("scanTaskId", scan.scanTaskId())
                .addValue("scanCandidateId", seed.scanCandidateId())
                .addValue("observedAt", Timestamp.from(scan.completedAt()))
                .addValue("disposition", disposition)
                .addValue("confidence", high ? "HIGH" : stableCount > 0 ? "MEDIUM" : "LOW")
                .addValue("operatorId", scan.operatorUserId())
                .addValue("itemId", seed.itemId())
                .addValue("projectId", seed.projectId())
                .addValue("candidateIdentityHash", seed.candidateIdentityHash()));
            captured++;
            if (high) {
                highConfidence++;
            }
        }
        return new EvidenceCaptureResult(captured, highConfidence, softRetirementCandidates);
    }

    @Transactional
    public int enrichPendingChecksumBatch() {
        List<PendingScan> scans = jdbcTemplate.query("""
            SELECT task.id, task.project_id, task.created_by, task.completed_at
            FROM data_file_source_governance_items governance
            JOIN data_asset_scan_tasks task
              ON task.id = governance.latest_scan_task_id
             AND task.deleted = 0
             AND task.status = 'SUCCEEDED'
            WHERE governance.deleted = 0
              AND governance.governance_status IN ('PENDING', 'DEFERRED', 'WAITING_RESCAN')
              AND governance.observed_checksum IS NULL
              AND governance.latest_scan_candidate_id IS NOT NULL
              AND governance.disposition = 'WAIT_FULL_CHECKSUM'
            GROUP BY task.id, task.project_id, task.created_by, task.completed_at
            ORDER BY MIN(CASE
                         WHEN governance.observed_size_bytes <= :maxFileBytes
                         THEN 0 ELSE 1
                     END),
                     task.completed_at, task.id
            LIMIT 1
            """, new MapSqlParameterSource(
            "maxFileBytes", autopilotHashMaxFileBytes), (rs, rowNum) -> new PendingScan(
            rs.getLong("id"),
            rs.getLong("project_id"),
            rs.getObject("created_by", Long.class),
            rs.getTimestamp("completed_at").toInstant()));
        if (scans.isEmpty()) {
            return 0;
        }
        PendingScan scan = scans.getFirst();
        ScanGate gate = scanGate(new NasScanCompletedEvent(
            scan.scanTaskId(), List.of(scan.projectId()), scan.operatorUserId(),
            scan.completedAt(), true, true));
        if (gate == null) {
            return 0;
        }
        int enriched = enrichFullChecksums(
            gate,
            AUTOPILOT_HASH_LIMIT,
            autopilotHashMaxFileBytes,
            autopilotHashBudgetBytes);
        if (enriched > 0) {
            captureEvidence(gate, 0);
        }
        return enriched;
    }

    public int applyCompletedScanHighConfidence(NasScanCompletedEvent event) {
        if (!autoApplyEnabled || event == null || event.scanTaskId() == null
            || event.operatorUserId() == null) {
            return 0;
        }
        List<ItemVersion> items = jdbcTemplate.query("""
            SELECT id, row_version
            FROM data_file_source_governance_items
            WHERE latest_scan_task_id = :scanTaskId
              AND deleted = 0
              AND governance_status = 'PENDING'
              AND confidence = 'HIGH'
              AND disposition = 'AUTO_APPLY_ELIGIBLE'
              AND evidence_kind IN (
                  'UNIQUE_FILE_KEY_RELOCATION_CANDIDATE',
                  'UNIQUE_CHECKSUM_RELOCATION_CANDIDATE',
                  'CHECKSUM_RELOCATION_HASH_PENDING'
              )
            ORDER BY id
            LIMIT :limit
            """, new MapSqlParameterSource()
            .addValue("scanTaskId", event.scanTaskId())
            .addValue("limit", AUTO_APPLY_LIMIT), (rs, rowNum) ->
            new ItemVersion(rs.getLong("id"), rs.getLong("row_version")));
        int applied = 0;
        for (ItemVersion item : items) {
            try {
                transactionTemplate.executeWithoutResult(ignored -> applyRelocation(
                    item.itemId(), item.rowVersion(), null, event.operatorUserId(),
                    "完整巡检后的高置信自动治理", true));
                applied++;
            } catch (BusinessException ignored) {
                // Evidence can legitimately become stale between capture and apply.
            }
        }
        return applied;
    }

    public int applyEligibleAutopilotBatch() {
        if (!autoApplyEnabled) {
            return 0;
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
            return 0;
        }
        Long operatorId = operators.getFirst();
        List<ItemVersion> items = jdbcTemplate.query("""
            SELECT id, row_version
            FROM data_file_source_governance_items
            WHERE deleted = 0
              AND governance_status = 'PENDING'
              AND confidence = 'HIGH'
              AND disposition = 'AUTO_APPLY_ELIGIBLE'
              AND evidence_kind IN (
                  'UNIQUE_FILE_KEY_RELOCATION_CANDIDATE',
                  'UNIQUE_CHECKSUM_RELOCATION_CANDIDATE',
                  'CHECKSUM_RELOCATION_HASH_PENDING'
              )
            ORDER BY last_evidence_at, id
            LIMIT :limit
            """, new MapSqlParameterSource("limit", AUTO_APPLY_LIMIT),
            (rs, rowNum) -> new ItemVersion(
                rs.getLong("id"), rs.getLong("row_version")));
        int applied = 0;
        for (ItemVersion item : items) {
            try {
                transactionTemplate.executeWithoutResult(ignored -> applyRelocation(
                    item.itemId(), item.rowVersion(), null, operatorId,
                    "Autopilot 高置信治理小批应用", true));
                applied++;
            } catch (BusinessException ignored) {
                // Per-item transaction rolls back stale evidence without stopping the batch.
            }
        }
        return applied;
    }

    @Transactional
    public AppliedAction applyRelocation(
        Long itemId,
        long expectedRowVersion,
        String candidateId,
        Long userId,
        String note,
        boolean automatic
    ) {
        GovernanceItem item = requireItem(itemId);
        requireExpectedVersion(item, expectedRowVersion);
        if (automatic && !isUniqueRelocation(item.evidenceKind())) {
            throw conflict("FILE_SOURCE_GOVERNANCE_ACTION_NOT_ALLOWED", "当前治理项不能自动确认改名或移动。");
        }
        if (!automatic && !isManualRelocation(item.evidenceKind())) {
            throw conflict("FILE_SOURCE_GOVERNANCE_ACTION_NOT_ALLOWED", "当前治理项不能确认改名或移动。");
        }
        List<Long> candidateBindingIds = candidateBindingIds(item.candidateBindingIdsJson());
        if (candidateBindingIds.isEmpty()) {
            throw conflict("FILE_SOURCE_GOVERNANCE_CANDIDATE_NOT_FOUND", "候选来源已失效，请重新巡检。");
        }
        if (automatic && candidateBindingIds.size() != 1) {
            throw conflict("FILE_SOURCE_GOVERNANCE_CANDIDATE_NOT_UNIQUE", "候选来源已不唯一，请重新巡检。");
        }
        Long bindingId = selectedCandidateBinding(
            item.projectId(), candidateBindingIds, candidateId);
        SourceBinding source = requireBinding(bindingId);
        List<StableObservation> observations = stableObservations(item.id());
        StableObservation latest = requireEquivalentStableObservations(item, observations);
        String observedMappingRoot = requireMappingRoot(item.projectId(), item.mappingId());
        PathSnapshot current = currentCandidateSnapshot(
            latest.rawPath(), observedMappingRoot, latest.observedSizeBytes(),
            latest.observedMtimeMillis());
        boolean oldSourceMissing = safelyMissing(source.sourceLocator(), source.mappingRoot());
        int paths = activePathCount(source.fileId());
        boolean pathConflict = newPathConflict(
            source.projectId(), source.fileId(), source.id(), item.observedPathDigest());
        StorageHighConfidenceSourceGovernancePolicy.Decision decision = policy.relocation(
            new StorageHighConfidenceSourceGovernancePolicy.RelocationFacts(
                observations.stream().allMatch(StableObservation::completeGate),
                observations.size(),
                normalizeFullSha(latest.fullChecksum()) != null,
                normalizeFullSha(latest.fullChecksum())
                    .equals(normalizeFullSha(source.checksum()))
                    && source.sizeBytes() == latest.observedSizeBytes(),
                Objects.equals(item.projectId(), source.projectId())
                    && observations.stream().allMatch(row ->
                        Objects.equals(item.projectId(), row.projectId())),
                policy.lifecycleActive(source.processStatus()),
                automatic
                    ? candidateBindingIds.size() == 1
                    : candidateBindingIds.contains(bindingId),
                oldSourceMissing,
                current.sizeBytes() == latest.observedSizeBytes()
                    && current.mtimeMillis() == latest.observedMtimeMillis()
                    && item.observedPathDigest().equals(sha256(current.path().toString())),
                paths,
                pathConflict));
        if (!decision.allowed()) {
            throw conflict("FILE_SOURCE_GOVERNANCE_EVIDENCE_STALE",
                "高置信证据已失效：" + decision.reason());
        }

        String before = json(snapshot(
            "fileIdentity", opaqueFileId(source),
            "assetIdentity", opaqueAssetId(source),
            "bindingIdentity", opaqueCandidateId(source.projectId(), source.id()),
            "sourcePathDigest", source.sourcePathDigest(),
            "sourceState", source.sourceState(),
            "bindingRowVersion", source.rowVersion(),
            "evidenceHash", item.evidenceHash(),
            "ruleVersion", item.ruleVersion()));
        String rollback = before;
        String after = json(snapshot(
            "fileIdentity", opaqueFileId(source),
            "assetIdentity", opaqueAssetId(source),
            "bindingIdentity", opaqueCandidateId(source.projectId(), source.id()),
            "sourcePathDigest", item.observedPathDigest(),
            "sourceState", "SOURCE_ACTIVE",
            "checksum", normalizeFullSha(latest.fullChecksum()),
            "ruleVersion", item.ruleVersion()));
        Long executionId = insertExecution(
            item, "CONFIRM_RELOCATION", expectedRowVersion, before, rollback, userId);
        int bindingUpdated = jdbcTemplate.update("""
            UPDATE data_file_source_bindings
            SET mapping_id = :mappingId,
                source_locator = :sourceLocator,
                source_path_digest = :pathDigest,
                source_file_key_digest = :fileKeyDigest,
                size_bytes = :sizeBytes,
                source_mtime_millis = :mtimeMillis,
                quick_fingerprint = :quickFingerprint,
                checksum = :checksum,
                source_state = 'SOURCE_ACTIVE',
                content_state = CASE
                    WHEN LOWER(COALESCE(objectified_checksum, '')) = LOWER(:checksum)
                         AND objectified_size_bytes = :sizeBytes
                    THEN 'IN_SYNC'
                    ELSE 'NEW_CONTENT_READY'
                END,
                stable_observation_count = GREATEST(stable_observation_count, 2),
                last_seen_at = :observedAt,
                missing_count = 0,
                row_version = row_version + 1,
                updated_by = :userId
            WHERE id = :bindingId
              AND file_id = :fileId
              AND project_id = :projectId
              AND row_version = :bindingRowVersion
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("mappingId", item.mappingId())
            .addValue("sourceLocator", current.path().toString())
            .addValue("pathDigest", item.observedPathDigest())
            .addValue("fileKeyDigest", current.fileKeyDigest())
            .addValue("sizeBytes", latest.observedSizeBytes())
            .addValue("mtimeMillis", latest.observedMtimeMillis())
            .addValue("quickFingerprint", item.observedQuickFingerprint())
            .addValue("checksum", normalizeFullSha(latest.fullChecksum()))
            .addValue("observedAt", Timestamp.from(latest.observedAt()))
            .addValue("userId", userId)
            .addValue("bindingId", source.id())
            .addValue("fileId", source.fileId())
            .addValue("projectId", source.projectId())
            .addValue("bindingRowVersion", source.rowVersion()));
        if (bindingUpdated != 1) {
            throw conflict("FILE_SOURCE_GOVERNANCE_BINDING_VERSION_CONFLICT",
                "来源绑定已更新，请刷新后重试。");
        }
        int fileUpdated = jdbcTemplate.update("""
            UPDATE data_file_resources
            SET size_bytes = :sizeBytes,
                checksum = :checksum,
                storage_provider = 'NAS',
                storage_uri = :storageUri,
                storage_key = :storageKey,
                source_path_digest = :pathDigest,
                source_state = 'SOURCE_ACTIVE',
                source_missing_count = 0,
                source_state_updated_at = CURRENT_TIMESTAMP,
                last_verified_at = :observedAt,
                updated_by = :userId
            WHERE id = :fileId
              AND project_id = :projectId
              AND deleted = 0
              AND source_path_digest = :oldPathDigest
            """, new MapSqlParameterSource()
            .addValue("sizeBytes", latest.observedSizeBytes())
            .addValue("checksum", normalizeFullSha(latest.fullChecksum()))
            .addValue("storageUri", "nas-source://" + item.observedPathDigest())
            .addValue("storageKey", item.observedPathDigest())
            .addValue("pathDigest", item.observedPathDigest())
            .addValue("oldPathDigest", source.sourcePathDigest())
            .addValue("observedAt", Timestamp.from(latest.observedAt()))
            .addValue("userId", userId)
            .addValue("fileId", source.fileId())
            .addValue("projectId", source.projectId()));
        if (fileUpdated != 1) {
            throw conflict("FILE_SOURCE_GOVERNANCE_FILE_VERSION_CONFLICT",
                "业务文件台账已更新，请刷新后重试。");
        }
        finishItem(
            item, expectedRowVersion, automatic ? "AUTO_RESOLVED" : "RESOLVED",
            automatic ? "AUTO_APPLIED" : "RESOLVED",
            "CONFIRM_RELOCATION", userId, note, before, rollback);
        finishExecution(executionId, after, rollback);
        auditLogApplicationService.record(
            item.projectId(), MODULE_CODE,
            automatic
                ? "storage.file-source-governance.relocation.auto-apply"
                : "storage.file-source-governance.relocation.confirm",
            "FILE_SOURCE_GOVERNANCE_ITEM", opaqueItemId(item), userId,
            Map.of(
                "groupId", item.aggregationKey(),
                "evidenceHash", item.evidenceHash(),
                "ruleVersion", item.ruleVersion(),
                "automatic", automatic));
        return new AppliedAction(item.id(), item.projectId(), "CONFIRM_RELOCATION", executionId);
    }

    @Transactional
    public AppliedAction applyIndependentCopy(
        Long itemId,
        long expectedRowVersion,
        String candidateId,
        Long userId,
        String note
    ) {
        GovernanceItem item = requireItem(itemId);
        requireExpectedVersion(item, expectedRowVersion);
        if (!isManualRelocation(item.evidenceKind())
            || !Set.of("AUTO_APPLY_ELIGIBLE", "MANUAL_APPLY_ELIGIBLE")
                .contains(item.disposition())
            || !"HIGH".equals(item.confidence())) {
            throw conflict("FILE_SOURCE_GOVERNANCE_ACTION_NOT_ALLOWED",
                "当前证据不能建立独立业务副本。");
        }
        List<Long> candidateBindingIds = candidateBindingIds(
            item.candidateBindingIdsJson());
        if (candidateBindingIds.isEmpty()) {
            throw conflict("FILE_SOURCE_GOVERNANCE_CANDIDATE_NOT_FOUND",
                "独立副本决定缺少可核对的业务候选。");
        }
        if (candidateId != null) {
            selectedCandidateBinding(
                item.projectId(), candidateBindingIds, candidateId);
        }

        List<StableObservation> observations = stableObservations(item.id());
        StableObservation latest = requireEquivalentStableObservations(item, observations);
        String fullChecksum = normalizeFullSha(latest.fullChecksum());
        String observedMappingRoot = requireMappingRoot(
            item.projectId(), item.mappingId());
        PathSnapshot current = currentCandidateSnapshot(
            latest.rawPath(), observedMappingRoot, latest.observedSizeBytes(),
            latest.observedMtimeMillis());
        if (fullChecksum == null
            || !item.observedPathDigest().equals(sha256(current.path().toString()))
            || newPathConflict(item.projectId(), -1L, -1L, item.observedPathDigest())) {
            throw conflict("FILE_SOURCE_GOVERNANCE_EVIDENCE_STALE",
                "当前文件证据已变化或路径已被其他业务台账占用。");
        }

        List<String> candidateIdentities = new ArrayList<>();
        for (Long bindingId : candidateBindingIds) {
            SourceBinding candidate = requireBinding(bindingId);
            boolean candidateSafe = Objects.equals(item.projectId(), candidate.projectId())
                && candidate.sizeBytes() == latest.observedSizeBytes()
                && fullChecksum.equals(normalizeFullSha(candidate.checksum()))
                && policy.lifecycleActive(candidate.processStatus())
                && safelyMissing(candidate.sourceLocator(), candidate.mappingRoot())
                && activePathCount(candidate.fileId()) == 1;
            if (!candidateSafe) {
                throw conflict("FILE_SOURCE_GOVERNANCE_EVIDENCE_STALE",
                    "候选业务身份或来源状态已变化，请重新巡检。");
            }
            candidateIdentities.add(
                opaqueCandidateId(candidate.projectId(), candidate.id()));
        }

        String before = json(snapshot(
            "candidateIdentities", List.copyOf(candidateIdentities),
            "sourcePathDigest", item.observedPathDigest(),
            "checksum", fullChecksum,
            "evidenceHash", item.evidenceHash(),
            "ruleVersion", item.ruleVersion()));
        String rollback = before;
        Long executionId = insertExecution(
            item, "MARK_INDEPENDENT_COPY", expectedRowVersion, before, rollback, userId);

        String opaqueStorageUri = "nas-source://" + item.observedPathDigest();
        Long fileId = bimAssetRepository.insertIndependentFileAssetIfAbsent(
            item.projectId(),
            latest.fileName(),
            latest.fileKind(),
            latest.observedSizeBytes(),
            opaqueStorageUri,
            "NAS",
            item.observedPathDigest(),
            item.observedPathDigest(),
            latest.discipline(),
            latest.versionNo(),
            "NAS_SCAN_INDEPENDENT_COPY",
            "HIGH",
            userId
        ).orElseThrow(() -> conflict(
            "FILE_SOURCE_GOVERNANCE_PATH_CONFLICT",
            "当前来源路径已建立业务台账，请刷新后重试。"));
        FileAssetResponse file = bimAssetRepository.getFileByIdPlain(fileId)
            .orElseThrow(() -> conflict(
                "FILE_SOURCE_GOVERNANCE_FILE_CREATE_FAILED",
                "独立业务台账创建后无法读取。"));
        if (newPathConflict(item.projectId(), fileId, -1L, item.observedPathDigest())) {
            throw conflict("FILE_SOURCE_GOVERNANCE_PATH_CONFLICT",
                "当前来源路径被其他业务台账并发占用。");
        }

        DynamicNasSourceBindingService.Observation bound =
            dynamicNasSourceBindingService.bindNew(
                fileId,
                file.assetUuid(),
                new PathMappingResponse(
                    item.mappingId(), item.projectId(), null, null,
                    "NAS", observedMappingRoot, "PREFIX", true,
                    0, null, null),
                current.path(),
                latest.observedSizeBytes(),
                latest.observedMtimeMillis(),
                new DynamicNasSourceBindingService.Observation(
                    "INDEPENDENT_COPY_APPROVED",
                    null,
                    null,
                    item.observedPathDigest(),
                    current.fileKeyDigest(),
                    item.observedQuickFingerprint(),
                    fullChecksum,
                    2,
                    "NEW_CONTENT_READY"),
                userId);
        int sourceEvidenceRecorded =
            nasSourceStateRepository.recordObjectificationScanObservation(
                latest.scanTaskId(),
                fileId,
                item.projectId(),
                latest.observedSizeBytes(),
                latest.observedMtimeMillis(),
                true,
                true);
        if (sourceEvidenceRecorded != 1
            || nasSourceStateRepository.confirmObjectificationScanEvidence(
                latest.scanTaskId()) < 1) {
            throw conflict("FILE_SOURCE_GOVERNANCE_QUEUE_EVIDENCE_FAILED",
                "独立业务台账未能接入现有对象化证据队列。");
        }
        scanCandidateRepository.updateReview(
            latest.scanCandidateId(),
            item.projectId(),
            null,
            latest.fileKind(),
            latest.discipline(),
            latest.versionNo(),
            "项目管理员确认该来源是独立业务副本",
            "AUTO_INGESTED",
            userId,
            fileId);

        String after = json(snapshot(
            "fileIdentity", opaqueFileId(item.projectId(), fileId),
            "assetIdentity", opaqueAssetId(item.projectId(), file.assetUuid()),
            "sourcePathDigest", item.observedPathDigest(),
            "sourceState", "SOURCE_ACTIVE",
            "checksum", fullChecksum,
            "bindingOutcome", bound.outcome(),
            "ruleVersion", item.ruleVersion()));
        finishItem(
            item, expectedRowVersion, "RESOLVED", "INDEPENDENT_COPY_ESTABLISHED",
            "MARK_INDEPENDENT_COPY", userId, note, after, rollback);
        finishExecution(executionId, after, rollback);
        auditLogApplicationService.record(
            item.projectId(), MODULE_CODE,
            "storage.file-source-governance.independent-copy.confirm",
            "FILE_SOURCE_GOVERNANCE_ITEM", opaqueItemId(item), userId,
            Map.of(
                "groupId", item.aggregationKey(),
                "evidenceHash", item.evidenceHash(),
                "newFileIdentity", opaqueFileId(item.projectId(), fileId),
                "ruleVersion", item.ruleVersion()));
        return new AppliedAction(
            item.id(), item.projectId(), "MARK_INDEPENDENT_COPY", executionId);
    }

    @Transactional
    public AppliedAction applySoftRetirement(
        Long itemId,
        long expectedRowVersion,
        String candidateId,
        Long userId,
        String note
    ) {
        GovernanceItem item = requireItem(itemId);
        requireExpectedVersion(item, expectedRowVersion);
        if (!isSoftRetirement(item.evidenceKind())
            || item.bindingId() == null
            || !"HIGH".equals(item.confidence())
            || item.stableObservationCount() < 2) {
            throw conflict("FILE_SOURCE_GOVERNANCE_ACTION_NOT_ALLOWED",
                "当前治理项不能确认软退役。");
        }
        List<Long> candidates = candidateBindingIds(item.candidateBindingIdsJson());
        if (candidates.size() != 1) {
            throw conflict("FILE_SOURCE_GOVERNANCE_CANDIDATE_NOT_UNIQUE",
                "规范记录候选已不唯一，请重新巡检。");
        }
        Long targetBindingId = candidates.getFirst();
        requireOpaqueCandidate(item.projectId(), targetBindingId, candidateId);
        SourceBinding source = requireBinding(item.bindingId());
        SourceBinding target = requireBinding(targetBindingId);
        List<StableObservation> observations = stableObservations(item.id());
        StableObservation latest = requireEquivalentStableObservations(item, observations);
        PathSnapshot targetSnapshot = currentCandidateSnapshot(
            latest.rawPath(), target.mappingRoot(), latest.observedSizeBytes(),
            latest.observedMtimeMillis());
        long references = businessReferenceCount(source.fileId());
        int matchingPaths = visibleMatchingPathCount(
            item.projectId(), latest.fullChecksum(), latest.observedSizeBytes());
        StorageHighConfidenceSourceGovernancePolicy.Decision decision = policy.softRetirement(
            new StorageHighConfidenceSourceGovernancePolicy.SoftRetirementFacts(
                observations.stream().allMatch(StableObservation::completeGate),
                observations.size(),
                normalizeFullSha(latest.fullChecksum()) != null,
                normalizeFullSha(latest.fullChecksum()).equals(normalizeFullSha(source.checksum()))
                    && normalizeFullSha(latest.fullChecksum()).equals(normalizeFullSha(target.checksum()))
                    && source.sizeBytes() == target.sizeBytes()
                    && source.sizeBytes() == latest.observedSizeBytes(),
                Objects.equals(item.projectId(), source.projectId())
                    && Objects.equals(item.projectId(), target.projectId()),
                "SOURCE_MISSING_CONFIRMED".equals(source.sourceState())
                    && safelyMissing(source.sourceLocator(), source.mappingRoot()),
                references,
                matchingPaths,
                "SOURCE_ACTIVE".equals(target.sourceState())
                    && policy.lifecycleActive(target.processStatus()),
                targetSnapshot.sizeBytes() == latest.observedSizeBytes()
                    && targetSnapshot.mtimeMillis() == latest.observedMtimeMillis()
                    && item.observedPathDigest().equals(sha256(targetSnapshot.path().toString()))));
        if (!decision.allowed()) {
            throw conflict("FILE_SOURCE_GOVERNANCE_EVIDENCE_STALE",
                "软退役证据已失效：" + decision.reason());
        }

        String before = json(snapshot(
            "sourceFileIdentity", opaqueFileId(source),
            "sourceAssetIdentity", opaqueAssetId(source),
            "sourceBindingIdentity", opaqueCandidateId(source.projectId(), source.id()),
            "sourceState", source.sourceState(),
            "sourceDeleted", false,
            "sourceBindingRowVersion", source.rowVersion(),
            "targetFileIdentity", opaqueFileId(target),
            "targetAssetIdentity", opaqueAssetId(target),
            "targetBindingIdentity", opaqueCandidateId(target.projectId(), target.id()),
            "evidenceHash", item.evidenceHash(),
            "ruleVersion", item.ruleVersion()));
        String rollback = before;
        String after = json(snapshot(
            "sourceFileIdentity", opaqueFileId(source),
            "sourceAssetIdentity", opaqueAssetId(source),
            "sourceBindingIdentity", opaqueCandidateId(source.projectId(), source.id()),
            "sourceState", "SOURCE_RETIRED",
            "sourceDeleted", true,
            "targetFileIdentity", opaqueFileId(target),
            "targetAssetIdentity", opaqueAssetId(target),
            "targetBindingIdentity", opaqueCandidateId(target.projectId(), target.id()),
            "ruleVersion", item.ruleVersion()));
        Long executionId = insertExecution(
            item, "CONFIRM_SOFT_RETIREMENT", expectedRowVersion, before, rollback, userId);
        int bindingUpdated = jdbcTemplate.update("""
            UPDATE data_file_source_bindings
            SET source_state = 'SOURCE_RETIRED',
                content_state = 'SOURCE_BLOCKED',
                row_version = row_version + 1,
                updated_by = :userId
            WHERE id = :bindingId
              AND file_id = :fileId
              AND project_id = :projectId
              AND row_version = :rowVersion
              AND source_state = 'SOURCE_MISSING_CONFIRMED'
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("bindingId", source.id())
            .addValue("fileId", source.fileId())
            .addValue("projectId", source.projectId())
            .addValue("rowVersion", source.rowVersion()));
        if (bindingUpdated != 1) {
            throw conflict("FILE_SOURCE_GOVERNANCE_BINDING_VERSION_CONFLICT",
                "来源绑定已更新，请刷新后重试。");
        }
        int fileUpdated = jdbcTemplate.update("""
            UPDATE data_file_resources
            SET source_state = 'SOURCE_RETIRED',
                source_state_updated_at = CURRENT_TIMESTAMP,
                deleted = 1,
                delete_token = id,
                updated_by = :userId
            WHERE id = :fileId
              AND project_id = :projectId
              AND deleted = 0
              AND source_state = 'SOURCE_MISSING_CONFIRMED'
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("fileId", source.fileId())
            .addValue("projectId", source.projectId()));
        if (fileUpdated != 1) {
            throw conflict("FILE_SOURCE_GOVERNANCE_FILE_VERSION_CONFLICT",
                "历史台账已更新，请刷新后重试。");
        }
        finishItem(
            item, expectedRowVersion, "RESOLVED", "RESOLVED",
            "CONFIRM_SOFT_RETIREMENT", userId, note, before, rollback);
        finishExecution(executionId, after, rollback);
        auditLogApplicationService.record(
            item.projectId(), MODULE_CODE,
            "storage.file-source-governance.soft-retirement.confirm",
            "FILE_SOURCE_GOVERNANCE_ITEM", opaqueItemId(item), userId,
            Map.of(
                "groupId", item.aggregationKey(),
                "evidenceHash", item.evidenceHash(),
                "ruleVersion", item.ruleVersion()));
        return new AppliedAction(
            item.id(), item.projectId(), "CONFIRM_SOFT_RETIREMENT", executionId);
    }

    String opaqueCandidateId(Long projectId, Long bindingId) {
        return sha256("M3Y5A2-D1:CANDIDATE:" + projectId + ":" + bindingId);
    }

    List<Long> parseCandidateBindingIds(String json) {
        return candidateBindingIds(json);
    }

    private ScanGate scanGate(NasScanCompletedEvent event) {
        if (event == null || event.scanTaskId() == null || !event.successful()
            || !event.completeMappingScan() || event.projectIds() == null
            || event.projectIds().size() != 1) {
            return null;
        }
        Long projectId = event.projectIds().getFirst();
        List<ScanGate> rows = jdbcTemplate.query("""
            SELECT id, project_id, status, `recursive`, cancel_requested,
                   failed_count, skipped_directories, completed_at, created_by,
                   COALESCE(
                       JSON_UNQUOTE(JSON_EXTRACT(scan_report_json, '$.sourceStateGateApplied')),
                       'false'
                   ) AS source_state_gate_applied
            FROM data_asset_scan_tasks
            WHERE id = :scanTaskId
              AND project_id = :projectId
              AND deleted = 0
              AND status = 'SUCCEEDED'
              AND `recursive` = 1
              AND cancel_requested = 0
              AND failed_count = 0
              AND skipped_directories = 0
              AND completed_at IS NOT NULL
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("scanTaskId", event.scanTaskId())
            .addValue("projectId", projectId), (rs, rowNum) -> new ScanGate(
            rs.getLong("id"),
            rs.getLong("project_id"),
            event.operatorUserId() == null
                ? rs.getObject("created_by", Long.class) : event.operatorUserId(),
            event.completedAt() == null
                ? rs.getTimestamp("completed_at").toInstant() : event.completedAt(),
            "true".equalsIgnoreCase(rs.getString("source_state_gate_applied"))));
        return rows.isEmpty() || !rows.getFirst().sourceStateGateApplied()
            ? null : rows.getFirst();
    }

    private int materializeSoftRetirementCandidates(ScanGate scan) {
        List<SoftRetirementSeed> rows = jdbcTemplate.query("""
            SELECT item.source_file_id, item.candidate_file_id,
                   source_binding.id AS source_binding_id,
                   candidate_binding.id AS candidate_binding_id,
                   candidate_binding.mapping_id,
                   candidate_binding.source_path_digest,
                   candidate_binding.size_bytes,
                   candidate_binding.source_mtime_millis,
                   candidate_binding.quick_fingerprint,
                   LOWER(candidate_binding.checksum) AS checksum
            FROM data_storage_reconciliation_items item
            JOIN data_storage_reconciliation_batches batch
              ON batch.id = item.batch_id
             AND batch.deleted = 0
             AND batch.status <> 'CANCELED'
            JOIN data_file_resources source_file
              ON source_file.id = item.source_file_id
             AND source_file.project_id = item.project_id
             AND source_file.deleted = 0
             AND source_file.source_state = 'SOURCE_MISSING_CONFIRMED'
            JOIN data_file_resources candidate_file
              ON candidate_file.id = item.candidate_file_id
             AND candidate_file.project_id = item.project_id
             AND candidate_file.deleted = 0
             AND candidate_file.source_state = 'SOURCE_ACTIVE'
            JOIN data_file_source_bindings source_binding
              ON source_binding.file_id = source_file.id
             AND source_binding.project_id = item.project_id
             AND source_binding.deleted = 0
            JOIN data_file_source_bindings candidate_binding
              ON candidate_binding.file_id = candidate_file.id
             AND candidate_binding.project_id = item.project_id
             AND candidate_binding.deleted = 0
             AND candidate_binding.source_state = 'SOURCE_ACTIVE'
            JOIN data_asset_scan_candidates scan_candidate
              ON scan_candidate.scan_task_id = :scanTaskId
             AND scan_candidate.matched_project_id = item.project_id
             AND SHA2(scan_candidate.raw_path, 256) = candidate_binding.source_path_digest
             AND scan_candidate.deleted = 0
            WHERE item.project_id = :projectId
              AND item.deleted = 0
              AND item.match_status = 'UNIQUE'
              AND item.candidate_count = 1
              AND item.review_status = 'APPROVED'
              AND item.ownership_reference_count = 0
              AND item.delivery_reference_count = 0
              AND item.model_reference_count = 0
              AND item.active_object_version_count = 0
              AND source_binding.checksum REGEXP '^[0-9a-fA-F]{64}$'
              AND candidate_binding.checksum REGEXP '^[0-9a-fA-F]{64}$'
              AND LOWER(source_binding.checksum) = LOWER(candidate_binding.checksum)
              AND source_binding.size_bytes = candidate_binding.size_bytes
            ORDER BY item.id
            LIMIT 100
            """, new MapSqlParameterSource()
            .addValue("scanTaskId", scan.scanTaskId())
            .addValue("projectId", scan.projectId()), (rs, rowNum) ->
            new SoftRetirementSeed(
                rs.getLong("source_file_id"),
                rs.getLong("candidate_file_id"),
                rs.getLong("source_binding_id"),
                rs.getLong("candidate_binding_id"),
                rs.getObject("mapping_id", Long.class),
                rs.getString("source_path_digest"),
                rs.getLong("size_bytes"),
                rs.getLong("source_mtime_millis"),
                rs.getString("quick_fingerprint"),
                rs.getString("checksum")));
        int created = 0;
        for (SoftRetirementSeed row : rows) {
            if (businessReferenceCount(row.sourceFileId()) != 0
                || visibleMatchingPathCount(
                    scan.projectId(), row.checksum(), row.sizeBytes()) != 1) {
                continue;
            }
            String candidatesJson = json(List.of(row.candidateBindingId()));
            String candidateIdentity = sha256(String.join("|",
                String.valueOf(scan.projectId()),
                String.valueOf(row.mappingId()),
                row.observedPathDigest(),
                candidatesJson));
            String aggregationKey = sha256(String.join("|",
                String.valueOf(scan.projectId()),
                "SOFT_RETIREMENT_CANDIDATE",
                candidateIdentity,
                RULE_VERSION));
            String evidenceHash = sha256(String.join("|",
                String.valueOf(scan.projectId()),
                String.valueOf(row.sourceBindingId()),
                String.valueOf(row.candidateBindingId()),
                row.checksum(),
                String.valueOf(row.sizeBytes()),
                RULE_VERSION));
            created += jdbcTemplate.update("""
                INSERT INTO data_file_source_governance_items (
                    project_id, mapping_id, binding_id, observed_path_digest,
                    candidate_identity_hash, evidence_kind, candidate_binding_ids_json,
                    observed_size_bytes, observed_mtime_millis,
                    observed_quick_fingerprint, observed_checksum,
                    governance_status, evidence_hash, rule_version, aggregation_key,
                    disposition, confidence, last_evidence_at, created_by, updated_by
                ) VALUES (
                    :projectId, :mappingId, :bindingId, :observedPathDigest,
                    :candidateIdentityHash, 'SOFT_RETIREMENT_CANDIDATE',
                    CAST(:candidateIds AS JSON), :sizeBytes, :mtimeMillis,
                    :quickFingerprint, :checksum,
                    'PENDING', :evidenceHash, :ruleVersion, :aggregationKey,
                    'GOVERNANCE_REQUIRED', 'UNVERIFIED', :observedAt,
                    :operatorId, :operatorId
                )
                ON DUPLICATE KEY UPDATE
                    candidate_identity_hash = VALUES(candidate_identity_hash),
                    candidate_binding_ids_json = VALUES(candidate_binding_ids_json),
                    observed_size_bytes = VALUES(observed_size_bytes),
                    observed_mtime_millis = VALUES(observed_mtime_millis),
                    observed_quick_fingerprint = VALUES(observed_quick_fingerprint),
                    observed_checksum = VALUES(observed_checksum),
                    aggregation_key = VALUES(aggregation_key),
                    last_evidence_at = VALUES(last_evidence_at),
                    updated_by = VALUES(updated_by)
                """, new MapSqlParameterSource()
                .addValue("projectId", scan.projectId())
                .addValue("mappingId", row.mappingId())
                .addValue("bindingId", row.sourceBindingId())
                .addValue("observedPathDigest", row.observedPathDigest())
                .addValue("candidateIdentityHash", candidateIdentity)
                .addValue("candidateIds", candidatesJson)
                .addValue("sizeBytes", row.sizeBytes())
                .addValue("mtimeMillis", row.mtimeMillis())
                .addValue("quickFingerprint", row.quickFingerprint())
                .addValue("checksum", row.checksum())
                .addValue("evidenceHash", evidenceHash)
                .addValue("ruleVersion", RULE_VERSION)
                .addValue("aggregationKey", aggregationKey)
                .addValue("observedAt", Timestamp.from(scan.completedAt()))
                .addValue("operatorId", scan.operatorUserId()));
        }
        return created;
    }

    private int enrichFullChecksums(
        ScanGate scan,
        int limit,
        long maxFileBytes,
        long totalBudgetBytes
    ) {
        List<HashSeed> rows = jdbcTemplate.query("""
            SELECT governance.id, governance.project_id, governance.mapping_id,
                   governance.observed_path_digest, governance.observed_size_bytes,
                   governance.observed_mtime_millis, governance.evidence_kind,
                   governance.candidate_binding_ids_json, governance.row_version,
                   mapping.nas_path AS mapping_root,
                   candidate.raw_path
            FROM data_file_source_governance_items governance
            JOIN data_asset_project_path_mappings mapping
              ON mapping.id = governance.mapping_id
             AND mapping.project_id = governance.project_id
             AND mapping.deleted = 0
             AND mapping.enabled = 1
            JOIN data_asset_scan_candidates candidate
              ON candidate.scan_task_id = :scanTaskId
             AND candidate.matched_project_id = governance.project_id
             AND SHA2(candidate.raw_path, 256) = governance.observed_path_digest
             AND candidate.deleted = 0
            WHERE governance.project_id = :projectId
              AND governance.deleted = 0
              AND governance.governance_status IN ('PENDING', 'DEFERRED', 'WAITING_RESCAN')
              AND governance.observed_checksum IS NULL
              AND governance.disposition <> 'HASH_SOURCE_INVALID'
            ORDER BY CASE
                         WHEN governance.observed_size_bytes <= :maxFileBytes
                         THEN 0 ELSE 1
                     END,
                     governance.id
            LIMIT :limit
            """, new MapSqlParameterSource()
            .addValue("scanTaskId", scan.scanTaskId())
            .addValue("projectId", scan.projectId())
            .addValue("maxFileBytes", maxFileBytes)
            .addValue("limit", Math.max(1, Math.min(limit, POST_SCAN_HASH_LIMIT))),
            (rs, rowNum) -> new HashSeed(
                rs.getLong("id"),
                rs.getLong("project_id"),
                rs.getObject("mapping_id", Long.class),
                rs.getString("observed_path_digest"),
                rs.getLong("observed_size_bytes"),
                rs.getLong("observed_mtime_millis"),
                rs.getString("evidence_kind"),
                rs.getString("candidate_binding_ids_json"),
                rs.getLong("row_version"),
                rs.getString("mapping_root"),
                rs.getString("raw_path")));
        int enriched = 0;
        HashBudget budget = new HashBudget(maxFileBytes, totalBudgetBytes);
        for (HashSeed row : rows) {
            if (!budget.reserve(row.sizeBytes())) {
                deferFullChecksum(row, scan, "WAIT_FULL_CHECKSUM");
                continue;
            }
            String checksum;
            try {
                PathSnapshot before = currentCandidateSnapshot(
                    row.rawPath(), row.mappingRoot(), row.sizeBytes(), row.mtimeMillis());
                checksum = sha256FileNoFollow(before.path(), before.sizeBytes());
                PathSnapshot after = currentCandidateSnapshot(
                    row.rawPath(), row.mappingRoot(), row.sizeBytes(), row.mtimeMillis());
                if (before.sizeBytes() != after.sizeBytes()
                    || before.mtimeMillis() != after.mtimeMillis()
                    || !Objects.equals(before.fileKeyDigest(), after.fileKeyDigest())) {
                    deferFullChecksum(row, scan, "WAIT_SOURCE_STABILITY");
                    continue;
                }
            } catch (BusinessException exception) {
                deferFullChecksum(row, scan, "HASH_SOURCE_INVALID");
                continue;
            }
            List<Long> originalCandidates = candidateBindingIds(row.candidateBindingIdsJson());
            List<Long> checksumMatches = checksumMatchingCandidates(
                row.projectId(), originalCandidates, row.sizeBytes(), checksum);
            List<Long> effectiveCandidates = isManualRelocation(row.evidenceKind())
                ? checksumMatches
                : originalCandidates;
            String candidatesJson = json(effectiveCandidates);
            String candidateIdentity = sha256(String.join("|",
                String.valueOf(row.projectId()),
                String.valueOf(row.mappingId()),
                row.observedPathDigest(),
                candidatesJson));
            String aggregationKey = sha256(String.join("|",
                String.valueOf(row.projectId()),
                row.evidenceKind(),
                candidateIdentity,
                RULE_VERSION));
            int updated = jdbcTemplate.update("""
                UPDATE data_file_source_governance_items
                SET observed_checksum = :checksum,
                    candidate_binding_ids_json = CAST(:candidateIds AS JSON),
                    candidate_identity_hash = :candidateIdentityHash,
                    aggregation_key = :aggregationKey,
                    last_evidence_at = :observedAt,
                    updated_by = :operatorId,
                    row_version = row_version + 1
                WHERE id = :itemId
                  AND project_id = :projectId
                  AND row_version = :rowVersion
                  AND observed_checksum IS NULL
                  AND observed_size_bytes = :sizeBytes
                  AND observed_mtime_millis = :mtimeMillis
                  AND observed_path_digest = :pathDigest
                  AND deleted = 0
                """, new MapSqlParameterSource()
                .addValue("checksum", checksum)
                .addValue("candidateIds", candidatesJson)
                .addValue("candidateIdentityHash", candidateIdentity)
                .addValue("aggregationKey", aggregationKey)
                .addValue("observedAt", Timestamp.from(scan.completedAt()))
                .addValue("operatorId", scan.operatorUserId())
                .addValue("itemId", row.itemId())
                .addValue("projectId", row.projectId())
                .addValue("rowVersion", row.rowVersion())
                .addValue("sizeBytes", row.sizeBytes())
                .addValue("mtimeMillis", row.mtimeMillis())
                .addValue("pathDigest", row.observedPathDigest()));
            enriched += updated;
        }
        return enriched;
    }

    private void deferFullChecksum(
        HashSeed row,
        ScanGate scan,
        String disposition
    ) {
        jdbcTemplate.update("""
            UPDATE data_file_source_governance_items
            SET latest_scan_task_id = :scanTaskId,
                last_evidence_at = :observedAt,
                disposition = :disposition,
                confidence = 'UNVERIFIED',
                updated_by = :operatorId,
                row_version = row_version + 1
            WHERE id = :itemId
              AND project_id = :projectId
              AND row_version = :rowVersion
              AND observed_checksum IS NULL
              AND deleted = 0
              AND governance_status IN ('PENDING', 'DEFERRED', 'WAITING_RESCAN')
            """, new MapSqlParameterSource()
            .addValue("scanTaskId", scan.scanTaskId())
            .addValue("observedAt", Timestamp.from(scan.completedAt()))
            .addValue("disposition", disposition)
            .addValue("operatorId", scan.operatorUserId())
            .addValue("itemId", row.itemId())
            .addValue("projectId", row.projectId())
            .addValue("rowVersion", row.rowVersion()));
    }

    private List<Long> checksumMatchingCandidates(
        Long projectId,
        List<Long> candidateBindingIds,
        long sizeBytes,
        String checksum
    ) {
        if (candidateBindingIds.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query("""
            SELECT id
            FROM data_file_source_bindings
            WHERE project_id = :projectId
              AND id IN (:bindingIds)
              AND deleted = 0
              AND size_bytes = :sizeBytes
              AND checksum REGEXP '^[0-9a-fA-F]{64}$'
              AND LOWER(checksum) = :checksum
            ORDER BY id
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("bindingIds", candidateBindingIds)
            .addValue("sizeBytes", sizeBytes)
            .addValue("checksum", checksum), (rs, rowNum) -> rs.getLong("id"));
    }

    private void markAwaitingFullChecksum(EvidenceSeed seed, ScanGate scan) {
        jdbcTemplate.update("""
            UPDATE data_file_source_governance_items
            SET latest_scan_task_id = :scanTaskId,
                latest_scan_candidate_id = :scanCandidateId,
                last_evidence_at = :observedAt,
                disposition = CASE
                    WHEN disposition IN ('HASH_SOURCE_INVALID', 'WAIT_SOURCE_STABILITY')
                    THEN disposition
                    ELSE 'WAIT_FULL_CHECKSUM'
                END,
                confidence = 'UNVERIFIED',
                updated_by = :operatorId,
                row_version = row_version + 1
            WHERE id = :itemId
              AND project_id = :projectId
              AND observed_checksum IS NULL
              AND deleted = 0
              AND governance_status IN ('PENDING', 'DEFERRED', 'WAITING_RESCAN')
            """, new MapSqlParameterSource()
            .addValue("scanTaskId", scan.scanTaskId())
            .addValue("scanCandidateId", seed.scanCandidateId())
            .addValue("observedAt", Timestamp.from(scan.completedAt()))
            .addValue("operatorId", scan.operatorUserId())
            .addValue("itemId", seed.itemId())
            .addValue("projectId", seed.projectId()));
    }

    private List<EvidenceSeed> evidenceSeeds(ScanGate scan) {
        return jdbcTemplate.query("""
            SELECT governance.id, governance.project_id, governance.mapping_id,
                   governance.candidate_identity_hash, governance.evidence_kind,
                   governance.observed_path_digest, governance.observed_size_bytes,
                   governance.observed_mtime_millis,
                   governance.observed_checksum, governance.candidate_binding_ids_json,
                   JSON_LENGTH(governance.candidate_binding_ids_json) AS candidate_count,
                   scan_candidate.id AS scan_candidate_id,
                   source_binding.id AS source_binding_id,
                   source_binding.file_id AS source_file_id,
                   source_binding.source_locator,
                   source_binding.checksum AS source_binding_checksum,
                   source_binding.size_bytes AS source_binding_size_bytes,
                   source_binding.row_version AS source_binding_row_version,
                   file.process_status,
                   source_mapping.nas_path AS source_mapping_root
            FROM data_file_source_governance_items governance
            JOIN data_asset_scan_candidates scan_candidate
              ON scan_candidate.scan_task_id = :scanTaskId
             AND scan_candidate.matched_project_id = governance.project_id
             AND SHA2(scan_candidate.raw_path, 256) = governance.observed_path_digest
             AND scan_candidate.deleted = 0
            LEFT JOIN data_file_source_bindings source_binding
              ON source_binding.id = COALESCE(
                  governance.binding_id,
                  CAST(JSON_UNQUOTE(
                      JSON_EXTRACT(governance.candidate_binding_ids_json, '$[0]')
                  ) AS UNSIGNED)
              )
             AND source_binding.project_id = governance.project_id
             AND source_binding.deleted = 0
            LEFT JOIN data_file_resources file
              ON file.id = source_binding.file_id
             AND file.project_id = governance.project_id
             AND file.deleted = 0
            LEFT JOIN data_asset_project_path_mappings source_mapping
              ON source_mapping.id = source_binding.mapping_id
             AND source_mapping.project_id = governance.project_id
             AND source_mapping.deleted = 0
             AND source_mapping.enabled = 1
            WHERE governance.project_id = :projectId
              AND governance.deleted = 0
              AND governance.governance_status IN ('PENDING', 'DEFERRED', 'WAITING_RESCAN')
              AND governance.rule_version = :ruleVersion
            ORDER BY governance.id
            LIMIT 500
            """, new MapSqlParameterSource()
            .addValue("scanTaskId", scan.scanTaskId())
            .addValue("projectId", scan.projectId())
            .addValue("ruleVersion", RULE_VERSION), (rs, rowNum) -> new EvidenceSeed(
            rs.getLong("id"),
            rs.getLong("project_id"),
            rs.getObject("mapping_id", Long.class),
            rs.getString("candidate_identity_hash"),
            rs.getString("evidence_kind"),
            rs.getString("observed_path_digest"),
            rs.getLong("observed_size_bytes"),
            rs.getLong("observed_mtime_millis"),
            rs.getString("observed_checksum"),
            rs.getString("candidate_binding_ids_json"),
            rs.getInt("candidate_count"),
            rs.getLong("scan_candidate_id"),
            rs.getObject("source_binding_id", Long.class),
            rs.getObject("source_file_id", Long.class),
            rs.getString("source_locator"),
            rs.getString("source_binding_checksum"),
            rs.getObject("source_binding_size_bytes", Long.class),
            rs.getObject("source_binding_row_version", Long.class),
            rs.getString("process_status"),
            rs.getString("source_mapping_root")));
    }

    private int stableObservationCount(EvidenceSeed seed, String fullChecksum) {
        Integer value = jdbcTemplate.queryForObject("""
            SELECT COUNT(DISTINCT scan_task_id)
            FROM data_file_source_governance_observations
            WHERE governance_item_id = :itemId
              AND project_id = :projectId
              AND candidate_identity_hash = :candidateIdentityHash
              AND observed_path_digest = :observedPathDigest
              AND observed_size_bytes = :sizeBytes
              AND observed_mtime_millis = :mtimeMillis
              AND LOWER(full_checksum) = :fullChecksum
              AND complete_recursive_scan = 1
              AND successful_scan = 1
            """, new MapSqlParameterSource()
            .addValue("itemId", seed.itemId())
            .addValue("projectId", seed.projectId())
            .addValue("candidateIdentityHash", seed.candidateIdentityHash())
            .addValue("observedPathDigest", seed.observedPathDigest())
            .addValue("sizeBytes", seed.observedSizeBytes())
            .addValue("mtimeMillis", seed.observedMtimeMillis())
            .addValue("fullChecksum", fullChecksum), Integer.class);
        return value == null ? 0 : value;
    }

    private GovernanceItem requireItem(Long itemId) {
        List<GovernanceItem> rows = jdbcTemplate.query("""
            SELECT id, project_id, mapping_id, binding_id, observed_path_digest,
                   candidate_identity_hash, evidence_kind,
                   candidate_binding_ids_json, observed_size_bytes,
                   observed_mtime_millis, observed_quick_fingerprint,
                   observed_checksum, governance_status, evidence_hash,
                   rule_version, aggregation_key, disposition, confidence,
                   stable_observation_count, row_version
            FROM data_file_source_governance_items
            WHERE id = :itemId
              AND deleted = 0
              AND governance_status IN ('PENDING', 'DEFERRED', 'WAITING_RESCAN')
            LIMIT 1
            FOR UPDATE
            """, new MapSqlParameterSource("itemId", itemId), (rs, rowNum) ->
            new GovernanceItem(
                rs.getLong("id"),
                rs.getLong("project_id"),
                rs.getObject("mapping_id", Long.class),
                rs.getObject("binding_id", Long.class),
                rs.getString("observed_path_digest"),
                rs.getString("candidate_identity_hash"),
                rs.getString("evidence_kind"),
                rs.getString("candidate_binding_ids_json"),
                rs.getLong("observed_size_bytes"),
                rs.getLong("observed_mtime_millis"),
                rs.getString("observed_quick_fingerprint"),
                rs.getString("observed_checksum"),
                rs.getString("governance_status"),
                rs.getString("evidence_hash"),
                rs.getString("rule_version"),
                rs.getString("aggregation_key"),
                rs.getString("disposition"),
                rs.getString("confidence"),
                rs.getInt("stable_observation_count"),
                rs.getLong("row_version")));
        if (rows.isEmpty()) {
            throw new BusinessException("FILE_SOURCE_GOVERNANCE_ITEM_NOT_FOUND",
                "治理项不存在或已处理。", HttpStatus.NOT_FOUND);
        }
        return rows.getFirst();
    }

    private SourceBinding requireBinding(Long bindingId) {
        List<SourceBinding> rows = jdbcTemplate.query("""
            SELECT binding.id, binding.file_id, binding.asset_uuid, binding.project_id,
                   binding.mapping_id, binding.source_locator, binding.source_path_digest,
                   binding.size_bytes, binding.source_mtime_millis, binding.checksum,
                   binding.source_state, binding.row_version,
                   file.process_status, mapping.nas_path AS mapping_root
            FROM data_file_source_bindings binding
            JOIN data_file_resources file
              ON file.id = binding.file_id
             AND file.project_id = binding.project_id
             AND file.deleted = 0
            JOIN data_asset_project_path_mappings mapping
              ON mapping.id = binding.mapping_id
             AND mapping.project_id = binding.project_id
             AND mapping.deleted = 0
             AND mapping.enabled = 1
            WHERE binding.id = :bindingId
              AND binding.deleted = 0
            LIMIT 1
            FOR UPDATE
            """, new MapSqlParameterSource("bindingId", bindingId), (rs, rowNum) ->
            new SourceBinding(
                rs.getLong("id"),
                rs.getLong("file_id"),
                rs.getString("asset_uuid"),
                rs.getLong("project_id"),
                rs.getObject("mapping_id", Long.class),
                rs.getString("source_locator"),
                rs.getString("source_path_digest"),
                rs.getLong("size_bytes"),
                rs.getLong("source_mtime_millis"),
                rs.getString("checksum"),
                rs.getString("source_state"),
                rs.getLong("row_version"),
                rs.getString("process_status"),
                rs.getString("mapping_root")));
        if (rows.isEmpty()) {
            throw conflict("FILE_SOURCE_GOVERNANCE_BINDING_STALE",
                "来源绑定不存在或映射已停用。");
        }
        return rows.getFirst();
    }

    private String requireMappingRoot(Long projectId, Long mappingId) {
        if (projectId == null || mappingId == null) {
            throw conflict("FILE_SOURCE_GOVERNANCE_MAPPING_STALE",
                "候选文件的项目映射已失效。");
        }
        List<String> roots = jdbcTemplate.query("""
            SELECT nas_path
            FROM data_asset_project_path_mappings
            WHERE id = :mappingId
              AND project_id = :projectId
              AND enabled = 1
              AND deleted = 0
            LIMIT 1
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("mappingId", mappingId)
            .addValue("projectId", projectId), (rs, rowNum) -> rs.getString("nas_path"));
        if (roots.isEmpty()) {
            throw conflict("FILE_SOURCE_GOVERNANCE_MAPPING_STALE",
                "候选文件的项目映射已失效。");
        }
        return roots.getFirst();
    }

    private List<StableObservation> stableObservations(Long itemId) {
        return jdbcTemplate.query("""
            SELECT observation.project_id, observation.scan_task_id,
                   observation.candidate_identity_hash,
                   observation.observed_path_digest,
                   observation.observed_size_bytes,
                   observation.observed_mtime_millis,
                   observation.full_checksum, observation.observed_at,
                   candidate.id AS scan_candidate_id, candidate.raw_path,
                   candidate.file_name, candidate.detected_file_kind,
                   candidate.detected_discipline, candidate.detected_version_no,
                   task.status AS scan_status, task.`recursive`,
                   task.cancel_requested, task.failed_count,
                   COALESCE(
                       JSON_UNQUOTE(JSON_EXTRACT(
                           task.scan_report_json, '$.sourceStateGateApplied'
                       )),
                       'false'
                   ) AS source_state_gate_applied
            FROM data_file_source_governance_observations observation
            JOIN data_asset_scan_tasks task
              ON task.id = observation.scan_task_id
             AND task.deleted = 0
            JOIN data_asset_scan_candidates candidate
              ON candidate.id = observation.scan_candidate_id
             AND candidate.scan_task_id = observation.scan_task_id
             AND candidate.deleted = 0
            WHERE observation.governance_item_id = :itemId
              AND observation.complete_recursive_scan = 1
              AND observation.successful_scan = 1
              AND observation.full_checksum REGEXP '^[0-9a-f]{64}$'
            ORDER BY observation.observed_at DESC, observation.id DESC
            LIMIT 2
            """, new MapSqlParameterSource("itemId", itemId), (rs, rowNum) ->
            new StableObservation(
                rs.getLong("project_id"),
                rs.getLong("scan_task_id"),
                rs.getString("candidate_identity_hash"),
                rs.getString("observed_path_digest"),
                rs.getLong("observed_size_bytes"),
                rs.getLong("observed_mtime_millis"),
                rs.getString("full_checksum"),
                rs.getTimestamp("observed_at").toInstant(),
                rs.getLong("scan_candidate_id"),
                rs.getString("raw_path"),
                rs.getString("file_name"),
                rs.getString("detected_file_kind"),
                rs.getString("detected_discipline"),
                rs.getString("detected_version_no"),
                "SUCCEEDED".equals(rs.getString("scan_status"))
                    && rs.getInt("recursive") == 1
                    && rs.getInt("cancel_requested") == 0
                    && rs.getInt("failed_count") == 0
                    && "true".equalsIgnoreCase(rs.getString("source_state_gate_applied"))));
    }

    private StableObservation requireEquivalentStableObservations(
        GovernanceItem item,
        List<StableObservation> rows
    ) {
        if (rows.size() != 2 || rows.get(0).scanTaskId() == rows.get(1).scanTaskId()) {
            throw conflict("FILE_SOURCE_GOVERNANCE_STABILITY_REQUIRED",
                "必须有两个不同完整巡检任务的稳定证据。");
        }
        StableObservation first = rows.get(0);
        StableObservation second = rows.get(1);
        boolean equivalent = first.completeGate() && second.completeGate()
            && Objects.equals(first.projectId(), second.projectId())
            && Objects.equals(first.candidateIdentityHash(), second.candidateIdentityHash())
            && Objects.equals(first.observedPathDigest(), second.observedPathDigest())
            && first.observedSizeBytes() == second.observedSizeBytes()
            && first.observedMtimeMillis() == second.observedMtimeMillis()
            && Objects.equals(normalizeFullSha(first.fullChecksum()),
                normalizeFullSha(second.fullChecksum()))
            && Objects.equals(item.candidateIdentityHash(), first.candidateIdentityHash())
            && Objects.equals(item.observedPathDigest(), first.observedPathDigest())
            && item.observedSizeBytes() == first.observedSizeBytes()
            && item.observedMtimeMillis() == first.observedMtimeMillis();
        if (!equivalent) {
            throw conflict("FILE_SOURCE_GOVERNANCE_EVIDENCE_NOT_EQUIVALENT",
                "两次巡检证据不等价，请重新巡检。");
        }
        return first;
    }

    private PathSnapshot currentCandidateSnapshot(
        String rawPath,
        String mappingRoot,
        long expectedSize,
        long expectedMtime
    ) {
        try {
            Path path = validatedPath(rawPath, mappingRoot, true);
            BasicFileAttributes attributes = Files.readAttributes(
                path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() != expectedSize
                || attributes.lastModifiedTime().toMillis() != expectedMtime) {
                throw conflict("FILE_SOURCE_GOVERNANCE_SOURCE_CHANGED",
                    "候选文件在确认前发生变化。");
            }
            return new PathSnapshot(
                path, attributes.size(), attributes.lastModifiedTime().toMillis(),
                sourceFileKeyDigest(path, attributes));
        } catch (IOException exception) {
            throw conflict("FILE_SOURCE_GOVERNANCE_SOURCE_NOT_READABLE",
                "候选文件当前不可读取。");
        }
    }

    private Path validatedPath(String rawPath, String mappingRoot, boolean mustExist)
        throws IOException {
        if (rawPath == null || rawPath.isBlank()
            || mappingRoot == null || mappingRoot.isBlank()) {
            throw conflict("FILE_SOURCE_GOVERNANCE_PATH_INVALID", "来源映射证据不完整。");
        }
        Path root = Path.of(mappingRoot).toAbsolutePath().normalize();
        Path candidate = Path.of(rawPath).toAbsolutePath().normalize();
        if (!candidate.startsWith(root) || hasSymlinkComponent(root, candidate)) {
            throw conflict("FILE_SOURCE_GOVERNANCE_PATH_OUTSIDE_MAPPING",
                "候选文件不在当前项目映射根目录内。");
        }
        Path realRoot = root.toRealPath();
        if (mustExist) {
            Path realCandidate = candidate.toRealPath(LinkOption.NOFOLLOW_LINKS);
            if (!realCandidate.startsWith(realRoot)) {
                throw conflict("FILE_SOURCE_GOVERNANCE_PATH_OUTSIDE_MAPPING",
                    "候选文件不在当前项目映射根目录内。");
            }
        }
        return candidate;
    }

    private boolean hasSymlinkComponent(Path root, Path candidate) {
        if (Files.isSymbolicLink(root)) {
            return true;
        }
        Path current = root;
        for (Path component : root.relativize(candidate)) {
            current = current.resolve(component);
            if (Files.isSymbolicLink(current)) {
                return true;
            }
        }
        return false;
    }

    private boolean safelyMissing(String sourceLocator, String mappingRoot) {
        try {
            Path source = validatedPath(sourceLocator, mappingRoot, false);
            return !Files.exists(source, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | RuntimeException exception) {
            return false;
        }
    }

    private String sourceFileKeyDigest(Path path, BasicFileAttributes attributes) {
        try {
            if (attributes.fileKey() == null) {
                return null;
            }
            return sha256(Files.getFileStore(path).name() + ":" + attributes.fileKey());
        } catch (IOException exception) {
            return null;
        }
    }

    private int activePathCount(Long fileId) {
        if (fileId == null) {
            return 0;
        }
        Integer value = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_file_source_bindings
            WHERE file_id = :fileId
              AND deleted = 0
              AND source_state <> 'SOURCE_RETIRED'
            """, new MapSqlParameterSource("fileId", fileId), Integer.class);
        return value == null ? 0 : value;
    }

    private boolean newPathConflict(
        Long projectId,
        Long fileId,
        Long bindingId,
        String newPathDigest
    ) {
        Integer value = jdbcTemplate.queryForObject("""
            SELECT (
                SELECT COUNT(1)
                FROM data_file_source_bindings binding
                WHERE binding.project_id = :projectId
                  AND binding.id <> :bindingId
                  AND binding.source_path_digest = :pathDigest
                  AND binding.deleted = 0
                  AND binding.source_state <> 'SOURCE_RETIRED'
            ) + (
                SELECT COUNT(1)
                FROM data_file_resources file
                WHERE file.project_id = :projectId
                  AND file.id <> :fileId
                  AND file.source_path_digest = :pathDigest
                  AND file.deleted = 0
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("bindingId", bindingId)
            .addValue("pathDigest", newPathDigest), Integer.class);
        return value == null || value != 0;
    }

    private int visibleMatchingPathCount(Long projectId, String checksum, long sizeBytes) {
        String normalized = normalizeFullSha(checksum);
        if (normalized == null) {
            return 0;
        }
        Integer value = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_file_source_bindings
            WHERE project_id = :projectId
              AND deleted = 0
              AND source_state = 'SOURCE_ACTIVE'
              AND size_bytes = :sizeBytes
              AND LOWER(checksum) = :checksum
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("sizeBytes", sizeBytes)
            .addValue("checksum", normalized), Integer.class);
        return value == null ? 0 : value;
    }

    private long businessReferenceCount(Long fileId) {
        if (fileId == null) {
            return 0L;
        }
        MapSqlParameterSource params = new MapSqlParameterSource("fileId", fileId);
        Long value = jdbcTemplate.queryForObject("""
            SELECT
                (SELECT COUNT(1) FROM data_file_ownership_assignments
                 WHERE file_id = :fileId AND deleted = 0)
              + (SELECT COUNT(1) FROM work_delivery_bindings
                 WHERE file_resource_id = :fileId AND deleted = 0)
              + (SELECT COUNT(1) FROM data_model_integrations
                 WHERE model_file_id = :fileId AND deleted = 0)
              + (SELECT COUNT(1) FROM data_file_revisions
                 WHERE file_id = :fileId)
              + (SELECT COUNT(1) FROM data_file_access_tickets
                 WHERE file_id = :fileId)
              + (SELECT COUNT(1) FROM data_file_object_versions
                 WHERE file_id = :fileId AND active = 1 AND deleted = 0)
            """, params, Long.class);
        return value == null ? 0L : value;
    }

    private Long insertExecution(
        GovernanceItem item,
        String action,
        long expectedVersion,
        String before,
        String rollback,
        Long userId
    ) {
        String requestId = UUID.randomUUID().toString();
        org.springframework.jdbc.support.GeneratedKeyHolder keyHolder =
            new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_source_governance_executions (
                governance_item_id, project_id, request_id, action, status,
                rule_version, evidence_hash, aggregation_key,
                expected_item_row_version, before_snapshot_json,
                rollback_snapshot_json, executed_by
            ) VALUES (
                :itemId, :projectId, :requestId, :action, 'RUNNING',
                :ruleVersion, :evidenceHash, :aggregationKey,
                :expectedVersion, CAST(:beforeSnapshot AS JSON),
                CAST(:rollbackSnapshot AS JSON), :userId
            )
            """, new MapSqlParameterSource()
            .addValue("itemId", item.id())
            .addValue("projectId", item.projectId())
            .addValue("requestId", requestId)
            .addValue("action", action)
            .addValue("ruleVersion", item.ruleVersion())
            .addValue("evidenceHash", item.evidenceHash())
            .addValue("aggregationKey", item.aggregationKey())
            .addValue("expectedVersion", expectedVersion)
            .addValue("beforeSnapshot", before)
            .addValue("rollbackSnapshot", rollback)
            .addValue("userId", userId), keyHolder);
        if (keyHolder.getKey() == null) {
            throw new IllegalStateException("Governance execution id was not generated");
        }
        return keyHolder.getKey().longValue();
    }

    private void finishExecution(Long executionId, String after, String rollback) {
        jdbcTemplate.update("""
            UPDATE data_file_source_governance_executions
            SET status = 'SUCCEEDED',
                after_snapshot_json = CAST(:afterSnapshot AS JSON),
                rollback_snapshot_json = CAST(:rollbackSnapshot AS JSON),
                executed_at = CURRENT_TIMESTAMP,
                row_version = row_version + 1
            WHERE id = :executionId
              AND status = 'RUNNING'
            """, new MapSqlParameterSource()
            .addValue("executionId", executionId)
            .addValue("afterSnapshot", after)
            .addValue("rollbackSnapshot", rollback));
    }

    private void finishItem(
        GovernanceItem item,
        long expectedVersion,
        String status,
        String disposition,
        String action,
        Long userId,
        String note,
        String executionSnapshot,
        String rollbackSnapshot
    ) {
        int updated = jdbcTemplate.update("""
            UPDATE data_file_source_governance_items
            SET governance_status = :status,
                disposition = :disposition,
                review_note = :note,
                reviewed_by = :userId,
                reviewed_at = CURRENT_TIMESTAMP,
                applied_action = :action,
                applied_by = :userId,
                applied_at = CURRENT_TIMESTAMP,
                execution_snapshot_json = CAST(:executionSnapshot AS JSON),
                rollback_snapshot_json = CAST(:rollbackSnapshot AS JSON),
                updated_by = :userId,
                row_version = row_version + 1
            WHERE id = :itemId
              AND row_version = :expectedVersion
              AND governance_status IN ('PENDING', 'DEFERRED', 'WAITING_RESCAN')
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("status", status)
            .addValue("disposition", disposition)
            .addValue("note", normalizeNote(note))
            .addValue("userId", userId)
            .addValue("action", action)
            .addValue("executionSnapshot", executionSnapshot)
            .addValue("rollbackSnapshot", rollbackSnapshot)
            .addValue("itemId", item.id())
            .addValue("expectedVersion", expectedVersion));
        if (updated != 1) {
            throw conflict("FILE_SOURCE_GOVERNANCE_ITEM_VERSION_CONFLICT",
                "治理项已更新，请刷新后重试。");
        }
    }

    private void requireExpectedVersion(GovernanceItem item, long expectedVersion) {
        if (item.rowVersion() != expectedVersion) {
            throw conflict("FILE_SOURCE_GOVERNANCE_ITEM_VERSION_CONFLICT",
                "治理项已更新，请刷新后重试。");
        }
    }

    private void requireOpaqueCandidate(Long projectId, Long bindingId, String candidateId) {
        if (candidateId == null) {
            return;
        }
        if (candidateId.matches("\\d+")
            || !candidateId.matches("^[0-9a-f]{64}$")
            || !opaqueCandidateId(projectId, bindingId).equals(candidateId)) {
            throw new BusinessException("FILE_SOURCE_GOVERNANCE_CANDIDATE_INVALID",
                "候选标识无效或已过期。", HttpStatus.BAD_REQUEST);
        }
    }

    private Long selectedCandidateBinding(
        Long projectId,
        List<Long> bindingIds,
        String candidateId
    ) {
        if (candidateId == null) {
            if (bindingIds.size() != 1) {
                throw new BusinessException(
                    "FILE_SOURCE_GOVERNANCE_CANDIDATE_REQUIRED",
                    "多个候选时必须明确选择 candidateId。",
                    HttpStatus.BAD_REQUEST);
            }
            return bindingIds.getFirst();
        }
        for (Long bindingId : bindingIds) {
            if (opaqueCandidateId(projectId, bindingId).equals(candidateId)) {
                return bindingId;
            }
        }
        throw new BusinessException(
            "FILE_SOURCE_GOVERNANCE_CANDIDATE_INVALID",
            "候选标识无效或已过期。",
            HttpStatus.BAD_REQUEST);
    }

    private List<Long> candidateBindingIds(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            List<Long> result = new ArrayList<>();
            if (root.isArray()) {
                root.forEach(node -> {
                    if (node.canConvertToLong()) {
                        result.add(node.asLong());
                    }
                });
            }
            return List.copyOf(result);
        } catch (JsonProcessingException exception) {
            throw conflict("FILE_SOURCE_GOVERNANCE_EVIDENCE_INVALID",
                "候选证据已损坏，请重新巡检。");
        }
    }

    private String normalizeFullSha(String value) {
        if (value == null || !value.matches(FULL_SHA256)) {
            return null;
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private boolean isUniqueRelocation(String evidenceKind) {
        return "UNIQUE_FILE_KEY_RELOCATION_CANDIDATE".equals(evidenceKind)
            || "UNIQUE_CHECKSUM_RELOCATION_CANDIDATE".equals(evidenceKind)
            || "CHECKSUM_RELOCATION_HASH_PENDING".equals(evidenceKind);
    }

    private boolean isManualRelocation(String evidenceKind) {
        return isUniqueRelocation(evidenceKind)
            || "AMBIGUOUS_FILE_KEY".equals(evidenceKind)
            || "AMBIGUOUS_CHECKSUM".equals(evidenceKind)
            || "QUICK_FINGERPRINT_CANDIDATE".equals(evidenceKind);
    }

    private boolean isSoftRetirement(String evidenceKind) {
        return "SOFT_RETIREMENT_CANDIDATE".equals(evidenceKind);
    }

    private String normalizeNote(String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        String normalized = note.trim();
        return normalized.length() <= 512 ? normalized : normalized.substring(0, 512);
    }

    private Map<String, Object> snapshot(Object... values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index + 1 < values.length; index += 2) {
            result.put(String.valueOf(values[index]), values[index + 1]);
        }
        return result;
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Failed to serialize governance evidence", exception);
        }
    }

    private String opaqueItemId(GovernanceItem item) {
        return sha256("M3Y5A2-D1:ITEM:" + item.projectId() + ":" + item.id());
    }

    private String opaqueFileId(SourceBinding binding) {
        return opaqueFileId(binding.projectId(), binding.fileId());
    }

    private String opaqueFileId(Long projectId, Long fileId) {
        return sha256("M3Y5A2-D1:FILE:" + projectId + ":" + fileId);
    }

    private String opaqueAssetId(SourceBinding binding) {
        return opaqueAssetId(binding.projectId(), binding.assetUuid());
    }

    private String opaqueAssetId(Long projectId, String assetUuid) {
        return sha256("M3Y5A2-D1:ASSET:" + projectId + ":" + assetUuid);
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private String sha256FileNoFollow(Path path, long expectedSize) {
        Set<OpenOption> options = Set.of(
            StandardOpenOption.READ,
            LinkOption.NOFOLLOW_LINKS);
        try (SeekableByteChannel channel = Files.newByteChannel(path, options);
             InputStream inputStream = Channels.newInputStream(channel)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[1024 * 1024];
            long remaining = expectedSize;
            while (remaining > 0) {
                int read = inputStream.read(
                    buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read < 0) {
                    throw conflict("FILE_SOURCE_GOVERNANCE_SOURCE_CHANGED",
                        "候选文件在完整校验时变短。");
                }
                if (read > 0) {
                    digest.update(buffer, 0, read);
                    remaining -= read;
                }
            }
            if (inputStream.read() >= 0) {
                throw conflict("FILE_SOURCE_GOVERNANCE_SOURCE_CHANGED",
                    "候选文件在完整校验时增长。");
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException exception) {
            throw conflict("FILE_SOURCE_GOVERNANCE_SOURCE_NOT_READABLE",
                "候选文件完整 SHA-256 读取失败。");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private BusinessException conflict(String code, String message) {
        return new BusinessException(code, message, HttpStatus.CONFLICT);
    }

    public record EvidenceCaptureResult(
        int capturedObservationCount,
        int highConfidenceItemCount,
        int softRetirementCandidateCount
    ) {
    }

    public record AppliedAction(
        Long governanceItemId,
        Long projectId,
        String action,
        Long executionId
    ) {
    }

    private record ScanGate(
        Long scanTaskId,
        Long projectId,
        Long operatorUserId,
        Instant completedAt,
        boolean sourceStateGateApplied
    ) {
    }

    private record EvidenceSeed(
        Long itemId,
        Long projectId,
        Long mappingId,
        String candidateIdentityHash,
        String evidenceKind,
        String observedPathDigest,
        long observedSizeBytes,
        long observedMtimeMillis,
        String fullChecksum,
        String candidateBindingIdsJson,
        int candidateCount,
        Long scanCandidateId,
        Long sourceBindingId,
        Long sourceFileId,
        String sourceLocator,
        String sourceBindingChecksum,
        Long sourceBindingSizeBytes,
        Long sourceBindingRowVersion,
        String processStatus,
        String sourceMappingRoot
    ) {
    }

    private record SoftRetirementSeed(
        Long sourceFileId,
        Long candidateFileId,
        Long sourceBindingId,
        Long candidateBindingId,
        Long mappingId,
        String observedPathDigest,
        long sizeBytes,
        long mtimeMillis,
        String quickFingerprint,
        String checksum
    ) {
    }

    private record GovernanceItem(
        Long id,
        Long projectId,
        Long mappingId,
        Long bindingId,
        String observedPathDigest,
        String candidateIdentityHash,
        String evidenceKind,
        String candidateBindingIdsJson,
        long observedSizeBytes,
        long observedMtimeMillis,
        String observedQuickFingerprint,
        String observedChecksum,
        String governanceStatus,
        String evidenceHash,
        String ruleVersion,
        String aggregationKey,
        String disposition,
        String confidence,
        int stableObservationCount,
        long rowVersion
    ) {
    }

    private record SourceBinding(
        Long id,
        Long fileId,
        String assetUuid,
        Long projectId,
        Long mappingId,
        String sourceLocator,
        String sourcePathDigest,
        long sizeBytes,
        long sourceMtimeMillis,
        String checksum,
        String sourceState,
        long rowVersion,
        String processStatus,
        String mappingRoot
    ) {
    }

    private record StableObservation(
        Long projectId,
        Long scanTaskId,
        String candidateIdentityHash,
        String observedPathDigest,
        long observedSizeBytes,
        long observedMtimeMillis,
        String fullChecksum,
        Instant observedAt,
        Long scanCandidateId,
        String rawPath,
        String fileName,
        String fileKind,
        String discipline,
        String versionNo,
        boolean completeGate
    ) {
    }

    private record PathSnapshot(
        Path path,
        long sizeBytes,
        long mtimeMillis,
        String fileKeyDigest
    ) {
    }

    private record ItemVersion(Long itemId, long rowVersion) {
    }

    private record HashSeed(
        Long itemId,
        Long projectId,
        Long mappingId,
        String observedPathDigest,
        long sizeBytes,
        long mtimeMillis,
        String evidenceKind,
        String candidateBindingIdsJson,
        long rowVersion,
        String mappingRoot,
        String rawPath
    ) {
    }

    private record PendingScan(
        Long scanTaskId,
        Long projectId,
        Long operatorUserId,
        Instant completedAt
    ) {
    }

    private static final class HashBudget {

        private final long maxFileBytes;
        private long remainingBytes;

        private HashBudget(long maxFileBytes, long totalBudgetBytes) {
            this.maxFileBytes = Math.max(0L, maxFileBytes);
            this.remainingBytes = Math.max(0L, totalBudgetBytes);
        }

        private boolean reserve(long sizeBytes) {
            if (sizeBytes < 0 || sizeBytes > maxFileBytes || sizeBytes > remainingBytes) {
                return false;
            }
            remainingBytes -= sizeBytes;
            return true;
        }
    }
}
