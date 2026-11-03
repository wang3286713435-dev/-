package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Real H2 ownership fixture; the original missing-class compile RED is separately archived. */
class JdbcNasCopyCleanupPreparationReaderTest {
    @Test
    void foreignOwnerInTheLastRequestedObjectRejectsTheWholeBatchBeforeReturningAnyCandidate() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:cleanup-preparation-" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(ds);
        try {
        jdbc.execute("""
            CREATE TABLE data_storage_objects (
                id BIGINT PRIMARY KEY,provider VARCHAR(32),bucket VARCHAR(255),object_key VARCHAR(1024),
                object_version VARCHAR(128),etag VARCHAR(255),checksum VARCHAR(128),size_bytes BIGINT,
                source_provider VARCHAR(32),source_uri_digest VARCHAR(128),source_path_digest VARCHAR(128),
                storage_state VARCHAR(32),migration_status VARCHAR(32),created_at TIMESTAMP(6),
                updated_at TIMESTAMP(6),last_verified_at TIMESTAMP(6),deleted INT,delete_token BIGINT)
            """);
        jdbc.execute("""
            CREATE TABLE data_file_resources (
                id BIGINT PRIMARY KEY,project_id BIGINT,checksum VARCHAR(128),deleted INT,
                logical_quarantine_record_id BIGINT,storage_provider VARCHAR(32),storage_uri VARCHAR(1024),storage_key VARCHAR(1024))
            """);
        jdbc.execute("""
            CREATE TABLE data_object_migration_tasks (
                id BIGINT PRIMARY KEY,project_id BIGINT,file_id BIGINT,target_object_id BIGINT,
                task_batch_id BIGINT,source_provider VARCHAR(32),target_provider VARCHAR(32),
                source_uri_digest VARCHAR(128),source_path_digest VARCHAR(128),migration_status VARCHAR(32),
                storage_state VARCHAR(32),created_at TIMESTAMP(6),updated_at TIMESTAMP(6),started_at TIMESTAMP(6),
                completed_at TIMESTAMP(6),last_verified_at TIMESTAMP(6),deleted INT,delete_token BIGINT)
            """);
        jdbc.execute("CREATE TABLE data_file_object_versions(id BIGINT PRIMARY KEY,file_id BIGINT,storage_object_id BIGINT)");
        jdbc.execute("""
            CREATE TABLE data_file_source_bindings (
                id BIGINT PRIMARY KEY,project_id BIGINT,file_id BIGINT,mapping_id BIGINT,row_version BIGINT,
                size_bytes BIGINT,source_mtime_millis BIGINT,checksum VARCHAR(128),source_path_digest VARCHAR(128),
                source_locator VARCHAR(1024),source_provider VARCHAR(32),source_state VARCHAR(40),
                authority_mode VARCHAR(32),stable_observation_count INT,content_state VARCHAR(40),deleted INT,delete_token BIGINT)
            """);
        var time = Timestamp.from(Instant.parse("2026-11-02T00:00:00Z"));
        for (long object : List.of(31L, 32L)) {
            long project = object == 31 ? 7 : 8;
            long file = object + 100;
            jdbc.update("INSERT INTO data_storage_objects VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                object, "MINIO", "isolated-test", "synthetic/" + object, "v1", "etag", "a".repeat(64), 4,
                "NAS", "b".repeat(64), "c".repeat(64), "OBJECT_STORED", "COMPLETED", time, time, time, 0, 0);
            jdbc.update("INSERT INTO data_file_resources VALUES(?,?,?,0,NULL,'NAS',NULL,NULL)", file, project, "a".repeat(64));
            jdbc.update("INSERT INTO data_object_migration_tasks VALUES(?,?,?,?,NULL,'NAS','MINIO',?,?,"
                    + "'COMPLETED','OBJECT_STORED',?,?,?,?,?,0,0)",
                object + 200, project, file, object, "b".repeat(64), "c".repeat(64), time, time, time, time, time);
            jdbc.update("INSERT INTO data_file_source_bindings VALUES(?,?,?,1,1,4,1000,?,?,?,'NAS',"
                    + "'SOURCE_ACTIVE','NAS_SOURCE',2,'IN_SYNC',0,0)",
                object + 300, project, file, "a".repeat(64), "c".repeat(64), "/synthetic/not-opened/" + object);
        }
        var reader = new JdbcNasCopyCleanupPreparationReader(new NamedParameterJdbcTemplate(ds));

        assertThatThrownBy(() -> reader.readOwned(7, List.of(31L, 32L)))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_SCOPE_INVALID");
        } finally {
            jdbc.execute("DROP ALL OBJECTS");
            jdbc.execute("SHUTDOWN");
        }
    }
}
