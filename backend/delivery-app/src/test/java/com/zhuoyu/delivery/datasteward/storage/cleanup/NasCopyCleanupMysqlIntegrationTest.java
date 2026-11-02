package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(named = "NAS_COPY_MYSQL_URL", matches = ".+")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class NasCopyCleanupMysqlIntegrationTest {
    private static JdbcTemplate admin;
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource source;
    private static String schema;
    private static boolean created;

    @BeforeAll static void database() {
        String url = System.getenv("NAS_COPY_MYSQL_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/mysql(?:\\?.*)?")
            || url.startsWith("jdbc:mysql://127.0.0.1:3306/")) {
            throw new IllegalStateException("Owned disposable loopback MySQL required");
        }
        admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
        assertThat(admin.queryForObject("SELECT VERSION()", String.class)).matches("8\\.(0\\.39|4\\.[0-9]+).*" );
        schema = "nas_cleanup_test_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        created = true;
        source = new DriverManagerDataSource(url.replace("/mysql", "/" + schema), "root", "");
        jdbc = new JdbcTemplate(source);
        migrate("113");
    }

    @AfterAll static void cleanup() {
        if (created) admin.execute("DROP DATABASE `" + schema + "`");
    }

    @Test @Order(1)
    void cleanupMigrationAppendsOnlyPrivateControlTablesAndPreservesPriorHistory() {
        var before = jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank");
        var users = jdbc.queryForList("SELECT * FROM core_users ORDER BY id");
        // The union must execute the real V114 before V115, without out-of-order or ignored migrations.
        assertThat(migrate("115")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version IS NOT NULL", Long.class)).isEqualTo(112);
        assertThat(jdbc.queryForObject("SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history", Integer.class)).isEqualTo(115);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success=0", Long.class)).isZero();
        assertThat(jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history WHERE CAST(version AS UNSIGNED)<=113 ORDER BY installed_rank"))
            .isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT * FROM core_users ORDER BY id")).isEqualTo(users);
        for (String table : java.util.List.of("data_nas_copy_cleanup_plans", "data_nas_copy_cleanup_items",
            "data_nas_copy_cleanup_commands", "data_nas_copy_key_fences")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class)).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_resources", Long.class)).isZero();
        assertThat(migrate("115")).isZero();
    }

    @Test @Order(2)
    void aCommittedKeyFenceRejectsANewBusinessVersionReference() {
        var fixture = fencedObject("guard-中文.txt");
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO data_file_object_versions(file_id,storage_object_id,version_no,checksum,size_bytes)
            VALUES (?,?,'V1',?,3)
            """, fixture.file(), fixture.object(), "a".repeat(64)))
            .hasStackTraceContaining("NAS_COPY_KEY_FENCED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_object_versions WHERE storage_object_id=?",
            Long.class, fixture.object())).isZero();
        assertThat(jdbc.queryForObject("SELECT state FROM data_nas_copy_key_fences WHERE key_digest=?",
            String.class, fixture.keyDigest())).isEqualTo("FENCED");
    }

    @Test @Order(3)
    void everyCurrentDirectObjectReferenceHasInsertAndUpdatePublicationGuards() {
        var references = jdbc.queryForList("""
            SELECT TABLE_NAME,COLUMN_NAME FROM information_schema.KEY_COLUMN_USAGE
            WHERE TABLE_SCHEMA=DATABASE() AND REFERENCED_TABLE_NAME='data_storage_objects'
              AND TABLE_NAME<>'data_nas_copy_cleanup_items'
            ORDER BY TABLE_NAME,COLUMN_NAME
            """);
        assertThat(references).hasSize(23);
        for (var reference : references) {
            String table = reference.get("TABLE_NAME").toString();
            String column = reference.get("COLUMN_NAME").toString();
            for (String event : java.util.List.of("INSERT", "UPDATE")) {
                var bodies = jdbc.queryForList("""
                    SELECT ACTION_STATEMENT FROM information_schema.TRIGGERS
                    WHERE TRIGGER_SCHEMA=DATABASE() AND EVENT_OBJECT_TABLE=?
                      AND EVENT_MANIPULATION=? AND ACTION_TIMING='BEFORE'
                    """, String.class, table, event);
                assertThat(bodies).as(table + "." + column + " " + event)
                    .anyMatch(body -> body.contains("nas_copy_assert_object(NEW." + column + ")")
                        || (body.contains("nas_copy_assert_objects(JSON_ARRAY(") && body.contains("NEW." + column)));
            }
        }
    }

    @Test @Order(4)
    void theObjectLedgerCannotMoveOrCreateAnAliasBehindTheFence() {
        var fixture = fencedObject("identity.txt");
        assertThatThrownBy(() -> jdbc.update("UPDATE data_storage_objects SET object_key=? WHERE id=?",
            fixture.key() + ".moved", fixture.object())).hasStackTraceContaining("NAS_COPY_KEY_FENCED");
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO data_storage_objects(provider,bucket,object_key,object_version,source_provider,delete_token)
            VALUES ('MINIO','cleanup-fixture',?,'version-two','NAS',999)
            """, fixture.key())).hasStackTraceContaining("NAS_COPY_KEY_FENCED");
        assertThat(jdbc.queryForObject("SELECT object_key FROM data_storage_objects WHERE id=?",
            String.class, fixture.object())).isEqualTo(fixture.key());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_storage_objects WHERE object_key=?",
            Long.class, fixture.key())).isEqualTo(1);
    }

    @Test @Order(5)
    void completedAbsenceRetiresOnlyTheOldIdAndExactVersion() {
        var fixture = fencedObject("retired.txt");
        completeAbsence(fixture);
        assertThatThrownBy(() -> jdbc.update("UPDATE data_storage_objects SET deleted=0,delete_token=0 WHERE id=?", fixture.object()))
            .hasStackTraceContaining("NAS_COPY_OBJECT_RETIRED");
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO data_storage_objects(provider,bucket,object_key,object_version,source_provider)
            VALUES ('MINIO','cleanup-fixture',?,'version-one','NAS')
            """, fixture.key())).hasStackTraceContaining("NAS_COPY_PHYSICAL_VERSION_RETIRED");
        assertThatCode(() -> jdbc.update("""
            INSERT INTO data_storage_objects(provider,bucket,object_key,object_version,source_provider)
            VALUES ('MINIO','cleanup-fixture',?,'version-two','NAS')
            """, fixture.key())).doesNotThrowAnyException();
        long newObject = jdbc.queryForObject("SELECT id FROM data_storage_objects WHERE object_key=? AND object_version='version-two'",
            Long.class, fixture.key());
        assertThatThrownBy(() -> jdbc.update("UPDATE data_storage_objects SET object_version='version-one' WHERE id=?", newObject))
            .hasStackTraceContaining("NAS_COPY_PHYSICAL_VERSION_RETIRED");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO data_file_object_versions(file_id,storage_object_id) VALUES (?,?)",
            fixture.file(), fixture.object())).hasStackTraceContaining("NAS_COPY_OBJECT_RETIRED");
    }

    @Test @Order(6)
    void anAbsenceReceiptCannotBeErasedResetOrRetargeted() {
        var fixture = fencedObject("immutable-receipt.txt");
        completeAbsence(fixture);
        var before = jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE item_handle=?", fixture.item());
        assertThatThrownBy(() -> jdbc.update("UPDATE data_nas_copy_cleanup_items SET status='READY' WHERE item_handle=?",
            fixture.item())).hasStackTraceContaining("NAS_COPY_RECEIPT_IMMUTABLE");
        assertThatThrownBy(() -> jdbc.update("UPDATE data_nas_copy_cleanup_items SET physical_version='replacement' WHERE item_handle=?",
            fixture.item())).hasStackTraceContaining("NAS_COPY_RECEIPT_IMMUTABLE");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM data_nas_copy_cleanup_items WHERE item_handle=?",
            fixture.item())).hasStackTraceContaining("NAS_COPY_RECEIPT_IMMUTABLE");
        assertThat(jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE item_handle=?", fixture.item())).isEqualTo(before);
    }

    @Test @Order(7)
    void aCommittedIntentCannotBeRetargetedToAnotherPhysicalVersion() {
        var fixture = fencedObject("fixed-intent.txt");
        var before = jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE item_handle=?", fixture.item());
        assertThatThrownBy(() -> jdbc.update("UPDATE data_nas_copy_cleanup_items SET physical_version='version-two' WHERE item_handle=?",
            fixture.item())).hasStackTraceContaining("NAS_COPY_TARGET_IMMUTABLE");
        assertThat(jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE item_handle=?", fixture.item())).isEqualTo(before);
    }

    @Test @Order(8)
    void anUncertainDeleteCannotLoseItsIntentOrReturnToReady() {
        var fixture = fencedObject("uncertain-intent.txt");
        jdbc.update("UPDATE data_nas_copy_cleanup_items SET status='OUTCOME_UNKNOWN',row_version=row_version+1 WHERE item_handle=?",
            fixture.item());
        var before = jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE item_handle=?", fixture.item());
        assertThatThrownBy(() -> jdbc.update("UPDATE data_nas_copy_cleanup_items SET status='READY',intent_digest=NULL WHERE item_handle=?",
            fixture.item())).hasStackTraceContaining("NAS_COPY_INTENT_IMMUTABLE");
        assertThatThrownBy(() -> jdbc.update("UPDATE data_nas_copy_cleanup_items SET intent_digest=? WHERE item_handle=?",
            "2".repeat(64), fixture.item())).hasStackTraceContaining("NAS_COPY_INTENT_IMMUTABLE");
        assertThat(jdbc.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE item_handle=?", fixture.item())).isEqualTo(before);
    }

    @Test @Order(9)
    void aFenceCannotOpenWhileTheExactDeleteOutcomeIsUnknown() {
        var fixture = fencedObject("owned-fence.txt");
        jdbc.update("UPDATE data_nas_copy_cleanup_items SET status='OUTCOME_UNKNOWN',row_version=row_version+1 WHERE item_handle=?",
            fixture.item());
        assertThatThrownBy(() -> jdbc.update("""
            UPDATE data_nas_copy_key_fences SET state='OPEN',owner_item_handle=NULL,row_version=row_version+1
            WHERE key_digest=?
            """, fixture.keyDigest())).hasStackTraceContaining("NAS_COPY_FENCE_RELEASE_REQUIRES_RECEIPT");
        assertThat(jdbc.queryForObject("SELECT state FROM data_nas_copy_key_fences WHERE key_digest=?",
            String.class, fixture.keyDigest())).isEqualTo("FENCED");
    }

    @Test @Order(10)
    void aPersistedKeyFenceCannotBeDeletedOrMovedToAnotherKey() {
        var fixture = fencedObject("immutable-fence.txt");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM data_nas_copy_key_fences WHERE key_digest=?",
            fixture.keyDigest())).hasStackTraceContaining("NAS_COPY_FENCE_IMMUTABLE");
        assertThatThrownBy(() -> jdbc.update("UPDATE data_nas_copy_key_fences SET object_key=? WHERE key_digest=?",
            fixture.key()+"-moved", fixture.keyDigest())).hasStackTraceContaining("NAS_COPY_FENCE_IMMUTABLE");
        assertThat(jdbc.queryForObject("SELECT object_key FROM data_nas_copy_key_fences WHERE key_digest=?",
            String.class, fixture.keyDigest())).isEqualTo(fixture.key());
    }

    @Test @Order(11)
    void anUnresolvedKeyFenceCannotBeTransferredToAnotherItem() {
        var fixture = fencedObject("first-owner.txt");
        var other = fencedObject("second-owner.txt");
        assertThatThrownBy(() -> jdbc.update("UPDATE data_nas_copy_key_fences SET owner_item_handle=? WHERE key_digest=?",
            other.item(),fixture.keyDigest())).hasStackTraceContaining("NAS_COPY_FENCE_OWNER_IMMUTABLE");
        assertThat(jdbc.queryForObject("SELECT owner_item_handle FROM data_nas_copy_key_fences WHERE key_digest=?",
            String.class,fixture.keyDigest())).isEqualTo(fixture.item());
    }

    @Test @Order(12)
    void swappedAttemptReferencesUseOneDeterministicKeyLockOrder() throws Exception {
        var fixture = fencedObject("race-anchor.txt");
        long a = openObject("race-a"), b = openObject("race-b");
        long job = conversionJob(fixture, a);
        jdbc.execute("""
            CREATE TRIGGER ncc_test_pause AFTER UPDATE ON data_nas_copy_key_fences FOR EACH ROW
            BEGIN
                IF @ncc_race_pause=1 THEN SET @ncc_race_pause=0; DO SLEEP(0.25); END IF;
            END
            """);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var start = new java.util.concurrent.CountDownLatch(1);
            var first = executor.submit(() -> { insertAttempt(job, 1, a, b, start); return null; });
            var second = executor.submit(() -> { insertAttempt(job, 2, b, a, start); return null; });
            start.countDown();
            first.get(10, java.util.concurrent.TimeUnit.SECONDS);
            second.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_conversion_attempts WHERE conversion_job_id=?",
                Integer.class, job)).isEqualTo(2);
        } finally {
            jdbc.execute("DROP TRIGGER ncc_test_pause");
        }
    }

    @Test @Order(13)
    void repeatedIdsAndPhysicalKeyAliasesAcquireTheFenceOnlyOnce() throws Exception {
        long a = openObject("deduplicated-key");
        jdbc.update("""
            INSERT INTO data_storage_objects(provider,bucket,object_key,object_version,source_provider)
            SELECT 'S3_COMPATIBLE',bucket,object_key,'alias-version','NAS' FROM data_storage_objects WHERE id=?
            """, a);
        long b = jdbc.queryForObject("SELECT id FROM data_storage_objects WHERE object_version='alias-version'", Long.class);
        jdbc.execute("CREATE TRIGGER ncc_test_count AFTER UPDATE ON data_nas_copy_key_fences FOR EACH ROW SET @ncc_visits=COALESCE(@ncc_visits,0)+1");
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute("SET @ncc_visits=0");
            statement.execute("CALL nas_copy_assert_objects(JSON_ARRAY(" + a + "," + b + "," + a + ",NULL))");
            try (var result = statement.executeQuery("SELECT @ncc_visits")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getInt(1)).isEqualTo(1);
            }
        } finally { jdbc.execute("DROP TRIGGER ncc_test_count"); }
    }

    @Test @Order(14)
    void currentRereadRejectsAPhysicalVersionChangedWhileWaitingForTheFence() throws Exception {
        long a = openObject("version-drift");
        try (var blocker = source.getConnection(); var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            blocker.setAutoCommit(false);
            blocker.createStatement().execute("CALL nas_copy_assert_object(" + a + ")");
            var waiting = executor.submit(() -> {
                try (var connection = source.getConnection(); var statement = connection.createStatement()) {
                    connection.setAutoCommit(false);
                    try { statement.execute("CALL nas_copy_assert_object(" + a + ")"); }
                    finally { connection.rollback(); }
                }
                return null;
            });
            try {
                awaitFenceWait();
                blocker.createStatement().executeUpdate("UPDATE data_storage_objects SET object_version='changed-version' WHERE id=" + a);
                blocker.commit();
                assertThatThrownBy(() -> waiting.get(10, java.util.concurrent.TimeUnit.SECONDS))
                    .hasStackTraceContaining("NAS_COPY_OBJECT_CHANGED");
            } finally { blocker.rollback(); }
        }
    }

    @Test @Order(15)
    void aFenceCommittedWhileAReferenceWaitsRejectsPublication() throws Exception {
        var fixture = cleanupObject("late-fence", false);
        long job = conversionJob(fixture, fixture.object());
        try (var blocker = source.getConnection(); var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.prepareStatement("UPDATE data_nas_copy_key_fences SET state='FENCED',owner_item_handle=? WHERE key_digest=?")) {
                statement.setString(1, fixture.item()); statement.setString(2, fixture.keyDigest()); statement.executeUpdate();
            }
            var waiting = executor.submit(() -> {
                insertAttempt(job, 1, fixture.object(), fixture.object(), new java.util.concurrent.CountDownLatch(0));
                return null;
            });
            try {
                awaitFenceWait();
                blocker.commit();
                assertThatThrownBy(() -> waiting.get(10, java.util.concurrent.TimeUnit.SECONDS)).hasStackTraceContaining("NAS_COPY_KEY_FENCED");
            } finally { blocker.rollback(); }
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_conversion_attempts WHERE conversion_job_id=?",
            Integer.class, job)).isZero();
    }

    @Test @Order(16)
    void aRawStorageUriCannotPublishAReferenceBehindTheFence() {
        var fixture = fencedObject("raw-uri.txt");
        assertThatThrownBy(() -> jdbc.update("UPDATE data_file_resources SET storage_uri=? WHERE id=?",
            "minio://cleanup-fixture/" + fixture.key(), fixture.file())).hasStackTraceContaining("NAS_COPY_KEY_FENCED");
    }

    @Test @Order(17)
    void knownRawLocatorWritersHaveInsertAndUpdateGuards() {
        var writers = java.util.Map.of(
            "data_file_resources", java.util.List.of("storage_uri", "storage_key"),
            "mobile_upload_object_artifacts", java.util.List.of("provider", "bucket", "object_key"),
            "data_nas_intake_inventory", java.util.List.of("manifest_bucket", "manifest_object_key"),
            "data_file_delivery_cache_entries", java.util.List.of("cache_provider", "provider_object_ref"));
        writers.forEach((table, fields) -> {
            for (String event : java.util.List.of("INSERT", "UPDATE")) {
                var guards = jdbc.queryForList("""
                    SELECT ACTION_STATEMENT FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA=DATABASE()
                        AND EVENT_OBJECT_TABLE=? AND EVENT_MANIPULATION=? AND ACTION_TIMING='BEFORE'
                    """, String.class, table, event);
                assertThat(guards).as(table + " " + event).anyMatch(body -> body.contains("nas_copy_assert_")
                    && fields.stream().allMatch(field -> body.contains("NEW." + field)));
            }
        });
    }

    @Test @Order(18)
    void aRawReferenceAfterRetirementRequiresALiveUnretiredPhysicalVersion() {
        var fixture = fencedObject("raw-retired.txt");
        completeAbsence(fixture);
        String uri = "minio://cleanup-fixture/" + fixture.key();
        assertThatThrownBy(() -> jdbc.update("UPDATE data_file_resources SET storage_uri=? WHERE id=?", uri, fixture.file()))
            .hasStackTraceContaining("NAS_COPY_RAW_RECREATION_UNPROVEN");
        jdbc.update("""
            INSERT INTO data_storage_objects(provider,bucket,object_key,object_version,source_provider,storage_state)
            VALUES ('MINIO','cleanup-fixture',?,'new-live-version','NAS','OBJECT_STORED')
            """, fixture.key());
        assertThatCode(() -> jdbc.update("UPDATE data_file_resources SET storage_uri=? WHERE id=?", uri, fixture.file()))
            .doesNotThrowAnyException();
    }

    @org.junit.jupiter.params.ParameterizedTest @Order(19)
    @org.junit.jupiter.params.provider.ValueSource(strings = {"https://unknown.invalid/bucket/key", "opaque-key",
        "minio://cleanup-fixture/a%2Fb", "minio://cleanup-fixture/key?versionId=x",
        "minio://cleanup-fixture/key#fragment", "minio://cleanup-fixture/a/../key",
        "minio://cleanup-fixture/a\\key", "mínio://cleanup-fixture/key"})
    void ambiguousOrUnknownRawLocatorsFailClosed(String locator) {
        var fixture = fencedObject("invalid-locator.txt");
        assertThatThrownBy(() -> jdbc.update("UPDATE data_file_resources SET storage_uri=? WHERE id=?", locator, fixture.file()))
            .hasStackTraceContaining("NAS_COPY_LOCATOR_UNRESOLVED");
    }

    @Test @Order(20)
    void rawStorageKeysAndNewFileRowsCannotBypassTheFence() {
        var fixture = fencedObject("raw-key.txt");
        String asset = jdbc.queryForObject("SELECT asset_uuid FROM data_file_resources WHERE id=?", String.class, fixture.file());
        assertThatThrownBy(() -> jdbc.update("""
            UPDATE data_file_resources SET storage_provider='MINIO',storage_uri=?,storage_key=? WHERE id=?
            """, "object://asset/" + asset, "cleanup-fixture/" + fixture.key(), fixture.file()))
            .hasStackTraceContaining("NAS_COPY_KEY_FENCED");
        var files = new com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository(
            new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(source));
        assertThatThrownBy(() -> files.insertFileAsset(fixture.project(), "new-raw-key.txt", "OTHER", 3L,
            "s3://cleanup-fixture/" + fixture.key(), "MINIO", null, null, null, "V1", "NAS", "TEST", 1L))
            .hasStackTraceContaining("NAS_COPY_KEY_FENCED");
    }

    @Test @Order(21)
    void mobileArtifactInsertAndUpdateRespectThePhysicalKeyFence() {
        var fixture = fencedObject("mobile-locator.txt");
        String request = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO mobile_file_upload_batches(project_id,user_id,client_batch_id,kind,expected_size)
            VALUES (?,1,?,'PHOTO',1)
            """, fixture.project(), request);
        long batch = jdbc.queryForObject("SELECT id FROM mobile_file_upload_batches WHERE client_batch_id=?", Long.class, request);
        jdbc.update("""
            INSERT INTO mobile_file_upload_requests(project_id,user_id,idempotency_key,batch_id,batch_index,
                original_name,safe_name,detected_content_type,size_bytes) VALUES (?,1,?,?,0,'image.png','image.png','image/png',3)
            """, fixture.project(), request, batch);
        long upload = jdbc.queryForObject("SELECT id FROM mobile_file_upload_requests WHERE idempotency_key=?", Long.class, request);
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO mobile_upload_object_artifacts(upload_id,object_role,provider,bucket,object_key,object_key_digest)
            VALUES (?,'PROMOTED','MINIO','cleanup-fixture',?,?)
            """, upload, fixture.key(), fixture.keyDigest())).hasStackTraceContaining("NAS_COPY_KEY_FENCED");
        jdbc.update("""
            INSERT INTO mobile_upload_object_artifacts(upload_id,object_role,provider,bucket,object_key,object_key_digest)
            VALUES (?,'PROMOTED','MINIO','cleanup-fixture','unfenced-key',?)
            """, upload, "a".repeat(64));
        assertThatThrownBy(() -> jdbc.update("UPDATE mobile_upload_object_artifacts SET object_key=?,object_key_digest=? WHERE upload_id=?",
            fixture.key(), fixture.keyDigest(), upload)).hasStackTraceContaining("NAS_COPY_KEY_FENCED");
    }

    @Test @Order(22)
    void inventoryManifestInsertUpdateAndPartialLocatorsFailClosed() {
        var fixture = fencedObject("manifest-locator.txt");
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS','/isolated-not-opened','PREFIX')", fixture.project());
        long mapping = jdbc.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?", Long.class, fixture.project());
        jdbc.update("""
            INSERT INTO data_nas_initialization_roots(project_id,project_handle,mapping_id,mapping_path_digest,root_identity_digest,rule_version)
            VALUES (?,?,?, ?,?,'test-v1')
            """, fixture.project(), "nsp_" + UUID.randomUUID(), mapping, "a".repeat(64), "b".repeat(64));
        String run = "nsr_" + UUID.randomUUID();
        jdbc.update("""
            INSERT INTO data_nas_initialization_runs(run_handle,project_id,generation,mode,root_identity_digest,rule_version,
                idempotency_digest,request_digest,requested_by) VALUES (?,?,1,'INITIALIZE',?,'test-v1',?,?,1)
            """, run, fixture.project(), "b".repeat(64), "c".repeat(64), "d".repeat(64));
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO data_nas_intake_inventory(run_handle,checkpoint_payload,checkpoint_digest,inventory_pass,manifest_bucket,manifest_object_key)
            VALUES (?,'x',?,'ENUMERATE','cleanup-fixture',?)
            """, run, "e".repeat(64), fixture.key())).hasStackTraceContaining("NAS_COPY_KEY_FENCED");
        jdbc.update("INSERT INTO data_nas_intake_inventory(run_handle,checkpoint_payload,checkpoint_digest,inventory_pass) VALUES (?,'x',?,'ENUMERATE')",
            run, "e".repeat(64));
        assertThatThrownBy(() -> jdbc.update("UPDATE data_nas_intake_inventory SET manifest_bucket='cleanup-fixture',manifest_object_key=? WHERE run_handle=?",
            fixture.key(), run)).hasStackTraceContaining("NAS_COPY_KEY_FENCED");
        assertThatThrownBy(() -> jdbc.update("UPDATE data_nas_intake_inventory SET manifest_bucket='cleanup-fixture' WHERE run_handle=?", run))
            .hasStackTraceContaining("NAS_COPY_LOCATOR_UNRESOLVED");
    }

    @Test @Order(23)
    void missingObjectsAndUnsupportedStructuredProvidersAreRejected() {
        assertThatThrownBy(() -> jdbc.execute("CALL nas_copy_assert_objects(JSON_ARRAY(9223372036854775807))"))
            .hasStackTraceContaining("NAS_COPY_OBJECT_REQUIRED");
        assertThatThrownBy(() -> jdbc.execute("CALL nas_copy_assert_raw_keys(JSON_ARRAY(JSON_OBJECT('provider','UNKNOWN','bucket','cleanup-fixture','key','test')))"))
            .hasStackTraceContaining("NAS_COPY_LOCATOR_UNRESOLVED");
        assertThatThrownBy(() -> jdbc.execute("CALL nas_copy_assert_delivery_ref('TENCENT_COS','minio://cleanup-fixture/test')"))
            .hasStackTraceContaining("NAS_COPY_LOCATOR_UNRESOLVED");
        assertThatCode(() -> jdbc.execute("CALL nas_copy_assert_delivery_ref('TENCENT_COS','delivery-cache/v1/known-key')"))
            .doesNotThrowAnyException();
    }

    @Test @Order(24)
    void anObjectWithAnUnknownProviderCannotSilentlySkipPublicationGuards() {
        String key = "unknown/" + UUID.randomUUID();
        jdbc.update("INSERT INTO data_storage_objects(provider,object_key,source_provider) VALUES ('UNKNOWN',?,'NAS')", key);
        long object = jdbc.queryForObject("SELECT id FROM data_storage_objects WHERE object_key=?", Long.class, key);
        assertThatThrownBy(() -> jdbc.execute("CALL nas_copy_assert_object(" + object + ")"))
            .hasStackTraceContaining("NAS_COPY_LOCATOR_UNRESOLVED");
    }

    @Test @Order(25)
    void anOversizedRawBucketCannotBeTruncatedIntoADifferentFenceIdentity() {
        var fixture = fencedObject("oversized-bucket.txt");
        assertThatThrownBy(() -> jdbc.update("UPDATE data_file_resources SET storage_uri=? WHERE id=?",
            "minio://" + "a".repeat(256) + "/key", fixture.file())).hasStackTraceContaining("NAS_COPY_LOCATOR_UNRESOLVED");
    }

    private static void awaitFenceWait() throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            int waits = jdbc.queryForObject("""
                SELECT COUNT(*) FROM performance_schema.data_lock_waits waiting
                JOIN performance_schema.data_locks requested ON requested.ENGINE_LOCK_ID=waiting.REQUESTING_ENGINE_LOCK_ID
                WHERE requested.OBJECT_SCHEMA=? AND requested.OBJECT_NAME='data_nas_copy_key_fences'
                """, Integer.class, schema);
            if (waits > 0) return;
            Thread.sleep(10);
        }
        throw new AssertionError("Reference writer did not reach the physical-key lock boundary");
    }

    private static void insertAttempt(long job, int attempt, long a, long b,
        java.util.concurrent.CountDownLatch start) throws Exception {
        try (var connection = source.getConnection()) {
            connection.setTransactionIsolation(java.sql.Connection.TRANSACTION_READ_COMMITTED);
            connection.setAutoCommit(false);
            try {
                connection.createStatement().execute("SET @ncc_race_pause=1");
                start.await();
                try (var statement = connection.prepareStatement("""
                    INSERT INTO visualization_conversion_attempts(conversion_job_id,provider,attempt_no,status,
                        output_glb_object_id,thumbnail_object_id) VALUES (?,'BLENDER',?,'READY',?,?)
                    """)) {
                    statement.setLong(1, job); statement.setInt(2, attempt);
                    statement.setLong(3, a); statement.setLong(4, b); statement.executeUpdate();
                }
                connection.commit();
                return;
            } catch (Exception failure) {
                connection.rollback();
                throw failure;
            }
        }
    }

    private static long openObject(String name) {
        String key = "test/" + UUID.randomUUID() + "/" + name;
        jdbc.update("""
            INSERT INTO data_storage_objects(provider,bucket,object_key,object_version,source_provider)
            VALUES ('MINIO','cleanup-fixture',?,'version-one','NAS')
            """, key);
        return jdbc.queryForObject("SELECT id FROM data_storage_objects WHERE object_key=?", Long.class, key);
    }

    private static long conversionJob(Fixture fixture, long object) {
        jdbc.update("INSERT INTO data_file_object_versions(file_id,storage_object_id,version_no) VALUES (?,?,'V1')",
            fixture.file(), object);
        long version = jdbc.queryForObject("SELECT id FROM data_file_object_versions WHERE file_id=?", Long.class, fixture.file());
        String identity = UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
            INSERT INTO visualization_conversion_jobs(project_id,file_id,source_object_version_id,preview_profile,
                selected_provider,status,idempotency_key) VALUES (?,?,?,'QUICK_3D','BLENDER','PENDING',?)
            """, fixture.project(), fixture.file(), version, identity);
        return jdbc.queryForObject("SELECT id FROM visualization_conversion_jobs WHERE idempotency_key=?", Long.class, identity);
    }

    private static void completeAbsence(Fixture fixture) {
        var transaction = new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThatCode(() -> transaction.executeWithoutResult(ignored -> {
            jdbc.update("UPDATE data_storage_objects SET deleted=1,delete_token=id WHERE id=?", fixture.object());
            jdbc.update("""
                INSERT INTO core_audit_logs(project_id,module_code,action_code,target_type,target_id,operator_id,trace_id,details_json)
                VALUES (?,'nas-copy-cleanup','storage.nas-copy-cleanup.absent-confirmed','NAS_COPY_CLEANUP_ITEM',?,1,?,'{}')
                """, fixture.project(), fixture.item(), UUID.randomUUID().toString());
            jdbc.update("""
                UPDATE data_nas_copy_cleanup_items SET status='ABSENT_CONFIRMED',absence_confirmed_at=UTC_TIMESTAMP(6),
                  lease_token_digest=NULL,lease_expires_at=NULL,row_version=row_version+1 WHERE item_handle=?
                """, fixture.item());
            jdbc.update("UPDATE data_nas_copy_key_fences SET state='OPEN',owner_item_handle=NULL,row_version=row_version+1 WHERE key_digest=?",
                fixture.keyDigest());
        })).doesNotThrowAnyException();
    }

    @Test @Order(33)
    void tenConnectionReplaysAdmitExactlyOneDurableCommand() throws Exception {
        var fixture = cleanupObject("command-replay.txt", false);
        jdbc.update("UPDATE data_nas_copy_cleanup_plans SET status='DRAFT' WHERE plan_handle=?", fixture.plan());
        var ledger = new JdbcNasCopyCleanupCommandLedger(
            new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(source), java.time.Clock.systemUTC());
        var executor = java.util.concurrent.Executors.newFixedThreadPool(10);
        var start = new java.util.concurrent.CountDownLatch(1);
        try {
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<JdbcNasCopyCleanupCommandLedger.Admission>>();
            for (int index = 0; index < 10; index++) tasks.add(executor.submit(() -> {
                start.await();
                var transaction = new org.springframework.transaction.support.TransactionTemplate(
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
                transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
                transaction.setTimeout(15);
                return transaction.execute(status -> ledger.begin(fixture.plan(), 1L, "e".repeat(64), "f".repeat(64),
                    "d".repeat(64), 1L, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
            }));
            start.countDown();
            var results = new java.util.ArrayList<JdbcNasCopyCleanupCommandLedger.Admission>();
            for (var task : tasks) results.add(task.get(20, java.util.concurrent.TimeUnit.SECONDS));
            assertThat(results.stream().filter(value -> !value.replayed())).hasSize(1);
            assertThat(results.stream().map(JdbcNasCopyCleanupCommandLedger.Admission::commandId).distinct()).hasSize(1);
            assertThat(results.stream().filter(JdbcNasCopyCleanupCommandLedger.Admission::replayed))
                .allSatisfy(value -> assertThat(value.lease()).isNull());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands WHERE plan_handle=?",
                Long.class, fixture.plan())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT execution_epoch FROM data_nas_copy_cleanup_plans WHERE plan_handle=?",
                Long.class, fixture.plan())).isEqualTo(1);
        } finally { executor.shutdownNow(); }
    }

    @Test @Order(34)
    void rolledBackAdmissionLeavesNoAuthorityEvenIfTheCallerKeptTheLeaseObject() {
        var fixture = cleanupObject("command-rollback.txt", false);
        jdbc.update("UPDATE data_nas_copy_cleanup_plans SET status='DRAFT' WHERE plan_handle=?", fixture.plan());
        var ledger = new JdbcNasCopyCleanupCommandLedger(
            new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(source), java.time.Clock.systemUTC());
        var transaction = new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        var admitted = transaction.execute(status -> {
            var result = ledger.begin(fixture.plan(), 1L, "e".repeat(64), "f".repeat(64), "d".repeat(64), 1L,
                JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1);
            status.setRollbackOnly();
            return result;
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_commands WHERE plan_handle=?",
            Long.class, fixture.plan())).isZero();
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> ledger.requireOwned(admitted.lease())))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_COMMAND_LEASE_LOST");
    }

    @Test @Order(35)
    void pauseStoresASafeJsonObjectWithoutClaimingAnObject() {
        var fixture = cleanupObject("command-pause.txt", false);
        jdbc.update("UPDATE data_nas_copy_cleanup_plans SET status='DRAFT' WHERE plan_handle=?", fixture.plan());
        var ledger = new JdbcNasCopyCleanupCommandLedger(
            new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(source), java.time.Clock.systemUTC());
        var transaction = new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        var paused = transaction.execute(status -> ledger.begin(fixture.plan(), 1L, "e".repeat(64), "f".repeat(64),
            "d".repeat(64), 1L, JdbcNasCopyCleanupCommandLedger.Operation.PAUSE, 0));
        assertThat(paused.lease()).isNull();
        assertThat(jdbc.queryForObject("""
            SELECT JSON_UNQUOTE(JSON_EXTRACT(safe_receipt_json,'$.planStatus'))
            FROM data_nas_copy_cleanup_commands WHERE id=?
            """, String.class, paused.commandId())).isEqualTo("PAUSED");
        assertThat(jdbc.queryForObject("SELECT status FROM data_nas_copy_cleanup_items WHERE item_handle=?",
            String.class, fixture.item())).isEqualTo("DELETE_REQUESTED");
    }

    @Test @Order(36)
    void aPlanCannotBorrowAnotherPlansExecutionCommand() {
        var first = cleanupObject("command-parent.txt", false);
        var other = cleanupObject("command-other.txt", false);
        jdbc.update("UPDATE data_nas_copy_cleanup_plans SET status='DRAFT' WHERE plan_handle=?", first.plan());
        var ledger = new JdbcNasCopyCleanupCommandLedger(
            new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(source), java.time.Clock.systemUTC());
        var transaction = new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.execute(status -> ledger.begin(first.plan(), 1L, "e".repeat(64), "f".repeat(64),
            "d".repeat(64), 1L, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE, 1));
        assertThatThrownBy(() -> jdbc.update("""
            UPDATE data_nas_copy_cleanup_plans destination JOIN data_nas_copy_cleanup_plans origin ON origin.plan_handle=?
            SET destination.execution_command_id=origin.execution_command_id,
              destination.execution_epoch=origin.execution_epoch,destination.execution_token_digest=origin.execution_token_digest,
              destination.execution_lease_expires_at=origin.execution_lease_expires_at
            WHERE destination.plan_handle=?
            """, first.plan(), other.plan())).hasStackTraceContaining("fk_nas_copy_plan_execution");
    }

    private static Fixture fencedObject(String name) {
        return cleanupObject(name, true);
    }

    private static Fixture cleanupObject(String name, boolean fence) {
        String code = "NCC-" + UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Cleanup fixture','TEST')", code);
        long project = jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?", Long.class, code);
        var files = new com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository(
            new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(source));
        long file = files.insertFileAsset(project,name,"OTHER",3L,"nas:///isolated/"+name,"NAS",
            "/isolated/"+name,null,null,"V1","NAS","TEST",1L);
        String key = "test/" + UUID.randomUUID() + "/" + name;
        jdbc.update("""
            INSERT INTO data_storage_objects(provider,bucket,object_key,object_version,checksum,size_bytes,source_provider,etag)
            VALUES ('MINIO','cleanup-fixture',?,'version-one',?,3,'NAS','fixture-etag')
            """, key, "a".repeat(64));
        long object = jdbc.queryForObject("SELECT id FROM data_storage_objects WHERE object_key=?", Long.class, key);
        String plan = "ncp_" + UUID.randomUUID();
        String item = "nci_" + UUID.randomUUID();
        jdbc.update("""
            INSERT INTO data_nas_copy_cleanup_plans(plan_handle,project_id,requested_by,idempotency_digest,
              request_digest,manifest_digest,cutoff_at,expires_at,max_delete_bytes,status)
            VALUES (?,?,1,?,?,?,UTC_TIMESTAMP(6),DATE_ADD(UTC_TIMESTAMP(6),INTERVAL 1 HOUR),100,'RUNNING')
            """, plan, project, "b".repeat(64), "c".repeat(64), "d".repeat(64));
        String digest = NasCopyCleanupPolicy.keyDigest("MINIO", "cleanup-fixture", key);
        jdbc.update("""
            INSERT INTO data_nas_copy_cleanup_items(item_handle,plan_handle,item_sequence,storage_object_id,file_id,
              snapshot_digest,status,key_digest,provider,bucket,object_key,physical_version,etag,checksum,size_bytes,
              lease_epoch,lease_token_digest,lease_expires_at,intent_digest,physical_digest)
            VALUES (?,?,1,?,?,?,'DELETE_REQUESTED',?,'MINIO','cleanup-fixture',?,'version-one','fixture-etag',?,3,
              1,?,DATE_ADD(UTC_TIMESTAMP(6),INTERVAL 120 SECOND),?,?)
            """, item, plan, object, file, "e".repeat(64), digest, key, "a".repeat(64), "f".repeat(64),
            "1".repeat(64), NasCopyCleanupPolicy.identityDigest("MINIO", "cleanup-fixture", key, "version-one"));
        if (fence) jdbc.update("""
            INSERT INTO data_nas_copy_key_fences(key_digest,provider,bucket,object_key,state,owner_item_handle)
            VALUES (?,'MINIO','cleanup-fixture',?,'FENCED',?)
            ON DUPLICATE KEY UPDATE state='FENCED',owner_item_handle=VALUES(owner_item_handle)
            """, digest, key, item);
        return new Fixture(project,file,object,plan,item,key,digest);
    }

    private record Fixture(long project,long file,long object,String plan,String item,String key,String keyDigest) { }

    private static int migrate(String target) {
        return Flyway.configure().dataSource(source).locations(
            System.getProperty("nas.copy.test.migration-location", "classpath:db/migration"))
            .target(target).load().migrate().migrationsExecuted;
    }
}
