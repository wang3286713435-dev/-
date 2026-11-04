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
    private static final List<String> RAW_TABLES = List.of("data_file_resources", "mobile_upload_object_artifacts",
        "data_nas_intake_inventory", "data_file_delivery_cache_entries", "data_file_source_bindings");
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
    void retainedObservationsWithoutAnyIntentOrLeaseDoNotPoisonAFreshPlanOrItsExactOwner() {
        var fixture = new Fixture();
        var retained = new HashMap<String, Object>();
        retained.put("item_handle", "nci_00000000-0000-0000-0000-000000000002");
        retained.put("status", "RETAINED");
        for (String field : List.of("intent_digest", "lease_token_digest", "lease_expires_at", "absence_confirmed_at"))
            retained.put(field, null);
        for (String field : List.of("lease_epoch", "delete_submitted", "delete_acknowledged")) retained.put(field, 0);
        fixture.cleanupItems = List.of(retained);
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_REFERENCES_CLEAR");
        fixture.cleanupItems = List.of(retained, cleanupItem());
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), OWN, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_REFERENCES_CLEAR");
    }

    @ParameterizedTest
    @ValueSource(strings = {"intent_digest", "lease_epoch", "lease_token_digest", "lease_expires_at",
        "delete_submitted", "delete_acknowledged", "absence_confirmed_at"})
    void aRetainedRowWithMissingExecutionEvidenceIsNotAssumedHarmless(String missing) {
        var fixture = new Fixture();
        var retained = new HashMap<String, Object>();
        retained.put("status", "RETAINED");
        for (String field : List.of("intent_digest", "lease_token_digest", "lease_expires_at", "absence_confirmed_at")) retained.put(field, null);
        for (String field : List.of("lease_epoch", "delete_submitted", "delete_acknowledged")) retained.put(field, 0);
        retained.remove(missing);
        fixture.cleanupItems = List.of(retained);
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
    void moreThanTenThousandUnrelatedRawRowsCanCompleteTheInspection() {
        var fixture = new Fixture();
        fixture.references.put("data_file_resources", java.util.stream.LongStream.rangeClosed(1, 10001)
            .mapToObj(id -> Map.<String, Object>of("scan_key", id, "storage_provider", "NAS",
                "storage_uri", "nas:///synthetic/other.txt")).toList());
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_REFERENCES_CLEAR");
        assertThat(fixture.largestPage).isEqualTo(256);
        assertThat(fixture.rawPages.get("data_file_resources")).isEqualTo(40);
    }

    @Test
    void aMissingRawPrimaryIndexRetainsBeforeReadingBusinessRows() {
        var fixture = new Fixture();
        fixture.rawIndexes.removeFirst();
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_RAW_SCAN_CATALOG_CHANGED");
        assertThat(fixture.sql).allMatch(query -> query.contains("information_schema."));
    }

    @ParameterizedTest
    @ValueSource(strings = {"mobile_upload_object_artifacts", "data_nas_intake_inventory",
        "data_file_delivery_cache_entries", "data_file_source_bindings"})
    void everyOtherRawOwnerAlsoCompletesPastTenThousandRows(String table) {
        var fixture = new Fixture();
        fixture.setRawRows(table, java.util.stream.LongStream.rangeClosed(1, 10001)
            .mapToObj(id -> rawRow(table, id)).toList());
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_REFERENCES_CLEAR");
        assertThat(fixture.rawPages.get(table)).isEqualTo(40);
        assertThat(fixture.largestPage).isEqualTo(256);
        assertThat(fixture.sql).filteredOn(query -> query.contains(" AS scan_key,"))
            .allMatch(query -> query.contains("ORDER BY ") && query.contains("LIMIT :pageSize")
                && !query.contains("OFFSET") && !query.contains("FOR UPDATE"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"FILE_URI", "FILE_KEY", "MOBILE", "INVENTORY"})
    void aReferenceOnTheLastPageRetainsAcrossProjectsAndInactiveHistory(String kind) {
        var fixture = new Fixture();
        String table = switch (kind) {
            case "MOBILE" -> "mobile_upload_object_artifacts";
            case "INVENTORY" -> "data_nas_intake_inventory";
            default -> "data_file_resources";
        };
        var rows = new ArrayList<>(java.util.stream.LongStream.rangeClosed(1, 10001)
            .mapToObj(id -> rawRow(table, id)).toList());
        var last = new HashMap<>(rows.getLast());
        last.putAll(Map.of("project_id", 88L, "deleted", 1, "active", 0));
        switch (kind) {
            case "FILE_URI" -> last.putAll(Map.of("storage_provider", "MINIO", "storage_uri", "minio://private-bucket/目录/中文.txt"));
            case "FILE_KEY" -> {
                last.remove("storage_uri");
                last.putAll(Map.of("storage_provider", "S3_COMPATIBLE", "storage_key", "private-bucket/目录/中文.txt"));
            }
            case "MOBILE" -> last.putAll(Map.of("bucket", "private-bucket", "object_key", "目录/中文.txt"));
            case "INVENTORY" -> last.putAll(Map.of("manifest_bucket", "private-bucket", "manifest_object_key", "目录/中文.txt"));
            default -> throw new AssertionError();
        }
        rows.set(rows.size() - 1, last);
        fixture.setRawRows(table, rows);
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_RAW_REFERENCE_PRESENT");
        assertThat(fixture.rawPages.get(table)).isEqualTo(40);
    }

    @ParameterizedTest
    @ValueSource(strings = {"data_file_resources", "mobile_upload_object_artifacts", "data_nas_intake_inventory",
        "data_file_delivery_cache_entries", "data_file_source_bindings"})
    void unknownEncodingOnLaterPagesStillRetains(String table) {
        var fixture = new Fixture();
        var rows = new ArrayList<>(java.util.stream.LongStream.rangeClosed(1, 257)
            .mapToObj(id -> rawRow(table, id)).toList());
        var last = new HashMap<>(rows.getLast());
        String field = switch (table) {
            case "data_file_resources" -> "storage_uri";
            case "mobile_upload_object_artifacts" -> "object_key";
            case "data_nas_intake_inventory" -> "manifest_object_key";
            case "data_file_delivery_cache_entries" -> "provider_object_ref";
            default -> "source_locator";
        };
        last.put(field, "minio://private-bucket/%E4%B8%AD.txt");
        rows.set(rows.size() - 1, last);
        fixture.setRawRows(table, rows);
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_RAW_LOCATOR_UNRESOLVED");
        assertThat(fixture.rawPages.get(table)).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 255, 256, 257, 512, 513})
    void numericAndAsciiKeysetBoundariesIncludeEveryRowAndExactPageEof(int count) {
        var fixture = new Fixture();
        for (String table : List.of("data_file_resources", "data_nas_intake_inventory")) {
            fixture.setRawRows(table, java.util.stream.LongStream.rangeClosed(1, count)
                .mapToObj(id -> rawRow(table, id)).toList());
        }
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_REFERENCES_CLEAR");
        assertThat(fixture.rawPages.get("data_file_resources")).isEqualTo(count / 256 + 1);
        assertThat(fixture.rawPages.get("data_nas_intake_inventory")).isEqualTo(count / 256 + 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"RENAMED", "NON_UNIQUE", "COMPOSITE", "PREFIX", "EXPRESSION", "INVISIBLE", "HASH",
        "NULLABLE", "UNSIGNED", "TYPE", "CHARSET", "COLLATION", "LENGTH", "ENGINE", "EXTRA_TABLE", "DUPLICATE"})
    void unsafeRawPrimaryCatalogIsRejectedBeforeBusinessQueries(String change) {
        var fixture = new Fixture();
        int index = List.of("CHARSET", "COLLATION", "LENGTH").contains(change) ? 2 : 0;
        var row = new HashMap<>(fixture.rawIndexes.get(index));
        switch (change) {
            case "RENAMED" -> row.put("column_name", "unknown; DROP TABLE secrets");
            case "NON_UNIQUE" -> row.put("non_unique", 1);
            case "COMPOSITE" -> row.put("seq_in_index", 2);
            case "PREFIX" -> row.put("sub_part", 10);
            case "EXPRESSION" -> row.put("expression", "lower(run_handle)");
            case "INVISIBLE" -> row.put("is_visible", "NO");
            case "HASH" -> row.put("index_type", "HASH");
            case "NULLABLE" -> row.put("is_nullable", "YES");
            case "UNSIGNED" -> row.put("column_type", "bigint unsigned");
            case "TYPE" -> row.put("data_type", "varchar");
            case "CHARSET" -> row.put("character_set_name", "utf8mb4");
            case "COLLATION" -> row.put("collation_name", "ascii_general_ci");
            case "LENGTH" -> row.put("character_maximum_length", 41L);
            case "ENGINE" -> row.put("engine", "MyISAM");
            case "EXTRA_TABLE" -> row.put("table_name", "unknown; DROP TABLE secrets");
            case "DUPLICATE" -> fixture.rawIndexes.add(row);
            default -> throw new AssertionError();
        }
        if (!change.equals("DUPLICATE")) fixture.rawIndexes.set(index, row);
        var result = inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof());
        assertThat(result.reasonCode()).isEqualTo("NAS_COPY_RAW_SCAN_CATALOG_CHANGED");
        assertThat(result.toString()).doesNotContain("unknown", "secrets", "DROP");
        assertThat(fixture.sql).allMatch(query -> query.contains("information_schema."));
    }

    @Test
    void finalRawPrimaryCatalogRereadRejectsDrift() {
        var fixture = new Fixture();
        var proof = fixture.proof();
        doAnswer(invocation -> { fixture.rawIndexes.removeLast(); return null; }).when(proof).requireDatabaseSnapshotCurrent();
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, proof).reasonCode())
            .isEqualTo("NAS_COPY_RAW_SCAN_CATALOG_CHANGED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"DUPLICATE", "BACKWARDS", "MISSING", "FRACTIONAL", "OVERFLOW", "BINARY", "OVERSIZED", "PADDED_ASCII", "NON_ASCII"})
    void malformedOrNonAdvancingSecondPagesCannotBeReportedComplete(String kind) {
        var fixture = new Fixture();
        String table = kind.endsWith("ASCII") ? "data_nas_intake_inventory" : "data_file_resources";
        fixture.setRawRows(table, java.util.stream.LongStream.rangeClosed(1, 257)
            .mapToObj(id -> rawRow(table, id)).toList());
        fixture.pageOverride = (owner, page) -> {
            if (!owner.equals(table) || fixture.rawPages.get(owner) != 2) return page;
            var row = new HashMap<>(page.getFirst());
            switch (kind) {
                case "DUPLICATE" -> row.put("scan_key", 256L);
                case "BACKWARDS" -> row.put("scan_key", 1L);
                case "MISSING" -> row.remove("scan_key");
                case "FRACTIONAL" -> row.put("scan_key", new java.math.BigDecimal("257.5"));
                case "OVERFLOW" -> row.put("scan_key", new java.math.BigInteger("9223372036854775808"));
                case "BINARY" -> row.put("scan_key", new byte[] {1});
                case "OVERSIZED" -> { return java.util.Collections.nCopies(257, row); }
                case "PADDED_ASCII" -> row.put("scan_key", " ".repeat(40));
                case "NON_ASCII" -> row.put("scan_key", "中".repeat(40));
                default -> throw new AssertionError();
            }
            return List.of(row);
        };
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_REFERENCE_SCAN_INCOMPLETE");
    }

    @Test
    void signedNumericKeysAreNotIncrementedOrTruncatedByTheCursor() {
        var fixture = new Fixture();
        fixture.references.put("data_file_resources", List.of(rawRow("data_file_resources", Long.MIN_VALUE),
            rawRow("data_file_resources", 0), rawRow("data_file_resources", Long.MAX_VALUE)));
        assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
            .isEqualTo("NAS_COPY_REFERENCES_CLEAR");
    }

    @Test
    void aFailedSecondPageNeverCertifiesTheUnscannedTailOrLeaksItsError() {
        var fixture = new Fixture();
        fixture.setRawRows("data_file_resources", java.util.stream.LongStream.rangeClosed(1, 257)
            .mapToObj(id -> rawRow("data_file_resources", id)).toList());
        fixture.pageOverride = (table, page) -> {
            if (table.equals("data_file_resources") && fixture.rawPages.get(table) == 2) {
                throw new IllegalStateException("private-bucket/目录/中文.txt");
            }
            return page;
        };
        var result = inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof());
        assertThat(result.reasonCode()).isEqualTo("NAS_COPY_REFERENCE_INSPECTION_UNAVAILABLE");
        assertThat(result.toString()).doesNotContain("private-bucket", "目录", "中文");
    }

    @Test
    void actualH2KeysetSqlScansAllFiveOwnersThenFindsTheLastPageReference() {
        var fixture = new Fixture();
        var source = new DriverManagerDataSource("jdbc:h2:mem:inspector_pages_"
            + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var sql = new JdbcTemplate(source);
        fixture.rawSql = new NamedParameterJdbcTemplate(source);
        // Only raw-page SQL is real here; MySQL catalogs, FK owners and NAS proof stay mocked.
        try {
            sql.execute("CREATE TABLE data_file_resources(id BIGINT PRIMARY KEY,storage_provider VARCHAR(32),storage_uri VARCHAR(512),storage_key VARCHAR(512))");
            sql.execute("CREATE TABLE mobile_upload_object_artifacts(id BIGINT PRIMARY KEY,provider VARCHAR(32),bucket VARCHAR(255),object_key VARCHAR(1024))");
            sql.execute("CREATE TABLE data_nas_intake_inventory(run_handle CHAR(40) PRIMARY KEY,manifest_bucket VARCHAR(255),manifest_object_key VARCHAR(1024))");
            sql.execute("CREATE TABLE data_file_delivery_cache_entries(id BIGINT PRIMARY KEY,cache_provider VARCHAR(32),provider_object_ref VARCHAR(768))");
            sql.execute("CREATE TABLE data_file_source_bindings(id BIGINT PRIMARY KEY,source_provider VARCHAR(32),source_locator VARCHAR(2048))");
            var ids = java.util.stream.LongStream.rangeClosed(1, 10001).boxed().toList();
            for (String table : RAW_TABLES) {
                String insert = switch (table) {
                    case "data_file_resources" -> "INSERT INTO data_file_resources VALUES (?,'NAS','nas:///synthetic/other.txt',NULL)";
                    case "mobile_upload_object_artifacts" -> "INSERT INTO mobile_upload_object_artifacts VALUES (?,'MINIO','unrelated','other.txt')";
                    case "data_nas_intake_inventory" -> "INSERT INTO data_nas_intake_inventory VALUES (?,'unrelated','other.txt')";
                    case "data_file_delivery_cache_entries" -> "INSERT INTO data_file_delivery_cache_entries VALUES (?,'TENCENT_COS','cos/v1/other.txt')";
                    default -> "INSERT INTO data_file_source_bindings VALUES (?,'NAS','nas:///synthetic/other.txt')";
                };
                sql.batchUpdate(insert, ids, 256, (statement, id) -> {
                    if (table.equals("data_nas_intake_inventory")) statement.setString(1, (String) rawRow(table, id).get("scan_key"));
                    else statement.setLong(1, id);
                });
            }
            assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
                .isEqualTo("NAS_COPY_REFERENCES_CLEAR");
            assertThat(fixture.rawPages.values()).containsOnly(40);
            assertThat(fixture.largestPage).isEqualTo(256);
            sql.update("UPDATE data_file_resources SET storage_provider='MINIO',storage_uri=? WHERE id=10001",
                "minio://private-bucket/目录/中文.txt");
            assertThat(inspector().inspect(7, 9, target(), NOW.minusSeconds(60), null, fixture.proof()).reasonCode())
                .isEqualTo("NAS_COPY_RAW_REFERENCE_PRESENT");
        } finally {
            sql.execute("DROP ALL OBJECTS");
            sql.execute("SHUTDOWN");
        }
    }

    private static Map<String, Object> rawRow(String table, long id) {
        var row = new HashMap<String, Object>();
        row.put("scan_key", table.equals("data_nas_intake_inventory")
            ? "nir_" + String.format(java.util.Locale.ROOT, "%036d", id) : id);
        switch (table) {
            case "data_file_resources" -> row.putAll(Map.of("storage_provider", "NAS", "storage_uri", "nas:///synthetic/other.txt"));
            case "mobile_upload_object_artifacts" -> row.putAll(Map.of("provider", "MINIO", "bucket", "unrelated", "object_key", "other.txt"));
            case "data_nas_intake_inventory" -> row.putAll(Map.of("manifest_bucket", "unrelated", "manifest_object_key", "other.txt"));
            case "data_file_delivery_cache_entries" -> row.putAll(Map.of("cache_provider", "TENCENT_COS", "provider_object_ref", "cos/v1/other.txt"));
            case "data_file_source_bindings" -> row.putAll(Map.of("source_provider", "NAS", "source_locator", "nas:///synthetic/other.txt"));
            default -> throw new AssertionError();
        }
        return row;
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
        List<Map<String, Object>> rawIndexes = new ArrayList<>(rawIndexes());
        List<Map<String, Object>> cleanupItems = List.of();
        List<Map<String, Object>> rawSources = List.of();
        final Map<String, Integer> rawPages = new HashMap<>();
        int largestPage;
        NamedParameterJdbcTemplate rawSql;
        java.util.function.BiFunction<String, List<Map<String, Object>>, List<Map<String, Object>>> pageOverride = (table, page) -> page;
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
                if (query.contains("information_schema.STATISTICS")) return rawIndexes;
                if (query.contains("information_schema.COLUMNS")) return rawFields;
                if (query.contains("FROM data_storage_objects WHERE id=")) return List.of(new HashMap<>(object));
                if (query.contains("FROM data_storage_objects WHERE id<>")) return otherObjects;
                if (query.contains("FROM data_nas_copy_cleanup_items")) return cleanupItems;
                if (query.contains(" AS scan_key,")) {
                    String table = RAW_TABLES.stream().filter(value -> query.contains("FROM " + value + " WHERE"))
                        .findFirst().orElseThrow();
                    Map<String, Object> parameters = invocation.getArgument(1);
                    if (rawSql != null) {
                        var page = rawSql.queryForList(query, parameters);
                        rawPages.merge(table, 1, Integer::sum);
                        largestPage = Math.max(largestPage, page.size());
                        return pageOverride.apply(table, page);
                    }
                    Object after = parameters.get("after");
                    int limit = ((Number) parameters.get("pageSize")).intValue();
                    List<Map<String, Object>> rows = table.equals("data_file_source_bindings") ? rawSources
                        : references.getOrDefault(table, List.of());
                    var page = java.util.stream.IntStream.range(0, rows.size()).mapToObj(index -> {
                        var row = new HashMap<>(rows.get(index));
                        row.computeIfAbsent("scan_key", ignored -> table.equals("data_nas_intake_inventory")
                            ? "nir_" + String.format(java.util.Locale.ROOT, "%036d", index + 1) : (long) index + 1);
                        return row;
                    }).filter(row -> after == null || (after instanceof String text
                        ? ((String) row.get("scan_key")).compareTo(text) > 0
                        : ((Number) row.get("scan_key")).longValue() > ((Number) after).longValue()))
                        .limit(limit).map(row -> (Map<String, Object>) row).toList();
                    rawPages.merge(table, 1, Integer::sum);
                    largestPage = Math.max(largestPage, page.size());
                    return pageOverride.apply(table, page);
                }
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

        void setRawRows(String table, List<Map<String, Object>> rows) {
            if (table.equals("data_file_source_bindings")) rawSources = rows;
            else references.put(table, rows);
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

    private static List<Map<String, Object>> rawIndexes() {
        return RAW_TABLES.stream().map(table -> {
            boolean textKey = table.equals("data_nas_intake_inventory");
            var row = new HashMap<String, Object>();
            row.putAll(Map.of("table_name", table, "column_name", textKey ? "run_handle" : "id",
                "index_name", "PRIMARY", "non_unique", 0, "seq_in_index", 1, "index_type", "BTREE",
                "is_visible", "YES", "is_nullable", "NO", "engine", "InnoDB"));
            row.putAll(Map.of("data_type", textKey ? "char" : "bigint", "column_type", textKey ? "char(40)" : "bigint",
                "extra", textKey ? "" : "auto_increment"));
            if (textKey) row.putAll(Map.of("character_set_name", "ascii", "collation_name", "ascii_bin", "character_maximum_length", 40L));
            return (Map<String, Object>) row;
        }).toList();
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
