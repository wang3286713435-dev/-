package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.revision.ObjectifiedFileRevisionProjector;
import com.zhuoyu.delivery.datasteward.storage.StorageMigrationApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "NAS_GENERATION_MYSQL_URL", matches = ".+")
class StorageAutopilotGenerationMysqlIntegrationTest {
    private static final String CHECKSUM = "a".repeat(64);
    private static JdbcTemplate admin;
    private static JdbcTemplate jdbc;
    private static NamedParameterJdbcTemplate named;
    private static TransactionTemplate transaction;
    private static StorageMigrationApplicationService service;
    private static String schema;
    private static String mysqlVersion;
    private static long nextId = 7_000_000;
    private static final List<String> passed = new ArrayList<>();
    private static final List<Long> queryTimes = new ArrayList<>();
    private static boolean oldSqlRejectedNewGeneration;

    @BeforeAll
    static void setup() {
        String url = System.getenv("NAS_GENERATION_MYSQL_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/mysql(?:\\?.*)?")
            || url.startsWith("jdbc:mysql://127.0.0.1:3306/")) throw new IllegalArgumentException("Disposable loopback MySQL required");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
        mysqlVersion = admin.queryForObject("SELECT VERSION()", String.class);
        if (!mysqlVersion.matches("8\\.(0\\.39|4\\.[0-9]+).*")) throw new IllegalArgumentException("Unsupported isolated MySQL");
        schema = "nas_generation_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        var dataSource = new DriverManagerDataSource(url.replace("/mysql", "/" + schema), "root", "");
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").cleanDisabled(true).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        jdbc.setQueryTimeout(5);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        named = new NamedParameterJdbcTemplate(jdbc);
        service = new StorageMigrationApplicationService(named,
            mock(AssetApplicationService.class), mock(StorageService.class), mock(AuditLogApplicationService.class),
            mock(PlatformTransactionManager.class), mock(SystemRoleApplicationService.class), mock(ObjectifiedFileRevisionProjector.class));
        assertThat(jdbc.queryForObject("SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history", Integer.class)).isEqualTo(109);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success=0", Integer.class)).isZero();
    }

    @Test
    void unchangedOldSqlReproducesTheFalseBlockAgainstTheSameFixture() throws Exception {
        String oldSql;
        try (var input = new ClassPathResource("nas-candidates/v106-stats.sql").getInputStream()) {
            oldSql = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String baseline = oldSql;
        transaction.executeWithoutResult(status -> {
            Case c = seed();
            assertThat(named.queryForList(baseline,new MapSqlParameterSource("userId",1L)
                .addValue("maxFileSizeBytes",16L*1024*1024*1024))).isEmpty();
            Map<?,?> stats = ReflectionTestUtils.invokeMethod(service,"autopilotCandidateStats",1L);
            assertThat(stats.containsKey(c.id())).isTrue();
            oldSqlRejectedNewGeneration = true;
            status.setRollbackOnly();
        });
    }

    @Test
    void thousandFreshFilesAndOneRecoveredGenerationStayWithinQueryBudget() {
        transaction.executeWithoutResult(status -> {
            Case c = seed();
            var rows = new ArrayList<Object[]>();
            for(long id=8_000_000;id<8_001_000;id++) rows.add(new Object[]{id,c.id(),"fixture://workload/"+id});
            jdbc.batchUpdate("""
                INSERT INTO data_file_resources(id,project_id,asset_uuid,original_name,file_kind,size_bytes,storage_uri)
                VALUES (?,?,UUID(),'workload.dwg','DRAWING',96,?)
                """,rows);
            jdbc.update("""
                INSERT INTO data_file_source_bindings(id,file_id,asset_uuid,project_id,mapping_id,source_locator,
                  source_path_digest,size_bytes,source_mtime_millis,content_state,stable_observation_count)
                SELECT id,id,asset_uuid,project_id,?,CONCAT('/fixture/workload/',id),SHA2(CONCAT('batch-',id),256),
                  96,2000,'NEW_CONTENT_READY',2 FROM data_file_resources WHERE project_id=? AND id>=8000000
                """,c.id(),c.id());
            jdbc.update("""
                INSERT INTO data_objectification_scan_observations(file_id,project_id,scan_task_id,observed_size_bytes,
                  readable,stable,complete_mapping_scan,source_state_gate_applied)
                SELECT id,project_id,?,96,1,1,1,1 FROM data_file_resources WHERE project_id=? AND id>=8000000
                """,c.id(),c.id());
            for(int i=0;i<3;i++) {
                long start=System.nanoTime();
                Map<?,?> stats=ReflectionTestUtils.invokeMethod(service,"autopilotCandidateStats",1L);
                assertThat(ReflectionTestUtils.<Long>invokeMethod(stats.get(c.id()),"count")).isEqualTo(1001L);
                List<?> selected=ReflectionTestUtils.invokeMethod(service,"autopilotCandidateRows",1L,c.id(),10);
                assertThat(selected).hasSize(10);
                long ms=(System.nanoTime()-start)/1_000_000;
                queryTimes.add(ms);
                assertThat(ms).isLessThan(5000L);
            }
            status.setRollbackOnly();
        });
    }

    @TestFactory
    Stream<DynamicTest> historicalFailuresAreScopedToVerifiedPublishedContent() {
        return List.of(
            scenario("legacy missing-path failure is superseded by verified exact current publication", c -> {}, true),
            scenario("known matching historical source is superseded", c -> jdbc.update(
                "UPDATE data_object_migration_tasks SET source_path_digest=?,source_uri_digest=? WHERE id=?", c.path(), c.path(), c.failed()), true),
            scenario("several old failures remain audit history but do not duplicate selection", c -> jdbc.update(
                "INSERT INTO data_object_migration_tasks(project_id,file_id,migration_status,completed_at) VALUES (?,?,'FAILED','2026-01-01 00:00:09')", c.id(), c.id()), true),
            scenario("current failure after proven success stays blocked", c -> jdbc.update(
                "UPDATE data_object_migration_tasks SET completed_at='2026-01-02' WHERE id=?", c.failed()), false),
            scenario("pending work remains file-wide blocker", c -> migration(c, "PENDING"), false),
            scenario("running work remains file-wide blocker", c -> migration(c, "RUNNING"), false),
            scenario("missing successful migration cannot resolve failure", c -> jdbc.update(
                "UPDATE data_object_migration_tasks SET migration_status='SKIPPED' WHERE id=?", c.success()), false),
            scenario("successful row without target object does not resolve failure", c -> jdbc.update(
                "UPDATE data_object_migration_tasks SET target_object_id=NULL WHERE id=?", c.success()), false),
            scenario("object checksum drift remains blocked", c -> jdbc.update(
                "UPDATE data_storage_objects SET checksum=? WHERE id=?", "b".repeat(64), c.id()), false),
            scenario("success from another project is not a proof", c -> jdbc.update(
                "UPDATE data_object_migration_tasks SET project_id=? WHERE id=?", c.id()+1, c.success()), false),
            scenario("missing current revision remains blocked", c -> jdbc.update(
                "UPDATE data_file_resources SET current_revision_id=NULL WHERE id=?", c.id()), false),
            scenario("retired current binding remains blocked", c -> jdbc.update(
                "UPDATE data_file_revision_objects SET current_read=0,retired_at=CURRENT_TIMESTAMP WHERE file_id=?", c.id()), false),
            scenario("new source path cannot inherit an old proof", c -> jdbc.update(
                "UPDATE data_file_source_bindings SET source_path_digest=? WHERE id=?", "b".repeat(64), c.id()), false),
            scenario("objectified checksum drift remains blocked", c -> jdbc.update(
                "UPDATE data_file_source_bindings SET objectified_checksum=? WHERE id=?", "b".repeat(64), c.id()), false),
            scenario("state label without a new content snapshot is insufficient", c -> {
                jdbc.update("UPDATE data_file_source_bindings SET size_bytes=64,source_mtime_millis=1000 WHERE id=?", c.id());
                jdbc.update("UPDATE data_objectification_scan_observations SET observed_size_bytes=64 WHERE file_id=?", c.id());
            }, false),
            scenario("known changed checksum can identify a new equal-metadata generation", c -> {
                jdbc.update("UPDATE data_file_source_bindings SET size_bytes=64,source_mtime_millis=1000,checksum=? WHERE id=?", "b".repeat(64), c.id());
                jdbc.update("UPDATE data_objectification_scan_observations SET observed_size_bytes=64 WHERE file_id=?", c.id());
            }, true),
            scenario("missing source remains blocked", c -> jdbc.update(
                "UPDATE data_file_source_bindings SET source_state='SOURCE_MISSING_CONFIRMED' WHERE id=?", c.id()), false),
            scenario("incomplete mapping scan remains blocked", c -> jdbc.update(
                "UPDATE data_objectification_scan_observations SET complete_mapping_scan=0 WHERE file_id=?", c.id()), false),
            scenario("withdrawn project membership remains blocked", c -> jdbc.update(
                "UPDATE core_user_project_roles SET deleted=1 WHERE project_id=?", c.id()), false),
            scenario("logical quarantine remains blocked", c -> jdbc.update(
                "UPDATE data_file_resources SET logical_quarantine_record_id=1 WHERE id=?", c.id()), false),
            scenario("failure pool is not bypassed", c -> queueItem(c, "FAILED"), false),
            scenario("active queue is not bypassed", c -> queueItem(c, "PENDING"), false),
            scenario("duplicate active object identity remains blocked", c -> jdbc.update(
                "INSERT INTO data_file_object_versions(file_id,storage_object_id,active,checksum,size_bytes,last_verified_at) VALUES (?,?,1,?,64,CURRENT_TIMESTAMP)", c.id(), c.id(), CHECKSUM), false),
            scenario("success without verification remains blocked", c -> jdbc.update(
                "UPDATE data_object_migration_tasks SET last_verified_at=NULL WHERE id=?", c.success()), false),
            scenario("different source provider is not a proof", c -> jdbc.update(
                "UPDATE data_object_migration_tasks SET source_provider='OTHER' WHERE id=?", c.success()), false),
            scenario("different historical source is not guessed", c -> jdbc.update(
                "UPDATE data_object_migration_tasks SET source_path_digest=? WHERE id=?", "b".repeat(64), c.failed()), false),
            scenario("unknown failure completion remains blocked", c -> jdbc.update(
                "UPDATE data_object_migration_tasks SET completed_at=NULL WHERE id=?", c.failed()), false),
            scenario("duplicate employee roles do not duplicate executable file", c -> jdbc.update(
                "INSERT INTO core_user_project_roles(user_id,project_id,role_id) VALUES (1,?,2)", c.id()), true),
            scenario("disabled project remains blocked", c -> jdbc.update(
                "UPDATE core_projects SET status='ARCHIVED' WHERE id=?", c.id()), false),
            scenario("unstable source remains blocked", c -> jdbc.update(
                "UPDATE data_file_source_bindings SET stable_observation_count=1 WHERE id=?", c.id()), false),
            scenario("object version without verification remains blocked", c -> jdbc.update(
                "UPDATE data_file_object_versions SET last_verified_at=NULL WHERE id=?", c.id()), false)
        ).stream().map(s -> DynamicTest.dynamicTest(s.name(), () -> transaction.executeWithoutResult(status -> {
            Case c = seed();
            s.mutation().accept(c);
            var before = jdbc.queryForList("SELECT * FROM data_object_migration_tasks WHERE file_id=? ORDER BY id", c.id());
            Map<?, ?> counts = ReflectionTestUtils.invokeMethod(service, "autopilotCandidateStats", 1L);
            List<?> files = ReflectionTestUtils.invokeMethod(service, "autopilotCandidateRows", 1L, c.id(), 10);
            assertThat(counts.containsKey(c.id())).as(s.name()+" stats").isEqualTo(s.eligible());
            assertThat(files).as(s.name()+" executable").hasSize(s.eligible() ? 1 : 0);
            if (s.eligible()) {
                assertThat(ReflectionTestUtils.<Long>invokeMethod(files.getFirst(), "fileId")).isEqualTo(c.id());
                assertThat(ReflectionTestUtils.<Long>invokeMethod(counts.get(c.id()), "count")).isEqualTo(1L);
            }
            assertThat(jdbc.queryForList("SELECT * FROM data_object_migration_tasks WHERE file_id=? ORDER BY id", c.id())).isEqualTo(before);
            passed.add(s.name());
            status.setRollbackOnly();
        })));
    }

    private static Scenario scenario(String name, Consumer<Case> mutation, boolean eligible) { return new Scenario(name, mutation, eligible); }

    private static Case seed() {
        long id = nextId += 10;
        String path = "c".repeat(64);
        for (long project : new long[] {id,id+1}) jdbc.update(
            "INSERT INTO core_projects(id,code,name,industry_type) VALUES (?,?,?,'TEST')", project, "GEN-"+project, "Isolated generation");
        jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id) VALUES (1,?,1)", id);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(id,project_id,nas_path) VALUES (?,?,?)", id,id,"/fixture/generation/"+id);
        jdbc.update("""
            INSERT INTO data_file_resources(id,project_id,asset_uuid,original_name,file_kind,size_bytes,checksum,storage_uri)
            VALUES (?,?,?,'generation.dwg','DRAWING',96,?,'fixture://generation')
            """,id,id,UUID.randomUUID().toString(),CHECKSUM);
        jdbc.update("""
            INSERT INTO data_file_source_bindings(id,file_id,asset_uuid,project_id,mapping_id,source_locator,
              source_path_digest,size_bytes,source_mtime_millis,content_state,stable_observation_count,
              objectified_size_bytes,objectified_source_mtime_millis,objectified_checksum)
            SELECT id,id,asset_uuid,project_id,?,'/fixture/generation/file',?,96,2000,'CONTENT_CHANGE_READY',2,64,1000,?
            FROM data_file_resources WHERE id=?
            """,id,path,CHECKSUM,id);
        jdbc.update("""
            INSERT INTO data_asset_scan_tasks(id,root_code,root_path,project_id,status,`recursive`,completed_at,scan_report_json)
            VALUES (?,'GEN','/fixture/generation',?,'SUCCEEDED',1,CURRENT_TIMESTAMP,JSON_OBJECT('sourceStateGateApplied',CAST('true' AS JSON)))
            """,id,id);
        jdbc.update("""
            INSERT INTO data_objectification_scan_observations(file_id,project_id,scan_task_id,observed_size_bytes,
              readable,stable,complete_mapping_scan,source_state_gate_applied) VALUES (?,?,?,96,1,1,1,1)
            """,id,id,id);
        jdbc.update("""
            INSERT INTO data_storage_objects(id,provider,bucket,object_key,checksum,size_bytes,source_provider,last_verified_at)
            VALUES (?,'MINIO','isolated-no-bytes',?, ?,64,'NAS','2026-01-01 00:00:13')
            """,id,"fixture/"+id,CHECKSUM);
        jdbc.update("""
            INSERT INTO data_file_object_versions(id,file_id,storage_object_id,active,checksum,size_bytes,last_verified_at)
            VALUES (?,?,?,1,?,64,'2026-01-01 00:00:13')
            """,id,id,id,CHECKSUM);
        jdbc.update("""
            INSERT INTO data_file_revisions(id,project_id,file_id,revision_no,version_label,source_upload_session_id,
              original_name,mime_type,size_bytes,checksum,status,uploaded_by)
            VALUES (?,?,?,1,'V1',?,'generation.dwg','image/vnd.dwg',64,?,'READY',1)
            """,id,id,id,"generation-"+id,CHECKSUM);
        jdbc.update("UPDATE data_file_resources SET current_revision_id=? WHERE id=?",id,id);
        jdbc.update("""
            INSERT INTO data_file_revision_objects(project_id,file_id,revision_id,object_version_id,binding_type,current_read)
            VALUES (?,?,?,?,'OBJECTIFICATION_PROVEN',1)
            """,id,id,id,id);
        jdbc.update("""
            INSERT INTO data_object_migration_tasks(id,project_id,file_id,migration_status,completed_at)
            VALUES (?,?,?,'FAILED','2026-01-01 00:00:10')
            """,id,id,id);
        jdbc.update("""
            INSERT INTO data_object_migration_tasks(id,project_id,file_id,migration_status,target_object_id,
              source_path_digest,source_uri_digest,started_at,completed_at,last_verified_at)
            VALUES (?,?,?,'COMPLETED',?,?,?,'2026-01-01 00:00:11','2026-01-01 00:00:12','2026-01-01 00:00:13')
            """,id+1,id,id,id,path,path);
        return new Case(id,id,id+1,path);
    }

    private static void migration(Case c, String state) {
        jdbc.update("INSERT INTO data_object_migration_tasks(project_id,file_id,migration_status) VALUES (?,?,?)", c.id(),c.id(),state);
    }

    private static void queueItem(Case c, String state) {
        jdbc.update("INSERT INTO data_objectification_jobs(id,job_code,job_name) VALUES (?,?,'Isolated generation')",c.id(),"GEN-"+c.id());
        jdbc.update("INSERT INTO data_objectification_job_items(job_id,project_id,file_id,item_status) VALUES (?,?,?,?)",c.id(),c.id(),c.id(),state);
    }

    @AfterAll
    static void cleanup() throws Exception {
        if (schema == null || admin == null) return;
        try {
            String directory = System.getenv("NAS_GENERATION_EVIDENCE_DIR");
            if (directory != null) new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                Path.of(directory,"mysql-"+mysqlVersion+"-generation-cases.json").toFile(), Map.of(
                    "mysql",mysqlVersion,"passedCases",passed,"maxFlyway",109,"migrationAdded",false,
                    "bytePublicationTest",false,"scope","REAL_SQL_CANDIDATE_SELECTION_ONLY",
                    "oldSqlRejectedNewGeneration",oldSqlRejectedNewGeneration,"thousandFileQueryMillis",queryTimes));
        } finally {
            admin.execute("DROP DATABASE IF EXISTS `"+schema+"`");
        }
    }

    private record Case(long id,long failed,long success,String path) { }
    private record Scenario(String name,Consumer<Case> mutation,boolean eligible) { }
}
