package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.fasterxml.jackson.annotation.JsonValue;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupNasProofService.VerifiedNasProof;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Server-private reference evidence, never an object-store deletion authority.
 * The owner supplies the key fence and live NAS proof; this component does no source or SDK I/O.
 */
@Component
final class NasCopyCleanupReferenceInspector {
    private static final int MAX_MIGRATION_ROWS = 10000;
    private static final int RAW_PAGE_SIZE = 256;
    private static final List<RawScan> RAW_SCANS = List.of(
        new RawScan("data_file_resources", "id", "storage_provider,storage_uri,storage_key", false),
        new RawScan("mobile_upload_object_artifacts", "id", "provider,bucket,object_key", false),
        new RawScan("data_nas_intake_inventory", "run_handle", "manifest_bucket,manifest_object_key", true),
        new RawScan("data_file_delivery_cache_entries", "id", "cache_provider,provider_object_ref", false),
        new RawScan("data_file_source_bindings", "id", "source_provider,source_locator", false));
    private static final Set<String> RAW_COLUMNS = Set.of(
        "data_file_resources.storage_uri", "data_file_resources.storage_key", "data_file_resources.storage_provider",
        "data_storage_objects.bucket", "data_storage_objects.object_key",
        "mobile_upload_object_artifacts.bucket", "mobile_upload_object_artifacts.object_key", "mobile_upload_object_artifacts.provider",
        "data_nas_intake_inventory.manifest_bucket", "data_nas_intake_inventory.manifest_object_key",
        "data_file_delivery_cache_entries.provider_object_ref", "data_file_delivery_cache_entries.cache_provider",
        "data_file_source_bindings.source_locator", "data_file_source_bindings.source_provider",
        "data_nas_copy_cleanup_items.bucket", "data_nas_copy_cleanup_items.object_key",
        "data_nas_copy_key_fences.bucket", "data_nas_copy_key_fences.object_key");
    private static final List<Reference> REFERENCES = List.of(
        new Reference("data_file_object_versions", "storage_object_id", "fk_file_object_storage_object"),
        new Reference("data_object_migration_tasks", "target_object_id", "fk_object_migration_target_object"),
        new Reference("data_file_derivatives", "storage_object_id", "fk_file_derivative_storage_object"),
        new Reference("data_preview_artifacts", "storage_object_id", "fk_preview_artifact_storage_object"),
        new Reference("mobile_employee_avatars", "storage_object_id", "fk_mobile_avatar_storage_object"),
        new Reference("collab_model_upload_sessions", "staging_object_id", "fk_collab_upload_staging_object"),
        new Reference("visualization_conversion_attempts", "output_glb_object_id", "fk_conversion_attempt_glb_object"),
        new Reference("visualization_conversion_attempts", "thumbnail_object_id", "fk_conversion_attempt_thumbnail_object"),
        new Reference("data_file_upload_entries", "staging_storage_object_id", "fk_file_upload_entry_staging_object"),
        new Reference("data_file_upload_parts", "storage_object_id", "fk_file_upload_part_storage_object"),
        new Reference("data_file_upload_cleanup_tasks", "storage_object_id", "fk_file_upload_cleanup_storage_object"),
        new Reference("data_objectification_job_items", "storage_object_id", "fk_objectification_item_storage_object"),
        new Reference("visualization_bim_lw_jobs", "source_storage_object_id", "fk_bim_lw_job_source_storage"),
        new Reference("visualization_bim_lw_artifact_sets", "source_storage_object_id", "fk_bim_lw_artifact_source_storage"),
        new Reference("data_project_storage_workspaces", "marker_storage_object_id", "fk_project_storage_workspace_marker"),
        new Reference("data_collaboration_file_tasks", "result_storage_object_id", "fk_collab_file_task_result_storage"),
        new Reference("data_collaboration_file_task_items", "result_storage_object_id", "fk_collab_file_task_item_result_storage"),
        new Reference("data_collaboration_file_task_artifacts", "storage_object_id", "fk_collab_file_task_artifact_storage"),
        new Reference("data_file_thumbnail_bindings", "thumbnail_storage_object_id", "fk_file_thumbnail_object"),
        new Reference("data_file_thumbnail_access_tickets", "thumbnail_storage_object_id", "fk_file_thumbnail_ticket_object"),
        new Reference("visualization_bim_lw_artifact_sets", "manifest_storage_object_id", "fk_bim_lw_artifact_manifest"),
        new Reference("visualization_bim_lw_artifact_slots", "storage_object_id", "fk_bim_lw_artifact_slot_object"),
        new Reference("data_nas_copy_cleanup_items", "storage_object_id", "fk_nas_copy_item_object"),
        // Real W3 V114 is required, never synthesized or treated as optional in C.
        new Reference("data_file_content_evidence", "storage_object_id", "fk_content_evidence_object")
    );
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    NasCopyCleanupReferenceInspector(NamedParameterJdbcTemplate jdbc, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.clock = Objects.requireNonNull(clock);
    }

