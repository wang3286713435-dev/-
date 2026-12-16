package com.zhuoyu.delivery.integration.collaboration.modelevents;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.collaboration.model.CollaborationModelActivityGateway;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class CollaborationModelActivityLedgerTest {
    @Test
    void scopesTheLedgerAndKeepsActiveJobsAheadOfNewerTerminalRows() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(ds);
        var store = new CollaborationModelActivity(new NamedParameterJdbcTemplate(ds), "a".repeat(64));
        for (String sql : List.of(
            "CREATE TABLE visualization_bim_lw_jobs(id BIGINT, job_key VARCHAR, status VARCHAR, updated_at TIMESTAMP,"
                + " project_id BIGINT, requested_by_user_id BIGINT, priority_class VARCHAR, request_origin VARCHAR,"
                + " source_mime_type VARCHAR, model_id BIGINT, file_id BIGINT, revision_id BIGINT,"
                + " source_revision_object_id BIGINT, source_object_version_id BIGINT, target_generation BIGINT)",
            "CREATE TABLE visualization_bim_lw_attempts(id BIGINT, job_id BIGINT, attempt_no INT, status VARCHAR,"
                + " active_job_id BIGINT, progress_updated_at TIMESTAMP, progress_basis_points INT)",
            "CREATE TABLE visualization_bim_lw_rollout_admissions(job_id BIGINT, project_id BIGINT, model_id BIGINT,"
                + " file_id BIGINT, revision_id BIGINT, source_revision_object_id BIGINT, source_object_version_id BIGINT,"
                + " target_generation BIGINT, cohort_id BIGINT, cohort_version BIGINT)",
            "CREATE TABLE visualization_bim_lw_rollout_cohorts(id BIGINT, cohort_version BIGINT, cohort_key VARCHAR)",
            "CREATE TABLE visualization_bim_lw_ready_pointers(current_artifact_set_id BIGINT, project_id BIGINT,"
                + " model_id BIGINT, file_id BIGINT, revision_id BIGINT, source_object_version_id BIGINT,"
                + " current_target_generation BIGINT, readiness_level VARCHAR)",
            "CREATE TABLE visualization_bim_lw_artifact_sets(id BIGINT, status VARCHAR, attempt_id BIGINT, job_id BIGINT)"
        )) jdbc.execute(sql);
        var timestamp = Timestamp.from(Instant.parse("2026-11-26T06:00:00Z"));
        jdbc.update("INSERT INTO visualization_bim_lw_rollout_cohorts VALUES (1,2,?)", "a".repeat(64));
        put(jdbc, 1, 842, 81, "RUNNING", timestamp, 1);
        jdbc.update("INSERT INTO visualization_bim_lw_attempts VALUES (1,1,1,'RUNNING',1,?,1200)", timestamp);
        for (int i = 2; i < 24; i++) put(jdbc, i, 842, 81, "FINAL_FAILED", Timestamp.from(timestamp.toInstant().plusSeconds(i)), 1);
        put(jdbc, 24, 842, 82, "RUNNING", timestamp, 1);
        put(jdbc, 25, 844, 81, "RUNNING", timestamp, 1);
        put(jdbc, 26, 842, 81, "RUNNING", timestamp, 2);
        put(jdbc, 27, 842, 81, "READY", timestamp, 1);

        var page = store.list(81, 842, 20);
        assertThat(page.items()).hasSize(20);
        assertThat(page.items().getFirst().status()).isEqualTo("RUNNING");
        assertThat(page.items().getFirst().progressPercent()).isEqualTo(12);
        assertThat(page.items().subList(1, 20)).allMatch(item -> item.status().equals("FAILED"));
        assertThat(store.list(83, 842, 20).items()).isEmpty();
        assertThat(store.list(81, 844, 20).items()).hasSize(1);
        assertThat(store.list(82, 842, 20).items()).hasSize(1);
        jdbc.update("INSERT INTO visualization_bim_lw_attempts VALUES (2,27,1,'SUCCEEDED',NULL,?,10000)", timestamp);
        jdbc.update("INSERT INTO visualization_bim_lw_artifact_sets VALUES (1,'READY',2,27)");
        jdbc.update("INSERT INTO visualization_bim_lw_ready_pointers VALUES (1,842,27,27,27,27,1,'VISUAL')");
        jdbc.update("DELETE FROM visualization_bim_lw_jobs WHERE status='FINAL_FAILED'");
        assertThat(store.list(81, 842, 20).items()).extracting(CollaborationModelActivityGateway.Item::status)
            .containsExactly("RUNNING", "READY");
    }

    @Test
    void unifiedQueueCombinesFileUploadsFileTasksAndModelJobs() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(ds);
        var store = new CollaborationModelActivity(new NamedParameterJdbcTemplate(ds), "b".repeat(64));
        for (String sql : List.of(
            "CREATE TABLE visualization_bim_lw_jobs(id BIGINT, job_key VARCHAR, status VARCHAR, updated_at TIMESTAMP,"
                + " project_id BIGINT, requested_by_user_id BIGINT, priority_class VARCHAR, request_origin VARCHAR,"
                + " source_mime_type VARCHAR, model_id BIGINT, file_id BIGINT, revision_id BIGINT,"
                + " source_revision_object_id BIGINT, source_object_version_id BIGINT, target_generation BIGINT)",
            "CREATE TABLE visualization_bim_lw_attempts(id BIGINT, job_id BIGINT, attempt_no INT, status VARCHAR,"
                + " active_job_id BIGINT, progress_updated_at TIMESTAMP, progress_basis_points INT)",
            "CREATE TABLE visualization_bim_lw_rollout_admissions(job_id BIGINT, project_id BIGINT, model_id BIGINT,"
                + " file_id BIGINT, revision_id BIGINT, source_revision_object_id BIGINT, source_object_version_id BIGINT,"
                + " target_generation BIGINT, cohort_id BIGINT, cohort_version BIGINT)",
            "CREATE TABLE visualization_bim_lw_rollout_cohorts(id BIGINT, cohort_version BIGINT, cohort_key VARCHAR)",
            "CREATE TABLE visualization_bim_lw_ready_pointers(current_artifact_set_id BIGINT, project_id BIGINT,"
                + " model_id BIGINT, file_id BIGINT, revision_id BIGINT, source_object_version_id BIGINT,"
                + " current_target_generation BIGINT, readiness_level VARCHAR)",
            "CREATE TABLE visualization_bim_lw_artifact_sets(id BIGINT, status VARCHAR, attempt_id BIGINT, job_id BIGINT)",
            "CREATE TABLE data_file_upload_sessions(id VARCHAR, project_id BIGINT, user_id BIGINT, status VARCHAR, updated_at TIMESTAMP)",
            "CREATE TABLE data_file_upload_entries(id BIGINT, session_id VARCHAR, entry_ordinal INT, original_name VARCHAR,"
                + " state VARCHAR, part_count INT, failure_message VARCHAR, updated_at TIMESTAMP)",
            "CREATE TABLE data_file_upload_parts(id BIGINT, entry_id BIGINT, status VARCHAR)",
            "CREATE TABLE data_collaboration_file_tasks(id BIGINT, task_uuid VARCHAR, project_id BIGINT, task_type VARCHAR,"
                + " action_code VARCHAR, requested_by BIGINT, target_name VARCHAR, state VARCHAR, progress_current BIGINT,"
                + " progress_total BIGINT, failure_message VARCHAR, requested_at TIMESTAMP, updated_at TIMESTAMP)"
        )) jdbc.execute(sql);
        var recent = Timestamp.from(Instant.now().minusSeconds(60));
        jdbc.update("INSERT INTO data_file_upload_sessions VALUES ('sess-1', 844, 81, 'UPLOADING', ?)", recent);
        jdbc.update("INSERT INTO data_file_upload_entries VALUES (10, 'sess-1', 1, 'demo.ifc', 'UPLOADING', 4, NULL, ?)", recent);
        jdbc.update("INSERT INTO data_file_upload_parts VALUES (1, 10, 'STORED'), (2, 10, 'STORED')");
        jdbc.update("INSERT INTO data_collaboration_file_tasks VALUES (1, 'task-zip-1', 844, 'ZIP', NULL, 81, 'docs.zip', 'RUNNING', 3, 10, NULL, ?, ?)", recent, recent);
        jdbc.update("INSERT INTO visualization_bim_lw_rollout_cohorts VALUES (1, 2, ?)", "b".repeat(64));
        put(jdbc, 1, 844, 81, "RUNNING", Timestamp.from(Instant.now().minusSeconds(120)), 1);

        var unified = store.list(81, 844, 20);
        assertThat(unified.items()).hasSize(3);
        assertThat(unified.items()).extracting(CollaborationModelActivityGateway.Item::id)
            .containsExactlyInAnyOrder("fup_sess-1:1", "ftask_task-zip-1", unified.items().stream()
                .filter(i -> i.id().startsWith("bimact_")).findFirst().orElseThrow().id());

        var fileOnly = store.listFileQueue(81, 844, 20);
        assertThat(fileOnly.items()).extracting(CollaborationModelActivityGateway.Item::id)
            .containsExactlyInAnyOrder("fup_sess-1:1", "ftask_task-zip-1");
        assertThat(fileOnly.items()).extracting(CollaborationModelActivityGateway.Item::progressPercent)
            .containsExactlyInAnyOrder(50, 30);
    }

    private static void put(JdbcTemplate jdbc, int id, int project, int owner, String status, Timestamp updated, int admissionGeneration) {
        jdbc.update("INSERT INTO visualization_bim_lw_jobs VALUES (?, ?, ?, ?, ?, ?, 'MANUAL_HIGH', 'MANUAL',"
            + " 'application/ifc', ?, ?, ?, ?, ?, 1)", id, "job-" + id, status, updated, project, owner, id, id, id, id, id);
        jdbc.update("INSERT INTO visualization_bim_lw_rollout_admissions VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, 2)",
            id, project, id, id, id, id, id, admissionGeneration);
    }
}
