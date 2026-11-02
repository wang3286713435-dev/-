package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyMap;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.audit.repository.AuditLogRepository;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.datasteward.nas.initialization.NasInitializationApplicationService;
import com.zhuoyu.delivery.datasteward.nas.initialization.NasInitializationRepository;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress;
import java.util.UUID;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

@EnabledIfEnvironmentVariable(named = "NAS_P2_MYSQL_URL", matches = ".+")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class NasInitializationMysqlIntegrationTest {
    private static JdbcTemplate admin;
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource dataSource;
    private static String schema;
    private static boolean schemaCreated;
    private static List<java.util.Map<String, Object>> originalFiles;

    @BeforeAll
    static void setup() {
        String url = System.getenv("NAS_P2_MYSQL_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/mysql(?:\\?.*)?")
            || url.startsWith("jdbc:mysql://127.0.0.1:3306/")) {
            throw new IllegalStateException("Disposable loopback non-3306 MySQL required");
        }
        admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
        assertThat(admin.queryForObject("SELECT VERSION()", String.class)).matches("8\\.(0\\.39|4\\.[0-9]+).*" );
        schema = "nas_p2_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        schemaCreated = true;
        dataSource = new DriverManagerDataSource(url.replace("/mysql", "/" + schema), "root", "");
        jdbc = new JdbcTemplate(dataSource);
        migrate("106");
        var old = seed();
        String asset = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO data_file_resources(project_id,asset_uuid,original_name,file_kind,size_bytes,storage_uri) VALUES (?,?,'legacy.txt','DOCUMENT',17,'fixture://legacy')", old.projectId(), asset);
        originalFiles = jdbc.queryForList("SELECT * FROM data_file_resources ORDER BY id");
    }

    @Test
    @Order(1)
    void appendOnlyMigrationCreatesRunLifecycleWithoutChangingExistingData() {
        assertThat(migrate("107")).isEqualTo(1);
        var before = jdbc.queryForList("SELECT version,checksum FROM flyway_schema_history ORDER BY installed_rank");
        var users = jdbc.queryForList("SELECT * FROM core_users");
        assertThat(migrate("109")).isEqualTo(2);
        before = jdbc.queryForList("SELECT version,checksum FROM flyway_schema_history ORDER BY installed_rank");
        assertThat(migrate("110")).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
            AND table_name IN ('data_nas_initialization_roots','data_nas_initialization_runs','data_nas_initialization_events')
            """, Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForList("SELECT version,checksum FROM flyway_schema_history WHERE CAST(version AS UNSIGNED)<=109 ORDER BY installed_rank"))
            .isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT * FROM core_users")).isEqualTo(users);
        assertThat(jdbc.queryForList("SELECT * FROM data_file_resources ORDER BY id")).isEqualTo(originalFiles);
        assertThat(migrate("110")).isZero();
        assertThat(migrate("114")).isEqualTo(4);
        assertThat(jdbc.queryForList("SELECT * FROM data_file_resources ORDER BY id")).isEqualTo(originalFiles);
    }

    @Test
    @Order(2)
    void registrationAndStartAreIdempotentAndRetainOneActiveGeneration() {
        var seed = seed();
        var service = service();
        var root = service.register(1L, seed.projectId(), seed.mappingId(), seed.identity(), "nas-rules-v1");
        assertThat(service.register(1L, seed.projectId(), seed.mappingId(), seed.identity(), "nas-rules-v1"))
            .isEqualTo(root);
        var run = service.start(1L, root.projectHandle(), root.rowVersion(), "request-0001", "INITIALIZE");
        assertThat(service.start(1L, root.projectHandle(), root.rowVersion(), "request-0001", "INITIALIZE"))
            .isEqualTo(run);
        assertThat(run.status()).isEqualTo(NasInitializationStatus.QUEUED);
        assertThat(run.generation()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs WHERE project_id=?", Integer.class, seed.projectId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_events WHERE run_handle=?", Integer.class, run.runHandle())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_audit_logs WHERE target_id=? AND action_code='nas.initialization.start'", Integer.class, run.runHandle())).isEqualTo(1);
        assertThatThrownBy(() -> service.start(1L, root.projectHandle(), root.rowVersion(), "request-0001", "REBUILD"))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_IDEMPOTENCY_CONFLICT");
        assertThatThrownBy(() -> service.start(1L, root.projectHandle(), 1, "request-0002", "INITIALIZE"))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PROJECT_BUSY");
    }

    @Test
    @Order(3)
    void cancelAndResumeKeepCheckpointButFenceTheOldLease() {
        var seed = seed();
        var service = service();
        var root = service.register(1L, seed.projectId(), seed.mappingId(), seed.identity(), "nas-rules-v1");
        var run = service.start(1L, root.projectHandle(), 0, "cancel-request", "INITIALIZE");
        var lease = service.claim(1L, root.projectHandle(), run.runHandle(), 0, "worker-fixture", 60);
        var progress = new NasInitializationProgress(3, 2, 0, 0, 1, 0, 0, 100, 0);
        lease = service.checkpoint(lease, NasInitializationPhase.INVENTORY, progress, "opaque-cursor-1");
        var saved = service().get(1L, root.projectHandle(), run.runHandle());
        assertThat(saved.progress()).isEqualTo(progress);
        var cancelled = service.cancel(1L, root.projectHandle(), run.runHandle(), saved.rowVersion());
        assertThat(service.cancel(1L, root.projectHandle(), run.runHandle(), saved.rowVersion())).isEqualTo(cancelled);
        var stale = lease;
        assertThatThrownBy(() -> service.checkpoint(stale, NasInitializationPhase.INVENTORY, progress, "opaque-cursor-2"))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_LEASE_LOST");
        var resumed = service.resume(1L, root.projectHandle(), run.runHandle(), cancelled.rowVersion());
        assertThat(service.resume(1L, root.projectHandle(), run.runHandle(), cancelled.rowVersion())).isEqualTo(resumed);
        assertThat(resumed.runHandle()).isEqualTo(run.runHandle());
        assertThat(resumed.generation()).isEqualTo(run.generation());
        assertThat(resumed.progress()).isEqualTo(progress);
        assertThat(jdbc.queryForObject("SELECT checkpoint_cursor FROM data_nas_initialization_runs WHERE run_handle=?", String.class, run.runHandle()))
            .isEqualTo("opaque-cursor-1");
        var next = service.claim(1L, root.projectHandle(), run.runHandle(), resumed.rowVersion(), "worker-next", 60);
        assertThat(next.epoch()).isGreaterThan(lease.epoch());
        assertThat(next.toString()).doesNotContain(next.token());
    }

    @Test
    @Order(4)
    void changedMappingCannotReuseAnOldInitializationProof() {
        var seed = seed();
        var service = service();
        var root = service.register(1L, seed.projectId(), seed.mappingId(), seed.identity(), "nas-rules-v1");
        var run = service.start(1L, root.projectHandle(), 0, "mapping-request", "INITIALIZE");
        jdbc.update("UPDATE data_asset_project_path_mappings SET nas_path=? WHERE id=?", "/isolated/changed-root", seed.mappingId());
        assertThatThrownBy(() -> service.get(1L, root.projectHandle(), run.runHandle()))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_CHANGED");
    }

    @Test
    @Order(5)
    void checkpointRenewsTheLeaseButExpiredEpochsAndReplaysAreRefused() {
        var seed = seed();
        var service = service();
        var root = service.register(1L, seed.projectId(), seed.mappingId(), seed.identity(), "nas-rules-v1");
        var run = service.start(1L, root.projectHandle(), 0, "expiry-request", "INITIALIZE");
        var lease = service.claim(1L, root.projectHandle(), run.runHandle(), 0, "worker-fixture", 30);
        var renewed = service.checkpoint(lease, NasInitializationPhase.DISCOVER, NasInitializationProgress.empty(), "");
        assertThat(jdbc.queryForObject("SELECT TIMESTAMPDIFF(SECOND,CURRENT_TIMESTAMP(6),lease_expires_at) FROM data_nas_initialization_runs WHERE run_handle=?", Long.class, run.runHandle()))
            .isGreaterThanOrEqualTo(59L);
        assertThatThrownBy(() -> service.checkpoint(lease, NasInitializationPhase.DISCOVER, NasInitializationProgress.empty(), ""))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_LEASE_LOST");
        jdbc.update("UPDATE data_nas_initialization_runs SET lease_expires_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE run_handle=?", run.runHandle());
        assertThatThrownBy(() -> service.checkpoint(renewed, NasInitializationPhase.DISCOVER, NasInitializationProgress.empty(), ""))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_LEASE_LOST");
        var recovered = service.claim(1L, root.projectHandle(), run.runHandle(), renewed.rowVersion(), "worker-next", 60);
        assertThat(recovered.epoch()).isGreaterThan(renewed.epoch());
        assertThatThrownBy(() -> service.checkpoint(renewed, NasInitializationPhase.DISCOVER, NasInitializationProgress.empty(), ""))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_LEASE_LOST");
    }

    @Test
    @Order(6)
    void durableAuditContainsSafeCheckpointStateAndDoesNotDuplicateRootRegistration() {
        var seed = seed();
        var service = service();
        var root = service.register(1L, seed.projectId(), seed.mappingId(), seed.identity(), "nas-rules-v1");
        service.register(1L, seed.projectId(), seed.mappingId(), seed.identity(), "nas-rules-v1");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_audit_logs WHERE target_id=? AND action_code='nas.initialization.register'", Integer.class, root.projectHandle())).isEqualTo(1);
        var run = service.start(1L, root.projectHandle(), 0, "audit-request", "INITIALIZE");
        var lease = service.claim(1L, root.projectHandle(), run.runHandle(), 0, "worker-fixture", 60);
        service.checkpoint(lease, NasInitializationPhase.INVENTORY, NasInitializationProgress.empty(), "private-cursor");
        String details = jdbc.queryForObject("SELECT details_json FROM data_nas_initialization_events WHERE run_handle=? AND event_type='CHECKPOINT'", String.class, run.runHandle());
        assertThat(details).contains("INVENTORY").contains("observed").doesNotContain("private-cursor", lease.token(), "/isolated/");
    }

    @Test
    @Order(7)
    void tenConcurrentRequestsHaveOneRunAndTheDatabaseAlsoEnforcesTheActiveSlot() throws Exception {
        var seed = seed();
        var service = service();
        var root = service.register(1L, seed.projectId(), seed.mappingId(), seed.identity(), "nas-rules-v1");
        var ready = new CountDownLatch(10);
        var start = new CountDownLatch(1);
        var handles = new ArrayList<String>();
        try (var pool = Executors.newFixedThreadPool(10)) {
            var results = new ArrayList<java.util.concurrent.Future<String>>();
            for (int i = 0; i < 10; i++) results.add(pool.submit(() -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("fixture barrier timeout");
                return service.start(1L, root.projectHandle(), 0, "concurrent-key", "INITIALIZE").runHandle();
            }));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (var result : results) handles.add(result.get(20, TimeUnit.SECONDS));
        }
        assertThat(handles.stream().distinct().count()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs WHERE project_id=?", Integer.class, seed.projectId())).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO data_nas_initialization_runs(run_handle,project_id,generation,mode,root_identity_digest,
                rule_version,idempotency_digest,request_digest,requested_by)
            SELECT ?,project_id,2,mode,root_identity_digest,rule_version,SHA2('other',256),request_digest,requested_by
            FROM data_nas_initialization_runs WHERE run_handle=?
            """, "nsr_" + UUID.randomUUID(), handles.getFirst()))
            .isInstanceOf(org.springframework.dao.DuplicateKeyException.class)
            .hasMessageContaining("uk_nas_initialization_active_project");
    }

    @Test
    @Order(8)
    void auditOrEventFailureRollsBackAllStateChanges() {
        var seed = seed();
        var normal = service();
        var root = normal.register(1L, seed.projectId(), seed.mappingId(), seed.identity(), "nas-rules-v1");
        var brokenAudit = mock(AuditLogApplicationService.class);
        doThrow(new IllegalStateException("isolated audit failure")).when(brokenAudit)
            .record(any(), anyString(), anyString(), anyString(), anyString(), any(), anyMap());
        assertThatThrownBy(() -> service(brokenAudit, true).start(1L, root.projectHandle(), 0, "rollback-key", "INITIALIZE"))
            .hasMessage("isolated audit failure");
        assertThat(jdbc.queryForObject("SELECT latest_generation FROM data_nas_initialization_roots WHERE project_id=?", Long.class, seed.projectId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs WHERE project_id=?", Integer.class, seed.projectId())).isZero();
        var run = normal.start(1L, root.projectHandle(), 0, "rollback-key", "INITIALIZE");
        var lease = normal.claim(1L, root.projectHandle(), run.runHandle(), 0, "worker-fixture", 60);
        var before = jdbc.queryForMap("SELECT * FROM data_nas_initialization_runs WHERE run_handle=?", run.runHandle());
        jdbc.execute("CREATE TRIGGER nas_p2_event_failure BEFORE INSERT ON data_nas_initialization_events FOR EACH ROW BEGIN IF NEW.event_type='CHECKPOINT' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated event failure'; END IF; END");
        try {
            assertThatThrownBy(() -> normal.checkpoint(lease, NasInitializationPhase.INVENTORY, NasInitializationProgress.empty(), "next-cursor"))
                .hasMessageContaining("isolated event failure");
        } finally { jdbc.execute("DROP TRIGGER nas_p2_event_failure"); }
        assertThat(jdbc.queryForMap("SELECT * FROM data_nas_initialization_runs WHERE run_handle=?", run.runHandle())).isEqualTo(before);
    }

    @Test
    @Order(9)
    void supersededGenerationsCannotResumeAndCrossProjectHandlesCannotRead() {
        var service = service();
        var a = seed();
        var b = seed();
        var root = service.register(1L, a.projectId(), a.mappingId(), a.identity(), "nas-rules-v1");
        var other = service.register(1L, b.projectId(), b.mappingId(), b.identity(), "nas-rules-v1");
        var first = service.start(1L, root.projectHandle(), 0, "old-generation", "INITIALIZE");
        var cancelled = service.cancel(1L, root.projectHandle(), first.runHandle(), 0);
        var second = service.start(1L, root.projectHandle(), 1, "new-generation", "REBUILD");
        assertThat(second.generation()).isEqualTo(2);
        assertThatThrownBy(() -> service.resume(1L, root.projectHandle(), first.runHandle(), cancelled.rowVersion()))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_GENERATION_STALE");
        assertThat(service.get(1L, root.projectHandle(), first.runHandle()).canResume()).isFalse();
        assertThatThrownBy(() -> service.get(1L, other.projectHandle(), first.runHandle()))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_NOT_FOUND");
    }

    @Test
    @Order(10)
    void disabledFeatureRevokedAdminArchivedProjectAndDisabledMappingFailClosed() {
        var seed = seed();
        var service = service();
        var root = service.register(1L, seed.projectId(), seed.mappingId(), seed.identity(), "nas-rules-v1");
        assertThatThrownBy(() -> service(mock(AuditLogApplicationService.class), false)
            .start(1L, root.projectHandle(), 0, "disabled-key", "INITIALIZE"))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_DISABLED");
        var run = service.start(1L, root.projectHandle(), 0, "authorization-key", "INITIALIZE");
        jdbc.update("UPDATE core_users SET status='DISABLED' WHERE id=1");
        try {
            assertThatThrownBy(() -> service.get(1L, root.projectHandle(), run.runHandle()))
                .hasFieldOrPropertyWithValue("code", "CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN");
        } finally { jdbc.update("UPDATE core_users SET status='ACTIVE' WHERE id=1"); }
        jdbc.update("UPDATE core_user_system_roles SET deleted=1 WHERE user_id=1");
        try {
            assertThatThrownBy(() -> service.get(1L, root.projectHandle(), run.runHandle()))
                .hasFieldOrPropertyWithValue("code", "CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN");
        } finally { jdbc.update("UPDATE core_user_system_roles SET deleted=0 WHERE user_id=1"); }
        jdbc.update("UPDATE core_projects SET status='ARCHIVED' WHERE id=?", seed.projectId());
        assertThatThrownBy(() -> service.get(1L, root.projectHandle(), run.runHandle()))
            .hasFieldOrPropertyWithValue("code", "CORE_PROJECT_ROLE_ASSIGN_FORBIDDEN");
        jdbc.update("UPDATE core_projects SET status='ACTIVE' WHERE id=?", seed.projectId());
        jdbc.update("UPDATE data_asset_project_path_mappings SET enabled=0 WHERE id=?", seed.mappingId());
        assertThatThrownBy(() -> service.get(1L, root.projectHandle(), run.runHandle()))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_CHANGED");
        assertThatThrownBy(() -> service.get(1L, "../../secrets", run.runHandle()))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_REQUEST_INVALID");
    }

    @Test
    @Order(11)
    void freshDatabaseHasTheSameConsecutiveMigrationChecksums() {
        String fresh = "nas_p2_fresh_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + fresh + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        try {
            var freshDataSource = new DriverManagerDataSource(System.getenv("NAS_P2_MYSQL_URL").replace("/mysql", "/" + fresh), "root", "");
            Flyway.configure().dataSource(freshDataSource).locations("classpath:db/migration").target("114").load().migrate();
            var freshJdbc = new JdbcTemplate(freshDataSource);
            assertThat(freshJdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank"))
                .isEqualTo(jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank"));
            assertThat(freshJdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs", Integer.class)).isZero();
        } finally { admin.execute("DROP DATABASE `" + fresh + "`"); }
    }

    @Test
    @Order(12)
    void pausedRunCanResumeWithoutConflictingWithItsOwnActiveSlot() {
        var seed = seed();
        var service = service();
        var root = service.register(1L, seed.projectId(), seed.mappingId(), seed.identity(), "nas-rules-v1");
        var run = service.start(1L, root.projectHandle(), 0, "paused-request", "INITIALIZE");
        jdbc.update("UPDATE data_nas_initialization_runs SET status='PAUSED' WHERE run_handle=?", run.runHandle());
        assertThat(service.get(1L, root.projectHandle(), run.runHandle()).canResume()).isTrue();
        assertThat(service.resume(1L, root.projectHandle(), run.runHandle(), 0).status())
            .isEqualTo(NasInitializationStatus.QUEUED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs WHERE active_project_id=?", Integer.class, seed.projectId()))
            .isEqualTo(1);
    }

    @Test
    @Order(13)
    void cannotJoinAnOuterRepeatableReadSnapshotThatCouldHideRevocation() {
        var seed = seed();
        var service = service();
        var root = service.register(1L, seed.projectId(), seed.mappingId(), seed.identity(), "nas-rules-v1");
        var outer = new org.springframework.transaction.support.TransactionTemplate(new DataSourceTransactionManager(dataSource));
        outer.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThatThrownBy(() -> outer.execute(ignored ->
            service.start(1L, root.projectHandle(), 0, "outer-isolation-key", "INITIALIZE")))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_ISOLATION_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs WHERE project_id=?", Integer.class, seed.projectId())).isZero();
    }

    private static NasInitializationApplicationService service() {
        var named = new NamedParameterJdbcTemplate(dataSource);
        return service(new AuditLogApplicationService(new AuditLogRepository(named), new ObjectMapper()), true);
    }

    private static NasInitializationApplicationService service(AuditLogApplicationService audit, boolean enabled) {
        var named = new NamedParameterJdbcTemplate(dataSource);
        var locks = new AuthorizationMutationLockService(new JdbcAuthorizationMutationLockRepository(named));
        var roles = new SystemRoleApplicationService(new SystemRoleRepository(named), mock(UnifiedSessionRevocationService.class), locks);
        return new NasInitializationApplicationService(new NasInitializationRepository(named), roles, locks,
            audit, new DataSourceTransactionManager(dataSource), new com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository(named), enabled);
    }

    private static Seed seed() {
        String code = "NAS-P2-" + UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Isolated P2','TEST')", code);
        long project = jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?", Long.class, code);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS',?,'PREFIX')", project, "/isolated/p2/" + code);
        long mapping = jdbc.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?", Long.class, project);
        return new Seed(project, mapping);
    }

    private record Seed(long projectId, long mappingId) {
        String identity() { return String.format("%064x", projectId); }
    }

    @Test
    @Order(14)
    void pausePersistsTheFrozenInventoryAndFencesThePreviousWorkerWithoutDeletingAnything() {
        var seed = seed();
        var service = service();
        var root = service.register(1, seed.projectId(), seed.mappingId(), "7".repeat(64), "nas-rules-v1");
        var run = service.start(1, root.projectHandle(), 0, "pause-project-fixture", "INITIALIZE");
        var lease = service.claim(1, root.projectHandle(), run.runHandle(), run.rowVersion(), "isolated-worker", 60);
        var progress = new com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress(
            3, 3, 0, 0, 0, 0, 0, 120, 0, true, 3L, 120L, null);
        var checkpoint = service.checkpoint(lease, com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase.INVENTORY, progress, "fixture_cursor");
        var paused = service.pause(1, root.projectHandle(), run.runHandle(), checkpoint.rowVersion());
        assertThat(paused.status()).isEqualTo(com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus.PAUSED);
        assertThat(paused.progress()).isEqualTo(progress);
        assertThat(paused.canPause()).isFalse();
        assertThat(paused.canResume()).isTrue();
        assertThat(paused.projectNavigationPath()).isEqualTo("/data-steward/assets/" + seed.projectId());
        assertThat(service.pause(1, root.projectHandle(), run.runHandle(), checkpoint.rowVersion())).isEqualTo(paused);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_events WHERE run_handle=? AND event_type='PAUSED'",
            Integer.class, run.runHandle())).isEqualTo(1);
        assertThatThrownBy(() -> service.checkpoint(checkpoint,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase.INVENTORY, progress, "fixture_cursor"))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_LEASE_LOST");
        var resumed = service.resume(1, root.projectHandle(), run.runHandle(), paused.rowVersion());
        assertThat(resumed.runHandle()).isEqualTo(run.runHandle());
        assertThat(resumed.progress()).isEqualTo(progress);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs WHERE project_id=?", Integer.class, seed.projectId()))
            .isEqualTo(1);
    }

    @Test
    @Order(15)
    void pausingRetainsTheActiveProjectSlotAndPartialCompletionIsNotReportedAsFullCompletion() {
        var seed = seed();
        var service = service();
        var root = service.register(1, seed.projectId(), seed.mappingId(), "8".repeat(64), "nas-rules-v1");
        var run = service.start(1, root.projectHandle(), 0, "partial-status-fixture", "INITIALIZE");
        jdbc.update("UPDATE data_nas_initialization_runs SET status='PAUSING' WHERE run_handle=?", run.runHandle());
        var pausing = service.get(1, root.projectHandle(), run.runHandle());
        assertThat(pausing.status()).isEqualTo(com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus.PAUSING);
        assertThat(pausing.canCancel()).isTrue();
        assertThatThrownBy(() -> service.start(1, root.projectHandle(), 1, "competing-status-fixture", "REBUILD"))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PROJECT_BUSY");
        jdbc.update("UPDATE data_nas_initialization_runs SET status='COMPLETED_WITH_ISSUES' WHERE run_handle=?", run.runHandle());
        var partial = service.get(1, root.projectHandle(), run.runHandle());
        assertThat(partial.status()).isEqualTo(com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus.COMPLETED_WITH_ISSUES);
        assertThat(partial.progress().inventoryComplete()).isFalse();
        assertThat(partial.progress().totalFiles()).isNull();
        assertThat(partial.progress().verified()).isZero();
    }

    private static int migrate(String target) {
        return Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
            .target(target).cleanDisabled(true).load().migrate().migrationsExecuted;
    }

    @AfterAll
    static void cleanup() {
        if (schemaCreated) {
            try {
                if (originalFiles != null) assertThat(jdbc.queryForList("SELECT * FROM data_file_resources ORDER BY id")).isEqualTo(originalFiles);
            }
            finally { admin.execute("DROP DATABASE `" + schema + "`"); }
        }
    }
}