    Inspection inspect(long projectId, long fileId, NasCopyCleanupObjectPort.Target target,
        Instant cutoff, String ownItemHandle, VerifiedNasProof proof) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            return new Inspection("NAS_COPY_TRANSACTION_REQUIRED");
        }
        if (!Integer.valueOf(Connection.TRANSACTION_READ_COMMITTED).equals(
            TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) {
            return new Inspection("NAS_COPY_READ_COMMITTED_REQUIRED");
        }
        try {
            var dataSource = jdbc.getJdbcTemplate().getDataSource();
            if (dataSource == null || !TransactionSynchronizationManager.hasResource(dataSource)) {
                return new Inspection("NAS_COPY_TRANSACTION_REQUIRED");
            }
            Boolean isolated = jdbc.getJdbcTemplate().execute((ConnectionCallback<Boolean>) connection ->
                DataSourceUtils.isConnectionTransactional(DataSourceUtils.getTargetConnection(connection), dataSource)
                    && !connection.getAutoCommit() && connection.getTransactionIsolation() == Connection.TRANSACTION_READ_COMMITTED);
            if (!Boolean.TRUE.equals(isolated)) return new Inspection("NAS_COPY_READ_COMMITTED_REQUIRED");
            if (!referenceCatalogMatches()) return new Inspection("NAS_COPY_REFERENCE_CATALOG_CHANGED");
            if (!rawCatalogMatches()) return new Inspection("NAS_COPY_RAW_CATALOG_CHANGED");
            if (!rawScanCatalogMatches()) return new Inspection("NAS_COPY_RAW_SCAN_CATALOG_CHANGED");
            if (projectId <= 0 || fileId <= 0 || target == null || cutoff == null || cutoff.isAfter(clock.instant())) {
                return new Inspection("NAS_COPY_INSPECTION_SCOPE_INVALID");
            }
            var objects = jdbc.queryForList("SELECT * FROM data_storage_objects WHERE id=:objectId",
                Map.of("objectId", target.storageObjectId()));
            if (objects.size() != 1 || !sameObject(objects.getFirst(), target, cutoff)) {
                return new Inspection("NAS_COPY_TARGET_CHANGED");
            }
            if (!jdbc.queryForList("""
                SELECT id FROM data_storage_objects WHERE id<>:objectId
                  AND CAST(bucket AS BINARY)=CAST(:bucket AS BINARY)
                  AND CAST(object_key AS BINARY)=CAST(:objectKey AS BINARY) LIMIT 1
                """, Map.of("objectId", target.storageObjectId(), "bucket", target.bucket(), "objectKey", target.objectKey())).isEmpty()) {
                return new Inspection("NAS_COPY_SHARED_PHYSICAL_KEY");
            }
            for (var reference : REFERENCES) {
                if (reference.table().equals("data_object_migration_tasks")
                    || reference.table().equals("data_nas_copy_cleanup_items")) continue;
                // Identifiers come only from REFERENCES, never from the metadata result.
                if (!jdbc.queryForList("SELECT 1 AS present FROM " + reference.table() + " WHERE "
                    + reference.column() + "=:objectId LIMIT 1", Map.of("objectId", target.storageObjectId())).isEmpty()) {
                    return new Inspection("NAS_COPY_REFERENCE_PRESENT");
                }
            }
            for (String query : List.of(
                "SELECT 1 AS present FROM data_objectification_job_items WHERE file_id=:fileId LIMIT 1",
                "SELECT 1 AS present FROM visualization_conversion_jobs WHERE file_id=:fileId LIMIT 1",
                "SELECT 1 AS present FROM visualization_bim_lw_jobs WHERE file_id=:fileId LIMIT 1",
                "SELECT 1 AS present FROM data_file_derivatives WHERE file_id=:fileId LIMIT 1",
                "SELECT 1 AS present FROM data_preview_artifacts WHERE file_id=:fileId LIMIT 1",
                "SELECT 1 AS present FROM data_collaboration_file_task_items WHERE source_file_id=:fileId OR result_file_id=:fileId LIMIT 1")) {
                if (!jdbc.queryForList(query, Map.of("fileId", fileId)).isEmpty()) return new Inspection("NAS_COPY_REFERENCE_PRESENT");
            }
            String rawReason = rawReferenceReason(target);
            if (rawReason != null) return new Inspection(rawReason);
            var cleanupItems = jdbc.queryForList("""
                SELECT item.*,plan.project_id FROM data_nas_copy_cleanup_items item
                LEFT JOIN data_nas_copy_cleanup_plans plan ON plan.plan_handle=item.plan_handle
                WHERE item.storage_object_id=:objectId OR (CAST(item.bucket AS BINARY)=CAST(:bucket AS BINARY)
                    AND CAST(item.object_key AS BINARY)=CAST(:objectKey AS BINARY)) LIMIT 10001
                """, Map.of("objectId", target.storageObjectId(), "bucket", target.bucket(), "objectKey", target.objectKey()));
            if (cleanupItems.size() > 10000) return new Inspection("NAS_COPY_REFERENCE_SCAN_INCOMPLETE");
            cleanupItems = cleanupItems.stream().filter(item -> !NasCopyCleanupPolicy.isUnissuedRetained(item)).toList();
            if (ownItemHandle == null && !cleanupItems.isEmpty()) return new Inspection("NAS_COPY_OTHER_CLEANUP_REFERENCE");
            if (ownItemHandle != null && (cleanupItems.size() != 1
                || !ownItemMatches(cleanupItems.getFirst(), ownItemHandle, projectId, fileId, target, objects.getFirst(), proof))) {
                return new Inspection("NAS_COPY_OWNER_ITEM_MISMATCH");
            }
            if (!terminalMigrationProof(projectId, fileId, target, objects.getFirst(), cutoff)) {
                return new Inspection("NAS_COPY_MIGRATION_PROVENANCE_UNPROVEN");
            }
            if (proof == null) return new Inspection("NAS_COPY_SOURCE_PROOF_REQUIRED");
            if (!currentSourceProof(projectId, fileId, target, objects.getFirst(), proof)) {
                return new Inspection("NAS_COPY_SOURCE_PROOF_REJECTED");
            }
            var reread = jdbc.queryForList("SELECT * FROM data_storage_objects WHERE id=:objectId",
                Map.of("objectId", target.storageObjectId()));
            if (reread.size() != 1 || !objects.getFirst().equals(reread.getFirst())) {
                return new Inspection("NAS_COPY_TARGET_CHANGED");
            }
            if (!referenceCatalogMatches() || !rawCatalogMatches()) return new Inspection("NAS_COPY_REFERENCE_CATALOG_CHANGED");
            if (!rawScanCatalogMatches()) return new Inspection("NAS_COPY_RAW_SCAN_CATALOG_CHANGED");
            return new Inspection("NAS_COPY_REFERENCES_CLEAR");
        } catch (RuntimeException unavailable) {
            return new Inspection("NAS_COPY_REFERENCE_INSPECTION_UNAVAILABLE");
        }
    }

    private static boolean ownItemMatches(Map<String, Object> row, String ownItemHandle, long projectId, long fileId,
        NasCopyCleanupObjectPort.Target target, Map<String, Object> object, VerifiedNasProof proof) {
        return proof != null && ownItemHandle.matches("nci_[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
            && ownItemHandle.equals(text(row, "item_handle")) && Long.valueOf(projectId).equals(number(row.get("project_id")))
            && Long.valueOf(fileId).equals(number(row.get("file_id")))
            && Long.valueOf(target.storageObjectId()).equals(number(row.get("storage_object_id")))
            && target.provider().equals(text(row, "provider")) && sameKey(target, text(row, "bucket"), text(row, "object_key"))
            && target.versionId().equals(text(row, "physical_version")) && target.etag().equals(text(row, "etag"))
            && target.checksum().equals(text(row, "checksum")) && Long.valueOf(target.sizeBytes()).equals(number(row.get("size_bytes")))
            && Long.valueOf(proof.sourceBindingId()).equals(number(row.get("source_binding_id")))
            && Long.valueOf(proof.sourceRowVersion()).equals(number(row.get("source_row_version")))
            && Long.valueOf(proof.sourceMtimeMillis()).equals(number(row.get("source_mtime_millis")))
            && digest(proof.sourceLocatorDigest()) && proof.sourceLocatorDigest().equals(text(row, "source_uri_digest"))
            && object.get("source_path_digest").equals(row.get("source_path_digest"))
            && target.keyDigest().equals(text(row, "key_digest")) && target.physicalDigest().equals(text(row, "physical_digest"))
            && Objects.equals(instant(object.get("created_at")), instant(row.get("object_created_at")))
            && Objects.equals(instant(object.get("updated_at")), instant(row.get("object_updated_at")))
            && Set.of("READY", "DELETE_REQUESTED", "OUTCOME_UNKNOWN").contains(text(row, "status") == null ? "" : text(row, "status"));
    }

    private boolean currentSourceProof(long projectId, long fileId, NasCopyCleanupObjectPort.Target target,
        Map<String, Object> object, VerifiedNasProof proof) {
        Instant observed = proof.observedAt();
        Instant now = clock.instant();
        if (observed == null || observed.isAfter(now) || observed.isBefore(now.minusSeconds(300))
            || proof.sourceBindingId() <= 0 || proof.sourceRowVersion() < 0 || proof.sourceMtimeMillis() < 0
            || proof.sizeBytes() != target.sizeBytes() || !target.checksum().equals(proof.checksum())) return false;
        // The proof owner performs SQL-only locking rereads; never invoke its NAS rehash here.
        proof.requireDatabaseSnapshotCurrent();
        var bindings = jdbc.queryForList("""
            SELECT source.id,source.project_id,source.file_id,source.row_version,source.size_bytes,
                   source.source_mtime_millis,source.checksum,source.source_path_digest,source.source_provider,
                   source.source_state,source.authority_mode,source.deleted,source.delete_token,
                   file.checksum AS current_file_checksum
            FROM data_file_source_bindings source
            JOIN data_file_resources file ON file.id=source.file_id AND file.project_id=source.project_id
            WHERE source.file_id=:fileId OR source.id=:bindingId LIMIT 2
            """, Map.of("fileId", fileId, "bindingId", proof.sourceBindingId()));
        if (bindings.size() != 1) return false;
        var row = bindings.getFirst();
        return Long.valueOf(proof.sourceBindingId()).equals(number(row.get("id")))
            && Long.valueOf(projectId).equals(number(row.get("project_id")))
            && Long.valueOf(fileId).equals(number(row.get("file_id")))
            && Long.valueOf(proof.sourceRowVersion()).equals(number(row.get("row_version")))
            && Long.valueOf(proof.sizeBytes()).equals(number(row.get("size_bytes")))
            && Long.valueOf(proof.sourceMtimeMillis()).equals(number(row.get("source_mtime_millis")))
            && target.checksum().equals(text(row, "checksum")) && target.checksum().equals(text(row, "current_file_checksum"))
            && object.get("source_path_digest").equals(row.get("source_path_digest"))
            && "NAS".equals(text(row, "source_provider")) && "SOURCE_ACTIVE".equals(text(row, "source_state"))
            && "NAS_SOURCE".equals(text(row, "authority_mode")) && Long.valueOf(0).equals(number(row.get("deleted")))
            && Long.valueOf(0).equals(number(row.get("delete_token")));
    }

    private boolean terminalMigrationProof(long projectId, long fileId, NasCopyCleanupObjectPort.Target target,
        Map<String, Object> object, Instant cutoff) {
        var rows = jdbc.queryForList("""
            SELECT task_batch_id,project_id,file_id,target_object_id,source_provider,target_provider,source_uri_digest,
                   source_path_digest,migration_status,storage_state,created_at,started_at,completed_at,
                   last_verified_at,updated_at
            FROM data_object_migration_tasks WHERE target_object_id=:objectId OR file_id=:fileId
                OR source_uri_digest=:uriDigest OR source_path_digest=:pathDigest LIMIT 10001
            """, Map.of("objectId", target.storageObjectId(), "fileId", fileId,
                "uriDigest", object.get("source_uri_digest"), "pathDigest", object.get("source_path_digest")));
        if (rows.isEmpty() || rows.size() > MAX_MIGRATION_ROWS) return false;
        for (var row : rows) {
            if (!Long.valueOf(projectId).equals(number(row.get("project_id")))
                || !Long.valueOf(fileId).equals(number(row.get("file_id")))
                || !Long.valueOf(target.storageObjectId()).equals(number(row.get("target_object_id")))
                || !"NAS".equals(text(row, "source_provider")) || !"MINIO".equals(text(row, "target_provider"))
                || !"COMPLETED".equals(text(row, "migration_status")) || !"OBJECT_STORED".equals(text(row, "storage_state"))
                || !object.get("source_uri_digest").equals(row.get("source_uri_digest"))
                || !object.get("source_path_digest").equals(row.get("source_path_digest"))
                || !beforeCutoff(row, cutoff, "created_at", "started_at", "completed_at", "last_verified_at", "updated_at")
                || instant(row.get("created_at")).isAfter(instant(row.get("started_at")))
                || instant(row.get("started_at")).isAfter(instant(row.get("completed_at")))
                || instant(row.get("completed_at")).isAfter(instant(row.get("last_verified_at")))
                || instant(row.get("completed_at")).isAfter(instant(row.get("updated_at")))) return false;
            if (row.get("task_batch_id") != null && !terminalBatch(number(row.get("task_batch_id")), projectId, cutoff)) return false;
        }
        return true;
    }

    private boolean terminalBatch(Long batchId, long projectId, Instant cutoff) {
        if (batchId == null || batchId <= 0) return false;
        var rows = jdbc.queryForList("""
            SELECT project_id,target_provider,task_status,storage_state,created_at,started_at,completed_at,updated_at
            FROM data_object_migration_task_batches WHERE id=:batchId LIMIT 2
            """, Map.of("batchId", batchId));
        if (rows.size() != 1) return false;
        var row = rows.getFirst();
        return Long.valueOf(projectId).equals(number(row.get("project_id"))) && "MINIO".equals(text(row, "target_provider"))
            && "COMPLETED".equals(text(row, "task_status")) && "OBJECT_STORED".equals(text(row, "storage_state"))
            && beforeCutoff(row, cutoff, "created_at", "started_at", "completed_at", "updated_at")
            && !instant(row.get("created_at")).isAfter(instant(row.get("started_at")))
            && !instant(row.get("started_at")).isAfter(instant(row.get("completed_at")))
            && !instant(row.get("completed_at")).isAfter(instant(row.get("updated_at")));
    }

    private static boolean sameObject(Map<String, Object> row, NasCopyCleanupObjectPort.Target target, Instant cutoff) {
        return Long.valueOf(target.storageObjectId()).equals(number(row.get("id")))
            && target.provider().equals(text(row, "provider")) && sameKey(target, text(row, "bucket"), text(row, "object_key"))
            && target.versionId().equals(text(row, "object_version")) && target.etag().equals(text(row, "etag"))
            && target.checksum().equals(text(row, "checksum")) && Long.valueOf(target.sizeBytes()).equals(number(row.get("size_bytes")))
            && "NAS".equals(text(row, "source_provider")) && "OBJECT_STORED".equals(text(row, "storage_state"))
            && "COMPLETED".equals(text(row, "migration_status")) && Long.valueOf(0).equals(number(row.get("deleted")))
            && Long.valueOf(0).equals(number(row.get("delete_token"))) && digest(text(row, "source_uri_digest"))
            && digest(text(row, "source_path_digest")) && beforeCutoff(row, cutoff, "created_at", "updated_at", "last_verified_at");
    }

    private static boolean digest(String value) { return value != null && value.matches("[0-9a-f]{64}"); }

    private static boolean beforeCutoff(Map<String, Object> row, Instant cutoff, String... fields) {
        for (String field : fields) {
            Instant instant = instant(row.get(field));
            if (instant == null || instant.isAfter(cutoff)) return false;
        }
        return true;
    }

    private static Instant instant(Object value) {
        return value instanceof Timestamp timestamp ? timestamp.toInstant() : value instanceof Instant instant ? instant : null;
    }

    private boolean rawCatalogMatches() {
        var rows = jdbc.queryForList("""
            SELECT c.TABLE_NAME AS table_name,c.COLUMN_NAME AS column_name
            FROM information_schema.COLUMNS c
            JOIN information_schema.TABLES t ON t.TABLE_SCHEMA=c.TABLE_SCHEMA AND t.TABLE_NAME=c.TABLE_NAME
            WHERE c.TABLE_SCHEMA=DATABASE() AND t.TABLE_TYPE='BASE TABLE' AND (
                c.COLUMN_NAME REGEXP '(^|_)(bucket|object_key|uri|locator|storage_key|provider_object_ref)$'
                OR (c.TABLE_NAME='data_file_resources' AND c.COLUMN_NAME='storage_provider')
                OR (c.TABLE_NAME='mobile_upload_object_artifacts' AND c.COLUMN_NAME='provider')
                OR (c.TABLE_NAME='data_file_delivery_cache_entries' AND c.COLUMN_NAME='cache_provider')
                OR (c.TABLE_NAME='data_file_source_bindings' AND c.COLUMN_NAME='source_provider'))
            """, Map.of());
        Set<String> found = new HashSet<>();
        for (var row : rows) {
            if (!found.add(row.get("table_name") + "." + row.get("column_name"))) return false;
        }
        return RAW_COLUMNS.equals(found);
    }

    private boolean rawScanCatalogMatches() {
        String tables = RAW_SCANS.stream().map(scan -> "'" + scan.table() + "'")
            .collect(java.util.stream.Collectors.joining(","));
        var rows = jdbc.queryForList("""
            SELECT s.TABLE_NAME AS table_name,s.COLUMN_NAME AS column_name,s.INDEX_NAME AS index_name,
                   s.NON_UNIQUE AS non_unique,s.SEQ_IN_INDEX AS seq_in_index,s.SUB_PART AS sub_part,
                   s.INDEX_TYPE AS index_type,s.IS_VISIBLE AS is_visible,s.EXPRESSION AS expression,
                   c.DATA_TYPE AS data_type,c.COLUMN_TYPE AS column_type,c.IS_NULLABLE AS is_nullable,
                   c.CHARACTER_SET_NAME AS character_set_name,c.COLLATION_NAME AS collation_name,
                   c.CHARACTER_MAXIMUM_LENGTH AS character_maximum_length,c.EXTRA AS extra,t.ENGINE AS engine
            FROM information_schema.STATISTICS s
            JOIN information_schema.COLUMNS c ON c.TABLE_SCHEMA=s.TABLE_SCHEMA
                AND c.TABLE_NAME=s.TABLE_NAME AND c.COLUMN_NAME=s.COLUMN_NAME
            JOIN information_schema.TABLES t ON t.TABLE_SCHEMA=s.TABLE_SCHEMA AND t.TABLE_NAME=s.TABLE_NAME
            WHERE s.TABLE_SCHEMA=DATABASE() AND s.INDEX_NAME='PRIMARY' AND s.TABLE_NAME IN (
            """ + tables + ")", Map.of());
        Set<String> found = new HashSet<>();
        for (var row : rows) {
            var scan = RAW_SCANS.stream().filter(value -> value.table().equals(row.get("table_name")))
                .findFirst().orElse(null);
            if (scan == null || !found.add(scan.table()) || !scan.key().equals(row.get("column_name"))
                || !"PRIMARY".equals(row.get("index_name")) || !Long.valueOf(0).equals(number(row.get("non_unique")))
                || !Long.valueOf(1).equals(number(row.get("seq_in_index"))) || row.get("sub_part") != null
                || row.get("expression") != null || !"BTREE".equals(row.get("index_type"))
                || !"YES".equals(row.get("is_visible")) || !"NO".equals(row.get("is_nullable"))
                || !"InnoDB".equals(row.get("engine"))) return false;
            if (scan.textKey()) {
                if (!"char".equals(row.get("data_type")) || !"char(40)".equals(row.get("column_type"))
                    || !"ascii".equals(row.get("character_set_name")) || !"ascii_bin".equals(row.get("collation_name"))
                    || !Long.valueOf(40).equals(number(row.get("character_maximum_length")))
                    || !"".equals(row.get("extra"))) return false;
            } else if (!"bigint".equals(row.get("data_type"))
                || !Set.of("bigint", "bigint(20)").contains(text(row, "column_type") == null ? "" : text(row, "column_type"))
                || !"auto_increment".equals(row.get("extra"))) return false;
        }
        return found.size() == RAW_SCANS.size();
    }

    private String rawReferenceReason(NasCopyCleanupObjectPort.Target target) {
        // The caller's physical-key fence guards reference writers throughout this SQL-only scan.
        for (var scan : RAW_SCANS) {
            Object after = null;
            while (true) {
                var parameters = new HashMap<String, Object>();
                parameters.put("pageSize", RAW_PAGE_SIZE);
                if (after != null) parameters.put("after", after);
                // Every identifier is from RAW_SCANS, never from catalog rows or caller input.
                var page = jdbc.queryForList("SELECT " + scan.key() + " AS scan_key," + scan.projection()
                    + " FROM " + scan.table() + " WHERE 1=1"
                    + (after == null ? "" : " AND " + scan.key() + ">:after")
                    + " ORDER BY " + scan.key() + " LIMIT :pageSize", parameters);
                if (page.size() > RAW_PAGE_SIZE) return "NAS_COPY_REFERENCE_SCAN_INCOMPLETE";
                for (var row : page) {
                    Object key = scan.textKey() ? text(row, "scan_key") : number(row.get("scan_key"));
                    if (key == null || (scan.textKey() && !((String) key).matches("[!-~]{40}"))
                        || (after != null && (scan.textKey()
                            ? ((String) key).compareTo((String) after) <= 0
                            : ((Long) key).compareTo((Long) after) <= 0))) {
                        return "NAS_COPY_REFERENCE_SCAN_INCOMPLETE";
                    }
                    after = key;
                    String reason = rawRowReason(scan.table(), row, target);
                    if (reason != null) return reason;
                }
                if (page.size() < RAW_PAGE_SIZE) break;
            }
        }
        return null;
    }

    private static String rawRowReason(String table, Map<String, Object> row, NasCopyCleanupObjectPort.Target target) {
        if ("data_file_resources".equals(table)) {
            if (row.get("storage_uri") == null && row.get("storage_key") == null) return "NAS_COPY_RAW_LOCATOR_UNRESOLVED";
            String provider = text(row, "storage_provider");
            if (!Set.of("MINIO", "S3_COMPATIBLE", "NAS", "METADATA").contains(provider == null ? "" : provider)) {
                return "NAS_COPY_RAW_LOCATOR_UNRESOLVED";
            }
            for (String field : List.of("storage_uri", "storage_key")) {
                if (!nullableText(row, field)) return "NAS_COPY_RAW_LOCATOR_UNRESOLVED";
                String locator = text(row, field);
                if (locator == null) continue;
                if (locator.isEmpty()) return "NAS_COPY_RAW_LOCATOR_UNRESOLVED";
                if (locator.matches("object://asset/[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")) continue;
                if ("NAS".equals(provider) && nasLocator(locator)) continue;
                if (!minioProvider(provider)) return "NAS_COPY_RAW_LOCATOR_UNRESOLVED";
                String path = locator;
                if (path.startsWith("minio://")) path = path.substring(8);
                else if (path.startsWith("s3://")) path = path.substring(5);
                else if (path.startsWith("oss://")) path = path.substring(6);
                else if (path.contains("://")) return "NAS_COPY_RAW_LOCATOR_UNRESOLVED";
                int slash = path.indexOf('/');
                if (slash < 1 || slash == path.length() - 1) return "NAS_COPY_RAW_LOCATOR_UNRESOLVED";
                String bucket = path.substring(0, slash), key = path.substring(slash + 1);
                if (!exactRawKey(bucket, key)) return "NAS_COPY_RAW_LOCATOR_UNRESOLVED";
                if (sameKey(target, bucket, key)) return "NAS_COPY_RAW_REFERENCE_PRESENT";
            }
        } else if ("mobile_upload_object_artifacts".equals(table)) {
            if (!minioProvider(text(row, "provider")) || !exactRawKey(text(row, "bucket"), text(row, "object_key"))) {
                return "NAS_COPY_RAW_LOCATOR_UNRESOLVED";
            }
            if (sameKey(target, text(row, "bucket"), text(row, "object_key"))) return "NAS_COPY_RAW_REFERENCE_PRESENT";
        } else if ("data_nas_intake_inventory".equals(table)) {
            if (!nullableText(row, "manifest_bucket") || !nullableText(row, "manifest_object_key")) {
                return "NAS_COPY_RAW_LOCATOR_UNRESOLVED";
            }
            String bucket = text(row, "manifest_bucket"), key = text(row, "manifest_object_key");
            if (bucket == null && key == null) return null;
            if (!exactRawKey(bucket, key)) return "NAS_COPY_RAW_LOCATOR_UNRESOLVED";
            if (sameKey(target, bucket, key)) return "NAS_COPY_RAW_REFERENCE_PRESENT";
        } else if ("data_file_delivery_cache_entries".equals(table)) {
            if (!nullableText(row, "provider_object_ref")) return "NAS_COPY_RAW_LOCATOR_UNRESOLVED";
            String ref = text(row, "provider_object_ref");
            if (!"TENCENT_COS".equals(text(row, "cache_provider")) || (ref != null
                && (!ref.matches("[A-Za-z0-9._/-]+") || ref.contains("..") || ref.indexOf("/v1/") < 1))) {
                return "NAS_COPY_RAW_LOCATOR_UNRESOLVED";
            }
        } else if ("data_file_source_bindings".equals(table)) {
            String locator = text(row, "source_locator");
            if (!"NAS".equals(text(row, "source_provider")) || !nasLocator(locator)) return "NAS_COPY_RAW_LOCATOR_UNRESOLVED";
        }
        return null;
    }

    private static boolean minioProvider(String provider) {
        return "MINIO".equals(provider) || "S3_COMPATIBLE".equals(provider);
    }

    private static boolean nasLocator(String locator) {
        if (locator == null) return false;
        String path = locator.startsWith("nas://") ? locator.substring(6) : locator;
        return path.startsWith("/") && !path.startsWith("//") && path.length() > 1 && path.equals(path.trim())
            && !path.contains("://") && !path.contains("..") && StandardCharsets.UTF_8.newEncoder().canEncode(path)
            && path.codePoints().noneMatch(c -> Character.isISOControl(c) || "%?#\\".indexOf(c) >= 0);
    }

    private static boolean exactRawKey(String bucket, String key) {
        return bucket != null && bucket.matches("[A-Za-z0-9][A-Za-z0-9.-]{0,254}")
            && key != null && !key.isBlank() && key.equals(key.trim()) && !key.startsWith("/")
            && StandardCharsets.UTF_8.newEncoder().canEncode(key) && key.getBytes(StandardCharsets.UTF_8).length <= 1024
            && !key.contains("..") && key.codePoints().noneMatch(c -> Character.isISOControl(c) || "%?#\\".indexOf(c) >= 0);
    }

    private static boolean sameKey(NasCopyCleanupObjectPort.Target target, String bucket, String key) {
        return target.bucket().equals(bucket) && target.objectKey().equals(key);
    }

    private static String text(Map<String, Object> row, String field) {
        return row.get(field) instanceof String value ? value : null;
    }

    private static boolean nullableText(Map<String, Object> row, String field) {
        return row.get(field) == null || row.get(field) instanceof String;
    }

    private boolean referenceCatalogMatches() {
        String schema = jdbc.queryForObject("SELECT DATABASE()", Map.of(), String.class);
        if (schema == null || schema.isBlank()) return false;
        var rows = jdbc.queryForList("""
            SELECT TABLE_SCHEMA AS table_schema,TABLE_NAME AS table_name,COLUMN_NAME AS column_name,
                   CONSTRAINT_NAME AS constraint_name,REFERENCED_TABLE_SCHEMA AS referenced_table_schema,
                   REFERENCED_COLUMN_NAME AS referenced_column_name,ORDINAL_POSITION AS ordinal_position,
                   POSITION_IN_UNIQUE_CONSTRAINT AS position_in_unique_constraint
            FROM information_schema.KEY_COLUMN_USAGE
            WHERE REFERENCED_TABLE_SCHEMA=DATABASE() AND REFERENCED_TABLE_NAME='data_storage_objects'
            """, Map.of());
        Set<Reference> found = new HashSet<>();
        for (var row : rows) {
            if (!schema.equals(row.get("table_schema")) || !schema.equals(row.get("referenced_table_schema"))
                || !"id".equals(row.get("referenced_column_name"))
                || !Long.valueOf(1).equals(number(row.get("ordinal_position")))
                || !Long.valueOf(1).equals(number(row.get("position_in_unique_constraint")))) return false;
            var reference = new Reference((String) row.get("table_name"), (String) row.get("column_name"),
                (String) row.get("constraint_name"));
            if (!REFERENCES.contains(reference) || !found.add(reference)) return false;
        }
        return found.equals(new HashSet<>(REFERENCES));
    }

    private static Long number(Object value) {
        if (!(value instanceof Number)) return null;
        try { return new BigDecimal(value.toString()).longValueExact(); }
        catch (NumberFormatException | ArithmeticException invalid) { return null; }
    }
    private record Reference(String table, String column, String constraint) { }
    private record RawScan(String table, String key, String projection, boolean textKey) { }

    static final class Inspection {
        private final String reasonCode;
        private Inspection(String reasonCode) { this.reasonCode = reasonCode; }
        String reasonCode() { return reasonCode; }
        @JsonValue private Map<String, String> safeJson() { return Map.of("reasonCode", reasonCode); }
        @Override public String toString() { return "NasCopyCleanupInspection[" + reasonCode + "]"; }
    }

}
