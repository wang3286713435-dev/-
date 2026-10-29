package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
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
class AssetStatisticsProjectRolesMysqlIntegrationTest {
    private static JdbcTemplate admin;
    private static String schema;
    private static boolean created;
    private static BimAssetRepository repository;
    private static final long ACTOR = 9_000_000_001L;
    private static final long PROJECT = 9_000_000_002L;
    private static final long MULTI_PROJECT_ACTOR = ACTOR + 10;
    private static final long REVOKED_ACTOR = ACTOR + 11;

    @BeforeAll
    static void setup() {
        String url = System.getenv("PROJECT_READY_MYSQL_URL");
        String container = System.getenv("PROJECT_READY_MYSQL_CONTAINER_ID");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{5}/mysql(?:\\?.*)?")
            || container == null || !container.matches("[a-f0-9]{64}")) {
            throw new IllegalStateException("An owned loopback MySQL container is required");
        }
        admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
        assertThat(admin.queryForObject("SELECT @@hostname", String.class)).isEqualTo(container.substring(0, 12));
        assertThat(admin.queryForObject("SELECT VERSION()", String.class)).matches("8\\.(0\\.39|4\\.[0-9]+).*");
        schema = "project_ready_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        created = true;
        var source = new DriverManagerDataSource(url.replace("/mysql", "/" + schema), "root", "");
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("107").load().migrate();
        var jdbc = new JdbcTemplate(source);
        repository = new BimAssetRepository(new NamedParameterJdbcTemplate(source));
        jdbc.update("""
            INSERT INTO core_users(id,username,password_hash,display_name,status)
            VALUES (?,'isolated-statistics-actor','not-a-login-credential','Isolated actor','ACTIVE'),
                   (?,'isolated-statistics-multi','not-a-login-credential','Multi project actor','ACTIVE'),
                   (?,'isolated-statistics-revoked','not-a-login-credential','Revoked actor','ACTIVE')
            """, ACTOR, MULTI_PROJECT_ACTOR, REVOKED_ACTOR);
        jdbc.update("""
            INSERT INTO core_projects(id,code,name,industry_type,asset_source,deleted)
            VALUES (?,'STATS-A','Project A','TEST','NAS_REAL',0),
                   (?,'STATS-B','Project B','TEST','FEISHU',0),
                   (?,'STATS-C','Deleted project','TEST','NAS_REAL',1)
            """, PROJECT, PROJECT + 1, PROJECT + 2);
        List<Long> roles = jdbc.queryForList("SELECT id FROM core_roles WHERE deleted=0 AND code IN ('PROJECT_ADMIN','PROJECT_VIEWER')", Long.class);
        assertThat(roles).hasSize(2);
        for (Long role : roles) {
            jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id) VALUES (?,?,?),(?,?,?)",
                ACTOR, PROJECT, role, MULTI_PROJECT_ACTOR, PROJECT, role);
        }
        jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id,deleted) VALUES (?,?,?,0),(?,?,?,0),(?,?,?,1)",
            MULTI_PROJECT_ACTOR, PROJECT + 1, roles.getFirst(),
            MULTI_PROJECT_ACTOR, PROJECT + 2, roles.getFirst(),
            REVOKED_ACTOR, PROJECT, roles.getFirst());
        jdbc.update("""
            INSERT INTO data_file_resources(id,project_id,asset_uuid,original_name,file_kind,size_bytes,discipline,storage_uri,deleted,delete_token)
            VALUES (?,?,'00000000-0000-4000-8000-000000000001','one.ifc','MODEL',100,'ARCH','fixture://one',0,0),
                   (?,?,'00000000-0000-4000-8000-000000000002','two.pdf','DRAWING',100,'ARCH','fixture://two',0,0),
                   (?,?,'00000000-0000-4000-8000-000000000003','deleted.pdf','DRAWING',500,'ARCH','fixture://deleted',1,1),
                   (?,?,'00000000-0000-4000-8000-000000000004','other.pdf','DRAWING',999,'ARCH','fixture://other',0,0),
                   (?,?,'00000000-0000-4000-8000-000000000005','deleted-project.pdf','DRAWING',777,'ARCH','fixture://deleted-project',0,0)
            """, PROJECT, PROJECT, PROJECT + 1, PROJECT, PROJECT + 2, PROJECT,
            PROJECT + 3, PROJECT + 1, PROJECT + 4, PROJECT + 2);
    }

    @Test
    void eachAssetContributesOnceToEveryStatisticDespiteMultipleProjectRoles() {
        assertStatistics(ACTOR, PROJECT, null, 2, 1, 1, 200);
    }

    @Test
    void globalStatisticsExcludeOtherProjectsAndDeletedFiles() {
        assertStatistics(ACTOR, null, null, 2, 1, 1, 200);
        assertThat(repository.countAssetProjects(ACTOR)).isEqualTo(1);
    }

    @Test
    void globalStatisticsPreserveSourceFiltersAndExcludeDeletedProjects() {
        assertStatistics(MULTI_PROJECT_ACTOR, null, null, 3, 1, 2, 1199);
        assertStatistics(MULTI_PROJECT_ACTOR, null, "NAS_REAL", 2, 1, 1, 200);
        assertStatistics(MULTI_PROJECT_ACTOR, null, "NAS*", 2, 1, 1, 200);
        assertStatistics(MULTI_PROJECT_ACTOR, null, "FEISHU", 1, 0, 1, 999);
        assertThat(repository.countAssetProjects(MULTI_PROJECT_ACTOR)).isEqualTo(2);
    }

    @Test
    void explicitProjectCannotBypassMembership() {
        assertStatistics(ACTOR, PROJECT + 1, null, 0, 0, 0, 0);
    }

    @Test
    void removedMembershipCannotContributeToAnyStatistic() {
        assertStatistics(REVOKED_ACTOR, null, null, 0, 0, 0, 0);
        assertStatistics(REVOKED_ACTOR, PROJECT, null, 0, 0, 0, 0);
    }

    private static void assertStatistics(long actor, Long project, String source,
                                         long all, long models, long drawings, long bytes) {
        var kinds = repository.capacityByFileKind(actor, project, source);
        var disciplines = repository.capacityByDiscipline(actor, project, source);
        var projects = repository.topProjectCapacity(actor, project, source);
        assertThat(List.of(
            (long) repository.countAllFiles(actor, project, source),
            (long) repository.countModelFiles(actor, project, source),
            (long) repository.countDrawingFiles(actor, project, source),
            repository.totalAllFileSize(actor, project, source),
            kinds.stream().mapToLong(item -> item.fileCount()).sum(),
            kinds.stream().mapToLong(item -> item.totalSizeBytes()).sum(),
            disciplines.stream().mapToLong(item -> item.fileCount()).sum(),
            disciplines.stream().mapToLong(item -> item.totalSizeBytes()).sum(),
            projects.stream().mapToLong(item -> item.fileCount()).sum(),
            projects.stream().mapToLong(item -> item.totalSizeBytes()).sum()
        )).containsExactly(all, models, drawings, bytes, all, bytes, all, bytes, all, bytes);
    }

    @AfterAll
    static void cleanup() {
        if (created) admin.execute("DROP DATABASE `" + schema + "`");
    }
}
