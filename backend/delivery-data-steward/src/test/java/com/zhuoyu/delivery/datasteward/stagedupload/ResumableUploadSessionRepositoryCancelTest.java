package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class ResumableUploadSessionRepositoryCancelTest {

    private JdbcTemplate jdbc;
    private ResumableUploadSessionRepository repository;

    @BeforeEach
    void setUp() {
        var dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(dataSource);
        repository = new ResumableUploadSessionRepository(new NamedParameterJdbcTemplate(dataSource));
        jdbc.execute("""
            CREATE TABLE data_file_upload_sessions (
                id VARCHAR(64) PRIMARY KEY, project_id BIGINT, user_id BIGINT,
                request_digest VARCHAR(128), status VARCHAR(32), expires_at TIMESTAMP(6),
                cancelled_at TIMESTAMP(6), row_version BIGINT DEFAULT 0)
            """);
        jdbc.execute("""
            CREATE TABLE data_file_upload_entries (
                id BIGINT PRIMARY KEY, session_id VARCHAR(64), state VARCHAR(32),
                staging_storage_object_id BIGINT, completed_at TIMESTAMP(6),
                row_version BIGINT DEFAULT 0)
            """);
        jdbc.execute("""
            CREATE TABLE data_file_upload_parts (
                id BIGINT AUTO_INCREMENT PRIMARY KEY, entry_id BIGINT,
                storage_object_id BIGINT, status VARCHAR(32))
            """);
        jdbc.execute("""
            CREATE TABLE data_file_object_versions (
                id BIGINT AUTO_INCREMENT PRIMARY KEY, storage_object_id BIGINT, deleted INT DEFAULT 0)
            """);
        jdbc.execute("""
            CREATE TABLE data_file_upload_cleanup_tasks (
                id BIGINT AUTO_INCREMENT PRIMARY KEY, session_id VARCHAR(64),
                entry_id BIGINT, storage_object_id BIGINT, status VARCHAR(32),
                next_attempt_at TIMESTAMP(6),
                UNIQUE(storage_object_id))
            """);
        jdbc.update(
            "INSERT INTO data_file_upload_sessions VALUES ('sess-scan', 844, 1, 'digest-1', 'UPLOADING', ?, NULL, 0)",
            Timestamp.from(Instant.now().plusSeconds(3600))
        );
        jdbc.update(
            "INSERT INTO data_file_upload_entries VALUES (54, 'sess-scan', 'SCANNING', 9001, NULL, 0)"
        );
    }

    @Test
    void cancelsSessionEvenWhenEntryIsStuckInScanningAndSchedulesCleanup() {
        Instant now = Instant.parse("2026-12-21T03:30:00Z");

        String resultingState = repository.changeSessionState(844L, 1L, "sess-scan", "CANCELLED", now);

        assertThat(resultingState).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject(
            "SELECT status FROM data_file_upload_sessions WHERE id = 'sess-scan'", String.class
        )).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject(
            "SELECT state FROM data_file_upload_entries WHERE id = 54", String.class
        )).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM data_file_upload_cleanup_tasks WHERE session_id = 'sess-scan' AND storage_object_id = 9001",
            Integer.class
        )).isEqualTo(1);
    }
}
