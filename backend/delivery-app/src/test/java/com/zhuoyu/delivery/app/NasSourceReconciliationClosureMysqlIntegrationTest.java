package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.DynamicNasSourceBindingService;
import com.zhuoyu.delivery.datasteward.asset.application.NasScanCompletedEvent;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanCandidateRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.NasSourceStateRepository;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageHighConfidenceSourceGovernanceApplicationService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

class NasSourceReconciliationClosureMysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "NAS_SOURCE_CLOSURE_MYSQL_URL", matches = ".+")
    void completeProjectNasSnapshotRetiresUnreferencedLedgersAndRetainsObjects() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            requiredEnvironment("NAS_SOURCE_CLOSURE_MYSQL_URL"),
            requiredEnvironment("NAS_SOURCE_CLOSURE_MYSQL_USERNAME"),
            requiredEnvironment("NAS_SOURCE_CLOSURE_MYSQL_PASSWORD"));
        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();

        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        NamedParameterJdbcTemplate namedJdbc = new NamedParameterJdbcTemplate(dataSource);
        TransactionTemplate transactions = new TransactionTemplate(
            new DataSourceTransactionManager(dataSource));
        AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
        StorageHighConfidenceSourceGovernanceApplicationService service =
            new StorageHighConfidenceSourceGovernanceApplicationService(
                namedJdbc,
                audit,
                new ObjectMapper(),
                transactions,
                mock(BimAssetRepository.class),
                mock(AssetScanCandidateRepository.class),
                mock(DynamicNasSourceBindingService.class),
                mock(NasSourceStateRepository.class),
                true,
                1024L,
                2048L,
                1024L,
                2048L,
                "503");

        Path nasRoot = Files.createTempDirectory("nas-source-closure-");
        Path secondaryNasRoot = Files.createTempDirectory("nas-source-closure-secondary-");
        Path sentinel = nasRoot.resolve("sentinel.bin");
        Files.writeString(sentinel, "NAS bytes must remain unchanged");
        FileSnapshot sentinelBefore = snapshot(sentinel);
        try {
            long mappingId = insertMapping(jdbc, nasRoot);
            insertMapping(jdbc, secondaryNasRoot);
            long retireFileId = insertMissingFile(jdbc, mappingId, nasRoot, "retire.rvt");
            long referencedFileId = insertMissingFile(
                jdbc, mappingId, nasRoot, "referenced.rvt");
            long objectifiedFileId = insertMissingFile(
                jdbc, mappingId, nasRoot, "objectified.rvt");
            insertBusinessReference(jdbc, referencedFileId);
            long storageObjectId = insertActiveObject(jdbc, objectifiedFileId);
            insertActiveTicket(jdbc, objectifiedFileId);
            Instant completedAt = Instant.now().plusSeconds(10);
            insertCompleteScan(jdbc, nasRoot, completedAt);
            insertCompleteScan(jdbc, nasRoot, completedAt.plusSeconds(1));
            insertCompleteScan(jdbc, secondaryNasRoot, completedAt.plusSeconds(2));
            long scanTaskId = insertCompleteScan(
                jdbc, secondaryNasRoot, completedAt.plusSeconds(3));

            var captured = service.recordCompletedScanEvidence(new NasScanCompletedEvent(
                scanTaskId, List.of(1L), 1L, completedAt.plusSeconds(3), true, true));

            assertThat(captured.staleLedgerCandidateCount()).isEqualTo(2);
            long olderPendingItemId = duplicatePendingStaleLedgerEvidence(
                jdbc, retireFileId);
            long refreshScanTaskId = insertCompleteScan(
                jdbc, secondaryNasRoot, completedAt.plusSeconds(4));
            var refreshed = service.recordCompletedScanEvidence(new NasScanCompletedEvent(
                refreshScanTaskId, List.of(1L), 1L,
                completedAt.plusSeconds(4), true, true));
            assertThat(refreshed.staleLedgerCandidateCount()).isEqualTo(2);
            assertThat(jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM data_file_source_governance_items
                WHERE evidence_kind = 'STALE_UNREFERENCED_LEDGER'
                  AND governance_status = 'PENDING'
                  AND latest_scan_task_id = ?
                  AND binding_id IN (
                      SELECT id FROM data_file_source_bindings
                      WHERE file_id IN (?, ?)
                  )
                """, Integer.class,
                refreshScanTaskId, retireFileId, objectifiedFileId)).isEqualTo(2);
            assertThat(jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM data_file_source_governance_items
                WHERE id = ?
                  AND governance_status = 'RESOLVED'
                  AND disposition = 'SUPERSEDED'
                  AND applied_action = 'SUPERSEDED'
                """, Integer.class, olderPendingItemId)).isEqualTo(1);
            Map<String, Object> item = jdbc.queryForMap("""
                SELECT id, row_version
                FROM data_file_source_governance_items
                WHERE binding_id = (
                    SELECT id FROM data_file_source_bindings WHERE file_id = ?
                )
                  AND evidence_kind = 'STALE_UNREFERENCED_LEDGER'
                  AND governance_status = 'PENDING'
                """, retireFileId);
            transactions.executeWithoutResult(ignored -> service.applyStaleLedgerRetirement(
                ((Number) item.get("id")).longValue(),
                ((Number) item.get("row_version")).longValue(),
                1L,
                "isolated automatic stale-ledger closure"));
            Map<String, Object> objectifiedItem = jdbc.queryForMap("""
                SELECT id, row_version
                FROM data_file_source_governance_items
                WHERE binding_id = (
                    SELECT id FROM data_file_source_bindings WHERE file_id = ?
                )
                  AND evidence_kind = 'STALE_UNREFERENCED_LEDGER'
                  AND governance_status = 'PENDING'
                """, objectifiedFileId);
            transactions.executeWithoutResult(ignored -> service.applyStaleLedgerRetirement(
                ((Number) objectifiedItem.get("id")).longValue(),
                ((Number) objectifiedItem.get("row_version")).longValue(),
                1L,
                "isolated object-retaining stale-ledger closure"));

            long backlogPendingItemId = duplicatePendingStaleLedgerEvidence(
                jdbc, retireFileId);
            long backlogCleanupScanTaskId = insertCompleteScan(
                jdbc, secondaryNasRoot, completedAt.plusSeconds(5));
            service.recordCompletedScanEvidence(new NasScanCompletedEvent(
                backlogCleanupScanTaskId, List.of(1L), 1L,
                completedAt.plusSeconds(5), true, true));
            assertThat(jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM data_file_source_governance_items
                WHERE id = ?
                  AND governance_status = 'RESOLVED'
                  AND disposition = 'SUPERSEDED'
                  AND applied_action = 'SUPERSEDED'
                """, Integer.class, backlogPendingItemId)).isEqualTo(1);

            assertRetired(jdbc, retireFileId);
            assertRetired(jdbc, objectifiedFileId);
            Map<String, Object> recoveryExecution = jdbc.queryForMap("""
                SELECT execution.id, execution.row_version
                FROM data_file_source_governance_executions execution
                JOIN data_file_source_governance_items item
                  ON item.id = execution.governance_item_id
                JOIN data_file_source_bindings binding
                  ON binding.id = item.binding_id
                WHERE binding.file_id = ?
                  AND execution.action = 'AUTO_RETIRE_STALE_LEDGER'
                  AND execution.status = 'SUCCEEDED'
                ORDER BY execution.id DESC
                LIMIT 1
                """, objectifiedFileId);
            transactions.executeWithoutResult(ignored ->
                service.restoreStaleLedgerRetirement(
                    ((Number) recoveryExecution.get("id")).longValue(),
                    ((Number) recoveryExecution.get("row_version")).longValue(),
                    1L,
                    "isolated recovery-window restore"));
            assertRestoredMissing(jdbc, objectifiedFileId);
            assertUnchangedMissing(jdbc, referencedFileId);
            assertThat(jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM data_file_source_governance_items
                WHERE evidence_kind = 'STALE_UNREFERENCED_LEDGER'
                  AND binding_id IN (
                      SELECT id FROM data_file_source_bindings
                      WHERE file_id = ?
                  )
                """, Integer.class, referencedFileId)).isZero();
            assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM data_storage_objects
                WHERE id = ? AND deleted = 0 AND storage_state = 'OBJECT_STORED'
                """, Integer.class, storageObjectId)).isEqualTo(1);
            assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM data_file_object_versions
                WHERE file_id = ? AND storage_object_id = ?
                  AND active = 1 AND deleted = 0
                """, Integer.class, objectifiedFileId, storageObjectId)).isEqualTo(1);
            assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM data_file_access_tickets
                WHERE file_id = ? AND status = 'REVOKED'
                """, Integer.class, objectifiedFileId)).isEqualTo(1);
            assertThat(snapshot(sentinel)).isEqualTo(sentinelBefore);
            assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("91");
            verify(audit, times(2)).record(
                eq(1L),
                eq("data-steward"),
                eq("storage.file-source-governance.stale-ledger.auto-retire"),
                eq("FILE_SOURCE_GOVERNANCE_ITEM"),
                anyString(),
                eq(1L),
                any());
            verify(audit).record(
                eq(1L),
                eq("data-steward"),
                eq("storage.file-source-governance.stale-ledger.restore"),
                eq("FILE_SOURCE_GOVERNANCE_EXECUTION"),
                anyString(),
                eq(1L),
                any());
        } finally {
            Files.deleteIfExists(sentinel);
            Files.deleteIfExists(nasRoot);
            Files.deleteIfExists(secondaryNasRoot);
        }
    }

    private static long insertMapping(JdbcTemplate jdbc, Path nasRoot) {
        jdbc.update("""
            INSERT INTO data_asset_project_path_mappings (
                project_id, provider_code, nas_path, match_strategy, enabled,
                sort_order, created_by, updated_by
            ) VALUES (1, 'NAS', ?, 'PREFIX', 1, 0, 1, 1)
            """, nasRoot.toString());
        return requiredLong(jdbc, """
            SELECT id FROM data_asset_project_path_mappings
            WHERE project_id = 1 AND nas_path = ? AND deleted = 0
            """, nasRoot.toString());
    }

    private static long insertMissingFile(
        JdbcTemplate jdbc,
        long mappingId,
        Path nasRoot,
        String fileName
    ) {
        String assetUuid = UUID.randomUUID().toString();
        String locator = nasRoot.resolve(fileName).toString();
        String digest = sha256(locator);
        jdbc.update("""
            INSERT INTO data_file_resources (
                asset_uuid, project_id, original_name, file_kind, mime_type,
                size_bytes, storage_uri, logical_path, storage_provider,
                storage_key, source_path_digest, source_type, source_state,
                source_missing_count, version_no, process_status, review_status,
                created_by, updated_by
            ) VALUES (?, 1, ?, 'MODEL', 'application/octet-stream', 1024,
                ?, ?, 'NAS', ?, ?, 'NAS_SCAN', 'SOURCE_MISSING_CONFIRMED',
                3, 'V1', 'PENDING', 'PENDING', 1, 1)
            """, assetUuid, fileName, "nas://missing/" + assetUuid,
            fileName, locator, digest);
        long fileId = requiredLong(jdbc, """
            SELECT id FROM data_file_resources
            WHERE asset_uuid = ? AND deleted = 0
            """, assetUuid);
        jdbc.update("""
            INSERT INTO data_file_source_bindings (
                file_id, asset_uuid, project_id, mapping_id, source_provider,
                source_locator, source_path_digest, size_bytes,
                source_mtime_millis, source_state, authority_mode,
                content_state, stable_observation_count, missing_count,
                created_by, updated_by
            ) VALUES (?, ?, 1, ?, 'NAS', ?, ?, 1024, 0,
                'SOURCE_MISSING_CONFIRMED', 'NAS_SOURCE', 'SOURCE_BLOCKED',
                0, 3, 1, 1)
            """, fileId, assetUuid, mappingId, locator, digest);
        return fileId;
    }

    private static void insertBusinessReference(JdbcTemplate jdbc, long fileId) {
        jdbc.update("""
            INSERT INTO data_file_ownership_assignments (
                project_id, file_id, node_key, node_label, node_path,
                ownership_type, status, confidence, source, created_by, updated_by
            ) VALUES (1, ?, ?, 'isolated', '/isolated', 'FILE',
                'CONFIRMED', 'HIGH', 'MANUAL', 1, 1)
            """, fileId, "isolated-" + fileId);
    }

    private static long insertActiveObject(JdbcTemplate jdbc, long fileId) {
        String objectKey = "isolated/" + UUID.randomUUID();
        jdbc.update("""
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, checksum, size_bytes,
                storage_state, migration_status, created_by, updated_by
            ) VALUES ('MINIO', 'isolated', ?, ?, 1024,
                'OBJECT_STORED', 'COMPLETED', 1, 1)
            """, objectKey, "a".repeat(64));
        long objectId = requiredLong(jdbc, """
            SELECT id FROM data_storage_objects
            WHERE provider = 'MINIO' AND object_key = ? AND deleted = 0
            """, objectKey);
        jdbc.update("""
            INSERT INTO data_file_object_versions (
                file_id, storage_object_id, version_no, active, storage_state,
                migration_status, checksum, size_bytes, created_by, updated_by
            ) VALUES (?, ?, 'V1', 1, 'OBJECT_STORED', 'COMPLETED', ?, 1024, 1, 1)
            """, fileId, objectId, "a".repeat(64));
        return objectId;
    }

    private static void insertActiveTicket(JdbcTemplate jdbc, long fileId) {
        jdbc.update("""
            INSERT INTO data_file_access_tickets (
                ticket, file_id, project_id, user_id, action, status, expires_at
            ) VALUES (?, ?, 1, 1, 'DOWNLOAD', 'ACTIVE', DATE_ADD(NOW(), INTERVAL 1 HOUR))
            """, "isolated-ticket-" + UUID.randomUUID(), fileId);
    }

    private static long duplicatePendingStaleLedgerEvidence(
        JdbcTemplate jdbc,
        long fileId
    ) {
        String evidenceHash = sha256("legacy-evidence-" + UUID.randomUUID());
        String aggregationKey = sha256("legacy-aggregation-" + UUID.randomUUID());
        jdbc.update("""
            INSERT INTO data_file_source_governance_items (
                project_id, mapping_id, binding_id, observed_path_digest,
                candidate_identity_hash, evidence_kind,
                candidate_binding_ids_json, observed_size_bytes,
                observed_mtime_millis, observed_quick_fingerprint,
                observed_checksum, stable_observation_count,
                latest_scan_task_id, latest_scan_candidate_id,
                last_evidence_at, governance_status, evidence_hash,
                rule_version, aggregation_key, disposition, confidence,
                created_by, updated_by
            )
            SELECT item.project_id, item.mapping_id, item.binding_id,
                   item.observed_path_digest, item.candidate_identity_hash,
                   item.evidence_kind, item.candidate_binding_ids_json,
                   item.observed_size_bytes, item.observed_mtime_millis,
                   item.observed_quick_fingerprint, item.observed_checksum,
                   item.stable_observation_count, item.latest_scan_task_id,
                   item.latest_scan_candidate_id, item.last_evidence_at,
                   'PENDING', ?, item.rule_version, ?,
                   'AUTO_APPLY_ELIGIBLE', 'HIGH', 1, 1
            FROM data_file_source_governance_items item
            JOIN data_file_source_bindings binding
              ON binding.id = item.binding_id
            WHERE binding.file_id = ?
              AND item.evidence_kind = 'STALE_UNREFERENCED_LEDGER'
              AND item.deleted = 0
            ORDER BY item.id DESC
            LIMIT 1
            """, evidenceHash, aggregationKey, fileId);
        return requiredLong(jdbc, """
            SELECT id FROM data_file_source_governance_items
            WHERE project_id = 1 AND evidence_hash = ? AND deleted = 0
            """, evidenceHash);
    }

    private static long insertCompleteScan(
        JdbcTemplate jdbc,
        Path nasRoot,
        Instant completedAt
    ) {
        jdbc.update("""
            INSERT INTO data_asset_scan_tasks (
                root_code, root_path, project_id, project_code, `recursive`,
                status, progress_message, total_scanned, auto_ingested,
                pending_review, failed_count, cancel_requested,
                skipped_low_value, skipped_directories, scan_report_json,
                started_at, completed_at, created_by, updated_by
            ) VALUES ('ISOLATED', ?, 1, 'SAMPLE-MEP-001', 1,
                'SUCCEEDED', 'complete', 1, 0, 0, 0, 0, 0, 0,
                JSON_OBJECT('sourceStateGateApplied', true),
                ?, ?, 1, 1)
            """, nasRoot.toString(), completedAt, completedAt);
        return requiredLong(jdbc, """
            SELECT id FROM data_asset_scan_tasks
            WHERE root_code = 'ISOLATED' AND root_path = ? AND project_id = 1
            ORDER BY id DESC LIMIT 1
            """, nasRoot.toString());
    }

    private static void assertRetired(JdbcTemplate jdbc, long fileId) {
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*) FROM data_file_resources
            WHERE id = ? AND deleted = 1 AND delete_token = id
              AND source_state = 'SOURCE_RETIRED'
            """, Integer.class, fileId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*) FROM data_file_source_bindings
            WHERE file_id = ? AND deleted = 0
              AND source_state = 'SOURCE_RETIRED'
              AND content_state = 'SOURCE_BLOCKED'
            """, Integer.class, fileId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*) FROM data_file_source_governance_executions execution
            JOIN data_file_source_governance_items item
              ON item.id = execution.governance_item_id
            WHERE item.binding_id = (
                SELECT id FROM data_file_source_bindings WHERE file_id = ?
            )
              AND execution.action = 'AUTO_RETIRE_STALE_LEDGER'
              AND execution.status = 'SUCCEEDED'
            """, Integer.class, fileId)).isEqualTo(1);
    }

    private static void assertUnchangedMissing(JdbcTemplate jdbc, long fileId) {
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*) FROM data_file_resources
            WHERE id = ? AND deleted = 0
              AND source_state = 'SOURCE_MISSING_CONFIRMED'
            """, Integer.class, fileId)).isEqualTo(1);
    }

    private static void assertRestoredMissing(JdbcTemplate jdbc, long fileId) {
        assertUnchangedMissing(jdbc, fileId);
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*) FROM data_file_source_bindings
            WHERE file_id = ? AND deleted = 0
              AND source_state = 'SOURCE_MISSING_CONFIRMED'
              AND content_state = 'SOURCE_BLOCKED'
            """, Integer.class, fileId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM data_file_source_governance_executions execution
            JOIN data_file_source_governance_items item
              ON item.id = execution.governance_item_id
            JOIN data_file_source_bindings binding
              ON binding.id = item.binding_id
            WHERE binding.file_id = ?
              AND execution.action = 'AUTO_RETIRE_STALE_LEDGER'
              AND execution.status = 'ROLLED_BACK'
              AND execution.rolled_back_at IS NOT NULL
            """, Integer.class, fileId)).isEqualTo(1);
    }

    private static String latestSuccessfulVersion(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
            SELECT version FROM flyway_schema_history
            WHERE success = 1 AND version IS NOT NULL
            ORDER BY installed_rank DESC LIMIT 1
            """, String.class);
    }

    private static long requiredLong(JdbcTemplate jdbc, String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        if (value == null) {
            throw new IllegalStateException("Expected numeric query result");
        }
        return value;
    }

    private static FileSnapshot snapshot(Path path) throws Exception {
        return new FileSnapshot(
            Files.size(path),
            Files.getLastModifiedTime(path).toMillis(),
            sha256(Files.readAllBytes(path)));
    }

    private static String sha256(String value) {
        return sha256(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private record FileSnapshot(long size, long modifiedAt, String checksum) {
    }
}
