package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;

import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.UUID;
import java.sql.Timestamp;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupNasProofService.VerifiedNasProof;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.Test;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class NasCopyCleanupReferenceInspectorTest {
    private static final Instant NOW = Instant.parse("2026-11-02T12:00:00Z");
    private static final String OWN = "nci_00000000-0000-0000-0000-000000000001";
    private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);

    @AfterEach void clearTransaction() {
        for (Object key : new ArrayList<>(TransactionSynchronizationManager.getResourceMap().keySet())) {
            TransactionSynchronizationManager.unbindResource(key);
        }
        TransactionSynchronizationManager.clear();
    }

    @Test
    void noTransactionRetainsWithoutQueryingOrExposingCoordinates() {
        var inspector = new NasCopyCleanupReferenceInspector(jdbc, Clock.fixed(NOW, ZoneOffset.UTC));
        var result = inspector.inspect(7, 9, target(), NOW.minusSeconds(60), null, null);
        assertThat(result.reasonCode()).isEqualTo("NAS_COPY_TRANSACTION_REQUIRED");
        assertThat(result.toString()).doesNotContain("private-bucket", "中文", "physical-version");
        verifyNoInteractions(jdbc);
    }

    @Test
    void unknownForeignKeyRetainsWithoutExecutingAnUnknownIdentifier() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(Connection.TRANSACTION_READ_COMMITTED);
        var classic = mock(JdbcTemplate.class);
        boundSource(classic);
        when(jdbc.getJdbcTemplate()).thenReturn(classic);
        when(classic.execute(any(ConnectionCallback.class))).thenReturn(true);
        when(jdbc.queryForObject("SELECT DATABASE()", Map.of(), String.class)).thenReturn("owned_schema");
        when(jdbc.queryForList(anyString(), any(Map.class))).thenReturn(List.of(Map.of(
            "table_schema", "owned_schema", "table_name", "unknown; DROP TABLE secrets",
            "column_name", "object_id", "constraint_name", "unknown_reference",
            "referenced_table_schema", "owned_schema", "referenced_column_name", "id",
            "ordinal_position", 1, "position_in_unique_constraint", 1)));
        var result = inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, null);
        assertThat(result.reasonCode()).isEqualTo("NAS_COPY_REFERENCE_CATALOG_CHANGED");
        assertThat(result.toString()).doesNotContain("unknown", "secrets", "DROP");
    }

    private NasCopyCleanupReferenceInspector inspector() {
        return new NasCopyCleanupReferenceInspector(jdbc, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @ParameterizedTest
    @ValueSource(strings = {"data_file_object_versions", "data_file_derivatives", "data_preview_artifacts",
        "data_objectification_job_items", "data_project_storage_workspaces", "visualization_bim_lw_jobs",
        "data_file_content_evidence"})
    void historicalSoftDeletedAndInactiveDirectReferencesAlwaysRetain(String table) {
        var fixture = new Fixture();
        fixture.references.put(table, List.of(Map.of("present", 1, "deleted", 1, "active", 0)));
        var result = inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, null);
        assertThat(result.reasonCode()).isEqualTo("NAS_COPY_REFERENCE_PRESENT");
        assertThat(fixture.sql).filteredOn(sql -> sql.contains("FROM " + table + " WHERE"))
            .allMatch(sql -> !sql.contains("deleted") && !sql.contains("active") && !sql.contains("status"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://example.invalid/private-bucket/目录/中文.txt", "mínio://private-bucket/a",
        "minio://private-bucket/%E4%B8%AD.txt", "minio://private-bucket/a?versionId=x",
        "minio://private-bucket/a#b", "minio://private-bucket/a/../b", "minio://private-bucket/a\\b"})
    void unknownRawUriAndEncodingRetainsEvenWithoutAnyDirectReference(String uri) {
        var fixture = new Fixture();
        fixture.references.put("data_file_resources", List.of(Map.of("storage_provider", "MINIO", "storage_uri", uri)));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, null).reasonCode())
            .isEqualTo("NAS_COPY_RAW_LOCATOR_UNRESOLVED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"provider", "bucket", "object_key", "object_version", "etag", "checksum",
        "size_bytes", "source_provider", "created_at", "updated_at", "last_verified_at"})
    void objectTupleOrProvenanceDriftRetains(String field) {
        var fixture = new Fixture();
        fixture.object.remove(field);
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, null).reasonCode())
            .isEqualTo("NAS_COPY_TARGET_CHANGED");
    }

    @Test
    void anotherLedgerAtTheSameKeyRetainsRegardlessOfVersionProviderOrSoftDeletion() {
        var fixture = new Fixture();
        fixture.otherObjects = List.of(Map.of("id", 12L, "provider", "S3_COMPATIBLE", "object_version", "other-version", "deleted", 1));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, null).reasonCode())
            .isEqualTo("NAS_COPY_SHARED_PHYSICAL_KEY");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "WRONG_PROJECT", "WRONG_FILE", "WRONG_OBJECT", "OTHER_SOURCE", "OTHER_TARGET", "LATE", "MISSING_TIME"})
    void everyRelatedMigrationMustBeAnExactOldTerminalNasToMinioRow(String kind) {
        var fixture = new Fixture();
        var bad = new HashMap<>(migration());
        switch (kind) {
            case "PENDING" -> bad.put("migration_status", "RUNNING");
            case "WRONG_PROJECT" -> bad.put("project_id", 8L);
            case "WRONG_FILE" -> bad.put("file_id", 10L);
            case "WRONG_OBJECT" -> bad.put("target_object_id", 12L);
            case "OTHER_SOURCE" -> bad.put("source_provider", "UNKNOWN");
            case "OTHER_TARGET" -> bad.put("target_provider", "UNKNOWN");
            case "LATE" -> bad.put("updated_at", Timestamp.from(NOW));
            case "MISSING_TIME" -> bad.remove("last_verified_at");
            default -> throw new AssertionError();
        }
        fixture.references.put("data_object_migration_tasks", List.of(migration(), bad));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, null).reasonCode())
            .isEqualTo("NAS_COPY_MIGRATION_PROVENANCE_UNPROVEN");
    }

    private static Map<String, Object> migration() {
        var row = new HashMap<String, Object>();
        row.putAll(Map.of("project_id", 7L, "file_id", 9L, "target_object_id", 11L, "source_provider", "NAS",
            "target_provider", "MINIO", "migration_status", "COMPLETED", "storage_state", "OBJECT_STORED",
            "source_uri_digest", "b".repeat(64), "source_path_digest", "c".repeat(64)));
        for (String field : List.of("created_at", "started_at", "completed_at", "last_verified_at", "updated_at")) {
            row.put(field, Timestamp.from(NOW.minusSeconds(3600)));
        }
        return row;
    }

    @Test
    void terminalProvenanceNeedsThePrivateServerProofAndOnlyReturnsReferenceEvidence() throws Exception {
        var fixture = new Fixture();
        var proof = fixture.proof();
        var result = inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, proof);
        assertThat(result.reasonCode()).isEqualTo("NAS_COPY_REFERENCES_CLEAR");
        verify(proof).requireDatabaseSnapshotCurrent();
        verify(proof, never()).requireCurrentSource();
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(result))
            .isEqualTo("{\"reasonCode\":\"NAS_COPY_REFERENCES_CLEAR\"}");
        assertThat(result.getClass().getDeclaredConstructors()).allMatch(constructor ->
            java.lang.reflect.Modifier.isPrivate(constructor.getModifiers()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"MISSING_V114", "RENAMED_CONSTRAINT", "RENAMED_COLUMN", "EXTRA_TABLE", "CROSS_SCHEMA", "DUPLICATE", "COMPOSITE"})
    void catalogChangesRetainBeforeAnyBusinessRowIsRead(String change) {
        var fixture = new Fixture();
        var row = new HashMap<>(fixture.foreignKeys.getLast());
        switch (change) {
            case "MISSING_V114" -> fixture.foreignKeys.removeLast();
            case "RENAMED_CONSTRAINT" -> { row.put("constraint_name", "future_name"); fixture.foreignKeys.set(23, row); }
            case "RENAMED_COLUMN" -> { row.put("column_name", "future_column"); fixture.foreignKeys.set(23, row); }
            case "EXTRA_TABLE" -> { row.put("table_name", "future_object_owner"); fixture.foreignKeys.add(row); }
            case "CROSS_SCHEMA" -> { row.put("table_schema", "other_schema"); fixture.foreignKeys.set(23, row); }
            case "DUPLICATE" -> fixture.foreignKeys.add(row);
            case "COMPOSITE" -> { row.put("ordinal_position", 2); fixture.foreignKeys.set(23, row); }
            default -> throw new AssertionError();
        }
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, null).reasonCode())
            .isEqualTo("NAS_COPY_REFERENCE_CATALOG_CHANGED");
        assertThat(fixture.sql).allMatch(sql -> sql.contains("information_schema.KEY_COLUMN_USAGE"));
    }

    @Test
    void unknownRawOwnerOrColumnRetains() {
        var fixture = new Fixture();
        fixture.rawFields.add(Map.of("table_name", "future_cache", "column_name", "archive_object_key"));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, null).reasonCode())
            .isEqualTo("NAS_COPY_RAW_CATALOG_CHANGED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"FILE_URI", "FILE_KEY", "MOBILE", "INVENTORY"})
    void byteExactChineseRawKeysRetainEvenForAnotherProjectAndInactiveHistory(String owner) {
        var fixture = new Fixture();
        switch (owner) {
            case "FILE_URI" -> fixture.references.put("data_file_resources", List.of(Map.of("storage_provider", "MINIO",
                "storage_uri", "minio://private-bucket/目录/中文.txt", "project_id", 88L, "deleted", 1)));
            case "FILE_KEY" -> fixture.references.put("data_file_resources", List.of(Map.of("storage_provider", "S3_COMPATIBLE",
                "storage_key", "private-bucket/目录/中文.txt", "project_id", 88L, "deleted", 1)));
            case "MOBILE" -> fixture.references.put("mobile_upload_object_artifacts", List.of(Map.of("provider", "S3_COMPATIBLE",
                "bucket", "private-bucket", "object_key", "目录/中文.txt", "status", "EXPIRED")));
            case "INVENTORY" -> fixture.references.put("data_nas_intake_inventory", List.of(Map.of("manifest_bucket", "private-bucket",
                "manifest_object_key", "目录/中文.txt", "project_id", 88L, "status", "STALE")));
            default -> throw new AssertionError();
        }
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, null).reasonCode())
            .isEqualTo("NAS_COPY_RAW_REFERENCE_PRESENT");
    }

    @Test
    void differentCaseIsNotNormalizedIntoTheSameKeyAndZeroReferencesStillNeedsProof() {
        var fixture = new Fixture();
        fixture.references.put("data_file_resources", List.of(Map.of("storage_provider", "MINIO",
            "storage_uri", "minio://private-bucket/目录/中文.TXT")));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, null).reasonCode())
            .isEqualTo("NAS_COPY_SOURCE_PROOF_REQUIRED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"UNKNOWN_PROVIDER", "URL", "ENCODED", "TRAVERSAL"})
    void deliveryCacheUnknownNamespaceRetains(String change) {
        var fixture = new Fixture();
        String provider = "UNKNOWN_PROVIDER".equals(change) ? "MINIO" : "TENCENT_COS";
        String ref = switch (change) {
            case "URL" -> "minio://private-bucket/目录/中文.txt";
            case "ENCODED" -> "bucket/v1/%61";
            case "TRAVERSAL" -> "bucket/v1/../a";
            default -> "bucket/v1/a";
        };
        fixture.references.put("data_file_delivery_cache_entries", List.of(Map.of("cache_provider", provider, "provider_object_ref", ref)));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, null).reasonCode())
            .isEqualTo("NAS_COPY_RAW_LOCATOR_UNRESOLVED");
    }

    @Test
    void anotherCleanupItemEvenATerminalReceiptRemainsAReference() {
        var fixture = new Fixture();
        fixture.cleanupItems = List.of(Map.of("item_handle", "nci_00000000-0000-0000-0000-000000000001", "status", "ABSENT_CONFIRMED"));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_OTHER_CLEANUP_REFERENCE");
    }

    @Test
    void onlyTheExactOwnerItemSnapshotCanBeExcludedFromReferences() {
        var fixture = new Fixture();
        fixture.cleanupItems = List.of(cleanupItem());
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), OWN, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_REFERENCES_CLEAR");
    }

    private static Map<String, Object> cleanupItem() {
        var row = new HashMap<String, Object>();
        row.putAll(Map.of("item_handle", OWN, "project_id", 7L, "file_id", 9L, "storage_object_id", 11L,
            "provider", "MINIO", "bucket", "private-bucket", "object_key", "目录/中文.txt",
            "physical_version", "physical-version", "etag", "etag-one", "checksum", "a".repeat(64)));
        row.putAll(Map.of("size_bytes", 3L, "source_binding_id", 13L, "source_row_version", 2L,
            "source_mtime_millis", 1000L, "source_uri_digest", "d".repeat(64), "source_path_digest", "c".repeat(64),
            "key_digest", target().keyDigest(), "physical_digest", target().physicalDigest(), "status", "READY"));
        row.put("object_created_at", Timestamp.from(NOW.minusSeconds(3600)));
        row.put("object_updated_at", Timestamp.from(NOW.minusSeconds(3600)));
        return row;
    }

    @ParameterizedTest
    @ValueSource(strings = {"data_objectification_job_items", "visualization_conversion_jobs", "visualization_bim_lw_jobs",
        "data_file_derivatives", "data_preview_artifacts", "data_collaboration_file_task_items"})
    void fileAssociatedQueueJobsAndDerivativeHistoryRetainEvenBeforeAnObjectIdIsWritten(String table) {
        var fixture = new Fixture();
        fixture.associations.put(table, List.of(Map.of("present", 1, "file_id", 9L, "deleted", 1, "status", "RUNNING")));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_REFERENCE_PRESENT");
    }

    @ParameterizedTest
    @ValueSource(strings = {"FILE_URI", "FILE_KEY", "INVENTORY", "CACHE"})
    void nonTextualRawEncodingNeverDisappearsAsIfItWereNull(String owner) {
        var fixture = new Fixture();
        byte[] bytes = "minio://private-bucket/目录/中文.txt".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        switch (owner) {
            case "FILE_URI" -> fixture.references.put("data_file_resources", List.of(Map.of("storage_provider", "MINIO", "storage_uri", bytes)));
            case "FILE_KEY" -> fixture.references.put("data_file_resources", List.of(Map.of("storage_provider", "MINIO", "storage_key", bytes)));
            case "INVENTORY" -> fixture.references.put("data_nas_intake_inventory", List.of(Map.of("manifest_bucket", bytes, "manifest_object_key", bytes)));
            case "CACHE" -> fixture.references.put("data_file_delivery_cache_entries", List.of(Map.of("cache_provider", "TENCENT_COS", "provider_object_ref", bytes)));
            default -> throw new AssertionError();
        }
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_RAW_LOCATOR_UNRESOLVED");
    }

    @Test
    void aSourceBindingCannotHideAnUnknownObjectLocatorBehindTheNasProvider() {
        var fixture = new Fixture();
        fixture.rawSources = List.of(Map.of("source_provider", "NAS", "source_locator", "minio://private-bucket/目录/中文.txt"));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_RAW_LOCATOR_UNRESOLVED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"nas://", "nas://relative/path", "/a/../b", "/a?version=x"})
    void ambiguousNasLocatorsAreNotAssumedToBeDisjoint(String locator) {
        var fixture = new Fixture();
        fixture.rawSources = List.of(Map.of("source_provider", "NAS", "source_locator", locator));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_RAW_LOCATOR_UNRESOLVED");
    }

    @Test
    void aCandidateProviderAliasIsNotSilentlyConvertedToMinio() {
        var fixture = new Fixture();
        fixture.object.put("provider", "S3_COMPATIBLE");
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_TARGET_CHANGED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"project_id", "file_id", "storage_object_id", "provider", "object_key", "physical_version",
        "etag", "checksum", "size_bytes", "source_binding_id", "source_row_version", "source_uri_digest", "key_digest", "object_updated_at"})
    void ownItemDoesNotExemptAnyMissingOrDifferentSnapshotField(String field) {
        var fixture = new Fixture();
        var item = new HashMap<>(cleanupItem());
        item.remove(field);
        fixture.cleanupItems = List.of(item);
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), OWN, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_OWNER_ITEM_MISMATCH");
    }

    @ParameterizedTest
    @ValueSource(strings = {"id", "project_id", "file_id", "row_version", "size_bytes", "source_mtime_millis",
        "checksum", "source_path_digest", "source_provider", "source_state", "current_file_checksum"})
    void serverProofMustMatchTheCurrentBindingAndFileEvenAfterItsOwnerCheck(String field) {
        var fixture = new Fixture();
        fixture.sourceBindings.getFirst().remove(field);
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_SOURCE_PROOF_REJECTED");
    }

    @Test
    void currentAndHistoricalBindingsCannotBeCollapsedIntoOneSuccessfulProof() {
        var fixture = new Fixture();
        var history = new HashMap<>(fixture.sourceBindings.getFirst());
        history.put("id", 14L);
        history.put("deleted", 1);
        fixture.sourceBindings = List.of(fixture.sourceBindings.getFirst(), history);
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_SOURCE_PROOF_REJECTED");
    }

    @Test
    void finalObjectRereadRejectsDriftAfterTheInitialFrozenTuple() {
        var fixture = new Fixture();
        var proof = fixture.proof();
        doAnswer(invocation -> { fixture.object.put("object_version", "changed"); return null; })
            .when(proof).requireDatabaseSnapshotCurrent();
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, proof).reasonCode())
            .isEqualTo("NAS_COPY_TARGET_CHANGED");
    }

    @Test
    void finalMetadataRereadRejectsCatalogDrift() {
        var fixture = new Fixture();
        var proof = fixture.proof();
        doAnswer(invocation -> { fixture.foreignKeys.removeLast(); return null; })
            .when(proof).requireDatabaseSnapshotCurrent();
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, proof).reasonCode())
            .isEqualTo("NAS_COPY_REFERENCE_CATALOG_CHANGED");
    }

    @Test
    void proofOwnerFailureIsSanitizedAndNeverTurnsIntoClearEvidence() {
        var fixture = new Fixture();
        var proof = fixture.proof();
        doThrow(new IllegalStateException("private-bucket/目录/中文.txt")).when(proof).requireDatabaseSnapshotCurrent();
        var result = inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, proof);
        assertThat(result.reasonCode()).isEqualTo("NAS_COPY_REFERENCE_INSPECTION_UNAVAILABLE");
        assertThat(result.toString()).doesNotContain("private-bucket", "目录", "中文");
    }

    @Test
    void boundedRawScanCannotClaimThatAnUnscannedTailHasNoReferences() {
        var fixture = new Fixture();
        fixture.references.put("data_file_resources", java.util.Collections.nCopies(10001,
            Map.of("storage_provider", "NAS", "storage_uri", "nas:///synthetic/other.txt")));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_REFERENCE_SCAN_INCOMPLETE");
    }

    @Test
    void repeatableReadDoesNotSatisfyTheInspectionContract() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(Connection.TRANSACTION_REPEATABLE_READ);
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, null).reasonCode())
            .isEqualTo("NAS_COPY_READ_COMMITTED_REQUIRED");
        verifyNoInteractions(jdbc);
    }

    @Test
    void aNewLedgerWithoutCompletedNasProvenanceRemainsRetained() {
        var fixture = new Fixture();
        fixture.object.put("migration_status", "NOT_REQUIRED");
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_TARGET_CHANGED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"EMPTY_URI", "EMPTY_KEY", "BOTH_NULL"})
    void emptyOrMissingFileLocatorIsNotEvidenceOfNoReference(String kind) {
        var fixture = new Fixture();
        var row = new HashMap<String, Object>();
        row.put("storage_provider", "MINIO");
        if ("EMPTY_URI".equals(kind)) row.put("storage_uri", "");
        if ("EMPTY_KEY".equals(kind)) row.put("storage_key", "");
        fixture.references.put("data_file_resources", List.of(row));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_RAW_LOCATOR_UNRESOLVED");
    }

    @Test
    void aTerminalTaskDoesNotExemptItsStillRunningParentBatch() {
        var fixture = new Fixture();
        var task = new HashMap<>(migration());
        task.put("task_batch_id", 17L);
        fixture.references.put("data_object_migration_tasks", List.of(task));
        var parent = completedBatch();
        parent.put("task_status", "RUNNING");
        fixture.references.put("data_object_migration_task_batches", List.of(parent));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_MIGRATION_PROVENANCE_UNPROVEN");
    }

    @Test
    void anExactlyMatchingOldCompletedBatchStillRequiresAndAcceptsOnlyServerProof() {
        var fixture = new Fixture();
        var task = new HashMap<>(migration());
        task.put("task_batch_id", 17L);
        fixture.references.put("data_object_migration_tasks", List.of(task));
        fixture.references.put("data_object_migration_task_batches", List.of(completedBatch()));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_REFERENCES_CLEAR");
    }

    private static Map<String, Object> completedBatch() {
        var row = new HashMap<>(migration());
        row.put("task_status", "COMPLETED");
        return row;
    }

    @ParameterizedTest
    @ValueSource(strings = {"STALE", "FUTURE", "SIZE", "CHECKSUM"})
    void staleOrDifferentServerProofCannotClearReferences(String change) {
        var fixture = new Fixture();
        var proof = fixture.proof();
        switch (change) {
            case "STALE" -> when(proof.observedAt()).thenReturn(NOW.minusSeconds(301));
            case "FUTURE" -> when(proof.observedAt()).thenReturn(NOW.plusSeconds(1));
            case "SIZE" -> when(proof.sizeBytes()).thenReturn(4L);
            case "CHECKSUM" -> when(proof.checksum()).thenReturn("f".repeat(64));
            default -> throw new AssertionError();
        }
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, proof).reasonCode())
            .isEqualTo("NAS_COPY_SOURCE_PROOF_REJECTED");
    }

    @Test
    void aTransactionForAnotherDataSourceDoesNotAuthorizeAnAutonomousConnection() {
        var fixture = new Fixture();
        TransactionSynchronizationManager.unbindResource(fixture.dataSource);
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_TRANSACTION_REQUIRED");
    }

    private static javax.sql.DataSource boundSource(JdbcTemplate classic) {
        var dataSource = mock(javax.sql.DataSource.class);
        when(classic.getDataSource()).thenReturn(dataSource);
        TransactionSynchronizationManager.bindResource(dataSource, new Object());
        return dataSource;
    }

    private final class Fixture {
        final javax.sql.DataSource dataSource;
        final List<String> sql = new ArrayList<>();
        final Map<String, List<Map<String, Object>>> references = new HashMap<>();
        final Map<String, List<Map<String, Object>>> associations = new HashMap<>();
        List<Map<String, Object>> otherObjects = List.of();
        List<Map<String, Object>> foreignKeys = new ArrayList<>(catalog());
        List<Map<String, Object>> rawFields = new ArrayList<>(rawColumns());
        List<Map<String, Object>> cleanupItems = List.of();
        List<Map<String, Object>> rawSources = List.of();
        List<Map<String, Object>> sourceBindings = List.of(new HashMap<>(Map.of(
            "id", 13L, "project_id", 7L, "file_id", 9L, "row_version", 2L, "size_bytes", 3L,
            "source_mtime_millis", 1000L, "checksum", "a".repeat(64), "source_path_digest", "c".repeat(64),
            "source_provider", "NAS", "source_state", "SOURCE_ACTIVE")));
        final Map<String, Object> object = new HashMap<>(Map.of(
            "id", 11L, "provider", "MINIO", "bucket", "private-bucket", "object_key", "目录/中文.txt",
            "object_version", "physical-version", "etag", "etag-one", "checksum", "a".repeat(64), "size_bytes", 3L,
            "source_provider", "NAS", "storage_state", "OBJECT_STORED"));

        Fixture() {
            references.put("data_object_migration_tasks", List.of(migration()));
            sourceBindings.getFirst().putAll(Map.of("authority_mode", "NAS_SOURCE", "deleted", 0,
                "delete_token", 0L, "current_file_checksum", "a".repeat(64)));
            object.putAll(Map.of("migration_status", "COMPLETED", "deleted", 0, "delete_token", 0L,
                "created_at", Timestamp.from(NOW.minusSeconds(3600)), "updated_at", Timestamp.from(NOW.minusSeconds(3600)),
                "last_verified_at", Timestamp.from(NOW.minusSeconds(3600)), "source_uri_digest", "b".repeat(64),
                "source_path_digest", "c".repeat(64)));
            TransactionSynchronizationManager.setActualTransactionActive(true);
            TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(Connection.TRANSACTION_READ_COMMITTED);
            var classic = mock(JdbcTemplate.class);
            dataSource = boundSource(classic);
            when(jdbc.getJdbcTemplate()).thenReturn(classic);
            when(classic.execute(any(ConnectionCallback.class))).thenReturn(true);
            when(jdbc.queryForObject("SELECT DATABASE()", Map.of(), String.class)).thenReturn("owned_schema");
            when(jdbc.queryForList(anyString(), any(Map.class))).thenAnswer(invocation -> {
                String query = invocation.getArgument(0);
                sql.add(query);
                if (query.contains("information_schema.KEY_COLUMN_USAGE")) return foreignKeys;
                if (query.contains("information_schema.COLUMNS")) return rawFields;
                if (query.contains("FROM data_storage_objects WHERE id=")) return List.of(new HashMap<>(object));
                if (query.contains("FROM data_storage_objects WHERE id<>")) return otherObjects;
                if (query.contains("FROM data_nas_copy_cleanup_items")) return cleanupItems;
                if (query.contains("SELECT source_provider,source_locator FROM data_file_source_bindings")) return rawSources;
                if (query.contains("FROM data_file_source_bindings")) return sourceBindings;
                for (var entry : associations.entrySet()) {
                    if (query.contains("FROM " + entry.getKey() + " WHERE") && query.contains(":fileId")) return entry.getValue();
                }
                for (var entry : references.entrySet()) {
                    if (query.contains("FROM " + entry.getKey() + " WHERE")) return entry.getValue();
                }
                if (query.startsWith("SELECT 1 AS present FROM ")) return List.of();
                if (query.contains("FROM data_file_resources WHERE") || query.contains("FROM mobile_upload_object_artifacts WHERE")
                    || query.contains("FROM data_nas_intake_inventory WHERE") || query.contains("FROM data_file_delivery_cache_entries WHERE")) {
                    return List.of();
                }
                throw new AssertionError("Unmodeled inspector query");
            });
        }

        VerifiedNasProof proof() {
            var proof = mock(VerifiedNasProof.class);
            when(proof.sourceBindingId()).thenReturn(13L);
            when(proof.sourceRowVersion()).thenReturn(2L);
            when(proof.sizeBytes()).thenReturn(3L);
            when(proof.sourceMtimeMillis()).thenReturn(1000L);
            when(proof.checksum()).thenReturn("a".repeat(64));
            when(proof.observedAt()).thenReturn(NOW.minusSeconds(1));
            when(proof.sourceLocatorDigest()).thenReturn("d".repeat(64));
            return proof;
        }
    }

    private static List<Map<String, Object>> rawColumns() {
        return List.of("data_file_resources.storage_uri", "data_file_resources.storage_key",
            "data_file_resources.storage_provider", "data_storage_objects.bucket", "data_storage_objects.object_key",
            "mobile_upload_object_artifacts.bucket", "mobile_upload_object_artifacts.object_key", "mobile_upload_object_artifacts.provider",
            "data_nas_intake_inventory.manifest_bucket", "data_nas_intake_inventory.manifest_object_key",
            "data_file_delivery_cache_entries.provider_object_ref", "data_file_delivery_cache_entries.cache_provider",
            "data_file_source_bindings.source_locator", "data_file_source_bindings.source_provider",
            "data_nas_copy_cleanup_items.bucket", "data_nas_copy_cleanup_items.object_key",
            "data_nas_copy_key_fences.bucket", "data_nas_copy_key_fences.object_key")
            .stream().map(field -> Map.<String, Object>of("table_name", field.split("\\.")[0],
                "column_name", field.split("\\.")[1])).toList();
    }

    // Independent FK contract, including the read-only real W3 V114 definition; no test DDL fabricates it.
    private static List<Map<String, Object>> catalog() {
        return List.of(
            "data_file_object_versions storage_object_id fk_file_object_storage_object",
            "data_object_migration_tasks target_object_id fk_object_migration_target_object",
            "data_file_derivatives storage_object_id fk_file_derivative_storage_object",
            "data_preview_artifacts storage_object_id fk_preview_artifact_storage_object",
            "mobile_employee_avatars storage_object_id fk_mobile_avatar_storage_object",
            "collab_model_upload_sessions staging_object_id fk_collab_upload_staging_object",
            "visualization_conversion_attempts output_glb_object_id fk_conversion_attempt_glb_object",
            "visualization_conversion_attempts thumbnail_object_id fk_conversion_attempt_thumbnail_object",
            "data_file_upload_entries staging_storage_object_id fk_file_upload_entry_staging_object",
            "data_file_upload_parts storage_object_id fk_file_upload_part_storage_object",
            "data_file_upload_cleanup_tasks storage_object_id fk_file_upload_cleanup_storage_object",
            "data_objectification_job_items storage_object_id fk_objectification_item_storage_object",
            "visualization_bim_lw_jobs source_storage_object_id fk_bim_lw_job_source_storage",
            "visualization_bim_lw_artifact_sets source_storage_object_id fk_bim_lw_artifact_source_storage",
            "data_project_storage_workspaces marker_storage_object_id fk_project_storage_workspace_marker",
            "data_collaboration_file_tasks result_storage_object_id fk_collab_file_task_result_storage",
            "data_collaboration_file_task_items result_storage_object_id fk_collab_file_task_item_result_storage",
            "data_collaboration_file_task_artifacts storage_object_id fk_collab_file_task_artifact_storage",
            "data_file_thumbnail_bindings thumbnail_storage_object_id fk_file_thumbnail_object",
            "data_file_thumbnail_access_tickets thumbnail_storage_object_id fk_file_thumbnail_ticket_object",
            "visualization_bim_lw_artifact_sets manifest_storage_object_id fk_bim_lw_artifact_manifest",
            "visualization_bim_lw_artifact_slots storage_object_id fk_bim_lw_artifact_slot_object",
            "data_nas_copy_cleanup_items storage_object_id fk_nas_copy_item_object",
            "data_file_content_evidence storage_object_id fk_content_evidence_object"
        ).stream().map(line -> {
            String[] fields = line.split(" ");
            return Map.<String, Object>of("table_schema", "owned_schema", "table_name", fields[0],
                "column_name", fields[1], "constraint_name", fields[2], "referenced_table_schema", "owned_schema",
                "referenced_column_name", "id", "ordinal_position", 1, "position_in_unique_constraint", 1);
        }).toList();
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @EnabledIfEnvironmentVariable(named = "NAS_COPY_INSPECTOR_MYSQL_URL", matches = ".+")
    class OwnedMysql {
        private JdbcTemplate admin;
        private JdbcTemplate sql;
        private DriverManagerDataSource source;
        private String schema;

        @BeforeAll void createOwnedSchema() {
            String url = System.getenv("NAS_COPY_INSPECTOR_MYSQL_URL");
            assertThat(url).matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/mysql(?:\\?.*)?");
            for (String forbidden : List.of("3306", "60382", "51966", "64427", "59475", "18187")) {
                assertThat(url).doesNotContain(":" + forbidden + "/");
            }
            admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
            assertThat(admin.queryForObject("SELECT VERSION()", String.class)).matches("8\\.4\\.[0-9]+.*");
            String owned = "nas_inspector_test_" + UUID.randomUUID().toString().replace("-", "");
            admin.execute("CREATE DATABASE `" + owned + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            schema = owned;
            source = new DriverManagerDataSource(url.replace("/mysql", "/" + schema), "root", "");
            sql = new JdbcTemplate(source);
            Flyway.configure().dataSource(source).locations("filesystem:backend/delivery-app/src/main/resources/db/migration").target("115")
                .cleanDisabled(true).load().migrate();
        }

        @AfterAll void dropOnlyOwnedSchema() {
            if (schema != null) admin.execute("DROP DATABASE `" + schema + "`");
        }

        @Test void realUnionCatalogIncludesTheActualContentEvidenceForeignKey() {
            var actual = sql.queryForList("""
                SELECT CONCAT(TABLE_NAME,' ',COLUMN_NAME,' ',CONSTRAINT_NAME)
                FROM information_schema.KEY_COLUMN_USAGE
                WHERE TABLE_SCHEMA=DATABASE() AND REFERENCED_TABLE_SCHEMA=DATABASE()
                  AND REFERENCED_TABLE_NAME='data_storage_objects'
                """, String.class);
            var expected = catalog().stream()
                .map(row -> row.get("table_name") + " " + row.get("column_name") + " " + row.get("constraint_name")).toList();
            assertThat(actual).containsExactlyInAnyOrderElementsOf(expected).hasSize(24);
            var raw = sql.queryForList("""
                SELECT CONCAT(c.TABLE_NAME,'.',c.COLUMN_NAME)
                FROM information_schema.COLUMNS c
                JOIN information_schema.TABLES t ON t.TABLE_SCHEMA=c.TABLE_SCHEMA AND t.TABLE_NAME=c.TABLE_NAME
                WHERE c.TABLE_SCHEMA=DATABASE() AND t.TABLE_TYPE='BASE TABLE' AND (
                    c.COLUMN_NAME REGEXP '(^|_)(bucket|object_key|uri|locator|storage_key|provider_object_ref)$'
                    OR (c.TABLE_NAME='data_file_resources' AND c.COLUMN_NAME='storage_provider')
                    OR (c.TABLE_NAME='mobile_upload_object_artifacts' AND c.COLUMN_NAME='provider')
                    OR (c.TABLE_NAME='data_file_delivery_cache_entries' AND c.COLUMN_NAME='cache_provider')
                    OR (c.TABLE_NAME='data_file_source_bindings' AND c.COLUMN_NAME='source_provider'))
                """, String.class);
            assertThat(raw).containsExactlyInAnyOrderElementsOf(rawColumns().stream()
                .map(row -> row.get("table_name") + "." + row.get("column_name")).toList());
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE()"
                + " AND TABLE_NAME='data_file_content_evidence'", Long.class)).isEqualTo(1);
            var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
            transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            var result = transaction.execute(status -> new NasCopyCleanupReferenceInspector(
                new NamedParameterJdbcTemplate(source), Clock.fixed(NOW, ZoneOffset.UTC))
                .inspect(7, 9, target(), NOW.minusSeconds(60), null, null));
            assertThat(result.reasonCode()).isEqualTo("NAS_COPY_TARGET_CHANGED");
        }

        @Test void aMissingRealEvidenceConstraintStillRetainsBeforeAnyTargetRead() {
            sql.execute("ALTER TABLE data_file_content_evidence DROP FOREIGN KEY fk_content_evidence_object");
            try {
                var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
                transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
                var result = transaction.execute(status -> new NasCopyCleanupReferenceInspector(
                    new NamedParameterJdbcTemplate(source), Clock.fixed(NOW, ZoneOffset.UTC))
                    .inspect(7, 9, target(), NOW.minusSeconds(60), null, null));
                assertThat(result.reasonCode()).isEqualTo("NAS_COPY_REFERENCE_CATALOG_CHANGED");
            } finally {
                sql.execute("ALTER TABLE data_file_content_evidence ADD CONSTRAINT fk_content_evidence_object "
                    + "FOREIGN KEY(storage_object_id) REFERENCES data_storage_objects(id)");
            }
        }
    }

    private static NasCopyCleanupObjectPort.Target target() {
        return new NasCopyCleanupObjectPort.Target(11, "MINIO", "private-bucket", "目录/中文.txt",
            "physical-version", "etag-one", "a".repeat(64), 3);
    }
}
