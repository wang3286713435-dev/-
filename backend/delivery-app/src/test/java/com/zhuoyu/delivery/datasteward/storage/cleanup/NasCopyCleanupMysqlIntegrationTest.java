package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
        assertThat(migrate("114")).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history WHERE CAST(version AS UNSIGNED)<=113 ORDER BY installed_rank"))
            .isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT * FROM core_users ORDER BY id")).isEqualTo(users);
        for (String table : java.util.List.of("data_nas_copy_cleanup_plans", "data_nas_copy_cleanup_items",
            "data_nas_copy_cleanup_commands", "data_nas_copy_key_fences")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class)).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_resources", Long.class)).isZero();
        assertThat(migrate("114")).isZero();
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
        assertThat(references).hasSize(22);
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
                    .anyMatch(body -> body.contains("nas_copy_assert_object(NEW." + column + ")"));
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

    private static Fixture fencedObject(String name) {
        String code = "NCC-" + UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Cleanup fixture','TEST')", code);
        long project = jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?", Long.class, code);
        var files = new com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository(
            new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(source));
        long file = files.insertFileAsset(project,name,"OTHER",3L,"nas:///isolated/"+name,"NAS",
            "/isolated/"+name,null,null,"V1","NAS","TEST",1L);
        String key = "test/" + UUID.randomUUID() + "/" + name;
        jdbc.update("""
            INSERT INTO data_storage_objects(provider,bucket,object_key,object_version,checksum,size_bytes,source_provider)
            VALUES ('MINIO','cleanup-fixture',?,'version-one',?,3,'NAS')
            """, key, "a".repeat(64));
        long object = jdbc.queryForObject("SELECT id FROM data_storage_objects WHERE object_key=?", Long.class, key);
        String plan = "ncp_" + UUID.randomUUID();
        String item = "nci_" + UUID.randomUUID();
        jdbc.update("""
            INSERT INTO data_nas_copy_cleanup_plans(plan_handle,project_id,requested_by,idempotency_digest,
              request_digest,manifest_digest,cutoff_at,expires_at,max_delete_bytes)
            VALUES (?,?,1,?,?,?,UTC_TIMESTAMP(6),DATE_ADD(UTC_TIMESTAMP(6),INTERVAL 1 HOUR),100)
            """, plan, project, "b".repeat(64), "c".repeat(64), "d".repeat(64));
        String digest = NasCopyCleanupPolicy.keyDigest("MINIO", "cleanup-fixture", key);
        jdbc.update("""
            INSERT INTO data_nas_copy_cleanup_items(item_handle,plan_handle,item_sequence,storage_object_id,
              snapshot_digest,status,key_digest) VALUES (?,?,1,?,?,'READY',?)
            """, item, plan, object, "e".repeat(64), digest);
        jdbc.update("""
            INSERT INTO data_nas_copy_key_fences(key_digest,provider,bucket,object_key,state,owner_item_handle)
            VALUES (?,'MINIO','cleanup-fixture',?,'FENCED',?)
            ON DUPLICATE KEY UPDATE state='FENCED',owner_item_handle=VALUES(owner_item_handle)
            """, digest, key, item);
        return new Fixture(project,file,object,plan,item,key,digest);
    }

    private record Fixture(long project,long file,long object,String plan,String item,String key,String keyDigest) { }

    private static int migrate(String target) {
        return Flyway.configure().dataSource(source).locations("classpath:db/migration")
            .target(target).load().migrate().migrationsExecuted;
    }
}
