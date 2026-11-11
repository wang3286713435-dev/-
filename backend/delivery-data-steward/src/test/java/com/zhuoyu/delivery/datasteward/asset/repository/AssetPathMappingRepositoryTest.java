package com.zhuoyu.delivery.datasteward.asset.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class AssetPathMappingRepositoryTest {

    @Test
    void temporaryWorkspaceAndManagedIntakeAreBothExcludedFromLegacyPatrol() {
        NamedParameterJdbcTemplate jdbc = testDatabase();
        JdbcTemplate schema = jdbc.getJdbcTemplate();
        Instant dueAt = Instant.parse("2026-11-11T00:00:00Z");
        for (long project = 1; project <= 3; project++) {
            insertProject(schema, project, "P" + project, "Workspace " + project,
                project == 1 ? "TEMPORARY" : "FORMAL");
            insertMapping(schema, project + 10, project, "/isolated/p" + project);
            insertPendingBinding(schema, project + 10, project, dueAt);
        }
        schema.update("INSERT INTO data_nas_initialization_runs(run_handle,project_id,status) VALUES ('managed',2,'PAUSED')");
        AssetPathMappingRepository repository = new AssetPathMappingRepository(jdbc);

        assertThat(repository.listEnabledPatrolMappings(10, dueAt, dueAt))
            .extracting(row -> row.id()).containsExactly(13L);
        assertThat(repository.listStabilityFollowUpMappings(10, dueAt, dueAt, dueAt))
            .extracting(row -> row.id()).containsExactly(13L);
    }

    @Test
    void selectsDueProductionStabilityFollowUpsAndExcludesSampleProjects() {
        NamedParameterJdbcTemplate jdbc = testDatabase();
        JdbcTemplate schema = jdbc.getJdbcTemplate();
        insertProject(schema, 1L, "P1", "Production project", "FORMAL");
        insertProject(schema, 2L, "P2", "Sample project", "SAMPLE");
        insertProject(schema, 3L, "P3", "巡检测试项目", "FORMAL");
        insertMapping(schema, 11L, 1L, "/nas/p1");
        insertMapping(schema, 12L, 2L, "/nas/p2");
        insertMapping(schema, 13L, 3L, "/nas/p3");
        Instant dueAt = Instant.parse("2026-08-04T00:00:00Z");
        insertPendingBinding(schema, 11L, 1L, dueAt);
        insertPendingBinding(schema, 12L, 2L, dueAt);
        insertPendingBinding(schema, 13L, 3L, dueAt);

        var rows = new AssetPathMappingRepository(jdbc).listStabilityFollowUpMappings(
            10,
            dueAt.plusSeconds(300),
            dueAt.plusSeconds(300),
            dueAt.minusSeconds(300)
        );

        assertThat(rows).extracting(row -> row.id()).containsExactly(11L);
    }

    @Test
    void stalePendingScanDoesNotBlockPatrolButFreshPendingScanDoes() {
        NamedParameterJdbcTemplate jdbc = testDatabase();
        JdbcTemplate schema = jdbc.getJdbcTemplate();
        insertProject(schema, 1L, "P1", "Production project", "FORMAL");
        insertMapping(schema, 11L, 1L, "/nas/p1");
        Instant now = Instant.parse("2026-08-10T12:00:00Z");
        insertScan(schema, 1L, "/nas/p1", "PENDING", now.minusSeconds(7_200));

        AssetPathMappingRepository repository = new AssetPathMappingRepository(jdbc);
        var staleRows = repository.listEnabledPatrolMappings(
            10, now.minusSeconds(900), now.minusSeconds(1_800));

        assertThat(staleRows).extracting(row -> row.id()).containsExactly(11L);

        schema.update("""
            UPDATE data_asset_scan_tasks
            SET status = 'FAILED', failure_reason = 'SCAN_LEASE_EXPIRED',
                completed_at = ?, updated_at = ?
            """, Timestamp.from(now), Timestamp.from(now));
        var recoveredRows = repository.listEnabledPatrolMappings(
            10, now.minusSeconds(900), now.minusSeconds(1_800));

        assertThat(recoveredRows).extracting(row -> row.id()).containsExactly(11L);

        schema.update("DELETE FROM data_asset_scan_tasks");
        insertScan(schema, 1L, "/nas/p1", "RUNNING", now.minusSeconds(60));

        var freshRows = repository.listEnabledPatrolMappings(
            10, now.minusSeconds(900), now.minusSeconds(1_800));

        assertThat(freshRows).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"QUEUED", "RUNNING", "PAUSING", "PAUSED"})
    void intakeOwnershipExcludesBothPatrolSelectorsWithoutBlockingAnotherProject(String status) {
        NamedParameterJdbcTemplate jdbc = testDatabase();
        JdbcTemplate schema = jdbc.getJdbcTemplate();
        Instant dueAt = Instant.parse("2026-08-04T00:00:00Z");
        for (long project = 1; project <= 2; project++) {
            insertProject(schema, project, "P" + project, "Production project " + project, "FORMAL");
            insertMapping(schema, project + 10, project, "/nas/p" + project);
            insertPendingBinding(schema, project + 10, project, dueAt);
        }
        schema.update("INSERT INTO data_nas_initialization_runs(run_handle,project_id,status) VALUES ('owned',1,?)", status);
        AssetPathMappingRepository repository = new AssetPathMappingRepository(jdbc);
        assertThat(repository.listEnabledPatrolMappings(10, dueAt, dueAt)).extracting(row -> row.id()).containsExactly(12L);
        assertThat(repository.listStabilityFollowUpMappings(10, dueAt, dueAt, dueAt)).extracting(row -> row.id()).containsExactly(12L);

        schema.update("UPDATE data_nas_initialization_runs SET status='COMPLETED' WHERE run_handle='owned'");
        assertThat(repository.listEnabledPatrolMappings(10, dueAt, dueAt)).extracting(row -> row.id()).containsExactly(11L, 12L);
        assertThat(repository.listStabilityFollowUpMappings(10, dueAt, dueAt, dueAt)).extracting(row -> row.id()).containsExactly(11L, 12L);
    }

    private static NamedParameterJdbcTemplate testDatabase() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:path-mapping-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa",
            ""
        );
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
            CREATE TABLE data_nas_initialization_runs (
                run_handle VARCHAR(40) PRIMARY KEY,
                project_id BIGINT NOT NULL,
                status VARCHAR(24) NOT NULL,
                active_project_id BIGINT GENERATED ALWAYS AS (
                    CASE WHEN status IN ('QUEUED','RUNNING','PAUSING','PAUSED') THEN project_id ELSE NULL END
                ),
                UNIQUE(active_project_id)
            )
            """);
        jdbc.execute("""
            CREATE TABLE core_projects (
                id BIGINT PRIMARY KEY,
                code VARCHAR(64) NOT NULL,
                name VARCHAR(255) NOT NULL,
                status VARCHAR(32),
                asset_status VARCHAR(32),
                asset_source VARCHAR(32),
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.execute("""
            CREATE TABLE data_asset_project_path_mappings (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                provider_code VARCHAR(32) NOT NULL,
                nas_path VARCHAR(1024) NOT NULL,
                match_strategy VARCHAR(32) NOT NULL,
                enabled TINYINT NOT NULL DEFAULT 1,
                sort_order INT NOT NULL DEFAULT 0,
                remark VARCHAR(255),
                last_patrol_attempt_at TIMESTAMP,
                created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.execute("""
            CREATE TABLE data_file_source_bindings (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                mapping_id BIGINT,
                project_id BIGINT NOT NULL,
                source_state VARCHAR(32) NOT NULL,
                content_state VARCHAR(32) NOT NULL,
                stable_observation_count INT NOT NULL DEFAULT 0,
                last_seen_at TIMESTAMP NOT NULL,
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.execute("""
            CREATE TABLE data_asset_scan_tasks (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                root_path VARCHAR(1024) NOT NULL,
                status VARCHAR(32) NOT NULL,
                started_at TIMESTAMP,
                completed_at TIMESTAMP,
                failure_reason VARCHAR(128),
                created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        return new NamedParameterJdbcTemplate(dataSource);
    }

    private static void insertProject(JdbcTemplate jdbc, Long id, String code, String name, String assetSource) {
        jdbc.update("""
            INSERT INTO core_projects (id, code, name, status, asset_status, asset_source, deleted)
            VALUES (?, ?, ?, 'ACTIVE', 'ACTIVE', ?, 0)
            """, id, code, name, assetSource);
    }

    private static void insertMapping(JdbcTemplate jdbc, Long id, Long projectId, String path) {
        jdbc.update("""
            INSERT INTO data_asset_project_path_mappings (
                id, project_id, provider_code, nas_path, match_strategy, enabled, sort_order, deleted
            ) VALUES (?, ?, 'NAS', ?, 'PREFIX', 1, 0, 0)
            """, id, projectId, path);
    }

    private static void insertPendingBinding(JdbcTemplate jdbc, Long mappingId, Long projectId, Instant lastSeenAt) {
        jdbc.update("""
            INSERT INTO data_file_source_bindings (
                mapping_id, project_id, source_state, content_state,
                stable_observation_count, last_seen_at, deleted
            ) VALUES (?, ?, 'SOURCE_ACTIVE', 'AWAITING_STABILITY', 1, ?, 0)
            """, mappingId, projectId, Timestamp.from(lastSeenAt));
    }

    private static void insertScan(
        JdbcTemplate jdbc,
        Long projectId,
        String rootPath,
        String status,
        Instant updatedAt
    ) {
        jdbc.update("""
            INSERT INTO data_asset_scan_tasks (
                project_id, root_path, status, created_at, updated_at, deleted
            ) VALUES (?, ?, ?, ?, ?, 0)
            """, projectId, rootPath, status, Timestamp.from(updatedAt), Timestamp.from(updatedAt));
    }
}
