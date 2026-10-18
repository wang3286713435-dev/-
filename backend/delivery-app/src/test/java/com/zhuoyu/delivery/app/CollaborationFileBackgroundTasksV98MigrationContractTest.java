package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class CollaborationFileBackgroundTasksV98MigrationContractTest {

    private static final Path MIGRATION = Path.of(
        "src/main/resources/db/migration/V98__collaboration_file_background_tasks.sql"
    );

    @Test
    void addsEpochUploadAndRetentionContracts() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("current_revision_epoch BIGINT NOT NULL DEFAULT 0")
            .contains("lifecycle_epoch BIGINT NOT NULL DEFAULT 0")
            .contains("selection_mode VARCHAR(24)")
            .contains("selection_mode IN ('CURRENT', 'FIXED_REVISION', 'LEGACY_EXACT')")
            .contains("expected_target_file_row_version BIGINT NULL")
            .contains("upload_intent VARCHAR(24) NOT NULL DEFAULT 'CREATE_FILE'")
            .contains("upload_intent IN ('CREATE_FILE', 'CREATE_REVISION')")
            .contains("CREATE TABLE data_project_change_retention_watermarks")
            .contains("retention_days SMALLINT NOT NULL DEFAULT 7")
            .contains("purged_through_event_id BIGINT NOT NULL DEFAULT 0");
    }

    @Test
    void grantsM2ActionsOnlyToActiveInternalSystemFileManagerRoles() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("SELECT 'SWITCH_CURRENT' AS action_code")
            .contains("UNION ALL SELECT 'ZIP'")
            .contains("role.role_type = 'SYSTEM'")
            .contains("role.status = 'ACTIVE'")
            .contains("'PROJECT_OWNER'")
            .contains("'DISCIPLINE_LEAD'")
            .contains("'PARTICIPANT'")
            .contains("'REVIEWER'")
            .contains("'DOCUMENT_CONTROLLER'")
            .contains("'BIM_LEAD'")
            .doesNotContain("'OBSERVER'")
            .doesNotContain("'EXTERNAL_PARTICIPANT'");
    }

    @Test
    void revokesAmbiguousLegacyAccessSessionsBeforeSelectionBackfill() throws Exception {
        String sql = Files.readString(MIGRATION);
        String revoke = "UPDATE collab_asset_access_sessions\nSET status = 'REVOKED',";
        String backfill = "UPDATE collab_asset_access_sessions\nSET selection_mode = CASE";

        assertThat(sql)
            .contains(revoke)
            .contains("revoked_at = COALESCE(revoked_at, CURRENT_TIMESTAMP)")
            .contains("WHERE status = 'ACTIVE'");
        assertThat(sql.indexOf(revoke)).isLessThan(sql.indexOf(backfill));
    }

    @Test
    void addsNullableProjectScopedEventIdempotencyWithoutBackfillingHistory() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("ALTER TABLE data_asset_events")
            .contains("ADD COLUMN event_idempotency_key VARCHAR(128)")
            .contains("CHARACTER SET ascii COLLATE ascii_bin NULL AFTER trace_id")
            .contains("UNIQUE KEY uk_asset_event_project_idempotency (")
            .contains("project_id, event_idempotency_key")
            .doesNotContain("UPDATE data_asset_events");
    }

    @Test
    void createsProjectScopedFencedTaskAndImmutableItemLedgers() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("CREATE TABLE data_collaboration_file_tasks")
            .contains("task_type IN ('DIRECTORY_COPY', 'ZIP', 'BATCH')")
            .contains("state IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED')")
            .contains("UNIQUE KEY uk_collab_file_task_idempotency")
            .contains("project_id, task_type, idempotency_key")
            .contains("request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL")
            .contains("lease_owner VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL")
            .contains("lease_epoch BIGINT NOT NULL DEFAULT 0")
            .contains("lease_token CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL")
            .contains("lease_expires_at TIMESTAMP NULL")
            .contains("last_heartbeat_at TIMESTAMP NULL")
            .contains("result_storage_object_id BIGINT NULL")
            .contains("result_object_version_id BIGINT NULL")
            .contains("TIMESTAMPADD(HOUR, 24, requested_at)")
            .contains("CREATE TABLE data_collaboration_file_task_items")
            .contains("UNIQUE KEY uk_collab_file_task_item_ordinal (task_id, ordinal)")
            .contains("expected_row_version BIGINT NOT NULL")
            .contains("source_checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL")
            .contains("target_relative_path VARCHAR(1024) NULL")
            .contains("CONSTRAINT chk_collab_file_task_item_target_path CHECK")
            .contains("error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL")
            .contains("error_message VARCHAR(1000) NULL")
            .contains("result_file_id BIGINT NULL")
            .contains("result_directory_id BIGINT NULL")
            .contains("result_revision_id BIGINT NULL")
            .contains("CREATE TRIGGER trg_v98_file_task_item_snapshot_immutable")
            .contains("file task item snapshot is immutable")
            .contains("FOREIGN KEY (project_id, task_id)")
            .contains("FOREIGN KEY (project_id, source_file_id, source_revision_id)");
    }

    @Test
    void createsZipArtifactAndRevocableShortLivedDownloadTicketLedgersWithoutLocators()
        throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("CREATE TABLE data_collaboration_file_task_artifacts")
            .contains("artifact_type IN ('ZIP')")
            .contains("state IN ('PREPARING', 'READY', 'CLEANUP_PENDING', 'CLEANED', 'FAILED')")
            .contains("CREATE TABLE data_collaboration_file_task_download_tickets")
            .contains("ticket_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL")
            .contains("state IN ('ACTIVE', 'CONSUMED', 'REVOKED', 'EXPIRED')")
            .contains("FOREIGN KEY (project_id, task_id, artifact_id)")
            .doesNotContain("bucket")
            .doesNotContain("object_key")
            .doesNotContain("storage_uri")
            .doesNotContain("provider_path")
            .doesNotContain("nas_path");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "COLLAB_FILE_M2_V98_MYSQL_URL", matches = ".+")
    void migratesFreshMysqlThroughV98WithAllStrictTablesAndConstraints() {
        String url = required("COLLAB_FILE_M2_V98_MYSQL_URL");
        String username = required("COLLAB_FILE_M2_V98_MYSQL_USERNAME");
        String password = required("COLLAB_FILE_M2_V98_MYSQL_PASSWORD");
        Flyway.configure()
            .dataSource(url, username, password)
            .locations("classpath:db/migration")
            .target("98")
            .cleanDisabled(true)
            .load()
            .migrate();
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(url, username, password));

        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name IN (
                  'data_collaboration_file_tasks',
                  'data_collaboration_file_task_items',
                  'data_collaboration_file_task_artifacts',
                  'data_collaboration_file_task_download_tickets',
                  'data_project_change_retention_watermarks'
              )
            """, Integer.class)).isEqualTo(5);
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM information_schema.check_constraints
            WHERE constraint_schema = DATABASE()
              AND constraint_name LIKE 'chk_collab_file_task%'
            """, Integer.class)).isGreaterThanOrEqualTo(20);
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
