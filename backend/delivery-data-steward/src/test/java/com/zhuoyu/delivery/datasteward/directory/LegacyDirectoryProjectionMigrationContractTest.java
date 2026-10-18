package com.zhuoyu.delivery.datasteward.directory;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class LegacyDirectoryProjectionMigrationContractTest {

    private static final Path MIGRATION = Path.of(
        "../delivery-app/src/main/resources/db/migration/V82__legacy_directory_projection.sql");

    @Test
    void addsFailClosedProjectionStateAndResumableProjectLedger() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("directory_projection_state VARCHAR(32) NOT NULL DEFAULT 'FALLBACK'")
            .contains("directory_projection_generation BIGINT NOT NULL DEFAULT 0")
            .contains("directory_projection_completed_at TIMESTAMP NULL")
            .contains("CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'STORED_ID'")
            .contains("legacy_alias_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL")
            .contains("ADD KEY idx_nas_directory_parent_active (\n"
                + "        parent_id, project_id, status, deleted, delete_token\n"
                + "    )")
            .contains("CREATE TABLE data_legacy_directory_projection_jobs")
            .contains("cursor_file_id BIGINT NOT NULL DEFAULT 0")
            .contains("scan_upper_file_id BIGINT NOT NULL DEFAULT 0")
            .contains("lease_owner VARCHAR(128) NULL")
            .contains("lease_until TIMESTAMP NULL")
            .contains("retry_count INT NOT NULL DEFAULT 0")
            .contains("eligible_file_count BIGINT NOT NULL DEFAULT 0")
            .contains("bound_file_count BIGINT NOT NULL DEFAULT 0")
            .contains("uncovered_file_count BIGINT NOT NULL DEFAULT 0")
            .contains("UNIQUE KEY uk_legacy_directory_projection_project")
            .contains("CREATE TABLE data_legacy_directory_identity_tombstones")
            .contains("UNIQUE KEY uk_legacy_directory_identity_tombstone")
            .contains("FOREIGN KEY (project_id) REFERENCES core_projects (id)")
            .doesNotContain("storage_uri")
            .doesNotContain("object_key")
            .doesNotContain("opaque_handle");
    }

    @Test
    void backfillsNonReusableStoredNodeIdentityDigestsForColdLookup() throws Exception {
        String sql = Files.readString(MIGRATION);

        int backfillStart = sql.indexOf("UPDATE data_nas_directory_records directory");
        String backfill = sql.substring(
            backfillStart,
            sql.indexOf("ALTER TABLE data_nas_directory_records", backfillStart)
        );
        assertThat(sql)
            .contains("CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'STORED_ID'")
            .contains("directory_identity_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL")
            .contains("SHA2(CONCAT(workspace.namespace_key, ':D:', directory.id), 256)")
            .contains("UNIQUE KEY uk_nas_directory_project_identity")
            .contains("project_id, directory_identity_digest");
        assertThat(backfill)
            .contains("SHA2(CONCAT(workspace.namespace_key, ':D:', directory.id), 256)")
            .doesNotContain(":P:");
        String identityUnique = sql.substring(
            sql.indexOf("ADD UNIQUE KEY uk_nas_directory_project_identity"),
            sql.indexOf("CREATE TABLE data_legacy_directory_projection_jobs")
        );
        assertThat(identityUnique).doesNotContain("delete_token");
    }

    @Test
    void pinsOneMappingRootSetPerProjectionGeneration() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("mapping_roots_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL")
            .contains("REGEXP_LIKE(mapping_roots_digest, '^[0-9a-f]{64}$', 'c')");
    }

    @Test
    void installsAnO1DirtySentinelAndRejectsMalformedDirectoryDigests() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("chk_nas_directory_identity_digest")
            .contains("REGEXP_LIKE(directory_identity_digest, '^[0-9a-f]{64}$', 'c')")
            .contains("CREATE TRIGGER trg_v82_file_projection_insert_stale")
            .contains("CREATE TRIGGER trg_v82_file_projection_update_stale")
            .contains("CREATE TRIGGER trg_v82_file_projection_delete_stale")
            .contains("CREATE TRIGGER trg_v82_directory_projection_insert_stale")
            .contains("CREATE TRIGGER trg_v82_directory_projection_update_stale")
            .contains("CREATE TRIGGER trg_v82_directory_projection_delete_stale")
            .contains("CREATE TRIGGER trg_v82_mapping_projection_insert_stale")
            .contains("CREATE TRIGGER trg_v82_mapping_projection_update_stale")
            .contains("CREATE TRIGGER trg_v82_mapping_projection_delete_stale")
            .contains("directory_projection_state = 'STALE'")
            .contains("BINARY OLD.original_name <=> BINARY NEW.original_name")
            .contains("BINARY OLD.logical_path <=> BINARY NEW.logical_path")
            .contains("OLD.logical_directory_id <=> NEW.logical_directory_id")
            .contains("OLD.logical_quarantine_record_id <=> NEW.logical_quarantine_record_id")
            .contains("directory_projection_state IN "
                + "('FALLBACK', 'RUNNING', 'READY', 'STALE')");
        assertThat(count(sql, "workspace.directory_projection_state IN "
            + "('FALLBACK', 'RUNNING', 'READY', 'STALE')"))
            .as("every file, directory, and mapping source mutation must lock the sentinel")
            .isGreaterThanOrEqualTo(9);
        assertThat(count(sql, "CREATE TRIGGER trg_v82_"))
            .isGreaterThanOrEqualTo(9);
        assertThat(sql)
            .contains("BINARY OLD.nas_path <=> BINARY NEW.nas_path")
            .contains("OLD.enabled <> NEW.enabled")
            .contains("OLD.deleted <> NEW.deleted");

        assertThat(sql.indexOf("CREATE TRIGGER trg_v82_file_projection_insert_stale"))
            .isGreaterThan(sql.indexOf("UPDATE data_nas_directory_records directory"));

        String fileUpdateTrigger = sql.substring(
            sql.indexOf("CREATE TRIGGER trg_v82_file_projection_update_stale"),
            sql.indexOf("CREATE TRIGGER trg_v82_file_projection_delete_stale")
        );
        assertThat(fileUpdateTrigger)
            .contains("workspace.directory_projection_state = 'READY'")
            .contains("NOT (OLD.logical_directory_id <=> NEW.logical_directory_id)");
    }

    @Test
    void stalesAClaimedGenerationWhenItsWorkspaceOrBusinessDirectoryTreeChanges() throws Exception {
        String sql = Files.readString(MIGRATION);

        String workspaceUpdateTrigger = sql.substring(
            sql.indexOf("CREATE TRIGGER trg_v82_workspace_projection_update_stale"),
            sql.indexOf("CREATE TRIGGER trg_v82_file_projection_insert_stale")
        );
        assertThat(workspaceUpdateTrigger)
            .contains("BEFORE UPDATE ON data_project_storage_workspaces")
            .contains("workspace namespace is immutable")
            .contains("BINARY OLD.namespace_key <=> BINARY NEW.namespace_key")
            .contains("SIGNAL SQLSTATE '45000'")
            .contains("OLD.directory_projection_state IN ('RUNNING', 'READY')")
            .contains("OLD.root_directory_id <=> NEW.root_directory_id")
            .contains("OLD.storage_mode <=> NEW.storage_mode")
            .contains("SET NEW.directory_projection_state = 'STALE'")
            .contains("SET NEW.directory_projection_completed_at = NULL");

        String directoryUpdateTrigger = sql.substring(
            sql.indexOf("CREATE TRIGGER trg_v82_directory_projection_update_stale"),
            sql.indexOf("CREATE TRIGGER trg_v82_directory_projection_delete_stale")
        );
        assertThat(directoryUpdateTrigger)
            .contains("workspace.directory_projection_state IN "
                + "('FALLBACK', 'RUNNING', 'READY', 'STALE')")
            .contains("OLD.parent_id <=> NEW.parent_id")
            .contains("BINARY OLD.relative_path <=> BINARY NEW.relative_path")
            .contains("BINARY OLD.display_name <=> BINARY NEW.display_name")
            .contains("BINARY OLD.parent_relative_path")
            .contains("OLD.root_node <> NEW.root_node")
            .contains("OLD.status <=> NEW.status")
            .contains("OLD.delete_token <> NEW.delete_token")
            .doesNotContain("directory_identity_digest");

        String directoryInsertTrigger = sql.substring(
            sql.indexOf("CREATE TRIGGER trg_v82_directory_projection_insert_stale"),
            sql.indexOf("CREATE TRIGGER trg_v82_directory_projection_update_stale")
        );
        assertThat(directoryInsertTrigger)
            .contains("workspace.directory_projection_state IN "
                + "('FALLBACK', 'RUNNING', 'READY', 'STALE')")
            .contains("workspace.row_version = workspace.row_version + 1")
            .contains("WHEN workspace.directory_projection_state = 'READY' THEN 'STALE'");
    }

    @Test
    void makesPersistedDirectoryIdentityImmutableAfterItsFirstDigestAssignment() throws Exception {
        String sql = Files.readString(MIGRATION);

        String identityTrigger = sql.substring(
            sql.indexOf("CREATE TRIGGER trg_v82_directory_identity_immutable"),
            sql.indexOf("CREATE TRIGGER trg_v82_directory_projection_insert_stale")
        );
        assertThat(identityTrigger)
            .contains("BEFORE UPDATE ON data_nas_directory_records")
            .contains("BINARY OLD.legacy_identity_source")
            .contains("<=> BINARY NEW.legacy_identity_source")
            .contains("OLD.directory_identity_digest IS NOT NULL")
            .contains("BINARY OLD.directory_identity_digest")
            .contains("<=> BINARY NEW.directory_identity_digest")
            .contains("OLD.legacy_alias_digest IS NOT NULL")
            .contains("<=> BINARY NEW.legacy_alias_digest")
            .contains("SIGNAL SQLSTATE '45000'");
    }

    @Test
    void tombstonesAReleasedLegacyAliasButRestoresItOnlyForTheSameDirectory()
        throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("CREATE TRIGGER trg_v82_directory_alias_update_tombstone")
            .contains("CREATE TRIGGER trg_v82_directory_alias_delete_tombstone")
            .contains("INSERT IGNORE INTO data_legacy_directory_identity_tombstones")
            .contains("OLD.legacy_alias_digest")
            .contains("NEW.status <> 'ACTIVE'")
            .contains("NEW.deleted <> 0")
            .contains("NEW.delete_token <> 0")
            .contains("DELETE FROM data_legacy_directory_identity_tombstones")
            .contains("alias_digest = NEW.legacy_alias_digest")
            .contains("original_directory_id = NEW.id");
    }

    private static int count(String source, String token) {
        return source.split(java.util.regex.Pattern.quote(token), -1).length - 1;
    }
}
