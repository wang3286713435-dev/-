package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupPlanWriter.Created;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupPlanWriter.Request;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupPlanWriter.Snapshot;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupPlanWriter.ItemInput;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupPlanWriter.RetainedRef;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupNasProofService.VerifiedNasProof;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.Target;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.support.TransactionTemplate;

/** Full real V1..V115 and InnoDB. Private source-proof handles are mocked; no NAS/SDK or p_s owner proof. */
@EnabledIfEnvironmentVariable(named = "NAS_COPY_PLAN_WRITER_MYSQL_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JdbcNasCopyCleanupPlanWriterMysqlTest {
    private static final String SERVER = "6048df66-d71e-11f1-8c5b-627c4d7346af";
    private static final Instant NOW = Instant.parse("2026-11-03T12:00:00Z");
    private static final Instant OLD = NOW.minusSeconds(3600);
    private static final Instant CUTOFF = NOW.minusSeconds(60);
    private static final String HASH = "a".repeat(64);
    private final Map<String, Object> evidence = new LinkedHashMap<>();
    private JdbcTemplate admin, sql;
    private DriverManagerDataSource source;
    private String schema;
    private boolean created;
    private long actor;
    private Candidate candidate;
    private MutableClock clock;
    private JdbcNasCopyCleanupPlanWriter writer;

    @BeforeAll void database() {
        String url = System.getenv("NAS_COPY_PLAN_WRITER_MYSQL_URL");
        assertThat(url).matches("jdbc:mysql://127\\.0\\.0\\.1:55215/mysql(?:\\?.*)?");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
        assertThat(admin.queryForObject("SELECT @@server_uuid", String.class)).isEqualTo(SERVER);
        assertThat(admin.queryForObject("SELECT VERSION()", String.class)).isEqualTo("8.4.10");
        evidence.put("serverUuid", SERVER);
        evidence.put("performanceSchemaEnabled", admin.queryForObject("SELECT @@performance_schema", Integer.class));
        evidence.put("lockOwnerProofClaimed", false);
        schema = "nas_plan_writer_mysql_" + UUID.randomUUID().toString().replace("-", "");
        assertThat(schema).matches("nas_plan_writer_mysql_[0-9a-f]{32}");
        evidence.put("schema", schema);
        evidence.put("createAttemptedAt", Instant.now().toString());
        saveEvidence();
        // Name is recorded before DDL so a failed setup still has an exact cleanup target.
        created = true;
        admin.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        evidence.put("createdAt", Instant.now().toString());
        saveEvidence();
        source = new DriverManagerDataSource(url.replace("/mysql", "/" + schema), "root", "");
        sql = new JdbcTemplate(source);
        var migrations = Flyway.configure().dataSource(source)
            .locations("filesystem:backend/delivery-app/src/main/resources/db/migration")
            .target("115").cleanDisabled(true).load().migrate();
        evidence.put("migrationsExecuted", migrations.migrationsExecuted);
        evidence.put("history", sql.queryForList("SELECT version,checksum,success FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank"));
        assertThat(sql.queryForObject("SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history", Integer.class)).isEqualTo(115);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success=0", Long.class)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version IN ('114','115') AND success=1", Long.class)).isEqualTo(2);
        actor = sql.queryForObject("SELECT id FROM core_users WHERE deleted=0 AND status='ACTIVE' ORDER BY id LIMIT 1", Long.class);
    }

    @AfterAll void cleanup() throws Exception {
        try {
            if (created) {
                assertThat(schema).matches("nas_plan_writer_mysql_[0-9a-f]{32}");
                assertThat(admin.queryForObject("SELECT @@server_uuid", String.class)).isEqualTo(SERVER);
                admin.execute("DROP DATABASE IF EXISTS `" + schema + "`");
                long remaining = admin.queryForObject("SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME=?", Long.class, schema);
                evidence.put("schemaCountAfterDrop", remaining);
                evidence.put("droppedAt", Instant.now().toString());
                assertThat(remaining).isZero();
            }
        } finally {
            evidence.put("actualNasIO", false);
            evidence.put("actualSdkIO", false);
            saveEvidence();
        }
    }

    private void saveEvidence() {
        try {
            new com.fasterxml.jackson.databind.ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                Path.of(System.getProperty("nas.plan.writer.evidence", "/tmp/nas-plan-writer-20261103"),
                    "mysql-schema-receipt.json").toFile(), evidence);
        } catch (java.io.IOException unavailable) { throw new IllegalStateException("OWNED_SCHEMA_EVIDENCE_UNAVAILABLE", unavailable); }
    }

    @BeforeEach void candidate() {
        clock = new MutableClock();
        writer = new JdbcNasCopyCleanupPlanWriter(new NamedParameterJdbcTemplate(source), clock);
        candidate = candidate(newProject());
    }

    @Test void tenConnectionsUseTheRealUniqueConstraintAndCreateOnePlanAndAudit() throws Exception {
        var ready = new CountDownLatch(10);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(10)) {
            var replies = new ArrayList<java.util.concurrent.Future<Created>>();
            for (int index = 0; index < 10; index++) replies.add(pool.submit(() -> {
                ready.countDown(); assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                return create(request(candidate, snapshot(candidate, NOW.minusSeconds(1)), 3), false);
            }));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue(); start.countDown();
            var results = new ArrayList<Created>();
            for (var reply : replies) results.add(reply.get(20, TimeUnit.SECONDS));
            assertThat(results.stream().map(Created::planHandle).distinct().count()).isEqualTo(1);
            assertThat(results.stream().filter(result -> !result.replayed()).count()).isEqualTo(1);
            String plan = results.getFirst().planHandle();
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_plans WHERE project_id=?", Long.class, candidate.project)).isEqualTo(1);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_items WHERE plan_handle=?", Long.class, plan)).isEqualTo(1);
            assertThat(audits(plan)).isEqualTo(1);
            assertThatThrownBy(() -> sql.update("""
                INSERT INTO data_nas_copy_cleanup_plans(plan_handle,project_id,requested_by,idempotency_digest,request_digest,
                    manifest_digest,cutoff_at,expires_at,max_delete_bytes)
                SELECT ?,project_id,requested_by,idempotency_digest,request_digest,manifest_digest,cutoff_at,expires_at,max_delete_bytes
                FROM data_nas_copy_cleanup_plans WHERE plan_handle=?
                """, "ncp_" + UUID.randomUUID(), plan)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        } finally { start.countDown(); }
    }

    @Test void refreshedNanosecondProofReusesTheFrozenManifestAndDoesNotMaskTupleDrift() {
        var first = create(request(candidate, snapshot(candidate, NOW.minusSeconds(1).plusNanos(123456789)), 3), false);
        var frozen = sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", first.planHandle());
        clock.value = NOW.plusSeconds(1);
        var fresh = snapshot(candidate, NOW.plusNanos(345678901));
        var replay = create(request(candidate, fresh, 3), false);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.planHandle()).isEqualTo(first.planHandle());
        assertThat(replay.manifestDigest()).isEqualTo(first.manifestDigest());
        assertThat(replay.expiresAt()).isEqualTo(first.expiresAt());
        assertThat(sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", first.planHandle())).isEqualTo(frozen);
        assertThat(audits(first.planHandle())).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT HEX(object_key) FROM data_nas_copy_cleanup_items WHERE plan_handle=?", String.class, first.planHandle()))
            .isEqualTo(java.util.HexFormat.of().formatHex(candidate.target.objectKey().getBytes(StandardCharsets.UTF_8)).toUpperCase(java.util.Locale.ROOT));
        for (String drift : List.of("PROVIDER", "VERSION", "SOURCE_VERSION")) {
            Target target = drift.equals("VERSION") ? new Target(candidate.object, "MINIO", "cleanup-writer", candidate.target.objectKey(),
                "other-version", "etag-one", HASH, 3) : fresh.target();
            var changed = new Snapshot(fresh.fileId(), fresh.sourceBindingId(), drift.equals("SOURCE_VERSION") ? 3 : fresh.sourceRowVersion(),
                fresh.sourceMtimeMillis(), fresh.sourceUriDigest(), fresh.sourcePathDigest(), fresh.sourceObservedAt(), target,
                fresh.objectCreatedAt(), fresh.objectUpdatedAt(), drift.equals("PROVIDER") ? "d".repeat(64) : fresh.providerDigest(),
                fresh.state(), fresh.reasonCode(), fresh.proof());
            assertThatThrownBy(() -> create(request(candidate, changed, 3), false))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_IDEMPOTENCY_CONFLICT").hasNoCause();
        }
    }

    @Test void anotherRequestCannotReuseTheSameScopedIdempotency() {
        create(request(candidate, snapshot(candidate, NOW.minusSeconds(1)), 3), false);
        assertThatThrownBy(() -> create(request(candidate, snapshot(candidate, NOW), 4), false))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_IDEMPOTENCY_CONFLICT");
    }

    @Test void projectAndHistoricalObjectOwnersCannotBeBorrowed() {
        long otherProject = newProject();
        var item = snapshot(candidate, NOW.minusSeconds(1));
        Request borrowed = new Request(otherProject, actor, "f".repeat(64), JdbcNasCopyCleanupPlanWriter.requestDigest(
            otherProject, actor, CUTOFF, 3, List.of(candidate.object)), CUTOFF, 3, List.of(item));
        assertThatThrownBy(() -> create(borrowed, false)).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_SCOPE_INVALID");
        var other = candidate(otherProject);
        assertThat(create(request(other, snapshot(other, NOW.minusSeconds(1)), 3), false).replayed()).isFalse();
        sql.update("INSERT INTO data_file_object_versions(file_id,storage_object_id,version_no,checksum,size_bytes,active) VALUES (?,?,'history',?,3,0)",
            other.file, candidate.object, HASH);
        assertThatThrownBy(() -> create(request(candidate, item, 3), false)).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_SCOPE_INVALID");
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_plans WHERE project_id=?", Long.class, candidate.project)).isZero();
    }

    @Test void caughtAuditFailureRollsBackPlanItemsAndRealAuditRows() {
        assertThatThrownBy(() -> transaction().execute(status -> {
            assertThatThrownBy(() -> writer.create(request(candidate, snapshot(candidate, NOW.minusSeconds(1)), 3), receipt -> {
                audit(candidate.project, receipt);
                throw new IllegalStateException("synthetic audit failure");
            })).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_WRITE_UNAVAILABLE").hasNoCause();
            return null;
        })).isInstanceOf(UnexpectedRollbackException.class);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_plans WHERE project_id=?", Long.class, candidate.project)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_items WHERE storage_object_id=?", Long.class, candidate.object)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM core_audit_logs WHERE project_id=? AND action_code='storage.nas-copy-cleanup.plan-created'", Long.class, candidate.project)).isZero();
    }

    @Test void actualV115TriggersKeepWriterSnapshotsImmutable() {
        var receipt = create(request(candidate, snapshot(candidate, NOW.minusSeconds(1)), 3), false);
        var frozen = sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", receipt.planHandle());
        for (String assignment : List.of("physical_version='replacement'", "source_row_version=99",
            "source_observed_at=DATE_ADD(source_observed_at,INTERVAL 1 SECOND)", "provider_digest='" + "d".repeat(64) + "'")) {
            assertThatThrownBy(() -> sql.update("UPDATE data_nas_copy_cleanup_items SET " + assignment + " WHERE plan_handle=?", receipt.planHandle()))
                .hasStackTraceContaining("NAS_COPY_TARGET_IMMUTABLE");
        }
        assertThatThrownBy(() -> sql.update("DELETE FROM data_nas_copy_cleanup_items WHERE plan_handle=?", receipt.planHandle()))
            .hasStackTraceContaining("NAS_COPY_RECEIPT_IMMUTABLE");
        assertThat(sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", receipt.planHandle())).isEqualTo(frozen);
    }

    @Test void aSecondPlanOrRetainedReferenceCannotBlockTheOriginalReadyPlan() {
        var first = create(request(candidate, snapshot(candidate, NOW.minusSeconds(1)), 3), false);
        var frozen = sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", first.planHandle());
        for (ItemInput input : List.of(snapshot(candidate, NOW), new RetainedRef(candidate.object, "NAS_COPY_SOURCE_PROOF_REQUIRED"))) {
            var original = request(candidate, input, 3);
            var otherKey = new Request(original.projectId(), original.creatorId(), "d".repeat(64), original.requestDigest(),
                original.cutoffAt(), original.maxDeleteBytes(), original.items());
            assertThatThrownBy(() -> create(otherKey, false)).hasFieldOrPropertyWithValue("code", "NAS_COPY_IDEMPOTENCY_CONFLICT");
        }
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_plans WHERE project_id=?", Long.class, candidate.project)).isEqualTo(1);
        assertThat(sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", first.planHandle())).isEqualTo(frozen);
        assertThat(audits(first.planHandle())).isEqualTo(1);
        assertThat(create(request(candidate, snapshot(candidate, NOW), 3), false).planHandle()).isEqualTo(first.planHandle());
    }

    @Test void tenDifferentIdempotenciesForOnePhysicalKeyCreateOnlyOnePlan() throws Exception {
        var ready = new CountDownLatch(10);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(10)) {
            var attempts = new ArrayList<java.util.concurrent.Future<Created>>();
            for (int index = 0; index < 10; index++) {
                String key = digest("different-plan-" + index);
                attempts.add(pool.submit(() -> {
                    ready.countDown(); assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                    var original = request(candidate, snapshot(candidate, NOW.minusSeconds(1)), 3);
                    var request = new Request(original.projectId(), actor, key, original.requestDigest(), CUTOFF, 3, original.items());
                    try { return create(request, false); }
                    catch (com.zhuoyu.delivery.shared.exception.BusinessException conflict) {
                        assertThat(conflict.getCode()).isEqualTo("NAS_COPY_IDEMPOTENCY_CONFLICT"); return null;
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue(); start.countDown();
            int admitted = 0;
            for (var attempt : attempts) if (attempt.get(20, TimeUnit.SECONDS) != null) admitted++;
            assertThat(admitted).isEqualTo(1);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_plans WHERE project_id=?", Long.class, candidate.project)).isEqualTo(1);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_items WHERE storage_object_id=?", Long.class, candidate.object)).isEqualTo(1);
        } finally { start.countDown(); }
    }

    @Test void nullableVersionAndMissingSourcePersistOnlyAsUnclaimableRetainedMetadata() {
        sql.update("DELETE FROM data_file_source_bindings WHERE id=?", candidate.binding);
        sql.update("UPDATE data_storage_objects SET object_version=NULL,size_bytes=NULL WHERE id=?", candidate.object);
        var request = request(candidate, new RetainedRef(candidate.object, "NAS_COPY_EXACT_VERSION_REQUIRED"), 1);
        var created = create(request, false);
        assertThat(created.totalBytes()).isZero();
        var frozen = sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", created.planHandle());
        assertThat(frozen).containsEntry("status", "RETAINED").containsEntry("physical_version", null)
            .containsEntry("source_binding_id", null).containsEntry("source_observed_at", null)
            .containsEntry("physical_digest", null).containsEntry("provider_digest", null).containsEntry("size_bytes", null);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_items WHERE plan_handle=? AND (status='READY' OR (status IN ('DELETE_REQUESTED','OUTCOME_UNKNOWN') AND intent_digest IS NOT NULL))",
            Long.class, created.planHandle())).isZero();
        assertThat(create(request, false).planHandle()).isEqualTo(created.planHandle());
        assertThatThrownBy(() -> sql.update("UPDATE data_nas_copy_cleanup_items SET physical_version='replacement' WHERE plan_handle=?", created.planHandle()))
            .hasStackTraceContaining("NAS_COPY_TARGET_IMMUTABLE");
        assertThat(sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", created.planHandle())).isEqualTo(frozen);
    }

    @Test void expiredPlansStillRequireControlledReplanningBeforeAnotherPlanCanUseTheKey() {
        var first = create(request(candidate, snapshot(candidate, NOW.minusSeconds(1)), 3), false);
        clock.value = NOW.plusSeconds(172800);
        var other = request(candidate, new RetainedRef(candidate.object, "NAS_COPY_SOURCE_PROOF_REQUIRED"), 1);
        var second = new Request(other.projectId(), actor, "d".repeat(64), other.requestDigest(), CUTOFF, 1, other.items());
        assertThatThrownBy(() -> create(second, false)).hasFieldOrPropertyWithValue("code", "NAS_COPY_IDEMPOTENCY_CONFLICT");
        var replay = create(request(candidate, snapshot(candidate, clock.value.minusSeconds(1)), 3), false);
        assertThat(replay.planHandle()).isEqualTo(first.planHandle());
        assertThat(replay.expiresAt()).isEqualTo(first.expiresAt());
    }

    private Created create(Request request, boolean failAudit) {
        return transaction().execute(status -> writer.create(request, receipt -> {
            audit(request.projectId(), receipt);
            if (failAudit) throw new IllegalStateException("synthetic audit failure");
        }));
    }

    private void audit(long project, Created receipt) {
        sql.update("""
            INSERT INTO core_audit_logs(project_id,module_code,action_code,target_type,target_id,operator_id,trace_id,details_json)
            VALUES (?,'nas-copy-cleanup','storage.nas-copy-cleanup.plan-created','NAS_COPY_CLEANUP_PLAN',?,?,?,'{}')
            """, project, receipt.planHandle(), actor, UUID.randomUUID().toString());
    }

    private long audits(String plan) {
        return sql.queryForObject("SELECT COUNT(*) FROM core_audit_logs WHERE action_code='storage.nas-copy-cleanup.plan-created' AND target_id=?", Long.class, plan);
    }

    private TransactionTemplate transaction() {
        var result = new TransactionTemplate(new DataSourceTransactionManager(source));
        result.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED); return result;
    }

    private long newProject() {
        String code = "PLAN-WRITER-" + UUID.randomUUID();
        sql.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Plan writer SQL fixture','TEST')", code);
        return sql.queryForObject("SELECT id FROM core_projects WHERE code=?", Long.class, code);
    }

    private Candidate candidate(long project) {
        String asset = UUID.randomUUID().toString(), locator = "/isolated/not-opened/" + asset;
        String key = "fixture/" + asset + "/目录/中文.txt";
        sql.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS',?,'PREFIX')", project, "/isolated/not-opened/" + asset);
        long mapping = sql.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=? ORDER BY id DESC LIMIT 1", Long.class, project);
        sql.update("""
            INSERT INTO data_file_resources(project_id,asset_uuid,original_name,file_kind,size_bytes,storage_provider,storage_uri,checksum)
            VALUES (?,?,'writer.bin','OTHER',3,'NAS',?,?)
            """, project, asset, locator, HASH);
        long file = sql.queryForObject("SELECT id FROM data_file_resources WHERE asset_uuid=?", Long.class, asset);
        String path = digest(locator);
        sql.update("""
            INSERT INTO data_file_source_bindings(file_id,asset_uuid,project_id,mapping_id,source_locator,source_path_digest,
                size_bytes,source_mtime_millis,checksum,content_state,stable_observation_count,row_version)
            VALUES (?,?,?,?,?,?,3,1000,?,'IN_SYNC',2,2)
            """, file, asset, project, mapping, locator, path, HASH);
        long binding = sql.queryForObject("SELECT id FROM data_file_source_bindings WHERE file_id=?", Long.class, file);
        sql.update("""
            INSERT INTO data_storage_objects(provider,bucket,object_key,object_version,etag,checksum,size_bytes,source_provider,
                source_uri_digest,source_path_digest,storage_state,migration_status,created_at,updated_at,last_verified_at)
            VALUES ('MINIO','cleanup-writer',?,'physical-version','etag-one',?,3,'NAS',?,?,'OBJECT_STORED','COMPLETED',?,?,?)
            """, key, HASH, path, path, Timestamp.from(OLD), Timestamp.from(OLD), Timestamp.from(OLD));
        long object = sql.queryForObject("SELECT id FROM data_storage_objects WHERE bucket='cleanup-writer' AND object_key=?", Long.class, key);
        sql.update("""
            INSERT INTO data_object_migration_tasks(project_id,file_id,target_object_id,source_provider,target_provider,
                source_uri_digest,source_path_digest,migration_status,storage_state,created_at,updated_at,started_at,completed_at,last_verified_at)
            VALUES (?,?,?,'NAS','MINIO',?,?,'COMPLETED','OBJECT_STORED',?,?,?,?,?)
            """, project, file, object, path, path, Timestamp.from(OLD), Timestamp.from(OLD), Timestamp.from(OLD), Timestamp.from(OLD), Timestamp.from(OLD));
        return new Candidate(project, file, binding, object, path,
            new Target(object, "MINIO", "cleanup-writer", key, "physical-version", "etag-one", HASH, 3));
    }

    private Snapshot snapshot(Candidate owner, Instant observed) {
        var proof = mock(VerifiedNasProof.class);
        when(proof.sourceBindingId()).thenReturn(owner.binding);
        when(proof.sourceRowVersion()).thenReturn(2L);
        when(proof.sourceMtimeMillis()).thenReturn(1000L);
        when(proof.sizeBytes()).thenReturn(3L);
        when(proof.checksum()).thenReturn(HASH);
        when(proof.observedAt()).thenReturn(observed);
        when(proof.sourceLocatorDigest()).thenReturn(owner.path);
        return new Snapshot(owner.file, owner.binding, 2, 1000, owner.path, owner.path, observed, owner.target,
            OLD, OLD, "e".repeat(64), NasCopyCleanupPolicy.ItemState.READY, null, proof);
    }

    private Request request(Candidate owner, ItemInput item, long maxBytes) {
        return new Request(owner.project, actor, "f".repeat(64), JdbcNasCopyCleanupPlanWriter.requestDigest(
            owner.project, actor, CUTOFF, maxBytes, List.of(owner.object)), CUTOFF, maxBytes, List.of(item));
    }

    private static String digest(String value) {
        try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception failure) { throw new AssertionError(failure); }
    }

    private record Candidate(long project, long file, long binding, long object, String path, Target target) { }
    private static final class MutableClock extends Clock {
        volatile Instant value = NOW;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return value; }
    }
}
