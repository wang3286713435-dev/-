package com.zhuoyu.delivery.datasteward.revision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class FileRevisionRepositoryTest {

    private JdbcTemplate jdbc;
    private FileRevisionRepository repository;

    @BeforeEach
    void setUp() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:file_revision_repository;MODE=MySQL;DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP ALL OBJECTS");
        jdbc.execute("""
            CREATE TABLE data_file_revisions (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                file_id BIGINT NOT NULL,
                revision_no INT NOT NULL,
                version_label VARCHAR(32) NOT NULL,
                supersedes_revision_id BIGINT,
                source_upload_session_id VARCHAR(128) NOT NULL,
                original_name VARCHAR(255) NOT NULL,
                mime_type VARCHAR(128),
                size_bytes BIGINT NOT NULL,
                checksum VARCHAR(128) NOT NULL,
                remark VARCHAR(1000),
                status VARCHAR(16) NOT NULL,
                failure_code VARCHAR(64),
                failure_message VARCHAR(1000),
                uploaded_by BIGINT,
                uploaded_at TIMESTAMP NOT NULL,
                processed_at TIMESTAMP
            )
            """);
        jdbc.execute("""
            CREATE TABLE data_storage_objects (
                id BIGINT PRIMARY KEY,
                checksum VARCHAR(128),
                size_bytes BIGINT,
                storage_state VARCHAR(32) NOT NULL,
                deleted TINYINT NOT NULL DEFAULT 0,
                delete_token BIGINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.execute("""
            CREATE TABLE data_file_object_versions (
                id BIGINT PRIMARY KEY,
                file_id BIGINT NOT NULL,
                storage_object_id BIGINT NOT NULL,
                active TINYINT NOT NULL,
                storage_state VARCHAR(32) NOT NULL,
                checksum VARCHAR(128),
                size_bytes BIGINT,
                updated_by BIGINT,
                deleted TINYINT NOT NULL DEFAULT 0,
                delete_token BIGINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.execute("""
            CREATE TABLE data_file_revision_objects (
                project_id BIGINT NOT NULL,
                file_id BIGINT NOT NULL,
                revision_id BIGINT NOT NULL,
                object_version_id BIGINT NOT NULL,
                current_read TINYINT NOT NULL,
                retired_at TIMESTAMP
            )
            """);
        jdbc.execute("""
            CREATE TABLE data_file_resources (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                current_revision_id BIGINT,
                row_version BIGINT NOT NULL,
                file_kind VARCHAR(32) NOT NULL,
                deleted TINYINT NOT NULL DEFAULT 0,
                delete_token BIGINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.execute("""
            CREATE TABLE data_model_integrations (
                project_id BIGINT NOT NULL,
                model_file_id BIGINT NOT NULL,
                deleted TINYINT NOT NULL DEFAULT 0,
                delete_token BIGINT NOT NULL DEFAULT 0
            )
            """);
        repository = new FileRevisionRepository(new NamedParameterJdbcTemplate(dataSource));
    }

    @Test
    void listsOnlyExactProjectFileRevisionsNewestFirst() {
        insertRevision(11L, 503L, 900L, 1);
        insertRevision(12L, 503L, 900L, 2);
        insertRevision(13L, 503L, 900L, 3);
        insertRevision(14L, 503L, 901L, 4);
        insertRevision(15L, 504L, 900L, 5);

        List<FileRevisionRepository.RevisionRecord> result = repository.listByFile(503L, 900L);

        assertThat(result).extracting(FileRevisionRepository.RevisionRecord::id)
            .containsExactly(13L, 12L, 11L);
    }

    @Test
    void atomicSwitchPreservesLogicalNamePathAndStorageLocation() {
        NamedParameterJdbcTemplate template = mock(NamedParameterJdbcTemplate.class);
        FileRevisionRepository subject = new FileRevisionRepository(template);
        when(template.update(anyString(), any(MapSqlParameterSource.class))).thenReturn(1);

        int updated = subject.switchCurrentRevision(503L, 900L, 31L, 7L, 1L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<MapSqlParameterSource> parameters =
            ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(template).update(sql.capture(), parameters.capture());
        assertThat(updated).isEqualTo(1);
        assertThat(sql.getValue())
            .contains("f.current_revision_id = r.id")
            .contains("f.version_no = r.version_label")
            .contains("f.mime_type = r.mime_type")
            .contains("f.size_bytes = r.size_bytes")
            .contains("f.checksum = r.checksum")
            .contains("f.row_version = f.row_version + 1")
            .contains("f.current_revision_epoch = f.current_revision_epoch + 1")
            .doesNotContain("f.original_name")
            .doesNotContain("logical_path")
            .doesNotContain("storage_uri")
            .doesNotContain("process_status")
            .doesNotContain("UPDATE data_file_revisions");
        assertThat(parameters.getValue().getValue("expectedFileRowVersion")).isEqualTo(7L);
    }

    @Test
    void resolvesAndReactivatesReadableInactiveHistoricalObjectVersion() {
        insertRevision(31L, 503L, 900L, 2);
        jdbc.update("""
            INSERT INTO data_storage_objects (
                id, checksum, size_bytes, storage_state, deleted, delete_token
            ) VALUES (801, ?, 1026, 'OBJECT_STORED', 0, 0)
            """, "a".repeat(64));
        jdbc.update("""
            INSERT INTO data_file_object_versions (
                id, file_id, storage_object_id, active, storage_state,
                checksum, size_bytes, deleted, delete_token
            ) VALUES
                (700, 900, 801, 1, 'OBJECT_STORED', ?, 1026, 0, 0),
                (701, 900, 801, 0, 'OBJECT_STORED', ?, 1026, 0, 0)
            """, "a".repeat(64), "a".repeat(64));
        jdbc.update("""
            INSERT INTO data_file_revision_objects (
                project_id, file_id, revision_id, object_version_id, current_read, retired_at
            ) VALUES (503, 900, 31, 701, 1, NULL)
            """);

        assertThat(repository.lockReadableObjectVersion(503L, 900L, 31L)).contains(701L);

        repository.activateObjectVersion(900L, 701L, 1L);
        assertThat(jdbc.queryForObject(
            "SELECT active FROM data_file_object_versions WHERE id = 700", Integer.class)).isZero();
        assertThat(jdbc.queryForObject(
            "SELECT active FROM data_file_object_versions WHERE id = 701", Integer.class)).isEqualTo(1);
    }

    @Test
    void exactFileLockFlagsAnyModelIntegrationHistory() {
        jdbc.update("""
            INSERT INTO data_file_resources (
                id, project_id, current_revision_id, row_version,
                file_kind, deleted, delete_token
            ) VALUES (900, 503, 31, 7, 'DOCUMENT', 0, 0)
            """);
        jdbc.update("""
            INSERT INTO data_model_integrations (
                project_id, model_file_id, deleted, delete_token
            ) VALUES (503, 900, 1, 44)
            """);

        FileRevisionRepository.FileState result = repository.lockFile(503L, 900L);

        assertThat(result).isNotNull();
        assertThat(result.rowVersion()).isEqualTo(7L);
        assertThat(result.fileKind()).isEqualTo("DOCUMENT");
        assertThat(result.modelManaged()).isTrue();
    }

    private void insertRevision(Long id, Long projectId, Long fileId, int revisionNo) {
        jdbc.update("""
            INSERT INTO data_file_revisions (
                id, project_id, file_id, revision_no, version_label,
                source_upload_session_id, original_name, size_bytes, checksum,
                status, uploaded_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'READY', CURRENT_TIMESTAMP)
            """, id, projectId, fileId, revisionNo, "V" + revisionNo,
            "session-" + id, "file-" + id + ".pdf", 1024L + revisionNo, "a".repeat(64));
    }
}
