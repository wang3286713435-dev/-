package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.app.bimlw.BimLwV2SubmissionProperties;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwDashboard;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwItem;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwItemState;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwSourceFormat;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwSummary;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.PriorityClass;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.RequestOrigin;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Project-scoped read model over the canonical DataHub and BIM-LW ledgers. */
@Component
public class DataHubBimLwV2ProjectDashboardReader {

    private static final int PROGRESS_STALE_AFTER_MS = 120_000;
    private static final String CURSOR_CONTEXT = "bim-lw-project-dashboard";

    private final NamedParameterJdbcTemplate jdbc;
    private final UnifiedFileOpaqueCodec codec;
    private final BimLwV2SubmissionProperties submission;

    public DataHubBimLwV2ProjectDashboardReader(
        NamedParameterJdbcTemplate jdbc,
        UnifiedFileOpaqueCodec codec,
        BimLwV2SubmissionProperties submission
    ) {
        this.jdbc = jdbc;
        this.codec = codec;
        this.submission = submission;
    }

    @Transactional(readOnly = true)
    public ProjectBimLwDashboard read(
        long projectId,
        String cursor,
        int pageSize,
        Set<ModelPreviewAction> grantedActions
    ) {
        Workspace workspace = requireWorkspace(projectId);
        int offset = decodeOffset(workspace.namespace(), cursor);
        List<ProjectBimLwItem> all = jdbc.query(
            dashboardSql(),
            new MapSqlParameterSource("projectId", projectId),
            (row, rowNumber) -> mapItem(
                projectId,
                workspace,
                Map.ofEntries(
                    nullable("file_id", row.getObject("file_id")),
                    nullable("asset_uuid", row.getObject("asset_uuid")),
                    nullable("file_name", row.getObject("file_name")),
                    nullable("file_kind", row.getObject("file_kind")),
                    nullable("file_mime_type", row.getObject("file_mime_type")),
                    nullable("process_status", row.getObject("process_status")),
                    nullable("source_state", row.getObject("source_state")),
                    nullable("revision_id", row.getObject("revision_id")),
                    nullable("revision_name", row.getObject("revision_name")),
                    nullable("revision_mime_type", row.getObject("revision_mime_type")),
                    nullable("revision_status", row.getObject("revision_status")),
                    nullable("revision_checksum", row.getObject("revision_checksum")),
                    nullable("revision_size_bytes", row.getObject("revision_size_bytes")),
                    nullable("revision_object_id", row.getObject("revision_object_id")),
                    nullable("object_version_id", row.getObject("object_version_id")),
                    nullable("version_checksum", row.getObject("version_checksum")),
                    nullable("version_size_bytes", row.getObject("version_size_bytes")),
                    nullable("version_storage_state", row.getObject("version_storage_state")),
                    nullable("version_active", row.getObject("version_active")),
                    nullable("storage_object_id", row.getObject("storage_object_id")),
                    nullable("object_provider", row.getObject("object_provider")),
                    nullable("object_checksum", row.getObject("object_checksum")),
                    nullable("object_size_bytes", row.getObject("object_size_bytes")),
                    nullable("object_storage_state", row.getObject("object_storage_state")),
                    nullable("model_id", row.getObject("model_id")),
                    nullable("job_id", row.getObject("job_id")),
                    nullable("job_status", row.getObject("job_status")),
                    nullable("priority_class", row.getObject("priority_class")),
                    nullable("request_origin", row.getObject("request_origin")),
                    nullable("first_queued_at", row.getTimestamp("first_queued_at")),
                    nullable("queue_position", row.getObject("queue_position")),
                    nullable("job_updated_at", row.getTimestamp("job_updated_at")),
                    nullable("attempt_status", row.getObject("attempt_status")),
                    nullable("attempt_updated_at", row.getTimestamp("attempt_updated_at")),
                    nullable("failure_code", row.getObject("failure_code")),
                    nullable("ready_id", row.getObject("ready_id")),
                    nullable("admission_status", row.getObject("admission_status")),
                    nullable("cohort_status", row.getObject("cohort_status")),
                    nullable("project_rollout_status", row.getObject("project_rollout_status"))
                ),
                grantedActions
            )
        );
        ProjectBimLwSummary summary = summarize(all);
        int safeOffset = Math.min(offset, all.size());
        int end = Math.min(safeOffset + pageSize, all.size());
        boolean hasMore = end < all.size();
        String next = hasMore
            ? codec.cursor(workspace.namespace(), CURSOR_CONTEXT, end)
            : null;
        return new ProjectBimLwDashboard(
            Long.toString(projectId), summary,
            List.copyOf(all.subList(safeOffset, end)), next, hasMore
        );
    }

