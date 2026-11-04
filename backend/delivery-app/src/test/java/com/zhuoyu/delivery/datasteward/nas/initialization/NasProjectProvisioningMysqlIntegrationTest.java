package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.audit.repository.AuditLogRepository;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import com.zhuoyu.delivery.core.project.application.ProjectContextApplicationService;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.DynamicNasSourceBindingService;
import com.zhuoyu.delivery.datasteward.asset.application.EventApplicationService;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetDisciplineRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetEventRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetImportJobRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetImportRowRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanCandidateRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanTaskRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.FileAccessTicketRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.NonstandardDirectoryRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.NasSourceStateRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.StorageRootRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionDefinition;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

@EnabledIfEnvironmentVariable(named = "NAS_P2B_MYSQL_URL", matches = ".+")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class NasProjectProvisioningMysqlIntegrationTest {
    private static JdbcTemplate admin;
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource dataSource;
    private static String schema;
    private static boolean created;

    @BeforeAll
    static void setup() {
        String url = System.getenv("NAS_P2B_MYSQL_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/mysql(?:\\?.*)?")
            || url.startsWith("jdbc:mysql://127.0.0.1:3306/")) throw new IllegalStateException("Disposable loopback MySQL required");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
        assertThat(admin.queryForObject("SELECT VERSION()", String.class)).matches("8\\.(0\\.39|4\\.[0-9]+).*" );
        schema = "nas_p2_owner_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        created = true;
        dataSource = new DriverManagerDataSource(url.replace("/mysql", "/" + schema), "root", "");
        jdbc = new JdbcTemplate(dataSource);
        migrate("111");
        jdbc.update("INSERT INTO core_projects(code,name,industry_type,project_manager_name) VALUES (?,'Legacy project','TEST','Legacy manager text')", "NAS-OWNER-" + UUID.randomUUID());
    }

    @Test
    void freezesAttributesInTheRealSharedProvisioningTransaction() {
        migrate("117");
        var harness=harness();
        var adapter=sharedAdapter(harness.assets());
        var metadata=new com.zhuoyu.delivery.datasteward.nas.metadata.ProjectMetadataIntentRepository(
            new NamedParameterJdbcTemplate(dataSource),new ObjectMapper());
        var attributes=new com.zhuoyu.delivery.shared.contract.nas.NasProjectAttributes("Property display name",
            new java.math.BigDecimal("25.00"),new java.math.BigDecimal("100000.00"),"CNY","Client",null,null);
        long owner=employee("Metadata owner");
        var prepared=transaction().execute(ignored->{
            var value=adapter.create(1L,"Metadata source folder","/isolated/nas/Metadata source folder",owner);
            metadata.freeze(1L,value.projectId(),"a".repeat(64),"b".repeat(64),
                com.zhuoyu.delivery.shared.contract.nas.NasProjectCreationKind.EXISTING_FOLDER,
                metadata.normalize("Metadata source folder",attributes));
            return value;
        });
        assertThat(jdbc.queryForObject("SELECT status FROM collab_project_spaces WHERE project_id=?",String.class,prepared.projectId())).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT name FROM core_projects WHERE id=?",String.class,prepared.projectId())).isEqualTo("Property display name");
        assertThat(jdbc.queryForObject("SELECT project_sequence_no FROM core_projects WHERE id=?",Integer.class,prepared.projectId())).isPositive();
        assertThat(jdbc.queryForObject("SELECT profile_source FROM core_project_business_profiles WHERE project_id=?",String.class,prepared.projectId())).isEqualTo("NAS_PENDING");
        assertThat(jdbc.queryForObject("SELECT state FROM data_nas_project_metadata_intents WHERE project_id=?",String.class,prepared.projectId())).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT project_progress_percent FROM core_project_business_profiles WHERE project_id=?",java.math.BigDecimal.class,prepared.projectId())).isEqualByComparingTo("25");
        verifyNoInteractions(harness.storage());
    }

    @Test
    @Order(1)
    void addsAnOptionalRealEmployeeReferenceWithoutRewritingLegacyProjectMetadata() {
        String columns = "id,code,name,industry_type,project_manager_name,status,created_at,updated_at,deleted";
        var projects = jdbc.queryForList("SELECT " + columns + " FROM core_projects ORDER BY id");
        var users = jdbc.queryForList("SELECT * FROM core_users ORDER BY id");
        var history = jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank");
        assertThat(migrate("112")).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT " + columns + " FROM core_projects ORDER BY id")).isEqualTo(projects);
        assertThat(jdbc.queryForList("SELECT * FROM core_users ORDER BY id")).isEqualTo(users);
        assertThat(jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history WHERE CAST(version AS UNSIGNED)<=111 ORDER BY installed_rank")).isEqualTo(history);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_projects WHERE project_manager_user_id IS NOT NULL", Integer.class)).isZero();
        assertThatThrownBy(() -> jdbc.update("UPDATE core_projects SET project_manager_user_id=? WHERE code LIKE 'NAS-OWNER-%'", Long.MAX_VALUE))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(migrate("112")).isZero();
    }

    @Test
    @Order(2)
    void preparesOneSharedNasProjectWithARealOwnerAndNoObjectStoreWrite() {
        long owner = employee("Selected owner");
        long outsider = employee("Other employee");
        var harness = harness();
        // Fresh migrations retain seed projects; their active slots must not be reused.
        var occupied = new java.util.HashSet<>(jdbc.queryForList("SELECT active_project_sequence_no FROM core_projects WHERE active_project_sequence_no IS NOT NULL", Integer.class));
        int expectedSequence = 1;
        while (occupied.contains(expectedSequence)) expectedSequence++;
        var prepared = transaction().execute(ignored -> harness.assets().createPreparedNasProject(
            1L, "118-新项目", "/isolated/nas/118-新项目", owner));
        long project = prepared.projectId();
        var record = jdbc.queryForMap("SELECT name,code,project_manager_user_id,project_manager_name,project_sequence_no FROM core_projects WHERE id=?", project);
        assertThat(record.get("name")).isEqualTo("118-新项目");
        assertThat(record.get("code").toString()).startsWith("NAS-").isNotEqualTo("118");
        assertThat(((Number) record.get("project_manager_user_id")).longValue()).isEqualTo(owner);
        assertThat(record.get("project_manager_name")).isEqualTo("Selected owner");
        assertThat(((Number) record.get("project_sequence_no")).intValue()).isEqualTo(expectedSequence);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_user_project_roles assignment JOIN core_roles role ON role.id=assignment.role_id WHERE assignment.user_id=? AND assignment.project_id=? AND assignment.deleted=0 AND assignment.grant_source='MANUAL' AND role.code='PROJECT_ADMIN'", Integer.class, owner, project)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_user_project_roles WHERE user_id=? AND project_id=? AND deleted=0", Integer.class, outsider, project)).isZero();
        var workspace = new LogicalDirectoryRepository(new NamedParameterJdbcTemplate(dataSource)).findWorkspace(project).orElseThrow();
        assertThat(workspace.storageMode()).isEqualTo("LEGACY_HYBRID");
        assertThat(jdbc.queryForObject("SELECT directory_mode FROM data_nas_directory_records WHERE id=?", String.class, workspace.rootDirectoryId())).isEqualTo("LEGACY_NAS");
        assertThat(jdbc.queryForObject("SELECT nas_path FROM data_asset_project_path_mappings WHERE id=? AND project_id=?", String.class, prepared.mappingId(), project)).isEqualTo("/isolated/nas/118-新项目");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_resources WHERE project_id=?", Integer.class, project)).isZero();
        verifyNoInteractions(harness.storage());
    }

    @Test
    @Order(3)
    void anUnassignedNasProjectIsVisibleOnlyToTheFrozenSuperAdministrators() {
        long outsider = employee("Unassigned employee");
        var harness = harness();
        var prepared = transaction().execute(ignored -> harness.assets().createPreparedNasProject(
            1L, "待配置项目", "/isolated/nas/待配置项目", null));
        var named = new NamedParameterJdbcTemplate(dataSource);
        var admins = new SystemRoleRepository(named).findActiveRoleUserIds(SystemRoleRepository.SUPER_ADMIN);
        assertThat(jdbc.queryForList("SELECT DISTINCT user_id FROM core_user_project_roles WHERE project_id=? AND deleted=0", Long.class, prepared.projectId()))
            .containsExactlyInAnyOrderElementsOf(admins);
        assertThat(jdbc.queryForObject("SELECT project_manager_user_id FROM core_projects WHERE id=?", Long.class, prepared.projectId())).isNull();
        assertThat(new BimAssetRepository(named).listProjects(outsider, null)).noneMatch(project -> project.projectId().equals(prepared.projectId()));
        verifyNoInteractions(harness.storage());
    }

    @Test
    @Order(4)
    void eventFailureRollsBackProjectOwnerGrantsRootsAndSequenceAllocation() {
        long owner = employee("Rollback owner");
        var before = counts();
        var allocator = jdbc.queryForList("SELECT * FROM core_project_sequence_allocator");
        jdbc.execute("CREATE TRIGGER nas_owner_event_failure BEFORE INSERT ON data_asset_events FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated owner event failure'");
        var harness = harness();
        try {
            assertThatThrownBy(() -> transaction().execute(ignored -> harness.assets().createPreparedNasProject(
                1L, "回滚项目", "/isolated/nas/回滚项目", owner))).hasMessageContaining("isolated owner event failure");
        } finally { jdbc.execute("DROP TRIGGER nas_owner_event_failure"); }
        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT * FROM core_project_sequence_allocator")).isEqualTo(allocator);
        verifyNoInteractions(harness.storage());
    }

    @Test
    @Order(5)
    void realSharedSpacePreparesTheSelectedOwnerDiscussionAndOnlyRepairsMissingDefaultRoles() {
        long owner = employee("Collab owner");
        long outsider = employee("Not a project member");
        var harness = harness();
        var adapter = sharedAdapter(harness.assets());
        var prepared = transaction().execute(ignored -> adapter.create(1L, "真实协同项目", "/isolated/nas/真实协同项目", owner));
        long project = prepared.projectId();
        assertThat(jdbc.queryForObject("SELECT status FROM collab_project_spaces WHERE project_id=?", String.class, project)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM collab_project_members member JOIN collab_member_roles assignment ON assignment.project_id=member.project_id AND assignment.member_id=member.id JOIN collab_roles role ON role.project_id=assignment.project_id AND role.id=assignment.role_id WHERE member.project_id=? AND member.user_id=? AND member.status='ACTIVE' AND role.code='PROJECT_OWNER'", Integer.class, project, owner)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM collab_project_members WHERE project_id=? AND user_id=?", Integer.class, project, outsider)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM collab_conversations WHERE project_id=?", Integer.class, project)).isEqualTo(1);
        long observer = jdbc.queryForObject("SELECT id FROM collab_roles WHERE project_id=? AND code='OBSERVER'", Long.class, project);
        jdbc.update("DELETE FROM collab_role_permissions WHERE project_id=? AND role_id=?", project, observer);
        jdbc.update("DELETE FROM collab_roles WHERE project_id=? AND id=?", project, observer);
        jdbc.update("UPDATE collab_roles SET status='DISABLED' WHERE project_id=? AND code='REVIEWER'", project);
        jdbc.update("DELETE permission FROM collab_role_permissions permission JOIN collab_roles role ON role.id=permission.role_id AND role.project_id=permission.project_id WHERE role.project_id=? AND role.code='PROJECT_OWNER' AND permission.module_code='FILE' AND permission.action_code='DOWNLOAD'", project);
        transaction().executeWithoutResult(ignored -> adapter.ensureInfrastructure(1L, project));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM collab_roles WHERE project_id=? AND code='OBSERVER' AND status='ACTIVE'", Integer.class, project)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM collab_roles WHERE project_id=? AND code='REVIEWER'", String.class, project)).isEqualTo("DISABLED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM collab_role_permissions permission JOIN collab_roles role ON role.id=permission.role_id AND role.project_id=permission.project_id WHERE role.project_id=? AND role.code='PROJECT_OWNER' AND permission.module_code='FILE' AND permission.action_code='DOWNLOAD'", Integer.class, project)).isZero();
        var after = counts();
        transaction().executeWithoutResult(ignored -> adapter.ensureInfrastructure(1L, project));
        assertThat(counts()).isEqualTo(after);
        verifyNoInteractions(harness.storage());
    }

    @Test
    @Order(6)
    void realDiscussionFailureRollsBackBothDataHubAndCollabPreparation() {
        long owner = employee("Discussion rollback owner");
        var harness = harness();
        var adapter = sharedAdapter(harness.assets());
        var before = counts();
        jdbc.execute("CREATE TRIGGER nas_discussion_failure BEFORE INSERT ON collab_conversations FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated discussion failure'");
        try {
            assertThatThrownBy(() -> transaction().execute(ignored -> adapter.create(1L, "协同回滚项目", "/isolated/nas/协同回滚项目", owner)))
                .hasMessageContaining("isolated discussion failure");
        } finally { jdbc.execute("DROP TRIGGER nas_discussion_failure"); }
        assertThat(counts()).isEqualTo(before);
        verifyNoInteractions(harness.storage());
    }

    @Test
    @Order(7)
    void theCreatingSuperAdministratorCanAlsoBeSelectedAsTheRealProjectOwner() {
        var harness = harness();
        var prepared = transaction().execute(ignored -> sharedAdapter(harness.assets()).create(
            1L, "管理员负责的项目", "/isolated/nas/管理员负责的项目", 1L));
        assertThat(jdbc.queryForObject("SELECT project_manager_user_id FROM core_projects WHERE id=?", Long.class, prepared.projectId())).isEqualTo(1L);
        // Ownership and system-wide administration keep independent revocation provenance.
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT assignment.role_id) FROM core_user_project_roles assignment JOIN core_roles role ON role.id=assignment.role_id WHERE assignment.project_id=? AND assignment.user_id=1 AND assignment.deleted=0 AND role.code='PROJECT_ADMIN'", Integer.class, prepared.projectId())).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT grant_source FROM core_user_project_roles assignment JOIN core_roles role ON role.id=assignment.role_id WHERE assignment.project_id=? AND assignment.user_id=1 AND assignment.deleted=0 AND role.code='PROJECT_ADMIN'", String.class, prepared.projectId()))
            .containsExactlyInAnyOrder("MANUAL", "SYSTEM_SUPER_ADMIN");
        verifyNoInteractions(harness.storage());
    }

    @Test
    @Order(8)
    void disabledExternalAndMissingOwnersCannotCreateAnyProjectOrGrant() {
        long disabled = employee("Disabled owner");
        jdbc.update("UPDATE core_users SET status='DISABLED' WHERE id=?", disabled);
        long external = employee("External owner");
        jdbc.update("UPDATE core_users SET account_type='COLLAB_EXTERNAL' WHERE id=?", external);
        var harness = harness();
        var before = counts();
        for (long owner : java.util.List.of(disabled, external, Long.MAX_VALUE)) {
            assertThatThrownBy(() -> transaction().execute(ignored -> harness.assets().createPreparedNasProject(
                1L, "无效负责人项目", "/isolated/nas/无效负责人项目", owner)))
                .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
            assertThat(counts()).isEqualTo(before);
        }
        verifyNoInteractions(harness.storage());
    }

    private static com.zhuoyu.delivery.integration.nas.SharedNasProjectProvisioningAdapter sharedAdapter(AssetApplicationService assets) {
        var named = new NamedParameterJdbcTemplate(dataSource);
        var spaces = new com.zhuoyu.delivery.collaboration.project.repository.JdbcProjectSpaceRepository(named);
        var source = new com.zhuoyu.delivery.collaboration.project.gateway.JdbcCoreProjectMembershipSource(named);
        var roles = new com.zhuoyu.delivery.collaboration.membership.repository.JdbcProjectRoleRepository(named);
        var members = new com.zhuoyu.delivery.collaboration.membership.repository.JdbcProjectMembershipRepository(named);
        var reconciliation = new com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService(
            spaces, source, members, roles, new com.zhuoyu.delivery.collaboration.project.application.CoreProjectRoleMapper(),
            new com.zhuoyu.delivery.collaboration.audit.ProjectAuditService(new com.zhuoyu.delivery.collaboration.audit.JdbcProjectAuditRepository(named)),
            mock(com.zhuoyu.delivery.collaboration.session.application.ProjectSessionInvalidationService.class));
        var discussion = new com.zhuoyu.delivery.collaboration.messaging.ProjectDiscussionInitializer(
            new com.zhuoyu.delivery.collaboration.messaging.JdbcMessagingRepository(named,
                new com.zhuoyu.delivery.collaboration.messaging.MessagingPublicIdGenerator()));
        return new com.zhuoyu.delivery.integration.nas.SharedNasProjectProvisioningAdapter(assets,
            new com.zhuoyu.delivery.collaboration.project.application.ProjectSpaceInitializationService(spaces, source, roles, reconciliation, members, discussion));
    }

    private static java.util.Map<String, Long> counts() {
        var counts = new java.util.LinkedHashMap<String, Long>();
        for (String table : java.util.List.of("core_projects", "core_user_project_roles", "core_project_sequence_assignments",
            "masterdata_section_nodes", "data_nas_directory_records", "data_project_storage_workspaces",
            "data_asset_project_path_mappings", "data_asset_events", "core_audit_logs", "collab_project_spaces",
            "collab_roles", "collab_role_permissions", "collab_project_members", "collab_member_roles", "collab_conversations", "collab_audit_logs")) {
            counts.put(table, jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class));
        }
        return counts;
    }

    private static long employee(String name) {
        String username = "nas.owner." + UUID.randomUUID();
        jdbc.update("INSERT INTO core_users(username,password_hash,display_name,status,account_type) VALUES (?,'disabled-isolated-fixture',?,'ACTIVE','COMPANY')", username, name);
        return jdbc.queryForObject("SELECT id FROM core_users WHERE username=?", Long.class, username);
    }

    private static TransactionTemplate transaction() {
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(15);
        return transaction;
    }

    private static Harness harness() {
        var named = new NamedParameterJdbcTemplate(dataSource);
        var audit = new AuditLogApplicationService(new AuditLogRepository(named), new ObjectMapper());
        var locks = new AuthorizationMutationLockService(new JdbcAuthorizationMutationLockRepository(named));
        var roles = new SystemRoleApplicationService(new SystemRoleRepository(named), mock(UnifiedSessionRevocationService.class), locks);
        var projects = new BimAssetRepository(named);
        var storage = mock(StorageService.class);
        var assets = new AssetApplicationService(projects, new AssetPathMappingRepository(named),
            mock(AssetScanTaskRepository.class), mock(AssetScanCandidateRepository.class), mock(AssetDisciplineRepository.class),
            mock(AssetImportJobRepository.class), mock(AssetImportRowRepository.class), mock(NonstandardDirectoryRepository.class),
            mock(NasSourceStateRepository.class), mock(StorageRootRepository.class), mock(FileAccessTicketRepository.class),
            mock(PermissionRepository.class), mock(ProjectAuthorizationApplicationService.class), jdbc, audit,
            mock(SecurityPrincipalAccessor.class), mock(ProjectContextApplicationService.class),
            new EventApplicationService(new AssetEventRepository(named), projects), storage, new LogicalDirectoryRepository(named),
            mock(DynamicNasSourceBindingService.class), new org.springframework.mock.env.MockEnvironment().withProperty("delivery.nas.initialization.enabled", "true"),
            mock(org.springframework.context.ApplicationEventPublisher.class), roles);
        return new Harness(assets, storage);
    }

    private record Harness(AssetApplicationService assets, StorageService storage) {}

    private static int migrate(String target) {
        return Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
            .target(target).cleanDisabled(true).load().migrate().migrationsExecuted;
    }

    @AfterAll
    static void cleanup() {
        if (created) admin.execute("DROP DATABASE `" + schema + "`");
    }
}
