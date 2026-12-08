package com.zhuoyu.delivery.integration.collaboration.modelevents;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.util.HexFormat;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** This is a projection of the authoritative ledger, not a second notification database. */
@Service
@ConditionalOnProperty(name = CollaborationModelActivityConfiguration.ENABLED, havingValue = "true")
public class CollaborationModelActivity {
    static final String LIST = """
        SELECT j.job_key, j.status,
               GREATEST(j.updated_at, COALESCE(latest.progress_updated_at, j.updated_at)) AS activity_at,
               CASE WHEN j.status = 'RUNNING' AND latest.active_job_id = j.id
                       THEN latest.progress_basis_points
                    WHEN j.status = 'READY' AND latest.status = 'SUCCEEDED'
                       THEN latest.progress_basis_points END AS progress_basis_points
        FROM visualization_bim_lw_jobs j
        LEFT JOIN visualization_bim_lw_attempts latest ON latest.job_id = j.id AND latest.attempt_no = (
            SELECT MAX(attempt.attempt_no) FROM visualization_bim_lw_attempts attempt WHERE attempt.job_id = j.id
        )
        WHERE j.project_id = :project AND j.requested_by_user_id = :recipient
          AND j.priority_class = 'MANUAL_HIGH' AND j.request_origin = 'MANUAL'
          AND j.source_mime_type = 'application/ifc'
          AND j.status IN ('PENDING','RUNNING','READY','RETRYABLE_FAILED','FINAL_FAILED','CANCELED','SUPERSEDED')
          AND EXISTS (
              SELECT 1
              FROM visualization_bim_lw_rollout_admissions admission
              JOIN visualization_bim_lw_rollout_cohorts cohort
                ON cohort.id = admission.cohort_id AND cohort.cohort_version = admission.cohort_version
              WHERE admission.job_id = j.id AND admission.project_id = j.project_id
                AND admission.model_id = j.model_id AND admission.file_id = j.file_id
                AND admission.revision_id = j.revision_id
                AND admission.source_revision_object_id = j.source_revision_object_id
                AND admission.source_object_version_id = j.source_object_version_id
                AND admission.target_generation = j.target_generation AND cohort.cohort_key = :cohort
          )
          AND (j.status <> 'READY' OR EXISTS (
              SELECT 1
              FROM visualization_bim_lw_ready_pointers pointer
              JOIN visualization_bim_lw_artifact_sets artifact
                ON artifact.id = pointer.current_artifact_set_id AND artifact.status = 'READY'
              JOIN visualization_bim_lw_attempts successful
                ON successful.id = artifact.attempt_id AND successful.job_id = j.id AND successful.status = 'SUCCEEDED'
              WHERE artifact.job_id = j.id AND pointer.project_id = j.project_id AND pointer.model_id = j.model_id
                AND pointer.file_id = j.file_id AND pointer.revision_id = j.revision_id
                AND pointer.source_object_version_id = j.source_object_version_id
                AND pointer.current_target_generation = j.target_generation
                AND pointer.readiness_level = 'VISUAL'
          ))
        ORDER BY (j.status IN ('PENDING','RUNNING')) DESC, activity_at DESC, j.id DESC
        LIMIT :limit
        """;

    private final NamedParameterJdbcTemplate jdbc;
    private final String cohortKey;

    CollaborationModelActivity(NamedParameterJdbcTemplate jdbc,
            @Value("${delivery.bim-lw.mac-manual-route.cohort-key:}") String cohortKey) {
        this.jdbc = jdbc;
        this.cohortKey = cohortKey;
    }

    @Transactional(readOnly = true)
    public Page list(long recipient, long project, int limit) {
        if (recipient <= 0 || project <= 0) {
            throw new IllegalArgumentException("Positive activity scope required");
        }
        if (cohortKey == null || !cohortKey.matches("[0-9a-f]{64}")) return new Page(Long.toString(project), List.of());
        var params = new MapSqlParameterSource("recipient", recipient)
            .addValue("project", project).addValue("cohort", cohortKey)
            .addValue("limit", Math.max(1, Math.min(20, limit)));
        return new Page(Long.toString(project), jdbc.query(LIST, params, (rs, n) -> item(
            recipient, project, rs.getString("job_key"), rs.getString("status"),
            rs.getTimestamp("activity_at"), rs.getObject("progress_basis_points", Integer.class))));
    }

    static Item item(long recipient, long project, String jobKey, String dbStatus, Timestamp when, Integer basisPoints) {
        var state = switch (dbStatus) {
            case "PENDING" -> State.QUEUED;
            case "RUNNING" -> State.RUNNING;
            case "READY" -> State.READY;
            case "RETRYABLE_FAILED", "FINAL_FAILED" -> State.FAILED;
            case "CANCELED", "SUPERSEDED" -> State.CANCELLED;
            default -> throw new IllegalStateException("Unclassified model activity");
        };
        Integer percent = basisPoints != null && basisPoints >= 0 &&
            (basisPoints < 10000 || (basisPoints == 10000 && state == State.READY)) &&
            (state == State.RUNNING || state == State.READY) ? basisPoints / 100 : null;
        return new Item(publicId(recipient, project, jobKey), state.name(), state.title, state.message,
            when.toInstant().toString(), percent);
    }

    private static String publicId(long recipient, long project, String jobKey) {
        try {
            var source = "collab-model-activity:v1:" + recipient + ":" + project + ":" + jobKey;
            return "bimact_" + HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private enum State {
        QUEUED("模型轻量化排队中", "已提交项目模型，正在等待处理。"),
        RUNNING("模型轻量化进行中", "系统正在处理本次提交的模型。"),
        READY("模型轻量化完成", "本次提交的模型已完成轻量化。"),
        FAILED("模型轻量化失败", "本次任务未完成，可在项目模型列表查看状态。"),
        CANCELLED("模型轻量化已停止", "本次轻量化任务已停止。");

        private final String title;
        private final String message;

        State(String title, String message) {
            this.title = title;
            this.message = message;
        }
    }

    public record Item(String id, String status, String title, String message, String updatedAt,
        @JsonInclude(JsonInclude.Include.ALWAYS) Integer progressPercent) {}
    public record Page(String projectId, List<Item> items) {}
}
