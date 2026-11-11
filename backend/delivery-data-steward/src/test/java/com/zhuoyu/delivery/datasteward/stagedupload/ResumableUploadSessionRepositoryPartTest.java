package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.time.Instant;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class ResumableUploadSessionRepositoryPartTest {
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
                status VARCHAR(32), expires_at TIMESTAMP(6), row_version BIGINT DEFAULT 0)
            """);
        jdbc.execute("""
            CREATE TABLE data_file_upload_entries (
                id BIGINT PRIMARY KEY, session_id VARCHAR(64), state VARCHAR(32),
                declared_size_bytes BIGINT, chunk_size_bytes BIGINT, part_count INT,
                row_version BIGINT DEFAULT 0)
            """);
        jdbc.execute("""
            CREATE TABLE data_storage_objects (
                id BIGINT AUTO_INCREMENT PRIMARY KEY, provider VARCHAR(32), bucket VARCHAR(64),
                object_key VARCHAR(256), etag VARCHAR(128), checksum VARCHAR(128),
                content_type VARCHAR(128), size_bytes BIGINT, source_provider VARCHAR(32),
                source_uri_digest VARCHAR(128), storage_state VARCHAR(32), migration_status VARCHAR(32),
                last_verified_at TIMESTAMP(6), created_by BIGINT, updated_by BIGINT)
            """);
        jdbc.execute("""
            CREATE TABLE data_file_upload_parts (
                id BIGINT AUTO_INCREMENT PRIMARY KEY, entry_id BIGINT, part_number INT,
                size_bytes BIGINT, checksum VARCHAR(128), storage_object_id BIGINT,
                status VARCHAR(32), received_at TIMESTAMP(6), UNIQUE(entry_id, part_number))
            """);
        jdbc.update("INSERT INTO data_file_upload_sessions VALUES ('session', 503, 7, 'PREPARED', ?, 0)",
            java.sql.Timestamp.from(Instant.now().plusSeconds(3600)));
        jdbc.update("INSERT INTO data_file_upload_entries VALUES (11, 'session', 'PREPARED', 8, 4, 2, 0)");
        jdbc.update("INSERT INTO data_file_upload_entries VALUES (12, 'session', 'PREPARED', 8, 4, 2, 0)");
    }

    @Test
    void siblingEntryStartingUploadDoesNotInvalidateAnAlreadyStreamingPart() {
        var secondEntry = repository.requirePartTarget(503L, 7L, "session", 12L);
        var firstEntry = repository.requirePartTarget(503L, 7L, "session", 11L);
        repository.recordPart(firstEntry, 1, object("first"));

        assertThatCode(() -> repository.recordPart(secondEntry, 1, object("second")))
            .doesNotThrowAnyException();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_upload_parts", Integer.class))
            .isEqualTo(2);
    }

    @Test
    void differentPartsAndIdenticalReplayRemainValidAfterProgressAdvances() {
        var target = repository.requirePartTarget(503L, 7L, "session", 11L);
        var first = repository.recordPart(target, 1, object("first"));
        repository.recordPart(target, 2, object("second"));
        var replay = repository.recordPart(target, 1, object("first"));

        assertThat(replay.alreadyStored()).isTrue();
        assertThat(replay.storageObjectId()).isEqualTo(first.storageObjectId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_storage_objects", Integer.class)).isEqualTo(2);
        assertThatThrownBy(() -> repository.recordPart(target, 1, object("conflicting")))
            .extracting("code").isEqualTo("UPLOAD_PART_CONFLICT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_storage_objects", Integer.class)).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PAUSED", "CANCELLED", "COMPLETED", "EXPIRED"})
    void currentNonWritableSessionStillRejectsInFlightParts(String status) {
        var target = repository.requirePartTarget(503L, 7L, "session", 11L);
        jdbc.update("UPDATE data_file_upload_sessions SET status = ?", status);
        assertThatThrownBy(() -> repository.recordPart(target, 1, object("rejected")))
            .extracting("code").isEqualTo("UPLOAD_ENTRY_NOT_WRITABLE");
        assertNoPartWrites();
    }

    @ParameterizedTest
    @ValueSource(strings = {"VERIFYING", "SCANNING", "COMMITTING", "CANCELLED", "AVAILABLE"})
    void currentNonWritableEntryStillRejectsInFlightParts(String state) {
        var target = repository.requirePartTarget(503L, 7L, "session", 11L);
        jdbc.update("UPDATE data_file_upload_entries SET state = ? WHERE id = 11", state);
        assertThatThrownBy(() -> repository.recordPart(target, 1, object("rejected")))
            .extracting("code").isEqualTo("UPLOAD_ENTRY_NOT_WRITABLE");
        assertNoPartWrites();
    }

    @Test
    void expiredSessionAndOwnershipDriftCannotPublishAnInFlightPart() {
        var target = repository.requirePartTarget(503L, 7L, "session", 11L);
        jdbc.update("UPDATE data_file_upload_sessions SET expires_at = ?",
            java.sql.Timestamp.from(Instant.now().minusSeconds(1)));
        assertThatThrownBy(() -> repository.recordPart(target, 1, object("expired")))
            .extracting("code").isEqualTo("UPLOAD_SESSION_EXPIRED");
        jdbc.update("UPDATE data_file_upload_sessions SET project_id = 504");
        assertThatThrownBy(() -> repository.recordPart(target, 1, object("foreign")))
            .extracting("code").isEqualTo("UPLOAD_ENTRY_NOT_FOUND");
        assertNoPartWrites();
    }

    @ParameterizedTest
    @ValueSource(strings = {"declared_size_bytes", "chunk_size_bytes", "part_count"})
    void immutableUploadPlanDriftIsStillRejected(String column) {
        var target = repository.requirePartTarget(503L, 7L, "session", 11L);
        jdbc.update("UPDATE data_file_upload_entries SET " + column + " = " + column + " + 1 WHERE id = 11");
        assertThatThrownBy(() -> repository.recordPart(target, 1, object("drifted")))
            .extracting("code").isEqualTo("UPLOAD_ENTRY_CHANGED");
        assertNoPartWrites();
    }

    private void assertNoPartWrites() {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_upload_parts", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_storage_objects", Integer.class)).isZero();
    }

    private static StorageService.ObjectWriteResult object(String key) {
        return new StorageService.ObjectWriteResult("MINIO", "isolated", key, key, key,
            "application/octet-stream", 4L, key, Instant.now());
    }
}
