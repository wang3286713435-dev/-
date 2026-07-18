package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationSoftRetirementDtos.RollbackRequest;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationSoftRetirementDtos.SoftRetirementExecutionItemResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationSoftRetirementDtos.SoftRetirementExecutionResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationSoftRetirementDtos.SoftRetirementPreviewItemResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationSoftRetirementDtos.SoftRetirementPreviewResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationSoftRetirementDtos.SoftRetirementRequest;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class StorageReconciliationSoftRetirementApplicationService {

    private static final String MODULE_CODE = "data-steward";
    private static final Set<String> EXECUTABLE_SOURCE_STATES = Set.of(
        "SOURCE_MISSING_CONFIRMED", "SOURCE_RELOCATED_CANDIDATE");

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final StorageReconciliationApplicationService reconciliationService;
    private final AuditLogApplicationService auditLogApplicationService;
    private final TransactionTemplate transactionTemplate;

    public StorageReconciliationSoftRetirementApplicationService(
        NamedParameterJdbcTemplate jdbcTemplate,
        StorageReconciliationApplicationService reconciliationService,
        AuditLogApplicationService auditLogApplicationService,
        PlatformTransactionManager transactionManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.reconciliationService = reconciliationService;
        this.auditLogApplicationService = auditLogApplicationService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public SoftRetirementPreviewResponse preview(Long userId, Long batchId, SoftRetirementRequest request) {
        reconciliationService.requireSuperAdmin(userId);
        NormalizedRequest normalized = normalizeRequest(request, false);
        BatchRecord batch = requireBatch(batchId, false);
        requireBatchVersion(batch, normalized.batchVersion());
        List<ItemRecord> items = requireItems(batchId, normalized.itemIds(), false);
        Map<Long, FileRecord> files = loadFiles(fileIds(items), false);
        List<SoftRetirementPreviewItemResponse> rows = items.stream()
            .map(item -> previewItem(item, files))
            .toList();
        int eligible = (int) rows.stream().filter(SoftRetirementPreviewItemResponse::eligible).count();
        return new SoftRetirementPreviewResponse(
            true, false, batch.id(), batch.projectId(), batch.rowVersion(), normalized.requestId(),
            rows.size(), eligible, rows.size() - eligible, rows, Instant.now()
        );
    }

    public SoftRetirementExecutionResponse execute(
        Long userId,
        Long batchId,
        SoftRetirementRequest request
    ) {
        reconciliationService.requireSuperAdmin(userId);
        NormalizedRequest normalized = normalizeRequest(request, true);
        String requestHash = requestHash("EXECUTE", batchId, normalized.itemIds(),
            normalized.batchVersion(), normalized.note());
        try {
            return transactionTemplate.execute(status -> executeInTransaction(
                userId, batchId, normalized, requestHash));
        } catch (DuplicateKeyException exception) {
            ExecutionRecord existing = findExecutionByRequest(normalized.requestId(), false);
            if (existing != null) {
                return idempotentExecution(existing, requestHash);
            }
            throw exception;
        } catch (BusinessException exception) {
            recordFailedExecution(userId, batchId, normalized, requestHash, exception);
            throw exception;
        }
    }

    public List<SoftRetirementExecutionResponse> list(Long userId, Long batchId) {
        reconciliationService.requireSuperAdmin(userId);
        requireBatch(batchId, false);
        return jdbcTemplate.query(executionSelect() + """
            WHERE execution.batch_id = :batchId
            ORDER BY execution.id DESC
            LIMIT 100
            """, new MapSqlParameterSource("batchId", batchId), this::mapExecutionRecord)
            .stream().map(this::toExecutionResponse).toList();
    }

    public SoftRetirementExecutionResponse get(Long userId, Long executionId) {
        reconciliationService.requireSuperAdmin(userId);
        return toExecutionResponse(requireExecution(executionId, false));
    }

    public SoftRetirementExecutionResponse rollback(
        Long userId,
        Long executionId,
        RollbackRequest request
    ) {
        reconciliationService.requireSuperAdmin(userId);
        NormalizedRollback normalized = normalizeRollback(request);
        return transactionTemplate.execute(status -> rollbackInTransaction(
            userId, executionId, normalized));
    }

    private SoftRetirementExecutionResponse executeInTransaction(
        Long userId,
        Long batchId,
        NormalizedRequest request,
        String requestHash
    ) {
        ExecutionRecord existing = findExecutionByRequest(request.requestId(), false);
        if (existing != null) {
            return idempotentExecution(existing, requestHash);
        }

        BatchRecord batch = requireBatch(batchId, true);
        requireBatchVersion(batch, request.batchVersion());
        if ("CANCELED".equals(batch.status())) {
            throw conflict("STORAGE_RECONCILIATION_BATCH_CANCELED", "已取消的治理草案不能执行软退役。");
        }
        List<ItemRecord> items = requireItems(batchId, request.itemIds(), true);
        Map<Long, FileRecord> files = loadFiles(fileIds(items), true);
        List<ExecutionContext> contexts = new ArrayList<>();
        for (ItemRecord item : items) {
            FileRecord source = files.get(item.sourceFileId());
            FileRecord candidate = files.get(item.candidateFileId());
            String reason = validationReason(item, source, candidate, true);
            if (reason != null) {
                throw conflict("STORAGE_RECONCILIATION_EXECUTION_STALE", validationMessage(reason));
            }
            contexts.add(new ExecutionContext(item, source, candidate));
        }

        Instant retiredAt = Instant.now();
        Long executionId = insertExecution(
            batch, request.requestId(), requestHash, request.itemIds().size(), request.note(),
            "EXECUTING", userId, null, null);
        for (ExecutionContext context : contexts) {
            insertSnapshot(executionId, context, retiredAt);
            retireSource(userId, context, retiredAt);
        }
        int batchUpdated = jdbcTemplate.update("""
            UPDATE data_storage_reconciliation_batches
            SET status = 'REVIEWING', updated_by = :userId, row_version = row_version + 1
            WHERE id = :batchId AND row_version = :rowVersion AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("batchId", batch.id())
            .addValue("rowVersion", batch.rowVersion()));
        if (batchUpdated != 1) {
            throw conflict("STORAGE_RECONCILIATION_BATCH_VERSION_CONFLICT", "治理批次已更新，请刷新后重试。");
        }
        int executionUpdated = jdbcTemplate.update("""
            UPDATE data_storage_reconciliation_executions
            SET status = 'SUCCEEDED', executed_at = :executedAt, row_version = row_version + 1
            WHERE id = :executionId AND status = 'EXECUTING'
            """, new MapSqlParameterSource()
            .addValue("executedAt", Timestamp.from(retiredAt))
            .addValue("executionId", executionId));
        if (executionUpdated != 1) {
            throw conflict("STORAGE_RECONCILIATION_EXECUTION_VERSION_CONFLICT", "执行记录已更新，请刷新后重试。");
        }
        auditLogApplicationService.record(
            batch.projectId(), MODULE_CODE, "storage.reconciliation.soft-retirement.execute",
            "STORAGE_RECONCILIATION_EXECUTION", String.valueOf(executionId), userId,
            Map.of(
                "batchId", batch.id(),
                "itemCount", request.itemIds().size(),
                "requestId", request.requestId(),
                "result", "SUCCEEDED"
            )
        );
        return toExecutionResponse(requireExecution(executionId, false));
    }

    private SoftRetirementExecutionResponse rollbackInTransaction(
        Long userId,
        Long executionId,
        NormalizedRollback request
    ) {
        ExecutionRecord initial = requireExecution(executionId, false);
        BatchRecord batch = requireBatch(initial.batchId(), true);
        ExecutionRecord execution = requireExecution(executionId, true);
        String rollbackHash = requestHash(
            "ROLLBACK", executionId, List.of(), request.executionVersion(), request.note());
        if ("ROLLED_BACK".equals(execution.status())) {
            if (request.requestId().equals(execution.rollbackRequestId())
                && rollbackHash.equals(execution.rollbackRequestHash())) {
                return toExecutionResponse(execution);
            }
            throw conflict("STORAGE_RECONCILIATION_ALREADY_ROLLED_BACK", "该执行记录已经回滚。");
        }
        if (!"SUCCEEDED".equals(execution.status())) {
            throw conflict("STORAGE_RECONCILIATION_ROLLBACK_STATUS_INVALID", "只有执行成功的记录可以回滚。");
        }
        if (execution.rowVersion() != request.executionVersion()) {
            throw conflict("STORAGE_RECONCILIATION_EXECUTION_VERSION_CONFLICT", "执行记录已更新，请刷新后重试。");
        }

        List<SnapshotRecord> snapshots = lockSnapshots(executionId);
        Map<Long, FileRecord> files = loadFiles(snapshotFileIds(snapshots), true);
        for (SnapshotRecord snapshot : snapshots) {
            FileRecord source = files.get(snapshot.sourceFileId());
            FileRecord candidate = files.get(snapshot.candidateFileId());
            String reason = rollbackValidationReason(snapshot, source, candidate);
            if (reason != null) {
                throw conflict("STORAGE_RECONCILIATION_ROLLBACK_STALE", rollbackValidationMessage(reason));
            }
        }
        for (SnapshotRecord snapshot : snapshots) {
            restoreSource(userId, snapshot);
        }
        int executionUpdated = jdbcTemplate.update("""
            UPDATE data_storage_reconciliation_executions
            SET status = 'ROLLED_BACK', rollback_request_id = :requestId,
                rollback_request_hash = :requestHash, rollback_note = :note,
                rolled_back_by = :userId, rolled_back_at = CURRENT_TIMESTAMP,
                row_version = row_version + 1
            WHERE id = :executionId AND status = 'SUCCEEDED' AND row_version = :rowVersion
            """, new MapSqlParameterSource()
            .addValue("requestId", request.requestId())
            .addValue("requestHash", rollbackHash)
            .addValue("note", request.note())
            .addValue("userId", userId)
            .addValue("executionId", executionId)
            .addValue("rowVersion", execution.rowVersion()));
        if (executionUpdated != 1) {
            throw conflict("STORAGE_RECONCILIATION_EXECUTION_VERSION_CONFLICT", "执行记录已更新，请刷新后重试。");
        }
        int batchUpdated = jdbcTemplate.update("""
            UPDATE data_storage_reconciliation_batches
            SET status = 'REVIEWING', updated_by = :userId, row_version = row_version + 1
            WHERE id = :batchId AND row_version = :rowVersion AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("batchId", batch.id())
            .addValue("rowVersion", batch.rowVersion()));
        if (batchUpdated != 1) {
            throw conflict("STORAGE_RECONCILIATION_BATCH_VERSION_CONFLICT", "治理批次已更新，请刷新后重试。");
        }
        auditLogApplicationService.record(
            execution.projectId(), MODULE_CODE, "storage.reconciliation.soft-retirement.rollback",
            "STORAGE_RECONCILIATION_EXECUTION", String.valueOf(executionId), userId,
            Map.of(
                "batchId", execution.batchId(),
                "itemCount", execution.itemCount(),
                "requestId", request.requestId(),
                "result", "ROLLED_BACK"
            )
        );
        return toExecutionResponse(requireExecution(executionId, false));
    }

    private SoftRetirementPreviewItemResponse previewItem(
        ItemRecord item,
        Map<Long, FileRecord> files
    ) {
        FileRecord source = files.get(item.sourceFileId());
        FileRecord candidate = files.get(item.candidateFileId());
        String reason = validationReason(item, source, candidate, false);
        return new SoftRetirementPreviewItemResponse(
            item.id(), item.sourceFileId(), item.sourceAssetUuid(), item.sourceFileName(),
            item.candidateFileId(), candidate == null ? null : candidate.assetUuid(),
            candidate == null ? null : candidate.originalName(), item.sourceStateBefore(),
            item.reviewStatus(), reason == null, reason
        );
    }

    private String validationReason(
        ItemRecord item,
        FileRecord source,
        FileRecord candidate,
        boolean lockCandidateSet
    ) {
        long snapshotReferences = item.ownershipReferenceCount() + item.deliveryReferenceCount()
            + item.modelReferenceCount() + item.activeObjectVersionCount();
        String approvalBlock = StorageReconciliationSoftRetirementPolicy.approvalBlockReason(
            item.matchStatus(), item.candidateCount(), item.blockCode(), snapshotReferences,
            item.sourceStateBefore());
        if (approvalBlock != null) {
            return approvalBlock;
        }
        if (!"APPROVED".equals(item.reviewStatus())) {
            return "ITEM_NOT_APPROVED";
        }
        if (source == null || candidate == null || item.candidateFileId() == null) {
            return "FILE_RECORD_MISSING";
        }
        if (source.deleted() || candidate.deleted()) {
            return "FILE_STATUS_CHANGED";
        }
        if (!item.projectId().equals(source.projectId()) || !item.projectId().equals(candidate.projectId())) {
            return "PROJECT_CHANGED";
        }
        if (!item.sourceAssetUuid().equals(source.assetUuid())
            || !item.sourceFileName().equals(source.originalName())
            || item.sourceSizeBytes() != source.sizeBytes()
            || !item.sourcePathDigest().equals(sourcePathDigest(source))) {
            return "SOURCE_EVIDENCE_CHANGED";
        }
        if (!item.sourceStateBefore().equals(source.sourceState())
            || !EXECUTABLE_SOURCE_STATES.contains(source.sourceState())) {
            return "SOURCE_STATE_CHANGED";
        }
        String sourceObservation = observe(source);
        if (!"MISSING".equals(sourceObservation)) {
            return "READABLE".equals(sourceObservation) ? "SOURCE_RESTORED" : "SOURCE_UNREADABLE";
        }
        if (!"SOURCE_ACTIVE".equals(candidate.sourceState())
            || !item.sourceFileName().equals(candidate.originalName())
            || item.sourceSizeBytes() != candidate.sizeBytes()
            || !checksumCompatible(source.checksum(), candidate.checksum())) {
            return "CANDIDATE_EVIDENCE_CHANGED";
        }
        if (!"READABLE".equals(observe(candidate))) {
            return "CANDIDATE_NOT_READABLE";
        }
        if (referenceCount(item.sourceFileId()) > 0) {
            return "REFERENCE_ADDED";
        }
        return liveCandidateReason(item, source, candidate, lockCandidateSet);
    }

    private String liveCandidateReason(
        ItemRecord item,
        FileRecord source,
        FileRecord candidate,
        boolean forUpdate
    ) {
        List<FileRecord> matches = jdbcTemplate.query("""
            SELECT id, project_id, asset_uuid, original_name, size_bytes, checksum,
                   storage_provider, storage_uri, storage_key, logical_path,
                   source_path_digest, source_state, source_missing_count,
                   source_state_updated_at, source_type, deleted, delete_token,
                   updated_by, updated_at
            FROM data_file_resources
            WHERE project_id = :projectId
              AND id <> :sourceFileId
              AND deleted = 0
              AND UPPER(storage_provider) = 'NAS'
              AND UPPER(COALESCE(source_type, '')) <> 'METADATA'
              AND LOWER(TRIM(original_name)) = LOWER(TRIM(:fileName))
              AND size_bytes = :sizeBytes
            ORDER BY id
            """ + (forUpdate ? " FOR UPDATE" : ""),
            new MapSqlParameterSource()
                .addValue("projectId", item.projectId())
                .addValue("sourceFileId", source.id())
                .addValue("fileName", item.sourceFileName())
                .addValue("sizeBytes", item.sourceSizeBytes()),
            this::mapFileRecord)
            .stream()
            .filter(row -> "SOURCE_ACTIVE".equals(row.sourceState()))
            .filter(row -> checksumCompatible(source.checksum(), row.checksum()))
            .filter(row -> "READABLE".equals(observe(row)))
            .toList();
        if (matches.size() != 1) {
            return "MATCH_NOT_UNIQUE";
        }
        return candidate.id().equals(matches.getFirst().id()) ? null : "CANDIDATE_EVIDENCE_CHANGED";
    }

    private String rollbackValidationReason(
        SnapshotRecord snapshot,
        FileRecord source,
        FileRecord candidate
    ) {
        if (source == null || candidate == null) {
            return "FILE_RECORD_MISSING";
        }
        if (!source.deleted() || source.deleteToken() != source.id()
            || !"SOURCE_RETIRED".equals(source.sourceState())) {
            return "SOURCE_STATUS_CHANGED";
        }
        if (!sameInstant(source.sourceStateUpdatedAt(), snapshot.retiredStateUpdatedAt())
            || !locationDigest(source).equals(snapshot.sourceLocationDigest())) {
            return "SOURCE_VERSION_CHANGED";
        }
        if (candidate.deleted() || !"SOURCE_ACTIVE".equals(candidate.sourceState())
            || !sameInstant(candidate.updatedAt(), snapshot.candidateUpdatedAtBefore())
            || !locationDigest(candidate).equals(snapshot.candidateLocationDigest())) {
            return "CANDIDATE_VERSION_CHANGED";
        }
        if (referenceCount(source.id()) > 0) {
            return "REFERENCE_ADDED";
        }
        Long duplicate = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_file_resources
            WHERE project_id = :projectId
              AND storage_uri = :location
              AND id <> :sourceFileId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", source.projectId())
            .addValue("location", source.storageUri())
            .addValue("sourceFileId", source.id()), Long.class);
        return duplicate != null && duplicate > 0 ? "ACTIVE_LOCATION_CONFLICT" : null;
    }

    private void retireSource(Long userId, ExecutionContext context, Instant retiredAt) {
        FileRecord source = context.source();
        ItemRecord item = context.item();
        int updated = jdbcTemplate.update("""
            UPDATE data_file_resources
            SET source_state = 'SOURCE_RETIRED', source_state_updated_at = :retiredAt,
                deleted = 1, delete_token = id, updated_by = :userId, updated_at = :retiredAt
            WHERE id = :sourceFileId
              AND deleted = 0
              AND source_state = :sourceState
            """, new MapSqlParameterSource()
            .addValue("retiredAt", Timestamp.from(retiredAt))
            .addValue("userId", userId)
            .addValue("sourceFileId", source.id())
            .addValue("sourceState", source.sourceState()));
        if (updated != 1) {
            throw conflict("STORAGE_RECONCILIATION_SOURCE_VERSION_CONFLICT", "旧台账记录已更新，请刷新后重试。");
        }
        int itemUpdated = jdbcTemplate.update("""
            UPDATE data_storage_reconciliation_items
            SET review_status = 'RETIRED', updated_by = :userId, row_version = row_version + 1
            WHERE id = :itemId AND row_version = :rowVersion AND review_status = 'APPROVED'
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("itemId", item.id())
            .addValue("rowVersion", item.rowVersion()));
        if (itemUpdated != 1) {
            throw conflict("STORAGE_RECONCILIATION_ITEM_VERSION_CONFLICT", "治理项已更新，请刷新后重试。");
        }
    }

    private void restoreSource(Long userId, SnapshotRecord snapshot) {
        int sourceUpdated = jdbcTemplate.update("""
            UPDATE data_file_resources
            SET source_state = :sourceState, source_missing_count = :missingCount,
                source_state_updated_at = :stateUpdatedAt, deleted = :deleted,
                delete_token = :deleteToken, updated_by = :updatedBy, updated_at = :updatedAt
            WHERE id = :sourceFileId
              AND source_state = 'SOURCE_RETIRED'
              AND deleted = 1
              AND delete_token = id
              AND source_state_updated_at = :retiredAt
            """, new MapSqlParameterSource()
            .addValue("sourceState", snapshot.sourceStateBefore())
            .addValue("missingCount", snapshot.sourceMissingCountBefore())
            .addValue("stateUpdatedAt", timestamp(snapshot.sourceStateUpdatedAtBefore()))
            .addValue("deleted", snapshot.sourceDeletedBefore())
            .addValue("deleteToken", snapshot.sourceDeleteTokenBefore())
            .addValue("updatedBy", snapshot.sourceUpdatedByBefore())
            .addValue("updatedAt", Timestamp.from(snapshot.sourceUpdatedAtBefore()))
            .addValue("sourceFileId", snapshot.sourceFileId())
            .addValue("retiredAt", Timestamp.from(snapshot.retiredStateUpdatedAt())));
        if (sourceUpdated != 1) {
            throw conflict("STORAGE_RECONCILIATION_ROLLBACK_STALE", "旧台账记录状态已变化，不能自动回滚。");
        }
        int itemUpdated = jdbcTemplate.update("""
            UPDATE data_storage_reconciliation_items
            SET review_status = 'ROLLED_BACK', updated_by = :userId, row_version = row_version + 1
            WHERE id = :itemId AND review_status = 'RETIRED' AND row_version = :rowVersion
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("itemId", snapshot.governanceItemId())
            .addValue("rowVersion", snapshot.governanceItemVersionBefore() + 1));
        if (itemUpdated != 1) {
            throw conflict("STORAGE_RECONCILIATION_ITEM_VERSION_CONFLICT", "治理项已变化，不能自动回滚。");
        }
        int snapshotUpdated = jdbcTemplate.update("""
            UPDATE data_storage_reconciliation_execution_items
            SET status = 'ROLLED_BACK', row_version = row_version + 1
            WHERE id = :snapshotId AND status = 'RETIRED'
            """, new MapSqlParameterSource("snapshotId", snapshot.id()));
        if (snapshotUpdated != 1) {
            throw conflict("STORAGE_RECONCILIATION_ROLLBACK_STALE", "回滚快照状态已变化，不能自动回滚。");
        }
    }

    private Long insertExecution(
        BatchRecord batch,
        String requestId,
        String requestHash,
        int itemCount,
        String note,
        String status,
        Long userId,
        String failureCode,
        String failureReason
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_storage_reconciliation_executions (
                batch_id, project_id, request_id, request_hash, status, item_count,
                execution_note, failure_code, failure_reason, executed_by, executed_at
            ) VALUES (
                :batchId, :projectId, :requestId, :requestHash, :status, :itemCount,
                :note, :failureCode, :failureReason, :userId,
                CASE WHEN :status = 'FAILED' THEN CURRENT_TIMESTAMP ELSE NULL END
            )
            """, new MapSqlParameterSource()
            .addValue("batchId", batch.id())
            .addValue("projectId", batch.projectId())
            .addValue("requestId", requestId)
            .addValue("requestHash", requestHash)
            .addValue("status", status)
            .addValue("itemCount", itemCount)
            .addValue("note", note)
            .addValue("failureCode", failureCode)
            .addValue("failureReason", failureReason)
            .addValue("userId", userId), keyHolder, new String[]{"id"});
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("Failed to create reconciliation execution");
        }
        return key.longValue();
    }

    private void insertSnapshot(Long executionId, ExecutionContext context, Instant retiredAt) {
        ItemRecord item = context.item();
        FileRecord source = context.source();
        FileRecord candidate = context.candidate();
        jdbcTemplate.update("""
            INSERT INTO data_storage_reconciliation_execution_items (
                execution_id, governance_item_id, source_file_id, candidate_file_id, status,
                source_asset_uuid, source_file_name, candidate_asset_uuid, candidate_file_name,
                source_checksum, candidate_checksum, source_size_bytes, candidate_size_bytes,
                evidence_hash, source_location_digest, candidate_location_digest,
                source_state_before, source_missing_count_before, source_state_updated_at_before,
                source_deleted_before, source_delete_token_before, source_updated_by_before,
                source_updated_at_before, candidate_updated_at_before,
                governance_item_version_before, retired_state_updated_at
            ) VALUES (
                :executionId, :itemId, :sourceFileId, :candidateFileId, 'RETIRED',
                :sourceAssetUuid, :sourceFileName, :candidateAssetUuid, :candidateFileName,
                :sourceChecksum, :candidateChecksum, :sourceSize, :candidateSize,
                :evidenceHash, :sourceLocationDigest, :candidateLocationDigest,
                :sourceState, :missingCount, :stateUpdatedAt,
                :deleted, :deleteToken, :updatedBy,
                :sourceUpdatedAt, :candidateUpdatedAt,
                :itemVersion, :retiredAt
            )
            """, new MapSqlParameterSource()
            .addValue("executionId", executionId)
            .addValue("itemId", item.id())
            .addValue("sourceFileId", source.id())
            .addValue("candidateFileId", candidate.id())
            .addValue("sourceAssetUuid", source.assetUuid())
            .addValue("sourceFileName", source.originalName())
            .addValue("candidateAssetUuid", candidate.assetUuid())
            .addValue("candidateFileName", candidate.originalName())
            .addValue("sourceChecksum", source.checksum())
            .addValue("candidateChecksum", candidate.checksum())
            .addValue("sourceSize", source.sizeBytes())
            .addValue("candidateSize", candidate.sizeBytes())
            .addValue("evidenceHash", item.evidenceHash())
            .addValue("sourceLocationDigest", locationDigest(source))
            .addValue("candidateLocationDigest", locationDigest(candidate))
            .addValue("sourceState", source.sourceState())
            .addValue("missingCount", source.sourceMissingCount())
            .addValue("stateUpdatedAt", timestamp(source.sourceStateUpdatedAt()))
            .addValue("deleted", source.deleted())
            .addValue("deleteToken", source.deleteToken())
            .addValue("updatedBy", source.updatedBy())
            .addValue("sourceUpdatedAt", Timestamp.from(source.updatedAt()))
            .addValue("candidateUpdatedAt", Timestamp.from(candidate.updatedAt()))
            .addValue("itemVersion", item.rowVersion())
            .addValue("retiredAt", Timestamp.from(retiredAt)));
    }

    private void recordFailedExecution(
        Long userId,
        Long batchId,
        NormalizedRequest request,
        String requestHash,
        BusinessException exception
    ) {
        transactionTemplate.executeWithoutResult(status -> {
            if (findExecutionByRequest(request.requestId(), false) != null) {
                return;
            }
            BatchRecord batch;
            try {
                batch = requireBatch(batchId, false);
            } catch (BusinessException ignored) {
                return;
            }
            try {
                insertExecution(
                    batch, request.requestId(), requestHash, request.itemIds().size(), request.note(),
                    "FAILED", userId, exception.getCode(), limit(exception.getMessage(), 512));
            } catch (DuplicateKeyException ignored) {
                // A concurrent retry already recorded the same idempotency key.
            }
        });
    }

    private BatchRecord requireBatch(Long batchId, boolean forUpdate) {
        List<BatchRecord> rows = jdbcTemplate.query("""
            SELECT id, project_id, status, row_version
            FROM data_storage_reconciliation_batches
            WHERE id = :batchId AND deleted = 0
            """ + (forUpdate ? " FOR UPDATE" : ""),
            new MapSqlParameterSource("batchId", batchId),
            (rs, rowNum) -> new BatchRecord(
                rs.getLong("id"), rs.getLong("project_id"), rs.getString("status"),
                rs.getLong("row_version")));
        if (rows.isEmpty()) {
            throw new BusinessException(
                "STORAGE_RECONCILIATION_DRAFT_NOT_FOUND", "治理草案不存在。", HttpStatus.NOT_FOUND);
        }
        return rows.getFirst();
    }

    private List<ItemRecord> requireItems(Long batchId, List<Long> itemIds, boolean forUpdate) {
        List<ItemRecord> rows = jdbcTemplate.query("""
            SELECT id, batch_id, project_id, source_file_id, candidate_file_id,
                   candidate_count, source_asset_uuid, source_file_name, source_size_bytes,
                   source_path_digest, match_status, review_status, block_code,
                   ownership_reference_count, delivery_reference_count,
                   model_reference_count, active_object_version_count,
                   source_state_before, evidence_hash, row_version
            FROM data_storage_reconciliation_items
            WHERE batch_id = :batchId AND id IN (:itemIds) AND deleted = 0
            ORDER BY id
            """ + (forUpdate ? " FOR UPDATE" : ""),
            new MapSqlParameterSource().addValue("batchId", batchId).addValue("itemIds", itemIds),
            this::mapItemRecord);
        if (rows.size() != itemIds.size()) {
            throw conflict("STORAGE_RECONCILIATION_ITEM_SET_CHANGED", "部分治理项不存在或已更新，请刷新后重试。");
        }
        return rows;
    }

    private Map<Long, FileRecord> loadFiles(Set<Long> fileIds, boolean forUpdate) {
        if (fileIds.isEmpty()) {
            return Map.of();
        }
        List<FileRecord> rows = jdbcTemplate.query("""
            SELECT id, project_id, asset_uuid, original_name, size_bytes, checksum,
                   storage_provider, storage_uri, storage_key, logical_path,
                   source_path_digest, source_state, source_missing_count,
                   source_state_updated_at, source_type, deleted, delete_token,
                   updated_by, updated_at
            FROM data_file_resources
            WHERE id IN (:fileIds)
            ORDER BY id
            """ + (forUpdate ? " FOR UPDATE" : ""),
            new MapSqlParameterSource("fileIds", fileIds), this::mapFileRecord);
        return rows.stream().collect(Collectors.toMap(FileRecord::id, Function.identity()));
    }

    private ExecutionRecord requireExecution(Long executionId, boolean forUpdate) {
        List<ExecutionRecord> rows = jdbcTemplate.query(executionSelect() + """
            WHERE execution.id = :executionId
            """ + (forUpdate ? " FOR UPDATE" : ""),
            new MapSqlParameterSource("executionId", executionId), this::mapExecutionRecord);
        if (rows.isEmpty()) {
            throw new BusinessException(
                "STORAGE_RECONCILIATION_EXECUTION_NOT_FOUND", "软退役执行记录不存在。", HttpStatus.NOT_FOUND);
        }
        return rows.getFirst();
    }

    private ExecutionRecord findExecutionByRequest(String requestId, boolean forUpdate) {
        List<ExecutionRecord> rows = jdbcTemplate.query(executionSelect() + """
            WHERE execution.request_id = :requestId
            """ + (forUpdate ? " FOR UPDATE" : ""),
            new MapSqlParameterSource("requestId", requestId), this::mapExecutionRecord);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private List<SnapshotRecord> lockSnapshots(Long executionId) {
        return jdbcTemplate.query("""
            SELECT id, execution_id, governance_item_id, source_file_id, candidate_file_id,
                   status, source_location_digest, candidate_location_digest,
                   source_state_before, source_missing_count_before,
                   source_state_updated_at_before, source_deleted_before,
                   source_delete_token_before, source_updated_by_before,
                   source_updated_at_before, candidate_updated_at_before,
                   governance_item_version_before, retired_state_updated_at
            FROM data_storage_reconciliation_execution_items
            WHERE execution_id = :executionId
            ORDER BY id
            FOR UPDATE
            """, new MapSqlParameterSource("executionId", executionId), this::mapSnapshotRecord);
    }

    private List<SoftRetirementExecutionItemResponse> executionItems(Long executionId) {
        return jdbcTemplate.query("""
            SELECT id, governance_item_id, source_file_id, source_asset_uuid, source_file_name,
                   candidate_file_id, candidate_asset_uuid, candidate_file_name, status
            FROM data_storage_reconciliation_execution_items
            WHERE execution_id = :executionId
            ORDER BY id
            """, new MapSqlParameterSource("executionId", executionId),
            (rs, rowNum) -> new SoftRetirementExecutionItemResponse(
                rs.getLong("id"), rs.getLong("governance_item_id"), rs.getLong("source_file_id"),
                rs.getString("source_asset_uuid"), rs.getString("source_file_name"),
                rs.getLong("candidate_file_id"), rs.getString("candidate_asset_uuid"),
                rs.getString("candidate_file_name"), rs.getString("status")));
    }

    private SoftRetirementExecutionResponse toExecutionResponse(ExecutionRecord record) {
        return new SoftRetirementExecutionResponse(
            record.id(), record.batchId(), record.projectId(), record.requestId(), record.status(),
            record.itemCount(), record.note(), record.failureCode(), record.failureReason(),
            record.executedBy(), record.executedAt(), record.rolledBackBy(), record.rolledBackAt(),
            record.rowVersion(), executionItems(record.id())
        );
    }

    private SoftRetirementExecutionResponse idempotentExecution(
        ExecutionRecord existing,
        String requestHash
    ) {
        if (!requestHash.equals(existing.requestHash())) {
            throw conflict("STORAGE_RECONCILIATION_REQUEST_ID_CONFLICT", "requestId 已用于另一份执行请求。");
        }
        if ("FAILED".equals(existing.status())) {
            throw conflict(
                existing.failureCode() == null ? "STORAGE_RECONCILIATION_EXECUTION_FAILED" : existing.failureCode(),
                existing.failureReason() == null ? "该幂等请求此前执行失败。" : existing.failureReason());
        }
        return toExecutionResponse(existing);
    }

    private NormalizedRequest normalizeRequest(SoftRetirementRequest request, boolean confirmedRequired) {
        if (request == null) {
            throw badRequest("STORAGE_RECONCILIATION_REQUEST_INVALID", "请求内容不能为空。");
        }
        StorageReconciliationSoftRetirementPolicy.validateSelection(request.itemIds(), request.requestId());
        if (request.batchVersion() == null || request.batchVersion() < 0) {
            throw badRequest("STORAGE_RECONCILIATION_BATCH_VERSION_REQUIRED", "batchVersion 不能为空。");
        }
        if (confirmedRequired && !Boolean.TRUE.equals(request.confirmed())) {
            throw badRequest("CONFIRMATION_REQUIRED", "请二次确认后再执行软退役。");
        }
        return new NormalizedRequest(
            request.itemIds().stream().sorted().toList(), request.batchVersion(),
            request.requestId().trim(), normalizeNote(request.note()));
    }

    private NormalizedRollback normalizeRollback(RollbackRequest request) {
        if (request == null || request.executionVersion() == null || request.executionVersion() < 0) {
            throw badRequest("STORAGE_RECONCILIATION_ROLLBACK_REQUEST_INVALID", "回滚请求缺少执行版本。");
        }
        StorageReconciliationSoftRetirementPolicy.requireUuid(
            request.requestId(), "STORAGE_RECONCILIATION_REQUEST_ID_INVALID", "requestId 必须是合法 UUID。");
        if (!Boolean.TRUE.equals(request.confirmed())) {
            throw badRequest("CONFIRMATION_REQUIRED", "请确认后再回滚软退役记录。");
        }
        return new NormalizedRollback(
            request.executionVersion(), request.requestId().trim(), normalizeNote(request.note()));
    }

    private void requireBatchVersion(BatchRecord batch, long requestedVersion) {
        if (batch.rowVersion() != requestedVersion) {
            throw conflict("STORAGE_RECONCILIATION_BATCH_VERSION_CONFLICT", "治理批次已更新，请刷新后重试。");
        }
    }

    private long referenceCount(Long fileId) {
        MapSqlParameterSource params = new MapSqlParameterSource("fileId", fileId);
        long ownership = count("""
            SELECT COUNT(1) FROM data_file_ownership_assignments
            WHERE file_id = :fileId AND deleted = 0
            """, params);
        long delivery = count("""
            SELECT COUNT(1) FROM work_delivery_bindings
            WHERE file_resource_id = :fileId AND deleted = 0
            """, params);
        long models = count("""
            SELECT COUNT(1) FROM data_model_integrations
            WHERE model_file_id = :fileId AND deleted = 0
            """, params);
        long versions = count("""
            SELECT COUNT(1) FROM data_file_object_versions
            WHERE file_id = :fileId AND active = 1 AND deleted = 0
            """, params);
        return ownership + delivery + models + versions;
    }

    private long count(String sql, MapSqlParameterSource params) {
        Long value = jdbcTemplate.queryForObject(sql, params, Long.class);
        return value == null ? 0 : value;
    }

    private Set<Long> fileIds(List<ItemRecord> items) {
        Set<Long> ids = new LinkedHashSet<>();
        items.forEach(item -> {
            ids.add(item.sourceFileId());
            if (item.candidateFileId() != null) {
                ids.add(item.candidateFileId());
            }
        });
        return ids;
    }

    private Set<Long> snapshotFileIds(List<SnapshotRecord> snapshots) {
        Set<Long> ids = new LinkedHashSet<>();
        snapshots.forEach(snapshot -> {
            ids.add(snapshot.sourceFileId());
            ids.add(snapshot.candidateFileId());
        });
        return ids;
    }

    private String observe(FileRecord file) {
        String value = sourcePath(file);
        if (value == null) {
            return "MISSING";
        }
        try {
            Path path = Path.of(value);
            if (Files.isRegularFile(path) && Files.isReadable(path)) {
                return "READABLE";
            }
            return Files.exists(path) ? "UNREADABLE" : "MISSING";
        } catch (InvalidPathException | SecurityException exception) {
            return "UNREADABLE";
        }
    }

    private String sourcePath(FileRecord file) {
        if (file.storageKey() != null && !file.storageKey().isBlank()) {
            return file.storageKey();
        }
        if (file.storageUri() != null && file.storageUri().startsWith("nas://")) {
            return file.storageUri().substring("nas://".length());
        }
        return null;
    }

    private String sourcePathDigest(FileRecord file) {
        if (file.sourcePathDigest() != null && !file.sourcePathDigest().isBlank()) {
            return file.sourcePathDigest();
        }
        String path = sourcePath(file);
        return sha256(path == null ? file.id() + ":" + file.originalName() : path);
    }

    private String locationDigest(FileRecord file) {
        return sha256(String.join("|",
            safe(file.storageProvider()), safe(file.storageUri()), safe(file.storageKey()),
            safe(file.logicalPath()), safe(file.sourcePathDigest())));
    }

    private boolean checksumCompatible(String sourceChecksum, String candidateChecksum) {
        String source = safe(sourceChecksum).trim().toLowerCase(Locale.ROOT);
        String candidate = safe(candidateChecksum).trim().toLowerCase(Locale.ROOT);
        return source.isEmpty() || candidate.isEmpty() || source.equals(candidate);
    }

    private String requestHash(String action, Long targetId, List<Long> itemIds, long version, String note) {
        String ids = itemIds.stream().sorted().map(String::valueOf).collect(Collectors.joining(","));
        return sha256(String.join("|", action, String.valueOf(targetId), ids,
            String.valueOf(version), safe(note)));
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte current : digest) {
                hex.append(String.format("%02x", current));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private String normalizeNote(String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        return limit(note.trim(), 512);
    }

    private String validationMessage(String reason) {
        return switch (reason) {
            case "ITEM_NOT_APPROVED" -> "存在尚未人工确认重复的治理项。";
            case "SOURCE_RESTORED" -> "旧来源已恢复可读，不能继续软退役。";
            case "SOURCE_UNREADABLE" -> "旧来源当前不可读，不能把临时故障当作缺失。";
            case "CANDIDATE_NOT_READABLE" -> "唯一候选当前不可读，请恢复后重试。";
            case "REFERENCE_ADDED" -> "治理项出现新的业务引用，不能继续软退役。";
            default -> "治理证据已经变化，请刷新并重新复核。";
        };
    }

    private String rollbackValidationMessage(String reason) {
        return switch (reason) {
            case "REFERENCE_ADDED" -> "旧台账记录出现新的业务引用，不能自动回滚。";
            case "ACTIVE_LOCATION_CONFLICT" -> "旧位置已被新的有效记录占用，不能自动回滚。";
            default -> "退役后的记录或候选记录已经变化，不能自动回滚。";
        };
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private String limit(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private boolean sameInstant(Instant left, Instant right) {
        return left != null && right != null && left.equals(right);
    }

    private Timestamp timestamp(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private BusinessException badRequest(String code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }

    private BusinessException conflict(String code, String message) {
        return new BusinessException(code, message, HttpStatus.CONFLICT);
    }

    private static String executionSelect() {
        return """
            SELECT execution.id, execution.batch_id, execution.project_id,
                   execution.request_id, execution.request_hash, execution.status,
                   execution.item_count, execution.execution_note, execution.failure_code,
                   execution.failure_reason, execution.executed_by, execution.executed_at,
                   execution.rollback_request_id, execution.rollback_request_hash,
                   execution.rolled_back_by, execution.rolled_back_at, execution.row_version
            FROM data_storage_reconciliation_executions execution
            """;
    }

    private ItemRecord mapItemRecord(ResultSet rs, int rowNum) throws SQLException {
        return new ItemRecord(
            rs.getLong("id"), rs.getLong("batch_id"), rs.getLong("project_id"),
            rs.getLong("source_file_id"), nullableLong(rs, "candidate_file_id"),
            rs.getInt("candidate_count"), rs.getString("source_asset_uuid"),
            rs.getString("source_file_name"), rs.getLong("source_size_bytes"),
            rs.getString("source_path_digest"), rs.getString("match_status"),
            rs.getString("review_status"), rs.getString("block_code"),
            rs.getLong("ownership_reference_count"), rs.getLong("delivery_reference_count"),
            rs.getLong("model_reference_count"), rs.getLong("active_object_version_count"),
            rs.getString("source_state_before"), rs.getString("evidence_hash"),
            rs.getLong("row_version")
        );
    }

    private FileRecord mapFileRecord(ResultSet rs, int rowNum) throws SQLException {
        return new FileRecord(
            rs.getLong("id"), rs.getLong("project_id"), rs.getString("asset_uuid"),
            rs.getString("original_name"), rs.getLong("size_bytes"), rs.getString("checksum"),
            rs.getString("storage_provider"), rs.getString("storage_uri"),
            rs.getString("storage_key"), rs.getString("logical_path"),
            rs.getString("source_path_digest"), rs.getString("source_state"),
            rs.getInt("source_missing_count"), instant(rs, "source_state_updated_at"),
            rs.getString("source_type"), rs.getInt("deleted") != 0, rs.getLong("delete_token"),
            nullableLong(rs, "updated_by"), instant(rs, "updated_at")
        );
    }

    private ExecutionRecord mapExecutionRecord(ResultSet rs, int rowNum) throws SQLException {
        return new ExecutionRecord(
            rs.getLong("id"), rs.getLong("batch_id"), rs.getLong("project_id"),
            rs.getString("request_id"), rs.getString("request_hash"), rs.getString("status"),
            rs.getInt("item_count"), rs.getString("execution_note"), rs.getString("failure_code"),
            rs.getString("failure_reason"), rs.getLong("executed_by"), instant(rs, "executed_at"),
            rs.getString("rollback_request_id"), rs.getString("rollback_request_hash"),
            nullableLong(rs, "rolled_back_by"), instant(rs, "rolled_back_at"),
            rs.getLong("row_version")
        );
    }

    private SnapshotRecord mapSnapshotRecord(ResultSet rs, int rowNum) throws SQLException {
        return new SnapshotRecord(
            rs.getLong("id"), rs.getLong("execution_id"), rs.getLong("governance_item_id"),
            rs.getLong("source_file_id"), rs.getLong("candidate_file_id"), rs.getString("status"),
            rs.getString("source_location_digest"), rs.getString("candidate_location_digest"),
            rs.getString("source_state_before"), rs.getInt("source_missing_count_before"),
            instant(rs, "source_state_updated_at_before"), rs.getInt("source_deleted_before") != 0,
            rs.getLong("source_delete_token_before"), nullableLong(rs, "source_updated_by_before"),
            instant(rs, "source_updated_at_before"), instant(rs, "candidate_updated_at_before"),
            rs.getLong("governance_item_version_before"), instant(rs, "retired_state_updated_at")
        );
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private record NormalizedRequest(
        List<Long> itemIds,
        long batchVersion,
        String requestId,
        String note
    ) {
    }

    private record NormalizedRollback(
        long executionVersion,
        String requestId,
        String note
    ) {
    }

    private record BatchRecord(Long id, Long projectId, String status, long rowVersion) {
    }

    private record ItemRecord(
        Long id,
        Long batchId,
        Long projectId,
        Long sourceFileId,
        Long candidateFileId,
        int candidateCount,
        String sourceAssetUuid,
        String sourceFileName,
        long sourceSizeBytes,
        String sourcePathDigest,
        String matchStatus,
        String reviewStatus,
        String blockCode,
        long ownershipReferenceCount,
        long deliveryReferenceCount,
        long modelReferenceCount,
        long activeObjectVersionCount,
        String sourceStateBefore,
        String evidenceHash,
        long rowVersion
    ) {
    }

    private record FileRecord(
        Long id,
        Long projectId,
        String assetUuid,
        String originalName,
        long sizeBytes,
        String checksum,
        String storageProvider,
        String storageUri,
        String storageKey,
        String logicalPath,
        String sourcePathDigest,
        String sourceState,
        int sourceMissingCount,
        Instant sourceStateUpdatedAt,
        String sourceType,
        boolean deleted,
        long deleteToken,
        Long updatedBy,
        Instant updatedAt
    ) {
    }

    private record ExecutionContext(ItemRecord item, FileRecord source, FileRecord candidate) {
    }

    private record ExecutionRecord(
        Long id,
        Long batchId,
        Long projectId,
        String requestId,
        String requestHash,
        String status,
        int itemCount,
        String note,
        String failureCode,
        String failureReason,
        Long executedBy,
        Instant executedAt,
        String rollbackRequestId,
        String rollbackRequestHash,
        Long rolledBackBy,
        Instant rolledBackAt,
        long rowVersion
    ) {
    }

    private record SnapshotRecord(
        Long id,
        Long executionId,
        Long governanceItemId,
        Long sourceFileId,
        Long candidateFileId,
        String status,
        String sourceLocationDigest,
        String candidateLocationDigest,
        String sourceStateBefore,
        int sourceMissingCountBefore,
        Instant sourceStateUpdatedAtBefore,
        boolean sourceDeletedBefore,
        long sourceDeleteTokenBefore,
        Long sourceUpdatedByBefore,
        Instant sourceUpdatedAtBefore,
        Instant candidateUpdatedAtBefore,
        long governanceItemVersionBefore,
        Instant retiredStateUpdatedAt
    ) {
    }
}
