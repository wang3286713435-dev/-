package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.datasteward.asset.application.DynamicNasSourceBindingService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.storage.StorageMigrationApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.file.Files;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "NAS_P6_MYSQL_URL", matches = ".+")
class NasLegacyIntakeFenceMysqlIntegrationTest {
    static JdbcTemplate admin, jdbc;
    static DriverManagerDataSource source;
    static String schema;
    static final java.util.List<java.nio.file.Path> directories = new java.util.ArrayList<>();

    @BeforeAll static void database() {
        String url = System.getenv("NAS_P6_MYSQL_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/mysql(?:\\?.*)?")
            || url.startsWith("jdbc:mysql://127.0.0.1:3306/")) throw new IllegalStateException("Disposable loopback MySQL required");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
        schema = "nas_p6_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        source = new DriverManagerDataSource(url.replace("/mysql", "/" + schema), "root", "");
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("113").load().migrate();
    }

    @AfterAll static void cleanup() throws Exception {
        if (admin != null && schema != null) admin.execute("DROP DATABASE `" + schema + "`");
        for (var directory : directories) try (var paths = Files.walk(directory)) {
            for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }

    @Test void activeIntakeBlocksLegacySourceObservationBeforeAnyWrite() throws Exception {
        var fixture = fixture();
        var init = initialization();
        init.start(1, fixture.handle(), 0, "p6-source-observation", "INITIALIZE");
        var file = Files.createTempFile("nas-p6-source-", ".txt");
        try {
            var bindings = new DynamicNasSourceBindingService(new NamedParameterJdbcTemplate(source));
            assertThatThrownBy(() -> transaction().execute(ignored -> bindings.observe(fixture.mapping(), file, 0, 0, 1L)))
                .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PROJECT_BUSY");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_source_bindings WHERE project_id=?", Integer.class, fixture.project())).isZero();
        } finally { Files.delete(file); }
    }

    static TransactionTemplate transaction() {
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return tx;
    }

    @Test void intakeCanQueueButCannotClaimUntilLegacyWorkDrains() {
        var fixture = fixture();
        jdbc.update("INSERT INTO data_object_migration_tasks(project_id,migration_status) VALUES (?,'RUNNING')", fixture.project());
        var init = initialization();
        var run = init.start(1, fixture.handle(), 0, "p6-legacy-drain-test", "INITIALIZE");
        assertThatThrownBy(() -> init.claim(1, fixture.handle(), run.runHandle(), 0, "p6-worker", 60))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_LEGACY_BUSY");
        assertThat(jdbc.queryForObject("SELECT migration_status FROM data_object_migration_tasks WHERE project_id=?", String.class, fixture.project())).isEqualTo("RUNNING");
        jdbc.update("UPDATE data_object_migration_tasks SET migration_status='COMPLETED' WHERE project_id=?", fixture.project());
        assertThat(init.claim(1, fixture.handle(), run.runHandle(), 0, "p6-worker", 60)).isNotNull();
    }

    @Test void readyAutopilotPositiveControlIsFencedOnlyForTheOwnedProject() throws Exception {
        var owned = fixture();
        var other = fixture();
        long ownedFile = executableFile(owned);
        executableFile(other);
        var legacy = legacy();
        java.util.List<com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageObjectificationAutopilotProject> projects =
            ReflectionTestUtils.invokeMethod(legacy, "autopilotProjectRows", 1L);
        assertThat(projects).filteredOn(p -> p.projectId().equals(owned.project()) || p.projectId().equals(other.project()))
            .hasSize(2).allSatisfy(p -> { assertThat(p.status()).isEqualTo("READY"); assertThat(p.eligibleCandidateFiles()).isEqualTo(1); });
        assertThat(candidates(legacy, owned.project())).hasSize(1);
        initialization().start(1, owned.handle(), 0, "p6-ready-positive-control", "INITIALIZE");
        assertThat(candidates(legacy(), owned.project())).isEmpty();
        assertThat(candidates(legacy(), other.project())).hasSize(1);
        var patrol = new com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository(new NamedParameterJdbcTemplate(source));
        var cutoff = java.time.Instant.now().plusSeconds(3600);
        assertThat(patrol.listEnabledPatrolMappings(200, cutoff, cutoff)).extracting(PathMappingResponse::projectId)
            .contains(other.project()).doesNotContain(owned.project());
        assertThatThrownBy(() -> legacy.createTask(1L, owned.project(),
            new com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageMigrationTaskCreateRequest(java.util.List.of(ownedFile), "MINIO")))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PROJECT_BUSY");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_object_migration_tasks WHERE project_id=?", Integer.class, owned.project())).isZero();
    }

    static java.util.List<?> candidates(StorageMigrationApplicationService legacy, long project) {
        return ReflectionTestUtils.invokeMethod(legacy, "autopilotCandidateRows", 1L, project, 10);
    }

    @Test void repeatableReadSnapshotCannotHideWorkCommittedBeforeTheProjectMutex() throws Exception {
        var fixture = fixture();
        var snapshot = new java.util.concurrent.CountDownLatch(1);
        var locked = new java.util.concurrent.CountDownLatch(1);
        var checking = new java.util.concurrent.CountDownLatch(1);
        var commit = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> {
                var tx = transaction();
                tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
                tx.executeWithoutResult(ignored -> {
                    jdbc.queryForObject("SELECT COUNT(*) FROM data_object_migration_tasks WHERE project_id=?", Integer.class, fixture.project());
                    snapshot.countDown();
                    await(locked);
                    checking.countDown();
                    new NasLegacyExecutionFence(new NamedParameterJdbcTemplate(source)).requireLegacyDrained(fixture.project());
                });
            });
            var b = executor.submit(() -> {
                await(snapshot);
                transaction().executeWithoutResult(ignored -> {
                    new NasLegacyExecutionFence(new NamedParameterJdbcTemplate(source)).lockProject(fixture.project());
                    jdbc.update("INSERT INTO data_object_migration_tasks(project_id,migration_status) VALUES (?,'RUNNING')", fixture.project());
                    locked.countDown();
                    await(commit);
                });
            });
            try {
                await(checking);
                assertThat(a.isDone()).isFalse();
            } finally { commit.countDown(); }
            b.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThatThrownBy(() -> a.get(10, java.util.concurrent.TimeUnit.SECONDS))
                .hasCauseInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
                .cause().hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_LEGACY_BUSY");
        }
    }

    static void await(java.util.concurrent.CountDownLatch latch) {
        try { if (!latch.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("Timed out waiting for race boundary"); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
    }

    @Test void queueLeaseSkipsOwnedProjectAndStillLeasesAnotherReadyProject() throws Exception {
        var owned = fixture();
        var other = fixture();
        long ownedFile = executableFile(owned), otherFile = executableFile(other);
        long ownedJob = queue(owned, ownedFile, "PENDING"), otherJob = queue(other, otherFile, "PENDING");
        var first = ReflectionTestUtils.invokeMethod(legacy(), "leaseNextQueueJob", "p6-positive");
        assertThat(ReflectionTestUtils.<Long>invokeMethod(first, "jobId")).isEqualTo(ownedJob);
        jdbc.update("UPDATE data_objectification_jobs SET worker_lease_until=NULL,worker_lease_owner=NULL,job_status='QUEUED' WHERE id=?", ownedJob);
        initialization().start(1, owned.handle(), 0, "p6-owned-queue-fence", "INITIALIZE");
        var selected = ReflectionTestUtils.invokeMethod(legacy(), "leaseNextQueueJob", "p6-other");
        assertThat(ReflectionTestUtils.<Long>invokeMethod(selected, "jobId")).isEqualTo(otherJob);
        assertThat(jdbc.queryForObject("SELECT job_status FROM data_objectification_jobs WHERE id=?", String.class, ownedJob)).isEqualTo("QUEUED");
    }

    static long queue(Fixture fixture, long file, String status) {
        String code = "P6-" + UUID.randomUUID();
        jdbc.update("INSERT INTO data_objectification_jobs(job_code,job_name,project_ids_json,created_by) VALUES (?,'P6 isolated queue',?,1)", code, "[" + fixture.project() + "]");
        long job = jdbc.queryForObject("SELECT id FROM data_objectification_jobs WHERE job_code=?", Long.class, code);
        jdbc.update("""
            INSERT INTO data_objectification_job_items(job_id,project_id,file_id,item_status,size_bytes,source_binding_id,
              source_snapshot_size_bytes,source_snapshot_mtime_millis,source_snapshot_path_digest,source_snapshot_row_version)
            SELECT ?,project_id,file_id,?,size_bytes,id,size_bytes,source_mtime_millis,source_path_digest,row_version
            FROM data_file_source_bindings WHERE project_id=? AND file_id=?
            """, job, status, fixture.project(), file);
        return job;
    }

    @Test void anotherProjectsLeaseInAMixedJobDoesNotBlockCurrentIntake() throws Exception {
        var current = fixture();
        var other = fixture();
        long currentFile = executableFile(current), otherFile = executableFile(other);
        long job = queue(current,currentFile,"OBJECT_STORED");
        jdbc.update("""
            INSERT INTO data_objectification_job_items(job_id,project_id,file_id,item_status,size_bytes,source_binding_id,
              source_snapshot_size_bytes,source_snapshot_mtime_millis,source_snapshot_path_digest,source_snapshot_row_version)
            SELECT ?,project_id,file_id,'PENDING',size_bytes,id,size_bytes,source_mtime_millis,source_path_digest,row_version
            FROM data_file_source_bindings WHERE project_id=? AND file_id=?
            """,job,other.project(),otherFile);
        var init = initialization();
        var run = init.start(1,current.handle(),0,"p6-mixed-completed-current","INITIALIZE");
        var lease = init.claim(1,current.handle(),run.runHandle(),0,"p6-current-worker",60);
        var selected = ReflectionTestUtils.invokeMethod(legacy(),"leaseNextQueueJob","p6-other-project");
        assertThat(ReflectionTestUtils.<Long>invokeMethod(selected,"jobId")).isEqualTo(job);
        String preserved = init.withLease(lease,(root,currentRun) -> currentRun.runHandle());
        assertThat(preserved).isEqualTo(run.runHandle());
    }

    @Test void aLateWholeJobCallbackCannotClearTheReplacementWorkersLease() throws Exception {
        var fixture = fixture();
        long file = executableFile(fixture), job = queue(fixture,file,"PENDING");
        var service = legacy();
        var oldLease = ReflectionTestUtils.invokeMethod(service,"leaseNextQueueJob","p6-old-whole-tick");
        assertThat(ReflectionTestUtils.<Long>invokeMethod(oldLease,"jobId")).isEqualTo(job);
        jdbc.update("UPDATE data_objectification_jobs SET worker_lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP) WHERE id=?",job);
        var replacement = ReflectionTestUtils.invokeMethod(service,"leaseNextQueueJob","p6-new-whole-tick");
        assertThat(ReflectionTestUtils.<Long>invokeMethod(replacement,"jobId")).isEqualTo(job);
        var before = jdbc.queryForMap("SELECT * FROM data_objectification_jobs WHERE id=?",job);
        ReflectionTestUtils.invokeMethod(service,"processQueueJob",oldLease);
        assertThat(jdbc.queryForMap("SELECT * FROM data_objectification_jobs WHERE id=?",job)).isEqualTo(before);
    }

    @Test void cachedPendingItemCannotBecomeRunningAfterIntakeStarts() throws Exception {
        var fixture = fixture();
        long file = executableFile(fixture), jobId = queue(fixture, file, "PENDING");
        var legacy = legacy();
        var job = ReflectionTestUtils.invokeMethod(legacy, "leaseNextQueueJob", "p6-before-start");
        assertThat(ReflectionTestUtils.<Long>invokeMethod(job, "jobId")).isEqualTo(jobId);
        java.util.List<?> items = ReflectionTestUtils.invokeMethod(legacy, "pendingQueueItems", job);
        assertThat(items).hasSize(1);
        initialization().start(1, fixture.handle(), 0, "p6-cached-selection-race", "INITIALIZE");
        ReflectionTestUtils.invokeMethod(legacy, "processQueueItem", job, items.getFirst());
        assertThat(jdbc.queryForObject("SELECT item_status FROM data_objectification_job_items WHERE job_id=?", String.class, jobId)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_object_migration_tasks WHERE project_id=?", Integer.class, fixture.project())).isZero();
    }

    @Test void pausedIntakeBlocksMissingSourceScanButIntakeInventoryBindingStillWorks() throws Exception {
        var fixture = fixture();
        long file = executableFile(fixture);
        var init = initialization();
        var run = init.start(1, fixture.handle(), 0, "p6-inventory-not-legacy", "INITIALIZE");
        var lease = init.claim(1, fixture.handle(), run.runHandle(), 0, "p6-inventory", 60);
        var bindings = new DynamicNasSourceBindingService(new NamedParameterJdbcTemplate(source));
        var path = java.nio.file.Path.of(fixture.mapping().nasPath(), "drawing.dwg");
        var observation = init.withLease(lease, (root, current) -> bindings.bindInventory(fixture.mapping(), path, 23,
            jdbc.queryForObject("SELECT source_mtime_millis FROM data_file_source_bindings WHERE file_id=?", Long.class, file),
            "b".repeat(64), () -> { throw new AssertionError("Existing inventory identity must be retained"); }, 1));
        assertThat(observation.fileId()).isEqualTo(file);
        init.pause(1, fixture.handle(), run.runHandle(), lease.rowVersion());
        var before = jdbc.queryForMap("SELECT * FROM data_file_source_bindings WHERE file_id=?", file);
        var sources = new com.zhuoyu.delivery.datasteward.asset.repository.NasSourceStateRepository(new NamedParameterJdbcTemplate(source));
        assertThatThrownBy(() -> transaction().execute(ignored -> sources.recordSuccessfulMappingScan(fixture.mapping(), java.time.Instant.now().plusSeconds(1), 1L)))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PROJECT_BUSY");
        assertThat(jdbc.queryForMap("SELECT * FROM data_file_source_bindings WHERE file_id=?", file)).isEqualTo(before);
    }

    @Test void expiredJobLeaseDoesNotBypassFreshItemAndStaleCompletionCannotTouchRecoveredWork() throws Exception {
        var fixture = fixture();
        long file = executableFile(fixture), jobId = queue(fixture, file, "PENDING");
        var legacy = legacy();
        var job = ReflectionTestUtils.invokeMethod(legacy, "leaseNextQueueJob", "p6-stale-callback");
        assertThat(ReflectionTestUtils.<Long>invokeMethod(job, "jobId")).isEqualTo(jobId);
        long item = jdbc.queryForObject("SELECT id FROM data_objectification_job_items WHERE job_id=?", Long.class, jobId);
        jdbc.update("UPDATE data_objectification_job_items SET item_status='RUNNING',last_heartbeat_at=TIMESTAMPADD(SECOND,-200,CURRENT_TIMESTAMP) WHERE id=?", item);
        jdbc.update("UPDATE data_objectification_jobs SET worker_lease_until=TIMESTAMPADD(SECOND,-181,CURRENT_TIMESTAMP) WHERE id=?", jobId);
        var init = initialization();
        var run = init.start(1, fixture.handle(), 0, "p6-stale-deadline-test", "INITIALIZE");
        ReflectionTestUtils.invokeMethod(legacy, "recoverStaleQueueItems");
        ReflectionTestUtils.invokeMethod(legacy, "recoverExpiredQueueJobLeases");
        assertThat(jdbc.queryForObject("SELECT item_status FROM data_objectification_job_items WHERE id=?", String.class, item)).isEqualTo("RUNNING");
        assertThatThrownBy(() -> init.claim(1, fixture.handle(), run.runHandle(), 0, "p6-after-180", 60))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_LEGACY_BUSY");
        jdbc.update("UPDATE data_objectification_job_items SET last_heartbeat_at=TIMESTAMPADD(SECOND,-361,CURRENT_TIMESTAMP) WHERE id=?", item);
        ReflectionTestUtils.invokeMethod(legacy, "recoverStaleQueueItems");
        ReflectionTestUtils.invokeMethod(legacy, "recoverExpiredQueueJobLeases");
        init.claim(1, fixture.handle(), run.runHandle(), 0, "p6-after-360", 60);
        var before = jdbc.queryForMap("SELECT * FROM data_objectification_job_items WHERE id=?", item);
        ReflectionTestUtils.invokeMethod(legacy, "markQueueItemDone", job, item, "OBJECT_STORED", null, null);
        ReflectionTestUtils.invokeMethod(legacy, "renewQueueLease", job, item);
        assertThat(jdbc.queryForMap("SELECT * FROM data_objectification_job_items WHERE id=?", item)).isEqualTo(before);
    }

    @Test void legacySourceGovernanceMustFenceBeforeLockingItsItem() {
        var fixture = fixture();
        jdbc.update("INSERT INTO data_file_source_governance_items(project_id,observed_path_digest,evidence_kind,evidence_hash,candidate_identity_hash,aggregation_key) VALUES (?,?,'UNIQUE_RELOCATION',?,?,?)",
            fixture.project(), "b".repeat(64), "c".repeat(64), "d".repeat(64), "e".repeat(64));
        long item = jdbc.queryForObject("SELECT id FROM data_file_source_governance_items WHERE project_id=?", Long.class, fixture.project());
        initialization().start(1, fixture.handle(), 0, "p6-governance-fence", "INITIALIZE");
        var governance = mock(com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageHighConfidenceSourceGovernanceApplicationService.class, CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(governance, "jdbcTemplate", new NamedParameterJdbcTemplate(source));
        ReflectionTestUtils.setField(governance, "executionFence", new NasLegacyExecutionFence(new NamedParameterJdbcTemplate(source)));
        assertThatThrownBy(() -> transaction().execute(ignored -> ReflectionTestUtils.invokeMethod(governance, "requireItem", item)))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PROJECT_BUSY");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void admittedLegacyExecutionAndRepairDrainBeforeIntakeCanClaim(boolean repair) throws Exception {
        var fixture = fixture();
        long file = executableFile(fixture);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var finish = new java.util.concurrent.CountDownLatch(1);
        var legacy = mirroringLegacy(fixture, file, entered, finish);
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var work = executor.submit(() -> {
                if (!repair) return (Object) legacy.createTask(1L, fixture.project(),
                    new com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageMigrationTaskCreateRequest(java.util.List.of(file), "MINIO"));
                return ReflectionTestUtils.invokeMethod(legacy, "repairIntegrityRow", 1L, fixture.project(), "MINIO",
                    record("IntegrityRepairConfig", 1, 1_000_000L, 1_000_000L),
                    record("ActiveObjectRow", file, UUID.randomUUID().toString(), "drawing.dwg", "DRAWING", 23L, 1L,
                        "OBJECT_STORED", "MINIO", "isolated", "old", "a".repeat(64), "application/octet-stream", "NAS", "b".repeat(64), "c".repeat(64), 23L));
            });
            try {
                await(entered);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_object_migration_tasks WHERE project_id=? AND migration_status='RUNNING'", Integer.class, fixture.project())).isEqualTo(1);
                var init = initialization();
                var run = init.start(1, fixture.handle(), 0, "p6-real-legacy-drain", "INITIALIZE");
                assertThatThrownBy(() -> init.claim(1, fixture.handle(), run.runHandle(), 0, "p6-before-drain", 60))
                    .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_LEGACY_BUSY");
                var paused = init.pause(1, fixture.handle(), run.runHandle(), 0);
                finish.countDown();
                var result = work.get(10, java.util.concurrent.TimeUnit.SECONDS);
                if (!repair) assertThat(((com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageMigrationTaskDetailResponse) result).successCount()).isEqualTo(1);
                else assertThat(ReflectionTestUtils.<Boolean>invokeMethod(result, "repaired")).isTrue();
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_object_migration_tasks WHERE project_id=? AND migration_status='COMPLETED'", Integer.class, fixture.project())).isEqualTo(1);
                var resumed = init.resume(1, fixture.handle(), run.runHandle(), paused.rowVersion());
                assertThat(init.claim(1, fixture.handle(), run.runHandle(), resumed.rowVersion(), "p6-after-drain", 60)).isNotNull();
            } finally { finish.countDown(); }
        }
    }

    static Object record(String type, Object... arguments) {
        try {
            var record = java.util.Arrays.stream(StorageMigrationApplicationService.class.getDeclaredClasses())
                .filter(c -> c.getSimpleName().equals(type)).findFirst().orElseThrow();
            var constructor = record.getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            return constructor.newInstance(arguments);
        } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
    }

    @Test void enqueueRechecksCachedExecutableSelectionAndRollsBackTheWholeJob() throws Exception {
        var fixture = fixture();
        executableFile(fixture);
        var legacy = legacy();
        var request = new com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageObjectificationQueueJobRequest(
            "P6 isolated enqueue", "SELECTED_PROJECTS", java.util.List.of(fixture.project()), null, null, null, null, null, true, true, "MINIO");
        var config = ReflectionTestUtils.invokeMethod(legacy, "normalizeQueueConfig", request, true);
        var selection = ReflectionTestUtils.invokeMethod(legacy, "selectAutopilotObjectificationRunFiles", 1L, fixture.project(), config);
        assertThat(ReflectionTestUtils.<Long>invokeMethod(selection, "selectedFileCount")).isEqualTo(1L);
        initialization().start(1, fixture.handle(), 0, "p6-enqueue-race-test", "INITIALIZE");
        int before = jdbc.queryForObject("SELECT COUNT(*) FROM data_objectification_jobs", Integer.class);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(legacy, "insertQueueJob", 1L, config, selection))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PROJECT_BUSY");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_objectification_jobs", Integer.class)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_objectification_job_items WHERE project_id=?", Integer.class, fixture.project())).isZero();
    }

    // Storage and safety I/O are mocked; admission, claim, lifecycle and publication SQL use real MySQL.
    static StorageMigrationApplicationService mirroringLegacy(Fixture fixture, long file,
        java.util.concurrent.CountDownLatch entered, java.util.concurrent.CountDownLatch finish) throws Exception {
        var named = new NamedParameterJdbcTemplate(source);
        var asset = new com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository(named).getFileByIdPlain(file).orElseThrow();
        var assets = mock(com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService.class);
        when(assets.getFileById(1L, file)).thenReturn(asset);
        var storage = mock(StorageService.class);
        when(storage.fileStorageStatus(any())).thenReturn(mock(com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileStorageStatusResponse.class));
        when(storage.probeObject(any(), any(), any(), any())).thenReturn(new StorageService.ObjectProbeResult(true, true, false, 23L, "isolated", null));
        var binding = jdbc.queryForMap("SELECT * FROM data_file_source_bindings WHERE file_id=?", file);
        String checksum = NasInitializationApplicationService.digest("isolated ordinary bytes");
        var proof = new com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.Proof(
            ((Number) binding.get("id")).longValue(), ((Number) binding.get("row_version")).longValue(), 23,
            ((Number) binding.get("source_mtime_millis")).longValue(), checksum, java.time.Instant.now());
        var content = mock(com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.VerifiedContent.class);
        when(content.proof()).thenReturn(proof);
        var verifier = mock(com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.class);
        when(verifier.prepare(fixture.project(), file)).thenReturn(content);
        when(verifier.prepareForRepair(fixture.project(), file)).thenReturn(content);
        when(storage.mirrorNasFileToObject(any(), eq("MINIO"), eq(content))).thenAnswer(call -> {
            entered.countDown(); await(finish);
            return new StorageService.ObjectMirrorResult("MINIO", "p6-isolated", UUID.randomUUID().toString(), "etag", checksum,
                "application/octet-stream", 23L, "NAS", "b".repeat(64), "c".repeat(64), java.time.Instant.now(),
                proof.sourceBindingId(), proof.sourceMtimeMillis(), proof.sourceRowVersion(), null);
        });
        var service = new StorageMigrationApplicationService(named, assets, storage,
            mock(com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService.class), new DataSourceTransactionManager(source),
            mock(com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService.class),
            mock(com.zhuoyu.delivery.datasteward.revision.ObjectifiedFileRevisionProjector.class));
        ReflectionTestUtils.setField(service, "generationContentSafety", verifier);
        return service;
    }

    @Test void tenWayStartsClaimsAndExpiredReclaimsHaveOneDurableWinner() throws Exception {
        var fixture = fixture();
        var starts = race(index -> {
            try { return initialization().start(1, fixture.handle(), 0, "p6-ten-way-start-" + index, "INITIALIZE"); }
            catch (com.zhuoyu.delivery.shared.exception.BusinessException conflict) { return null; }
        });
        assertThat(starts).filteredOn(java.util.Objects::nonNull).hasSize(1);
        var run = starts.stream().filter(java.util.Objects::nonNull).findFirst().orElseThrow();
        var claims = race(index -> {
            try { return initialization().claim(1, fixture.handle(), run.runHandle(), 0, "p6-claim-" + index, 60); }
            catch (com.zhuoyu.delivery.shared.exception.BusinessException conflict) { return null; }
        });
        assertThat(claims).filteredOn(java.util.Objects::nonNull).hasSize(1);
        var stale = claims.stream().filter(java.util.Objects::nonNull).findFirst().orElseThrow();
        jdbc.update("UPDATE data_nas_initialization_runs SET lease_expires_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE run_handle=?", run.runHandle());
        assertThatThrownBy(() -> legacy().createTask(1L, fixture.project(),
            new com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageMigrationTaskCreateRequest(java.util.List.of(1L), "MINIO")))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PROJECT_BUSY");
        var recovered = race(index -> {
            try { return initialization().claim(1, fixture.handle(), run.runHandle(), stale.rowVersion(), "p6-reclaim-" + index, 60); }
            catch (com.zhuoyu.delivery.shared.exception.BusinessException conflict) { return null; }
        });
        assertThat(recovered).filteredOn(java.util.Objects::nonNull).hasSize(1);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        assertThatThrownBy(() -> initialization().withLease(stale, (root, current) -> calls.incrementAndGet()))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_LEASE_LOST");
        assertThat(calls.get()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs WHERE project_id=?", Integer.class, fixture.project())).isEqualTo(1);
    }

    static <T> java.util.List<T> race(java.util.function.IntFunction<T> operation) throws Exception {
        var ready = new java.util.concurrent.CountDownLatch(10);
        var go = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(10)) {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<T>>();
            for (int i = 0; i < 10; i++) {
                int index = i;
                futures.add(executor.submit(() -> { ready.countDown(); await(go); return operation.apply(index); }));
            }
            await(ready); go.countDown();
            var results = new java.util.ArrayList<T>();
            for (var future : futures) results.add(future.get(15, java.util.concurrent.TimeUnit.SECONDS));
            return results;
        } finally { go.countDown(); }
    }

    @Test void scanFileAndBindingShareOneGuardedTransactionWhileAnotherProjectStillIngests() throws Exception {
        var owned = fixture();
        var other = fixture();
        initialization().start(1, owned.handle(), 0, "p6-per-file-scan-fence", "INITIALIZE");
        var named = new NamedParameterJdbcTemplate(source);
        var target = new DynamicNasSourceBindingService(named);
        var proxy = new org.springframework.aop.framework.ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new org.springframework.transaction.interceptor.TransactionInterceptor(
            new DataSourceTransactionManager(source), new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource()));
        var bindings = (DynamicNasSourceBindingService) proxy.getProxy();
        var scanner = mock(com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService.class, CALLS_REAL_METHODS);
        var tasks = new com.zhuoyu.delivery.datasteward.asset.repository.AssetScanTaskRepository(named);
        ReflectionTestUtils.setField(scanner, "bimAssetRepository", new com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository(named));
        ReflectionTestUtils.setField(scanner, "scanCandidateRepository", new com.zhuoyu.delivery.datasteward.asset.repository.AssetScanCandidateRepository(named));
        ReflectionTestUtils.setField(scanner, "scanTaskRepository", tasks);
        ReflectionTestUtils.setField(scanner, "nasSourceStateRepository", new com.zhuoyu.delivery.datasteward.asset.repository.NasSourceStateRepository(named));
        ReflectionTestUtils.setField(scanner, "dynamicNasSourceBindingService", bindings);
        ReflectionTestUtils.setField(scanner, "auditLogApplicationService", mock(com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService.class));
        ReflectionTestUtils.setField(scanner, "eventApplicationService", mock(com.zhuoyu.delivery.datasteward.asset.application.EventApplicationService.class));
        for (var fixture : java.util.List.of(owned, other)) {
            var path = Files.writeString(java.nio.file.Path.of(fixture.mapping().nasPath(), "new.dwg"), "isolated scan bytes");
            long task = tasks.insert("P6", fixture.mapping().nasPath(), fixture.project(), fixture.mapping().projectCode(), true, ".dwg", false, null, 1L);
            var type = java.util.Arrays.stream(com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService.class.getDeclaredClasses())
                .filter(c -> c.getSimpleName().equals("ScanCounters")).findFirst().orElseThrow();
            var constructor = type.getDeclaredConstructor(); constructor.setAccessible(true);
            var counters = constructor.newInstance();
            var failures = new StringBuilder();
            ReflectionTestUtils.invokeMethod(scanner, "processScanFile", tasks.requireById(task), path.toFile(),
                java.util.List.of(fixture.mapping()), 1L, java.util.Set.of(fixture.project()), counters, failures);
            assertThat(ReflectionTestUtils.getField(counters, "intakeFenced")).isEqualTo(fixture == owned);
            assertThat(ReflectionTestUtils.getField(counters, "failedCount")).as(failures.toString()).isEqualTo(0);
            if (fixture == other) assertThat(ReflectionTestUtils.getField(counters, "autoIngested"))
                .as("other project scan, pendingReview=%s", ReflectionTestUtils.getField(counters, "pendingReview")).isEqualTo(1);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_resources WHERE project_id=?", Integer.class, owned.project())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_source_bindings WHERE project_id=?", Integer.class, owned.project())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_resources WHERE project_id=?", Integer.class, other.project())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_source_bindings WHERE project_id=?", Integer.class, other.project())).isEqualTo(1);
    }

    @Test void failedLegacyAdmissionRollsBackBatchAndEveryTaskBeforeStorageIO() throws Exception {
        var fixture = fixture();
        long file = executableFile(fixture);
        var audit = mock(com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService.class);
        doThrow(new IllegalStateException("Isolated audit failure")).when(audit)
            .record(any(), anyString(), anyString(), anyString(), anyString(), any(), anyMap());
        var storage = mock(StorageService.class);
        var assets = mock(com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService.class);
        var legacy = new StorageMigrationApplicationService(new NamedParameterJdbcTemplate(source), assets, storage, audit,
            new DataSourceTransactionManager(source), mock(com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService.class),
            mock(com.zhuoyu.delivery.datasteward.revision.ObjectifiedFileRevisionProjector.class));
        assertThatThrownBy(() -> legacy.createTask(1L, fixture.project(),
            new com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageMigrationTaskCreateRequest(java.util.List.of(file), "MINIO")))
            .isInstanceOf(IllegalStateException.class).hasMessage("Isolated audit failure");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_object_migration_tasks WHERE project_id=?", Integer.class, fixture.project())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_object_migration_task_batches WHERE project_id=?", Integer.class, fixture.project())).isZero();
        verifyNoInteractions(storage, assets);
        var run = initialization().start(1, fixture.handle(), 0, "p6-after-rollback", "INITIALIZE");
        assertThat(initialization().claim(1, fixture.handle(), run.runHandle(), 0, "p6-rollback", 60)).isNotNull();
    }

    @Test void pauseOwnsLegacyBindingsAndFailedBindingRollsBackFileCreationWithoutAffectingAnotherProject() throws Exception {
        var owned = fixture();
        var other = fixture();
        long ownedFile = executableFile(owned);
        executableFile(other);
        var init = initialization();
        var run = init.start(1, owned.handle(), 0, "p6-paused-bindings", "INITIALIZE");
        var lease = init.claim(1, owned.handle(), run.runHandle(), 0, "p6-pause", 60);
        init.pause(1, owned.handle(), run.runHandle(), lease.rowVersion());
        var named = new NamedParameterJdbcTemplate(source);
        var bindings = new DynamicNasSourceBindingService(named);
        var path = java.nio.file.Path.of(owned.mapping().nasPath(), "drawing.dwg");
        var before = jdbc.queryForMap("SELECT * FROM data_file_source_bindings WHERE file_id=?", ownedFile);
        assertThatThrownBy(() -> transaction().execute(ignored -> bindings.observe(owned.mapping(), path, 23, 0, 1L)))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PROJECT_BUSY");
        assertThatThrownBy(() -> transaction().execute(ignored -> bindings.recordUnreadable(owned.mapping(), path, 1L)))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PROJECT_BUSY");
        assertThatThrownBy(() -> transaction().execute(ignored -> {
            long file = new com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository(named).insertFileAsset(
                owned.project(), "new.dwg", "DRAWING", 23L, "nas://new", "NAS", "new", null, null, "V1", "NAS_SCAN", "HIGH", 1L);
            return bindings.bindNew(file, UUID.randomUUID().toString(), owned.mapping(), path, 23, 0,
                new DynamicNasSourceBindingService.Observation("NEW", null, null, "d".repeat(64), "e".repeat(64), "f".repeat(64), null, 1, "AWAITING_STABILITY"), 1L);
        })).hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PROJECT_BUSY");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_resources WHERE project_id=?", Integer.class, owned.project())).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT * FROM data_file_source_bindings WHERE file_id=?", ownedFile)).isEqualTo(before);
        var otherPath = java.nio.file.Path.of(other.mapping().nasPath(), "drawing.dwg");
        var observed = transaction().execute(ignored -> bindings.observe(other.mapping(), otherPath, 23, 0, 1L));
        assertThat(observed).isNotNull();
        var otherRun = init.start(1, other.handle(), 0, "p6-unaffected-intake", "INITIALIZE");
        assertThat(init.claim(1, other.handle(), otherRun.runHandle(), 0, "p6-unaffected", 60)).isNotNull();
    }

    static StorageMigrationApplicationService legacy() {
        return new StorageMigrationApplicationService(new NamedParameterJdbcTemplate(source),
            mock(com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService.class), mock(StorageService.class),
            mock(com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService.class), new DataSourceTransactionManager(source),
            mock(com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService.class),
            mock(com.zhuoyu.delivery.datasteward.revision.ObjectifiedFileRevisionProjector.class));
    }

    static long executableFile(Fixture fixture) throws Exception {
        var path = Files.writeString(java.nio.file.Path.of(fixture.mapping().nasPath(), "drawing.dwg"), "isolated ordinary bytes");
        var named = new NamedParameterJdbcTemplate(source);
        long file = new com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository(named).insertFileAsset(
            fixture.project(), "drawing.dwg", "DRAWING", Files.size(path), "nas://" + path, "NAS", path.toString(),
            null, null, "V1", "NAS_SCAN", "HIGH", 1L);
        var bindings = new DynamicNasSourceBindingService(named);
        long size = Files.size(path), mtime = Files.getLastModifiedTime(path).toMillis();
        transaction().executeWithoutResult(ignored -> {
            var observation = bindings.observe(fixture.mapping(), path, size, mtime, 1L);
            bindings.bindNew(file, jdbc.queryForObject("SELECT asset_uuid FROM data_file_resources WHERE id=?", String.class, file),
                fixture.mapping(), path, size, mtime, observation, 1L);
            bindings.observe(fixture.mapping(), path, size, mtime, 1L);
        });
        jdbc.update("INSERT INTO data_asset_scan_tasks(root_code,root_path,project_id,status,`recursive`,completed_at,scan_report_json) VALUES ('P6',?,?,'SUCCEEDED',1,CURRENT_TIMESTAMP,JSON_OBJECT('sourceStateGateApplied',CAST('true' AS JSON)))",
            fixture.mapping().nasPath(), fixture.project());
        long scan = jdbc.queryForObject("SELECT id FROM data_asset_scan_tasks WHERE project_id=?", Long.class, fixture.project());
        jdbc.update("INSERT INTO data_objectification_scan_observations(file_id,project_id,scan_task_id,observed_size_bytes,observed_mtime_millis,readable,stable,complete_mapping_scan,source_state_gate_applied) VALUES (?,?,?,?,?,1,1,1,1)",
            file, fixture.project(), scan, size, mtime);
        return file;
    }

    static NasInitializationApplicationService initialization() {
        var named = new NamedParameterJdbcTemplate(source);
        var locks = new com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService(
            new com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository(named));
        var roles = new com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService(
            new com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository(named),
            mock(com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService.class), locks);
        return new NasInitializationApplicationService(new NasInitializationRepository(named), roles, locks,
            new com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService(
                new com.zhuoyu.delivery.core.audit.repository.AuditLogRepository(named), new com.fasterxml.jackson.databind.ObjectMapper()),
            new DataSourceTransactionManager(source), new com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository(named), true);
    }

    @Test void tenWayLegacyExecutionVersusIntakeStartNeverGivesBothExecutionOwnership() throws Exception {
        var fixture = fixture();
        var other = fixture();
        long file = executableFile(fixture);
        executableFile(other);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var finish = new java.util.concurrent.CountDownLatch(1);
        var ready = new java.util.concurrent.CountDownLatch(10);
        var go = new java.util.concurrent.CountDownLatch(1);
        var legacy = mirroringLegacy(fixture, file, entered, finish);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(10)) {
            var starts = new java.util.ArrayList<java.util.concurrent.Future<com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun>>();
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i = 0; i < 5; i++) {
                int index = i;
                starts.add(executor.submit(() -> {
                    ready.countDown(); await(go);
                    try { return initialization().start(1, fixture.handle(), 0, "p6-mixed-race-" + index, "INITIALIZE"); }
                    catch (com.zhuoyu.delivery.shared.exception.BusinessException conflict) { return null; }
                }));
                tasks.add(executor.submit(() -> {
                    ready.countDown(); await(go);
                    try {
                        return legacy.createTask(1L, fixture.project(),
                            new com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageMigrationTaskCreateRequest(java.util.List.of(file), "MINIO")).successCount() == 1;
                    } catch (com.zhuoyu.delivery.shared.exception.BusinessException conflict) {
                        assertThat(conflict.getCode()).isEqualTo("NAS_INITIALIZATION_PROJECT_BUSY");
                        return false;
                    }
                }));
            }
            try {
                await(ready); go.countDown();
                var winners = new java.util.ArrayList<com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun>();
                for (var start : starts) { var run = start.get(10, java.util.concurrent.TimeUnit.SECONDS); if (run != null) winners.add(run); }
                assertThat(winners).hasSize(1);
                var run = winners.getFirst();
                int inFlight = jdbc.queryForObject("SELECT COUNT(*) FROM data_object_migration_tasks WHERE project_id=? AND migration_status IN ('PENDING','RUNNING')", Integer.class, fixture.project());
                if (inFlight > 0) assertThatThrownBy(() -> initialization().claim(1, fixture.handle(), run.runHandle(), 0, "p6-race-claim", 60))
                    .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_LEGACY_BUSY");
                else assertThat(initialization().claim(1, fixture.handle(), run.runHandle(), 0, "p6-race-claim", 60)).isNotNull();
                assertThat(candidates(legacy(), other.project())).hasSize(1);
                finish.countDown();
                for (var task : tasks) task.get(10, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_object_migration_tasks WHERE project_id=? AND migration_status IN ('PENDING','RUNNING')", Integer.class, fixture.project())).isZero();
            } finally { go.countDown(); finish.countDown(); }
        }
    }

    static Fixture fixture() {
        String code = "P6-" + UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type,asset_source) VALUES (?,'Legacy fence fixture','TEST','NAS')", code);
        long project = jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?", Long.class, code);
        java.nio.file.Path directory;
        try { directory = Files.createTempDirectory("nas-p6-project-"); }
        catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
        directories.add(directory);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS',?,'PREFIX')", project, directory.toString());
        long mapping = jdbc.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?", Long.class, project);
        var root = initialization().register(1, project, mapping, NasInitializationApplicationService.digest(code), "nas-rules-v1");
        jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id) VALUES (1,?,1)", project);
        return new Fixture(project, root.projectHandle(), new PathMappingResponse(mapping, project, code, "Legacy fence fixture", "NAS", directory.toString(), "PREFIX", true, 0, null, null));
    }

    @Test void independentJvmRestartKeepsOwnershipAndRecoversOnlyAnExpiredIntakeLease() throws Exception {
        var owned = fixture();
        var other = fixture();
        var run = initialization().start(1, owned.handle(), 0, "p6-independent-jvm", "INITIALIZE");
        assertThat(child("claim", owned, run.runHandle(), 0).exit()).isZero();
        assertThat(jdbc.queryForObject("SELECT lease_epoch FROM data_nas_initialization_runs WHERE run_handle=?", Long.class, run.runHandle())).isEqualTo(1);
        var blocked = child("legacy", owned, run.runHandle(), 0);
        assertThat(blocked.exit()).as(blocked.output()).isEqualTo(3);
        assertThat(blocked.output()).contains("NAS_INITIALIZATION_PROJECT_BUSY");
        assertThat(child("legacy", other, run.runHandle(), 0).exit()).isZero();
        jdbc.update("UPDATE data_nas_initialization_runs SET lease_expires_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE run_handle=?", run.runHandle());
        var reclaimed = child("claim", owned, run.runHandle(), 1);
        assertThat(reclaimed.exit()).as(reclaimed.output()).isZero();
        assertThat(jdbc.queryForObject("SELECT lease_epoch FROM data_nas_initialization_runs WHERE run_handle=?", Long.class, run.runHandle())).isEqualTo(2);
        initialization().pause(1, owned.handle(), run.runHandle(), 2);
        var paused = child("legacy", owned, run.runHandle(), 0);
        assertThat(paused.exit()).as(paused.output()).isEqualTo(3);
        assertThat(paused.output()).contains("NAS_INITIALIZATION_PROJECT_BUSY");
    }

    static Child child(String mode, Fixture fixture, String run, long version) throws Exception {
        var builder = new ProcessBuilder(java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
            NasLegacyIntakeFenceMysqlIntegrationTest.class.getName(), mode, source.getUrl(), Long.toString(fixture.project()),
            fixture.handle(), run, Long.toString(version));
        builder.environment().clear();
        builder.environment().putAll(java.util.Map.of("HOME", System.getProperty("user.home"), "PATH", "/usr/bin:/bin", "TMPDIR", "/tmp",
            "MINIO_ENDPOINT", "", "MINIO_ACCESS_KEY", "", "MINIO_SECRET_KEY", "",
            "DELIVERY_STORAGE_MINIO_ENDPOINT", "", "DELIVERY_STORAGE_MINIO_ACCESS_KEY", "", "DELIVERY_STORAGE_MINIO_SECRET_KEY", ""));
        builder.redirectErrorStream(true);
        var process = builder.start();
        try {
            if (!process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("Independent JVM timed out");
            return new Child(process.exitValue(), new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } finally {
            if (process.isAlive()) { process.destroyForcibly(); process.waitFor(); }
        }
    }

    public static void main(String[] args) {
        if (args.length != 6 || !args[1].matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/nas_p6_[a-f0-9]{32}(?:\\?.*)?")
            || args[1].startsWith("jdbc:mysql://127.0.0.1:3306/")) throw new IllegalArgumentException("Disposable P6 schema required");
        source = new DriverManagerDataSource(args[1], "root", "");
        jdbc = new JdbcTemplate(source);
        try {
            if ("claim".equals(args[0])) initialization().claim(1, args[3], args[4], Long.parseLong(args[5]), "p6-independent-jvm", 60);
            else if ("legacy".equals(args[0])) transaction().executeWithoutResult(ignored ->
                new NasLegacyExecutionFence(new NamedParameterJdbcTemplate(source)).requireLegacyAdmission(Long.parseLong(args[2])));
            else throw new IllegalArgumentException("Unknown isolated probe");
            System.out.println("ALLOWED");
        } catch (com.zhuoyu.delivery.shared.exception.BusinessException conflict) {
            System.out.println(conflict.getCode());
            System.exit(3);
        }
    }

    record Child(int exit, String output) { }

    record Fixture(long project, String handle, PathMappingResponse mapping) { }
}