    private int decodeOffset(String namespace, String cursor) {
        if (cursor == null || cursor.isBlank()) return 0;
        try {
            return codec.cursorOffset(namespace, CURSOR_CONTEXT, cursor);
        } catch (IllegalArgumentException invalid) {
            throw new BusinessException(
                "BIM_LW_DASHBOARD_CURSOR_INVALID",
                "轻量化列表游标无效或已过期",
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private Workspace requireWorkspace(long projectId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT workspace.namespace_key, workspace.storage_mode
            FROM data_project_storage_workspaces workspace
            JOIN core_projects project
              ON project.id = workspace.project_id
             AND project.deleted = 0
             AND UPPER(COALESCE(project.status, 'ACTIVE')) = 'ACTIVE'
            WHERE workspace.project_id = :projectId
              AND workspace.deleted = 0
              AND workspace.delete_token = 0
            LIMIT 2
            """, new MapSqlParameterSource("projectId", projectId));
        if (rows.size() != 1) throw notFound();
        String namespace = text(rows.getFirst(), "namespace_key");
        String mode = text(rows.getFirst(), "storage_mode");
        if (namespace == null || mode == null) throw notFound();
        return new Workspace(
            namespace,
            "OBJECT_PRIMARY".equalsIgnoreCase(mode)
                ? FileDirectoryIdentityMode.CANONICAL
                : FileDirectoryIdentityMode.LEGACY_HYBRID
        );
    }

    private ProjectBimLwItem mapItem(
        long projectId,
        Workspace workspace,
        Map<String, Object> row,
        Set<ModelPreviewAction> grantedActions
    ) {
        long fileId = positive(row.get("file_id"));
        Long revisionId = nullablePositive(row.get("revision_id"));
        Long modelId = nullablePositive(row.get("model_id"));
        Long jobId = nullablePositive(row.get("job_id"));
        String name = firstText(text(row, "revision_name"), text(row, "file_name"));
        ProjectBimLwSourceFormat format = format(name);
        boolean exact = format == ProjectBimLwSourceFormat.IFC && exactSource(row);
        String effectiveJobStatus = effectiveStatus(
            text(row, "job_status"), text(row, "attempt_status")
        );
        boolean admitted = "APPROVED".equals(text(row, "admission_status"))
            && "APPROVED".equals(text(row, "cohort_status"))
            && "ALLOWED".equals(text(row, "project_rollout_status"));
        ProjectBimLwItemState state = state(
            format, exact, present(row.get("ready_id")),
            effectiveJobStatus, admitted, submission.isEnabled()
        );
        String fileHandle = codec.fileHandle(
            text(row, "asset_uuid"), workspace.identityMode()
        );
        String sourceRevisionHandle = revisionId == null ? null
            : codec.revisionHandle(
                workspace.namespace(), revisionId, workspace.identityMode()
            );
        String modelHandle = modelId == null || revisionId == null ? null
            : codec.modelHandle(projectId, modelId, fileId, revisionId);
        String modelRevisionHandle = modelId == null || revisionId == null ? null
            : codec.modelRevisionHandle(projectId, modelId, revisionId);
        String jobHandle = jobId == null || revisionId == null ? null
            : codec.modelJobHandle(projectId, jobId, fileId, revisionId);
        boolean active = state == ProjectBimLwItemState.QUEUED
            || state == ProjectBimLwItemState.RUNNING;
        boolean failed = state == ProjectBimLwItemState.FAILED;
        boolean queued = state == ProjectBimLwItemState.QUEUED
            || state == ProjectBimLwItemState.QUEUE_PAUSED;
        Instant firstQueuedAt = queued ? instant(row.get("first_queued_at")) : null;
        return new ProjectBimLwItem(
            fileHandle,
            name,
            format,
            sourceRevisionHandle,
            safeChecksum(text(row, "revision_checksum")),
            value(row.get("revision_size_bytes")),
            state,
            modelHandle,
            modelRevisionHandle,
            jobHandle,
            active ? phase(effectiveJobStatus) : null,
            null,
            null,
            null,
            null,
            null,
            active ? latestInstant(row) : null,
            active ? PROGRESS_STALE_AFTER_MS : null,
            failed ? safeFailureCode(text(row, "failure_code")) : null,
            failed ? "模型轻量化失败，可在确认来源版本后重试" : null,
            allowedActions(state, grantedActions),
            queued ? integerValue(row.get("queue_position")) : null,
            queued ? PriorityClass.valueOf(text(row, "priority_class")) : null,
            queued ? RequestOrigin.valueOf(text(row, "request_origin")) : null,
            firstQueuedAt,
            queued ? Math.max(0L, Duration.between(firstQueuedAt, Instant.now()).toSeconds()) : null
        );
    }

    static ProjectBimLwItemState state(
        ProjectBimLwSourceFormat format,
        boolean exact,
        boolean ready,
        String jobStatus,
        boolean admitted,
        boolean submissionEnabled
    ) {
        if (format == ProjectBimLwSourceFormat.RVT) {
            return ProjectBimLwItemState.UNSUPPORTED;
        }
        if (!exact) return ProjectBimLwItemState.SOURCE_NOT_READY;
        if (ready) return ProjectBimLwItemState.READY;
        if (jobStatus == null) {
            return submissionEnabled
                ? ProjectBimLwItemState.NOT_LIGHTWEIGHTED
                : ProjectBimLwItemState.QUEUE_PAUSED;
        }
        return switch (jobStatus) {
            case "PENDING", "QUEUED" -> admitted
                ? ProjectBimLwItemState.QUEUED
                : ProjectBimLwItemState.QUEUE_PAUSED;
            case "RUNNING", "VALIDATING", "PUBLISHING", "OUTCOME_UNKNOWN" ->
                ProjectBimLwItemState.RUNNING;
            case "RETRYABLE_FAILED", "FINAL_FAILED", "FAILED", "CANCELED" ->
                ProjectBimLwItemState.FAILED;
            default -> ProjectBimLwItemState.SOURCE_NOT_READY;
        };
    }

    private static Set<ModelPreviewAction> allowedActions(
        ProjectBimLwItemState state,
        Set<ModelPreviewAction> granted
    ) {
        ModelPreviewAction required = switch (state) {
            case READY -> ModelPreviewAction.VIEW_MODEL;
            case NOT_LIGHTWEIGHTED -> ModelPreviewAction.SUBMIT_LIGHTWEIGHT;
            case FAILED -> ModelPreviewAction.RETRY_LIGHTWEIGHT;
            default -> null;
        };
        return required != null && granted.contains(required)
            ? Set.of(required)
            : Set.of();
    }

    private static ProjectBimLwSummary summarize(List<ProjectBimLwItem> items) {
        long ifc = 0, rvt = 0, ready = 0, queued = 0, running = 0;
        long failed = 0, notLightweighted = 0, sourceNotReady = 0;
        for (ProjectBimLwItem item : items) {
            if (item.sourceFormat() == ProjectBimLwSourceFormat.IFC) ifc++; else rvt++;
            switch (item.state()) {
                case READY -> ready++;
                case QUEUED -> queued++;
                case RUNNING -> running++;
                case FAILED -> failed++;
                case NOT_LIGHTWEIGHTED -> notLightweighted++;
                case SOURCE_NOT_READY, UNSUPPORTED -> sourceNotReady++;
                case QUEUE_PAUSED -> {
                    if (item.jobId() == null) notLightweighted++; else queued++;
                }
            }
        }
        return new ProjectBimLwSummary(
            ifc, rvt, ready, queued, running, failed,
            notLightweighted, sourceNotReady
        );
    }

    private static boolean exactSource(Map<String, Object> row) {
        String checksum = normalizeChecksum(text(row, "revision_checksum"));
        Long size = nullablePositive(row.get("revision_size_bytes"));
        return nullablePositive(row.get("revision_id")) != null
            && nullablePositive(row.get("revision_object_id")) != null
            && nullablePositive(row.get("object_version_id")) != null
            && nullablePositive(row.get("storage_object_id")) != null
            && "READY".equalsIgnoreCase(text(row, "revision_status"))
            && "PROCESSED".equalsIgnoreCase(text(row, "process_status"))
            && "SOURCE_ACTIVE".equalsIgnoreCase(text(row, "source_state"))
            && "OBJECT_STORED".equalsIgnoreCase(text(row, "version_storage_state"))
            && "OBJECT_STORED".equalsIgnoreCase(text(row, "object_storage_state"))
            && "MINIO".equalsIgnoreCase(text(row, "object_provider"))
            && value(row.get("version_active")) == 1L
            && checksum != null && checksum.matches("[0-9a-f]{64}")
            && checksum.equals(normalizeChecksum(text(row, "version_checksum")))
            && checksum.equals(normalizeChecksum(text(row, "object_checksum")))
            && size != null
            && size.equals(nullablePositive(row.get("version_size_bytes")))
            && size.equals(nullablePositive(row.get("object_size_bytes")));
    }

    private static String dashboardSql() {
        return """
            SELECT file.id AS file_id, file.asset_uuid,
                   file.original_name AS file_name, file.file_kind,
                   file.mime_type AS file_mime_type,
                   file.process_status, file.source_state,
                   revision.id AS revision_id,
                   revision.original_name AS revision_name,
                   revision.mime_type AS revision_mime_type,
                   revision.status AS revision_status,
                   revision.checksum AS revision_checksum,
                   revision.size_bytes AS revision_size_bytes,
                   binding.id AS revision_object_id,
                   version.id AS object_version_id,
                   version.checksum AS version_checksum,
                   version.size_bytes AS version_size_bytes,
                   version.storage_state AS version_storage_state,
                   version.active AS version_active,
                   object.id AS storage_object_id,
                   object.provider AS object_provider,
                   object.checksum AS object_checksum,
                   object.size_bytes AS object_size_bytes,
                   object.storage_state AS object_storage_state,
                   model.id AS model_id,
                   job.id AS job_id, job.status AS job_status,
                   job.priority_class, job.request_origin, job.first_queued_at,
                   CASE WHEN job.status = 'PENDING' THEN (
                       SELECT COUNT(*) + 1
                       FROM visualization_bim_lw_jobs queued_job
                       WHERE queued_job.project_id = file.project_id
                         AND queued_job.status = 'PENDING'
                         AND (
                             queued_job.priority_rank < job.priority_rank
                             OR (
                                 queued_job.priority_rank = job.priority_rank
                                 AND queued_job.first_queued_at < job.first_queued_at
                             )
                             OR (
                                 queued_job.priority_rank = job.priority_rank
                                 AND queued_job.first_queued_at = job.first_queued_at
                                 AND queued_job.id < job.id
                             )
                         )
                   ) ELSE NULL END AS queue_position,
                   job.updated_at AS job_updated_at,
                   attempt.status AS attempt_status,
                   attempt.updated_at AS attempt_updated_at,
                   attempt.failure_code,
                   ready.id AS ready_id,
                   admission.status AS admission_status,
                   cohort.status AS cohort_status,
                   rollout_project.status AS project_rollout_status
            FROM data_file_resources file
            LEFT JOIN data_file_revisions revision
              ON revision.project_id = file.project_id
             AND revision.file_id = file.id
             AND revision.id = file.current_revision_id
            LEFT JOIN data_file_revision_objects binding
              ON binding.project_id = revision.project_id
             AND binding.file_id = revision.file_id
             AND binding.revision_id = revision.id
             AND binding.current_read = 1
             AND binding.retired_at IS NULL
            LEFT JOIN data_file_object_versions version
              ON version.file_id = file.id
             AND version.id = binding.object_version_id
             AND version.deleted = 0 AND version.delete_token = 0
            LEFT JOIN data_storage_objects object
              ON object.id = version.storage_object_id
             AND object.deleted = 0 AND object.delete_token = 0
            LEFT JOIN (
                SELECT candidate.project_id, candidate.model_file_id,
                       candidate.published_revision_id,
                       MIN(candidate.id) AS model_id,
                       COUNT(*) AS model_count
                FROM data_model_integrations candidate
                WHERE candidate.deleted = 0
                  AND candidate.delete_token = 0
                  AND candidate.archived_at IS NULL
                GROUP BY candidate.project_id, candidate.model_file_id,
                         candidate.published_revision_id
            ) model_scope
              ON model_scope.project_id = file.project_id
             AND model_scope.model_file_id = file.id
             AND model_scope.published_revision_id = revision.id
            LEFT JOIN data_model_integrations model
              ON model.id = model_scope.model_id
             AND model_scope.model_count = 1
            LEFT JOIN visualization_bim_lw_jobs job
              ON job.id = (
                  SELECT candidate.id
                  FROM visualization_bim_lw_jobs candidate
                  WHERE candidate.project_id = file.project_id
                    AND candidate.model_id = model.id
                    AND candidate.file_id = file.id
                    AND candidate.revision_id = revision.id
                    AND candidate.source_revision_object_id = binding.id
                    AND candidate.source_object_version_id = version.id
                    AND candidate.source_checksum = revision.checksum
                    AND candidate.source_size_bytes = revision.size_bytes
                    AND candidate.desired_profile = 'BIM_VIEW'
                    AND candidate.status <> 'SUPERSEDED'
                  ORDER BY candidate.target_generation DESC, candidate.id DESC
                  LIMIT 1
              )
            LEFT JOIN visualization_bim_lw_attempts attempt
              ON attempt.job_id = job.id
             AND attempt.attempt_no = (
                 SELECT MAX(numbered.attempt_no)
                 FROM visualization_bim_lw_attempts numbered
                 WHERE numbered.job_id = job.id
             )
            LEFT JOIN visualization_bim_lw_rollout_admissions admission
              ON admission.job_id = job.id
            LEFT JOIN visualization_bim_lw_rollout_cohorts cohort
              ON cohort.id = admission.cohort_id
             AND cohort.cohort_version = admission.cohort_version
            LEFT JOIN visualization_bim_lw_rollout_cohort_projects rollout_project
              ON rollout_project.cohort_id = admission.cohort_id
             AND rollout_project.cohort_version = admission.cohort_version
             AND rollout_project.project_id = file.project_id
            LEFT JOIN visualization_bim_lw_ready_pointers ready
              ON ready.project_id = file.project_id
             AND ready.model_id = model.id
             AND ready.file_id = file.id
             AND ready.revision_id = revision.id
             AND ready.source_object_version_id = version.id
             AND ready.desired_profile = 'BIM_VIEW'
             AND ready.readiness_level = 'VISUAL'
            WHERE file.project_id = :projectId
              AND file.deleted = 0 AND file.delete_token = 0
              AND file.logical_quarantine_record_id IS NULL
              AND UPPER(COALESCE(file.file_kind, '')) = 'MODEL'
              AND (
                  LOWER(COALESCE(revision.original_name, file.original_name)) LIKE '%.ifc'
                  OR LOWER(COALESCE(revision.original_name, file.original_name)) LIKE '%.rvt'
              )
              AND UPPER(COALESCE(file.process_status, 'ACTIVE')) NOT IN (
                  'ARCHIVED', 'QUARANTINED', 'DELETED',
                  'DELETE_REQUESTED', 'PENDING_DELETE'
              )
            ORDER BY LOWER(COALESCE(revision.original_name, file.original_name)), file.id
            """;
    }

    private static ProjectBimLwSourceFormat format(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).endsWith(".rvt")
            ? ProjectBimLwSourceFormat.RVT
            : ProjectBimLwSourceFormat.IFC;
    }

    private static String effectiveStatus(String job, String attempt) {
        return "PENDING".equals(job) || attempt == null ? job : attempt;
    }

    private static String phase(String status) {
        return switch (status) {
            case "PENDING", "QUEUED" -> "QUEUED";
            case "RUNNING" -> "CONVERTING";
            case "VALIDATING" -> "VALIDATING";
            case "PUBLISHING", "OUTCOME_UNKNOWN" -> "PUBLISHING_READY";
            default -> throw new IllegalStateException("active BIM-LW status is invalid");
        };
    }

    private static Instant latestInstant(Map<String, Object> row) {
        Object attemptUpdatedAt = row.get("attempt_updated_at");
        Object value = attemptUpdatedAt == null || attemptUpdatedAt == NullValue.INSTANCE
            ? row.get("job_updated_at") : attemptUpdatedAt;
        if (value instanceof Timestamp timestamp) return timestamp.toInstant();
        if (value instanceof Instant instant) return instant;
        throw new IllegalStateException("active BIM-LW task has no persisted progress time");
    }

    private static Instant instant(Object value) {
        if (value instanceof Timestamp timestamp) return timestamp.toInstant();
        if (value instanceof Instant instant) return instant;
        throw new IllegalStateException("queued BIM-LW task has no first queued time");
    }

    private static Integer integerValue(Object value) {
        return value instanceof Number number && number.intValue() > 0
            ? number.intValue() : null;
    }

    private static String safeFailureCode(String code) {
        return code != null && code.matches("[A-Z0-9_]{3,64}")
            ? code : "BIM_LW_PROCESSING_FAILED";
    }

    private static ProjectBimLwSummary emptySummary() {
        return new ProjectBimLwSummary(0, 0, 0, 0, 0, 0, 0, 0);
    }

    private static Map.Entry<String, Object> nullable(String key, Object value) {
        return Map.entry(key, value == null ? NullValue.INSTANCE : value);
    }

    private static String text(Map<String, Object> row, String key) {
        Object value = row.get(key);
        if (value == NullValue.INSTANCE || value == null) return null;
        String normalized = value.toString().trim();
        return normalized.isEmpty() ? null : normalized;
    }

    private static long positive(Object value) {
        Long result = nullablePositive(value);
        if (result == null) throw new IllegalStateException("dashboard identity is invalid");
        return result;
    }

    private static Long nullablePositive(Object value) {
        if (value == NullValue.INSTANCE || value == null) return null;
        return value instanceof Number number && number.longValue() > 0L
            ? number.longValue() : null;
    }

    private static long value(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static boolean present(Object value) {
        return value != null && value != NullValue.INSTANCE;
    }

    private static String firstText(String first, String second) {
        return first == null ? second : first;
    }

    private static String normalizeChecksum(String value) {
        if (value == null) return null;
        String normalized = value.toLowerCase(Locale.ROOT);
        return normalized.startsWith("sha256:")
            ? normalized.substring("sha256:".length()) : normalized;
    }

    private static String safeChecksum(String value) {
        String checksum = normalizeChecksum(value);
        return checksum != null && checksum.matches("[0-9a-f]{64}")
            ? checksum : null;
    }

    private static BusinessException notFound() {
        return new BusinessException(
            "BIM_LW_PROJECT_NOT_FOUND",
            "项目不存在或无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    private enum NullValue { INSTANCE }

    private record Workspace(
        String namespace,
        FileDirectoryIdentityMode identityMode
    ) {}
}
