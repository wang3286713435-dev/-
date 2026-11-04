package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import java.nio.file.Files;
import java.nio.file.Path;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.audit.repository.AuditLogRepository;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.junit.jupiter.api.io.TempDir;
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

@EnabledIfEnvironmentVariable(named = "NAS_P2B_MYSQL_URL", matches = ".+")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class NasRootAdmissionMysqlIntegrationTest {
    private static final FileWorkGate GATE = new FileWorkGate(FileWorkGate.Mode.OPEN);
    private static JdbcTemplate admin;
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource dataSource;
    private static String schema;
    private static boolean created;
    @TempDir Path temporary;

    @BeforeAll
    static void setup() {
        String url = System.getenv("NAS_P2B_MYSQL_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/mysql(?:\\?.*)?")
            || url.startsWith("jdbc:mysql://127.0.0.1:3306/")) throw new IllegalStateException("Disposable loopback MySQL required");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
        assertThat(admin.queryForObject("SELECT VERSION()", String.class)).matches("8\\.(0\\.39|4\\.[0-9]+).*" );
        schema = "nas_p2b_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        created = true;
        dataSource = new DriverManagerDataSource(url.replace("/mysql", "/" + schema), "root", "");
        jdbc = new JdbcTemplate(dataSource);
        migrate("110");
    }

    @Test
    @Order(1)
    void discoveryProofMigrationIsAppendOnlyAndEnforcesOnePhysicalRootPerProject() {
        var before = jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank");
        var users = jdbc.queryForList("SELECT * FROM core_users");
        assertThat(migrate("111")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='data_nas_root_discoveries'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history WHERE CAST(version AS UNSIGNED)<=110 ORDER BY installed_rank")).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT * FROM core_users")).isEqualTo(users);
        assertThat(migrate("111")).isZero();
        // Current run projections depend on V113; keep the V111 migration assertions above intact.
        migrate("113");
    }

    @Test
    @Order(2)
    void discoversAndPreflightsAnExistingMappingWithoutChangingTheProject() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Path directory = Files.createDirectory(authority.resolve("95-实际项目"));
        String code = "P2B-" + UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Existing project','TEST')", code);
        long project = jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?", Long.class, code);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS',?,'PREFIX')", project, directory.toString());
        var before = jdbc.queryForMap("SELECT * FROM core_projects WHERE id=?", project);
        var service = service(authority);

        var discovery = service.discover(1L);
        assertThat(discovery.projects()).hasSize(1);
        var candidate = discovery.projects().getFirst();
        assertThat(candidate.name()).isEqualTo(directory.getFileName().toString());
        assertThat(candidate.identityAvailable()).isTrue();
        var preflight = service.preflight(1L, candidate.candidateHandle());
        assertThat(preflight.disposition()).isEqualTo("EXISTING_PROJECT");
        assertThat(preflight.canInitialize()).isTrue();
        assertThat(new ObjectMapper().findAndRegisterModules().writeValueAsString(preflight))
            .doesNotContain(authority.toString(), "sourcePath", "mappingId", "identityDigest");
        assertThat(jdbc.queryForMap("SELECT * FROM core_projects WHERE id=?", project)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_roots", Integer.class)).isZero();
    }

    @Test
    @Order(3)
    void admitsOnlyAFreshServerProofAndIsIdempotentWithoutStartingWork() throws Exception {
        var fixture = fixture("95-既有项目");
        var service = service(fixture.authority());
        var candidate = service.discover(1L).projects().getFirst();
        var root = service.admitExisting(1L, candidate.candidateHandle(), 0);
        assertThat(root.projectHandle()).startsWith("nsp_");
        assertThat(service.admitExisting(1L, candidate.candidateHandle(), 0)).isEqualTo(root);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_roots WHERE project_id=?", Integer.class, fixture.project())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs WHERE project_id=?", Integer.class, fixture.project())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_audit_logs WHERE target_id=? AND action_code='nas.initialization.admit'", Integer.class, candidate.candidateHandle())).isEqualTo(1);
        Files.move(fixture.directory(), fixture.authority().resolve("renamed"));
        assertThatThrownBy(() -> service.admitExisting(1L, candidate.candidateHandle(), 0))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_CHANGED");
    }

    @Test
    @Order(4)
    void staleProofsAmbiguousMappingsAndRevokedAdministratorsCannotAdmit() throws Exception {
        var fixture = fixture("项目");
        var service = service(fixture.authority());
        var candidate = service.discover(1L).projects().getFirst();
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS',?,'PREFIX')",
            fixture.project(), fixture.directory() + "/");
        assertThat(service.preflight(1L, candidate.candidateHandle()).reasonCode()).isEqualTo("NAS_ROOT_MAPPING_AMBIGUOUS");
        assertThatThrownBy(() -> service.admitExisting(1L, candidate.candidateHandle(), 0))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PREFLIGHT_BLOCKED");
        jdbc.update("UPDATE data_nas_root_discoveries SET observed_at=TIMESTAMPADD(MINUTE,-20,CURRENT_TIMESTAMP(6)),expires_at=TIMESTAMPADD(MINUTE,-10,CURRENT_TIMESTAMP(6)) WHERE candidate_handle=?", candidate.candidateHandle());
        assertThatThrownBy(() -> service.preflight(1L, candidate.candidateHandle()))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PREFLIGHT_EXPIRED");
        jdbc.update("UPDATE core_users SET status='DISABLED' WHERE id=1");
        try {
            assertThatThrownBy(() -> service.discover(1L)).hasFieldOrPropertyWithValue("code", "CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN");
        } finally { jdbc.update("UPDATE core_users SET status='ACTIVE' WHERE id=1"); }
        assertThatThrownBy(() -> service.preflight(1L, "../../private"))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_REQUEST_INVALID");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_roots WHERE project_id=?", Integer.class, fixture.project())).isZero();
    }

    @Test
    @Order(5)
    void auditFailureRollsBackTheAnchorAndTheAdmissionProofTogether() throws Exception {
        var fixture = fixture("审计回滚");
        var audit = org.mockito.Mockito.spy(new AuditLogApplicationService(
            new AuditLogRepository(new NamedParameterJdbcTemplate(dataSource)), new ObjectMapper()));
        org.mockito.Mockito.doThrow(new IllegalStateException("isolated admission audit failure")).when(audit)
            .record(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq("nas.initialization.admit"), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyMap());
        var service = service(fixture.authority(), audit);
        var candidate = service.discover(1L).projects().getFirst();
        assertThatThrownBy(() -> service.admitExisting(1L, candidate.candidateHandle(), 0))
            .hasMessage("isolated admission audit failure");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_roots WHERE project_id=?", Integer.class, fixture.project())).isZero();
        assertThat(jdbc.queryForObject("SELECT admitted_project_id FROM data_nas_root_discoveries WHERE candidate_handle=?", Long.class, candidate.candidateHandle())).isNull();
        assertThat(jdbc.queryForObject("SELECT row_version FROM data_nas_root_discoveries WHERE candidate_handle=?", Long.class, candidate.candidateHandle())).isZero();
    }

    @Test
    @Order(6)
    void tenConcurrentAdmissionsKeepOneAnchorAndOneAdmissionAudit() throws Exception {
        var fixture = fixture("并发项目");
        var service = service(fixture.authority());
        var candidate = service.discover(1L).projects().getFirst();
        var gate = new java.util.concurrent.CountDownLatch(1);
        var handles = new java.util.ArrayList<String>();
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(10)) {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<String>>();
            for (int i=0; i<10; i++) futures.add(pool.submit(() -> {
                gate.await();
                return service.admitExisting(1L, candidate.candidateHandle(), 0).projectHandle();
            }));
            gate.countDown();
            for (var future : futures) handles.add(future.get(30, java.util.concurrent.TimeUnit.SECONDS));
        }
        assertThat(handles.stream().distinct().count()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_roots WHERE project_id=?", Integer.class, fixture.project())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_audit_logs WHERE target_id=? AND action_code='nas.initialization.admit'", Integer.class, candidate.candidateHandle())).isEqualTo(1);
    }

    @Test
    @Order(7)
    void verifiedDirectoryRenameRebindsTheSameProjectAndFencesItsOldRun() throws Exception {
        var fixture = fixture("原目录");
        var service = service(fixture.authority());
        var original = service.discover(1L).projects().getFirst();
        var root = service.admitExisting(1L, original.candidateHandle(), 0);
        var initialization = initialization();
        var run = initialization.start(1L, root.projectHandle(), 0, "rename-proof-run", "INITIALIZE");
        var lease = initialization.claim(1L, root.projectHandle(), run.runHandle(), 0, "isolated-worker", 60);
        Path next = Files.move(fixture.directory(), fixture.authority().resolve("新目录"));
        var renamed = service.discover(1L).projects().getFirst();
        var preflight = service.preflight(1L, renamed.candidateHandle());
        assertThat(preflight.disposition()).isEqualTo("RENAME_REVIEW");
        assertThat(preflight.projectHandle()).isEqualTo(root.projectHandle());

        var rebound = service.rebind(1L, renamed.candidateHandle(), 0, root.projectHandle(), 1);
        assertThat(rebound.projectHandle()).isEqualTo(root.projectHandle());
        assertThat(rebound.rowVersion()).isEqualTo(2);
        assertThat(service.rebind(1L, renamed.candidateHandle(), 0, root.projectHandle(), 1)).isEqualTo(rebound);
        assertThat(jdbc.queryForObject("SELECT nas_path FROM data_asset_project_path_mappings WHERE project_id=?", String.class, fixture.project())).isEqualTo(next.toString());
        assertThat(initialization.get(1L, root.projectHandle(), run.runHandle()).status().name()).isEqualTo("CANCELLED");
        assertThatThrownBy(() -> initialization.checkpoint(lease,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase.DISCOVER,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress.empty(), ""))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_GENERATION_STALE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_audit_logs WHERE target_id=? AND action_code='nas.initialization.rebind'", Integer.class, root.projectHandle())).isEqualTo(1);
    }

    @Test
    @Order(8)
    void rebindAuditFailurePreservesTheOldMappingAndRunAndAnOccupiedOldPathIsBlocked() throws Exception {
        var fixture = fixture("old");
        var normal = service(fixture.authority());
        var root = normal.admitExisting(1L, normal.discover(1L).projects().getFirst().candidateHandle(), 0);
        var run = initialization().start(1L, root.projectHandle(), 0, "rebind-rollback-run", "INITIALIZE");
        var beforeRoot = jdbc.queryForMap("SELECT * FROM data_nas_initialization_roots WHERE project_id=?", fixture.project());
        var beforeRun = jdbc.queryForMap("SELECT * FROM data_nas_initialization_runs WHERE run_handle=?", run.runHandle());
        var beforeMapping = jdbc.queryForMap("SELECT * FROM data_asset_project_path_mappings WHERE project_id=?", fixture.project());
        Files.move(fixture.directory(), fixture.authority().resolve("new"));
        var candidate = normal.discover(1L).projects().getFirst();
        var audit = org.mockito.Mockito.spy(new AuditLogApplicationService(new AuditLogRepository(new NamedParameterJdbcTemplate(dataSource)), new ObjectMapper()));
        org.mockito.Mockito.doThrow(new IllegalStateException("isolated rebind audit failure")).when(audit)
            .record(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq("nas.initialization.rebind"), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyMap());
        var broken = service(fixture.authority(), audit);
        assertThatThrownBy(() -> broken.rebind(1L, candidate.candidateHandle(), 0, root.projectHandle(), 1))
            .hasMessage("isolated rebind audit failure");
        assertThat(jdbc.queryForMap("SELECT * FROM data_nas_initialization_roots WHERE project_id=?", fixture.project())).isEqualTo(beforeRoot);
        assertThat(jdbc.queryForMap("SELECT * FROM data_nas_initialization_runs WHERE run_handle=?", run.runHandle())).isEqualTo(beforeRun);
        assertThat(jdbc.queryForMap("SELECT * FROM data_asset_project_path_mappings WHERE project_id=?", fixture.project())).isEqualTo(beforeMapping);
        Files.createDirectory(fixture.directory());
        assertThatThrownBy(() -> normal.rebind(1L, candidate.candidateHandle(), 0, root.projectHandle(), 1))
            .hasFieldOrPropertyWithValue("code", "NAS_ROOT_OLD_PATH_OCCUPIED");
    }

    @Test
    @Order(9)
    void nativeUniqueConstraintRejectsASecondProjectClaimingTheSamePhysicalRoot() throws Exception {
        var fixture = fixture("unique-root");
        var service = service(fixture.authority());
        var root = service.admitExisting(1L, service.discover(1L).projects().getFirst().candidateHandle(), 0);
        String identity = jdbc.queryForObject("SELECT root_identity_digest FROM data_nas_initialization_roots WHERE project_id=?", String.class, fixture.project());
        String code = "P2B-OTHER-" + UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Other project','TEST')", code);
        long other = jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?", Long.class, code);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS',?,'PREFIX')", other, "/isolated/other/" + code);
        long mapping = jdbc.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?", Long.class, other);
        assertThatThrownBy(() -> initialization().register(1L, other, mapping, identity, "nas-authority-v1"))
            .isInstanceOf(org.springframework.dao.DuplicateKeyException.class)
            .hasMessageContaining("uk_nas_initialization_physical_root");
        assertThat(jdbc.queryForObject("SELECT project_handle FROM data_nas_initialization_roots WHERE root_identity_digest=?", String.class, identity)).isEqualTo(root.projectHandle());
    }

    @Test
    @Order(10)
    void freshThrough111MatchesTheConsecutiveUpgradeChecksums() {
        String fresh = "nas_p2b_fresh_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + fresh + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        try {
            var ds = new DriverManagerDataSource(System.getenv("NAS_P2B_MYSQL_URL").replace("/mysql", "/" + fresh), "root", "");
            Flyway.configure().dataSource(ds).locations("classpath:db/migration").target("111").load().migrate();
            var freshJdbc = new JdbcTemplate(ds);
            assertThat(freshJdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank"))
                .isEqualTo(jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history WHERE CAST(version AS UNSIGNED)<=111 ORDER BY installed_rank"));
            assertThat(freshJdbc.queryForObject("SELECT COUNT(*) FROM data_nas_root_discoveries", Integer.class)).isZero();
        } finally { admin.execute("DROP DATABASE `" + fresh + "`"); }
    }

    @Test
    @Order(11)
    void aLexicallyEquivalentMappingCannotHideAnUnverifiedTraversalPath() throws Exception {
        var fixture = fixture("project");
        String unsafe = fixture.authority().resolve("missing").resolve("..").resolve("project").toString();
        jdbc.update("UPDATE data_asset_project_path_mappings SET nas_path=? WHERE project_id=?", unsafe, fixture.project());
        var service = service(fixture.authority());
        var candidate = service.discover(1L).projects().getFirst();
        var preflight = service.preflight(1L, candidate.candidateHandle());
        assertThat(preflight.disposition()).isEqualTo("BLOCKED");
        assertThat(preflight.reasonCode()).isEqualTo("NAS_ROOT_MAPPING_NOT_CANONICAL");
        assertThatThrownBy(() -> service.admitExisting(1L, candidate.candidateHandle(), 0))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_PREFLIGHT_BLOCKED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_roots WHERE project_id=?", Integer.class, fixture.project())).isZero();
    }

    @Test
    @Order(12)
    @org.junit.jupiter.api.Timeout(5)
    void aLateUninterruptibleNasTimeoutRollsBackTheAlreadyPreparedAdmission() throws Exception {
        var fixture = fixture("timeout-project");
        var files = org.mockito.Mockito.spy(new NioNasRootFileSystem());
        var store = Files.getFileStore(fixture.authority());
        var release = new java.util.concurrent.CountDownLatch(1);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        try (var scanner = new NasProjectRootScanner(files, true, fixture.authority().toString(), store.name(), store.type(), 100, GATE)) {
            var named = new NamedParameterJdbcTemplate(dataSource);
            var service = service(scanner, new AuditLogApplicationService(new AuditLogRepository(named), new ObjectMapper()));
            var candidate = service.discover(1L).projects().getFirst();
            org.mockito.Mockito.doAnswer(invocation -> {
                if (calls.incrementAndGet() >= 3) {
                    while (release.getCount() != 0) {
                        try { release.await(); } catch (InterruptedException ignored) { /* Simulate blocked SMB I/O. */ }
                    }
                }
                return invocation.callRealMethod();
            }).when(files).children(fixture.authority());
            try {
                assertThatThrownBy(() -> service.admitExisting(1L, candidate.candidateHandle(), 0))
                    .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_TIMEOUT");
                assertThat(calls.get()).isEqualTo(3);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_roots WHERE project_id=?", Integer.class, fixture.project())).isZero();
                assertThat(jdbc.queryForObject("SELECT admitted_project_id FROM data_nas_root_discoveries WHERE candidate_handle=?", Long.class, candidate.candidateHandle())).isNull();
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_audit_logs WHERE target_id=? AND action_code='nas.initialization.admit'", Integer.class, candidate.candidateHandle())).isZero();
            } finally { release.countDown(); }
        }
    }

    @Test
    @Order(13)
    void initializationCoordinatesInfrastructureAndOneDurableRunWithExactReplay() throws Exception {
        var fixture = fixture("initialize-project");
        var provisioner = org.mockito.Mockito.mock(NasProjectProvisioningPort.class);
        var named = new NamedParameterJdbcTemplate(dataSource);
        var audit = new AuditLogApplicationService(new AuditLogRepository(named), new ObjectMapper());
        var store = Files.getFileStore(fixture.authority());
        try (var scanner = new NasProjectRootScanner(new NioNasRootFileSystem(), true, fixture.authority().toString(), store.name(), store.type(), 5000, GATE)) {
            var service = service(scanner, audit, provisioner);
            var candidate = service.discover(1L).projects().getFirst();
            var request = new com.zhuoyu.delivery.shared.contract.nas.NasInitializationStartRequest(0L, 0L,
                com.zhuoyu.delivery.shared.contract.nas.NasInitializationMode.INITIALIZE, false, null);
            var run = service.initialize(1L, candidate.candidateHandle(), "initialize-replay-key", request);
            assertThat(run.status().name()).isEqualTo("QUEUED");
            assertThat(service(scanner, audit, provisioner).initialize(1L, candidate.candidateHandle(), "initialize-replay-key", request)).isEqualTo(run);
            org.mockito.Mockito.verify(provisioner).ensureInfrastructure(1L, fixture.project());
            org.mockito.Mockito.verifyNoMoreInteractions(provisioner);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs WHERE project_id=?", Integer.class, fixture.project())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_audit_logs WHERE target_id=? AND action_code='nas.initialization.start'", Integer.class, run.runHandle())).isEqualTo(1);
        }
    }

    @Test
    @Order(14)
    void infrastructureFailureRollsBackAdmissionRunAndAuditTogether() throws Exception {
        var fixture = fixture("infrastructure-rollback");
        var provisioner = org.mockito.Mockito.mock(NasProjectProvisioningPort.class);
        org.mockito.Mockito.doThrow(new IllegalStateException("isolated space failure")).when(provisioner)
            .ensureInfrastructure(1L, fixture.project());
        var store = Files.getFileStore(fixture.authority());
        try (var scanner = new NasProjectRootScanner(new NioNasRootFileSystem(), true, fixture.authority().toString(), store.name(), store.type(), 5000, GATE)) {
            var audit = new AuditLogApplicationService(new AuditLogRepository(new NamedParameterJdbcTemplate(dataSource)), new ObjectMapper());
            var service = service(scanner, audit, provisioner);
            var candidate = service.discover(1L).projects().getFirst();
            assertThatThrownBy(() -> service.initialize(1L, candidate.candidateHandle(), "rollback-infrastructure", startRequest(false, null)))
                .hasMessageContaining("isolated space failure");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_roots WHERE project_id=?", Integer.class, fixture.project())).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs WHERE project_id=?", Integer.class, fixture.project())).isZero();
            assertThat(jdbc.queryForObject("SELECT admitted_project_id FROM data_nas_root_discoveries WHERE candidate_handle=?", Long.class, candidate.candidateHandle())).isNull();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_audit_logs WHERE project_id=?", Integer.class, fixture.project())).isZero();
        }
    }

    @Test
    @Order(15)
    void sourceDriftDuringInfrastructurePreparationRollsBackTheWholeInitialization() throws Exception {
        var fixture = fixture("source-drift");
        var provisioner = org.mockito.Mockito.mock(NasProjectProvisioningPort.class);
        org.mockito.Mockito.doAnswer(ignored -> {
            Files.move(fixture.directory(), fixture.authority().resolve("moved-during-prepare"));
            return null;
        }).when(provisioner).ensureInfrastructure(1L, fixture.project());
        var store = Files.getFileStore(fixture.authority());
        try (var scanner = new NasProjectRootScanner(new NioNasRootFileSystem(), true, fixture.authority().toString(), store.name(), store.type(), 5000, GATE)) {
            var audit = new AuditLogApplicationService(new AuditLogRepository(new NamedParameterJdbcTemplate(dataSource)), new ObjectMapper());
            var service = service(scanner, audit, provisioner);
            var candidate = service.discover(1L).projects().getFirst();
            assertThatThrownBy(() -> service.initialize(1L, candidate.candidateHandle(), "source-drift-request", startRequest(false, null)))
                .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_CHANGED");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_roots WHERE project_id=?", Integer.class, fixture.project())).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs WHERE project_id=?", Integer.class, fixture.project())).isZero();
            assertThat(jdbc.queryForObject("SELECT admitted_project_id FROM data_nas_root_discoveries WHERE candidate_handle=?", Long.class, candidate.candidateHandle())).isNull();
        }
    }

    @Test
    @Order(16)
    void tenConcurrentInitializationsReuseOneRunAndChangedPayloadCannotReplay() throws Exception {
        var fixture = fixture("concurrent-initialize");
        var provisioner = org.mockito.Mockito.mock(NasProjectProvisioningPort.class);
        var store = Files.getFileStore(fixture.authority());
        try (var scanner = new NasProjectRootScanner(new NioNasRootFileSystem(), true, fixture.authority().toString(), store.name(), store.type(), 5000, GATE);
             var executor = java.util.concurrent.Executors.newFixedThreadPool(10)) {
            var audit = new AuditLogApplicationService(new AuditLogRepository(new NamedParameterJdbcTemplate(dataSource)), new ObjectMapper());
            var service = service(scanner, audit, provisioner);
            var candidate = service.discover(1L).projects().getFirst();
            var gate = new java.util.concurrent.CountDownLatch(1);
            var calls = java.util.stream.IntStream.range(0, 10).mapToObj(index -> executor.submit(() -> {
                gate.await();
                return service.initialize(1L, candidate.candidateHandle(), "concurrent-initialize", startRequest(false, null));
            })).toList();
            gate.countDown();
            var results = new java.util.ArrayList<com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun>();
            for (var call : calls) results.add(call.get(30, java.util.concurrent.TimeUnit.SECONDS));
            assertThat(results.stream().map(com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun::runHandle).distinct()).hasSize(1);
            org.mockito.Mockito.verify(provisioner).ensureInfrastructure(1L, fixture.project());
            var changed = new com.zhuoyu.delivery.shared.contract.nas.NasInitializationStartRequest(0L, 0L,
                com.zhuoyu.delivery.shared.contract.nas.NasInitializationMode.REBUILD, false, null);
            assertThatThrownBy(() -> service.initialize(1L, candidate.candidateHandle(), "concurrent-initialize", changed))
                .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_IDEMPOTENCY_CONFLICT");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs WHERE project_id=?", Integer.class, fixture.project())).isEqualTo(1);
        }
    }

    @Test
    @Order(17)
    void newRootCreatesOneProjectAndReplaysOnlyTheSameOwnerAndRequest() throws Exception {
        migrate("112");
        Path authority = Files.createDirectory(temporary.resolve("new-authority")).toRealPath();
        Path root = Files.createDirectory(authority.resolve("新项目-无编号"));
        var provisioner = org.mockito.Mockito.mock(NasProjectProvisioningPort.class);
        org.mockito.Mockito.when(provisioner.create(1L, root.getFileName().toString(), root.toString(), null)).thenAnswer(ignored -> {
            String code = "CREATED-" + UUID.randomUUID();
            jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,?,'TEST')", code, root.getFileName().toString());
            long project = jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?", Long.class, code);
            jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS',?,'PREFIX')", project, root.toString());
            long mapping = jdbc.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?", Long.class, project);
            return new NasProjectProvisioningPort.PreparedProject(project, mapping);
        });
        var store = Files.getFileStore(authority);
        try (var scanner = new NasProjectRootScanner(new NioNasRootFileSystem(), true, authority.toString(), store.name(), store.type(), 5000, GATE)) {
            var audit = new AuditLogApplicationService(new AuditLogRepository(new NamedParameterJdbcTemplate(dataSource)), new ObjectMapper());
            var service = service(scanner, audit, provisioner);
            var candidate = service.discover(1L).projects().getFirst();
            assertThat(service.preflight(1L, candidate.candidateHandle()).disposition()).isEqualTo("NEW_PROJECT");
            var run = service.initialize(1L, candidate.candidateHandle(), "create-new-root-once", startRequest(true, null));
            assertThat(service.initialize(1L, candidate.candidateHandle(), "create-new-root-once", startRequest(true, null))).isEqualTo(run);
            org.mockito.Mockito.verify(provisioner).create(1L, root.getFileName().toString(), root.toString(), null);
            org.mockito.Mockito.verifyNoMoreInteractions(provisioner);
            assertThatThrownBy(() -> service.initialize(1L, candidate.candidateHandle(), "create-new-root-once", startRequest(true, 1L)))
                .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_IDEMPOTENCY_CONFLICT");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs WHERE run_handle=?", Integer.class, run.runHandle())).isEqualTo(1);
        }
    }

    private static com.zhuoyu.delivery.shared.contract.nas.NasInitializationStartRequest startRequest(boolean create, Long owner) {
        return new com.zhuoyu.delivery.shared.contract.nas.NasInitializationStartRequest(0L, 0L,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationMode.INITIALIZE, create, owner);
    }

    @Test
    @Order(18)
    void aNewRunRequiresTheCurrentCandidateVersionWhileExactReplayRemainsValid() throws Exception {
        var fixture = fixture("candidate-cas");
        var service = service(fixture.authority());
        var candidate = service.discover(1L).projects().getFirst();
        var first = service.initialize(1L, candidate.candidateHandle(), "first-candidate-version", startRequest(false, null));
        initialization().cancel(1L, first.projectHandle(), first.runHandle(), first.rowVersion());
        var stale = new com.zhuoyu.delivery.shared.contract.nas.NasInitializationStartRequest(0L, 1L,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationMode.REBUILD, false, null);
        assertThatThrownBy(() -> service.initialize(1L, candidate.candidateHandle(), "second-candidate-version", stale))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_VERSION_CONFLICT");
        var current = new com.zhuoyu.delivery.shared.contract.nas.NasInitializationStartRequest(1L, 1L,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationMode.REBUILD, false, null);
        var next = service.initialize(1L, candidate.candidateHandle(), "second-candidate-version", current);
        assertThat(next.generation()).isEqualTo(2);
    }

    @Test
    @Order(19)
    void preflightReturnsVersionsExpiryAndTheLatestRunForLostClientRecovery() throws Exception {
        var fixture = fixture("recover-preflight");
        var service = service(fixture.authority());
        var candidate = service.discover(1L).projects().getFirst();
        var before = service.preflight(1L, candidate.candidateHandle());
        assertThat(before.candidateRowVersion()).isZero();
        assertThat(before.rootRowVersion()).isZero();
        assertThat(before.proofExpiresAt()).isAfter(java.time.Instant.now());
        assertThat(before.currentRun()).isNull();
        var run = service.initialize(1L, candidate.candidateHandle(), "recover-preflight-run", startRequest(false, null));
        var after = service.preflight(1L, candidate.candidateHandle());
        assertThat(after.candidateRowVersion()).isEqualTo(1);
        assertThat(after.rootRowVersion()).isEqualTo(1);
        assertThat(after.currentRun()).usingRecursiveComparison().ignoringFields("deferred").isEqualTo(run);
        assertThat(after.currentRun().deferred().available()).isTrue();
        assertThat(after.currentRun().deferred().deferredFiles()).isZero();
    }

    @Test
    @Order(20)
    void resumeRequiresFreshPhysicalProofAndCannotUseAnotherProjectsCandidate() throws Exception {
        var fixture = fixture("resume-proof");
        var service = service(fixture.authority());
        var candidate = service.discover(1L).projects().getFirst();
        var run = service.initialize(1L, candidate.candidateHandle(), "resume-proof-start", startRequest(false, null));
        var cancelled = initialization().cancel(1L, run.projectHandle(), run.runHandle(), run.rowVersion());
        var request = new com.zhuoyu.delivery.shared.contract.nas.NasInitializationResumeRequest(candidate.candidateHandle(), 1L, cancelled.rowVersion());
        var resumed = service.resume(1L, run.projectHandle(), run.runHandle(), request);
        assertThat(resumed.status().name()).isEqualTo("QUEUED");
        assertThat(service.resume(1L, run.projectHandle(), run.runHandle(), request)).isEqualTo(resumed);
        var again = initialization().cancel(1L, run.projectHandle(), run.runHandle(), resumed.rowVersion());
        Files.move(fixture.directory(), fixture.authority().resolve("unproved-rename"));
        assertThatThrownBy(() -> service.resume(1L, run.projectHandle(), run.runHandle(),
            new com.zhuoyu.delivery.shared.contract.nas.NasInitializationResumeRequest(candidate.candidateHandle(), 1L, again.rowVersion())))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_CHANGED");
        assertThat(initialization().get(1L, run.projectHandle(), run.runHandle()).status().name()).isEqualTo("CANCELLED");
        Path other = Files.createDirectory(fixture.authority().resolve("another-project"));
        String code = "P2B-OTHER-" + UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Other project','TEST')", code);
        long project = jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?", Long.class, code);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS',?,'PREFIX')", project, other.toString());
        var wrong = service.discover(1L).projects().stream().filter(item -> item.name().equals("another-project")).findFirst().orElseThrow();
        assertThatThrownBy(() -> service.resume(1L, run.projectHandle(), run.runHandle(),
            new com.zhuoyu.delivery.shared.contract.nas.NasInitializationResumeRequest(wrong.candidateHandle(), 0L, again.rowVersion())))
            .hasFieldOrPropertyWithValue("code", "NAS_ROOT_PROJECT_CONFLICT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_roots WHERE project_id=?", Integer.class, project)).isZero();
    }

    private static NasInitializationApplicationService initialization() {
        var named = new NamedParameterJdbcTemplate(dataSource);
        var locks = new AuthorizationMutationLockService(new JdbcAuthorizationMutationLockRepository(named));
        var roles = new SystemRoleApplicationService(new SystemRoleRepository(named),
            org.mockito.Mockito.mock(UnifiedSessionRevocationService.class), locks);
        return new NasInitializationApplicationService(new NasInitializationRepository(named), roles, locks,
            new AuditLogApplicationService(new AuditLogRepository(named), new ObjectMapper()), new DataSourceTransactionManager(dataSource),
            new com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository(named), true);
    }

    private Fixture fixture(String name) throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Path directory = Files.createDirectory(authority.resolve(name));
        String code = "P2B-" + UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Existing project','TEST')", code);
        long project = jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?", Long.class, code);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS',?,'PREFIX')", project, directory.toString());
        return new Fixture(authority, directory, project);
    }

    private record Fixture(Path authority, Path directory, long project) {}

    private static NasRootAdmissionService service(Path authority) throws Exception {
        var named = new NamedParameterJdbcTemplate(dataSource);
        return service(authority, new AuditLogApplicationService(new AuditLogRepository(named), new ObjectMapper()));
    }

    private static NasRootAdmissionService service(Path authority, AuditLogApplicationService audit) throws Exception {
        var store = Files.getFileStore(authority);
        return service(new NasProjectRootScanner(new NioNasRootFileSystem(), true, authority.toString(), store.name(), store.type(), 5000, GATE), audit);
    }

    private static NasRootAdmissionService service(NasProjectRootScanner scanner, AuditLogApplicationService audit) {
        return service(scanner, audit, org.mockito.Mockito.mock(NasProjectProvisioningPort.class));
    }

    private static NasRootAdmissionService service(NasProjectRootScanner scanner, AuditLogApplicationService audit, NasProjectProvisioningPort provisioner) {
        var named = new NamedParameterJdbcTemplate(dataSource);
        var locks = new AuthorizationMutationLockService(new JdbcAuthorizationMutationLockRepository(named));
        var roles = new SystemRoleApplicationService(new SystemRoleRepository(named),
            org.mockito.Mockito.mock(UnifiedSessionRevocationService.class), locks);
        var manager = new DataSourceTransactionManager(dataSource);
        return new NasRootAdmissionService(scanner, new NasRootAdmissionRepository(named), roles,
            audit, manager, new NasInitializationApplicationService(new NasInitializationRepository(named), roles, locks, audit, manager,
                new com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository(named), true), provisioner, true);
    }

    private static int migrate(String target) {
        return Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
            .target(target).cleanDisabled(true).load().migrate().migrationsExecuted;
    }

    @AfterAll
    static void cleanup() {
        if (created) admin.execute("DROP DATABASE `" + schema + "`");
    }
}
