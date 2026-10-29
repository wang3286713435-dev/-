package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.datasteward.asset.repository.AssetQualityRepository;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(named = "PROJECT_READY_MYSQL_URL", matches = ".+")
class AssetQualityProjectRolesMysqlIntegrationTest {
    private static final long ACTOR = 9_100_000_001L;
    private static final long PROJECT = 9_100_000_002L;
    private static JdbcTemplate admin;
    private static String schema;
    private static boolean created;
    private static AssetQualityRepository repository;
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void setup() {
        String url = System.getenv("PROJECT_READY_MYSQL_URL");
        String container = System.getenv("PROJECT_READY_MYSQL_CONTAINER_ID");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{5}/mysql(?:\\?.*)?")
            || container == null || !container.matches("[a-f0-9]{64}")) {
            throw new IllegalStateException("An owned loopback MySQL container is required");
        }
        admin = new JdbcTemplate(new DriverManagerDataSource(url,"root",""));
        assertThat(admin.queryForObject("SELECT @@hostname",String.class)).isEqualTo(container.substring(0,12));
        assertThat(admin.queryForObject("SELECT VERSION()",String.class)).matches("8\\.(0\\.39|4\\.[0-9]+).*");
        schema = "project_ready_" + UUID.randomUUID().toString().replace("-","");
        admin.execute("CREATE DATABASE `"+schema+"` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        created = true;
        var source = new DriverManagerDataSource(url.replace("/mysql","/"+schema),"root","");
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("107").load().migrate();
        jdbc = new JdbcTemplate(source);
        repository = new AssetQualityRepository(new NamedParameterJdbcTemplate(source));
        jdbc.update("INSERT INTO core_users(id,username,password_hash,display_name,status) VALUES (?,'isolated-quality-actor','not-a-login-credential','Isolated actor','ACTIVE'),(?,'isolated-quality-revoked','not-a-login-credential','Revoked actor','ACTIVE')",ACTOR,ACTOR+10);
        jdbc.update("INSERT INTO core_projects(id,code,name,industry_type,asset_source) VALUES (?,'QUALITY-A','Project A','TEST','NAS_REAL'),(?,'QUALITY-B','Project B','TEST','FEISHU')",PROJECT,PROJECT+1);
        List<Long> roles = jdbc.queryForList("SELECT id FROM core_roles WHERE deleted=0 AND code IN ('PROJECT_ADMIN','PROJECT_VIEWER')",Long.class);
        assertThat(roles).hasSize(2);
        for (Long role : roles) jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id) VALUES (?,?,?)",ACTOR,PROJECT,role);
        jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id,deleted) VALUES (?,?,?,1)",ACTOR+10,PROJECT,roles.getFirst());
        jdbc.update("""
            INSERT INTO data_file_resources(id,project_id,asset_uuid,original_name,file_kind,size_bytes,discipline,storage_uri)
            VALUES (?,?,'10000000-0000-4000-8000-000000000001','one.pdf','DRAWING',100,'ARCH','fixture://one'),
                   (?,?,'10000000-0000-4000-8000-000000000002','two.pdf','DRAWING',100,'ARCH','fixture://two')
            """,PROJECT,PROJECT,PROJECT+1,PROJECT);
        jdbc.update("""
            INSERT INTO data_asset_scan_tasks(id,root_code,root_path,project_id,status,created_by,deleted)
            VALUES (9101,'Q-A','fixture://a',?,'PENDING',?,0),
                   (9102,'Q-A','fixture://a',?,'FAILED',?,0),
                   (9103,'Q-B','fixture://b',?,'PENDING',?,0),
                   (9104,'Q-GLOBAL','fixture://global',NULL,'PENDING',?,0),
                   (9105,'Q-DELETED','fixture://deleted',?,'PENDING',?,1)
            """,PROJECT,ACTOR,PROJECT,ACTOR,PROJECT+1,ACTOR,ACTOR,PROJECT,ACTOR);
        jdbc.update("""
            INSERT INTO data_asset_scan_candidates(id,scan_task_id,matched_project_id,raw_path,file_name,file_ext,review_status,deleted,delete_token)
            VALUES (9201,9101,?,'fixture://pending','one.pdf','pdf','PENDING',0,0),
                   (9202,9101,?,'fixture://approved','two.pdf','pdf','APPROVED',0,0),
                   (9203,9103,?,'fixture://other','other.pdf','pdf','PENDING',0,0),
                   (9204,9104,NULL,'fixture://global','global.pdf','pdf','PENDING',0,0),
                   (9205,9105,?,'fixture://deleted-task','old.pdf','pdf','PENDING',0,0),
                   (9206,9101,?,'fixture://deleted-candidate','gone.pdf','pdf','PENDING',1,1)
            """,PROJECT,PROJECT,PROJECT+1,PROJECT,PROJECT);
        jdbc.update("""
            INSERT INTO data_asset_events(id,event_type,project_id,action_code,operator_id,created_at)
            VALUES (9301,'FILE',?,'create',?,'2026-01-01 00:00:00'),
                   (9302,'FILE',?,'update',?,'2026-01-02 00:00:00'),
                   (9303,'FILE',?,'create',?,'2026-01-03 00:00:00'),
                   (9304,'SCAN',NULL,'create',?,'2026-01-04 00:00:00'),
                   (9305,'SCAN',NULL,'create',?,'2026-01-05 00:00:00')
            """,PROJECT,ACTOR,PROJECT,ACTOR,PROJECT+1,ACTOR,ACTOR,ACTOR+10);
        var rowsBefore = jdbc.queryForList("SELECT * FROM data_asset_scan_candidates ORDER BY id");
        var historyBefore = jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank");
        var upgrade = Flyway.configure().dataSource(source).locations("classpath:db/migration").target("108").load().migrate();
        assertThat(upgrade.migrationsExecuted).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT * FROM data_asset_scan_candidates ORDER BY id")).isEqualTo(rowsBefore);
        assertThat(jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history WHERE CAST(version AS UNSIGNED)<=107 ORDER BY installed_rank")).isEqualTo(historyBefore);
    }

    @Test
    void multipleRolesCannotMultiplyQualityCountsOrEvents() {
        assertThat(List.of(
            repository.countPendingReviewCandidates(ACTOR,PROJECT,null),
            repository.countScanTasksByStatus(ACTOR,PROJECT,null,List.of("PENDING")),
            repository.countScanTasksByStatus(ACTOR,PROJECT,null,List.of("FAILED")),
            repository.countFilesByCondition(ACTOR,PROJECT,null,"f.checksum IS NULL"),
            (long) repository.recentEvents(ACTOR,PROJECT,null,10).size(),
            (long) repository.topRiskProjects(ACTOR,PROJECT,null,10).size()
        )).containsExactly(1L,1L,1L,2L,2L,1L);
    }

    @Test
    void globalAndSourceFiltersPreserveOwnedUnmatchedTaskSemantics() {
        assertThat(repository.countPendingReviewCandidates(ACTOR,null,null)).isEqualTo(2);
        assertThat(repository.countPendingReviewCandidates(ACTOR,null,"NAS_REAL")).isEqualTo(1);
        assertThat(repository.countPendingReviewCandidates(ACTOR,null,"NAS*")).isEqualTo(1);
        assertThat(repository.countPendingReviewCandidates(ACTOR,null,"FEISHU")).isZero();
        assertThat(repository.recentEvents(ACTOR,null,null,10)).hasSize(3);
    }

    @Test
    void crossProjectAndRemovedMembershipRemainInvisible() {
        assertThat(repository.countPendingReviewCandidates(ACTOR,PROJECT+1,null)).isZero();
        assertThat(repository.countScanTasksByStatus(ACTOR,PROJECT+1,null,List.of("PENDING"))).isZero();
        assertThat(repository.recentEvents(ACTOR,PROJECT+1,null,10)).isEmpty();
        assertThat(repository.countPendingReviewCandidates(ACTOR+10,PROJECT,null)).isZero();
        assertThat(repository.countFilesByCondition(ACTOR+10,PROJECT,null,"f.checksum IS NULL")).isZero();
    }

    @Test
    void qualityCounterHasProjectScopedCoveringIndex() {
        assertThat(jdbc.queryForList("""
            SELECT COLUMN_NAME FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='data_asset_scan_candidates'
              AND INDEX_NAME='idx_asset_candidate_quality_project' AND NON_UNIQUE=1
            ORDER BY SEQ_IN_INDEX
            """,String.class)).containsExactly("matched_project_id","deleted","review_status","scan_task_id");
    }

    @Test
    void freshMigrationChainContainsExactlyOneSuccessfulV108() {
        String fresh = schema + "_fresh";
        admin.execute("CREATE DATABASE `"+fresh+"` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        try {
            String url = System.getenv("PROJECT_READY_MYSQL_URL");
            var source = new DriverManagerDataSource(url.replace("/mysql","/"+fresh),"root","");
            var migrated = Flyway.configure().dataSource(source).locations("classpath:db/migration").target("108").load().migrate();
            assertThat(migrated.migrationsExecuted).isEqualTo(105);
            var freshJdbc = new JdbcTemplate(source);
            assertThat(freshJdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success=0",Integer.class)).isZero();
            assertThat(freshJdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='108' AND success=1",Integer.class)).isEqualTo(1);
        } finally {
            admin.execute("DROP DATABASE `"+fresh+"`");
        }
    }

    @AfterAll
    static void cleanup() {
        if (created) admin.execute("DROP DATABASE `"+schema+"`");
    }
}
