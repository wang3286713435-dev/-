package com.zhuoyu.delivery.integration.collaboration.modelevents;

import com.zhuoyu.delivery.collaboration.model.CollaborationModelActivityConfiguration;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelActivityGateway;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwLiveProgressTracker;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore.PublicationRecord;
import com.zhuoyu.delivery.visualization.bimlw.preview.TemporaryModelPublicationStore.PublicationStage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** This is a projection of the authoritative ledger, not a second notification database. */
@Service
@ConditionalOnProperty(name = CollaborationModelActivityConfiguration.ENABLED, havingValue = "true")
public class CollaborationModelActivity implements CollaborationModelActivityGateway {
    static final String LIST = """
        SELECT j.id AS job_id, j.job_key, j.status,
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

    static final String LIST_FILE_UPLOADS = """
        SELECT s.id AS session_id,
               s.status AS session_status,
               e.entry_ordinal,
               e.original_name,
               e.state AS entry_state,
               e.part_count,
               e.failure_message,
               GREATEST(COALESCE(e.updated_at, s.updated_at), s.updated_at) AS activity_at,
               COALESCE((
                   SELECT COUNT(*)
                   FROM data_file_upload_parts p
                   WHERE p.entry_id = e.id AND p.status = 'STORED'
               ), 0) AS stored_parts
        FROM data_file_upload_sessions s
        JOIN data_file_upload_entries e ON e.session_id = s.id
        WHERE s.project_id = :project
          AND s.user_id = :recipient
          AND (
              (s.status NOT IN ('CANCELLED', 'EXPIRED')
               AND e.state IN ('PREPARED', 'WAITING_FOR_CONFLICT', 'UPLOADING', 'RETRYING', 'VERIFYING', 'SCANNING', 'COMMITTING'))
              OR COALESCE(e.updated_at, s.updated_at) >= :recentCutoff
          )
        ORDER BY (
            s.status NOT IN ('CANCELLED', 'EXPIRED')
            AND e.state IN ('PREPARED', 'WAITING_FOR_CONFLICT', 'UPLOADING', 'RETRYING', 'VERIFYING', 'SCANNING', 'COMMITTING')
        ) DESC, activity_at DESC, e.id DESC
        LIMIT :limit
        """;

    static final String LIST_FILE_TASKS = """
        SELECT t.task_uuid,
               t.task_type,
               t.action_code,
               t.target_name,
               t.state,
               t.progress_current,
               t.progress_total,
               t.failure_message,
               GREATEST(COALESCE(t.updated_at, t.requested_at), t.requested_at) AS activity_at
        FROM data_collaboration_file_tasks t
        WHERE t.project_id = :project
          AND t.requested_by = :recipient
          AND (
              t.state IN ('PENDING', 'RUNNING')
              OR GREATEST(COALESCE(t.updated_at, t.requested_at), t.requested_at) >= :recentCutoff
          )
        ORDER BY (t.state IN ('PENDING', 'RUNNING')) DESC, activity_at DESC, t.id DESC
        LIMIT :limit
        """;

    private final NamedParameterJdbcTemplate jdbc;
    private final String cohortKey;
    private TemporaryModelPublicationStore publicationStore;
    private BimLwLiveProgressTracker progressTracker;

    @Autowired(required = false)
    public void setPublicationStore(TemporaryModelPublicationStore publicationStore) {
        this.publicationStore = publicationStore;
    }

    @Autowired(required = false)
    public void setProgressTracker(BimLwLiveProgressTracker progressTracker) {
        this.progressTracker = progressTracker;
    }

    @Autowired
    CollaborationModelActivity(NamedParameterJdbcTemplate jdbc,
            @Value("${delivery.bim-lw.mac-manual-route.cohort-key:}") String cohortKey) {
        this.jdbc = jdbc;
        this.cohortKey = cohortKey;
    }

    @Override
    @Transactional(readOnly = true)
    public Page list(long recipient, long project, int limit) {
        if (recipient <= 0 || project <= 0) {
            throw new IllegalArgumentException("Positive activity scope required");
        }
        int safeLimit = Math.max(1, Math.min(20, limit));
        List<Item> combined = new ArrayList<>();
        Set<Long> coveredJobIds = new HashSet<>();

        if (publicationStore != null) {
            List<PublicationRecord> publications = publicationStore.listByProject(project, safeLimit);
            for (PublicationRecord pub : publications) {
                if (pub.createdBy() != recipient || pub.stage() == PublicationStage.EXPIRED) {
                    continue;
                }
                if (pub.bimLwJobId() != null) {
                    coveredJobIds.add(pub.bimLwJobId());
                }
                combined.add(publicationItem(pub, progressTracker));
            }
        }

        if (cohortKey != null && cohortKey.matches("[0-9a-f]{64}")) {
            var params = new MapSqlParameterSource("recipient", recipient)
                .addValue("project", project).addValue("cohort", cohortKey)
                .addValue("limit", safeLimit);
            List<BimJobRow> jobRows = jdbc.query(LIST, params, (rs, n) -> new BimJobRow(
                rs.getObject("job_id", Long.class),
                item(
                    recipient, project, rs.getString("job_key"), rs.getString("status"),
                    rs.getTimestamp("activity_at"), rs.getObject("progress_basis_points", Integer.class)
                )
            ));
            for (BimJobRow row : jobRows) {
                if (row.jobId() != null && coveredJobIds.contains(row.jobId())) {
                    continue;
                }
                combined.add(row.item());
            }
        }

        combined.addAll(queryFileUploadItems(recipient, project, safeLimit));
        combined.addAll(queryFileTaskItems(recipient, project, safeLimit));
        return new Page(Long.toString(project), sortAndLimit(combined, safeLimit));
    }

    @Override
    @Transactional(readOnly = true)
    public Page listFileQueue(long recipient, long project, int limit) {
        if (recipient <= 0 || project <= 0) {
            throw new IllegalArgumentException("Positive activity scope required");
        }
        int safeLimit = Math.max(1, Math.min(20, limit));
        List<Item> combined = new ArrayList<>();
        combined.addAll(queryFileUploadItems(recipient, project, safeLimit));
        combined.addAll(queryFileTaskItems(recipient, project, safeLimit));
        return new Page(Long.toString(project), sortAndLimit(combined, safeLimit));
    }

    private List<Item> queryFileUploadItems(long recipient, long project, int limit) {
        try {
            Timestamp cutoff = Timestamp.from(Instant.now().minus(Duration.ofHours(24)));
            var params = new MapSqlParameterSource("recipient", recipient)
                .addValue("project", project)
                .addValue("recentCutoff", cutoff)
                .addValue("limit", limit);
            return jdbc.query(LIST_FILE_UPLOADS, params, (rs, n) -> fileUploadItem(
                rs.getString("session_id"),
                rs.getString("session_status"),
                rs.getInt("entry_ordinal"),
                rs.getString("original_name"),
                rs.getString("entry_state"),
                rs.getInt("part_count"),
                rs.getInt("stored_parts"),
                rs.getString("failure_message"),
                rs.getTimestamp("activity_at")
            ));
        } catch (DataAccessException ignored) {
            return List.of();
        }
    }

    private List<Item> queryFileTaskItems(long recipient, long project, int limit) {
        try {
            Timestamp cutoff = Timestamp.from(Instant.now().minus(Duration.ofHours(24)));
            var params = new MapSqlParameterSource("recipient", recipient)
                .addValue("project", project)
                .addValue("recentCutoff", cutoff)
                .addValue("limit", limit);
            return jdbc.query(LIST_FILE_TASKS, params, (rs, n) -> fileTaskItem(
                rs.getString("task_uuid"),
                rs.getString("task_type"),
                rs.getString("action_code"),
                rs.getString("target_name"),
                rs.getString("state"),
                rs.getLong("progress_current"),
                rs.getLong("progress_total"),
                rs.getString("failure_message"),
                rs.getTimestamp("activity_at")
            ));
        } catch (DataAccessException ignored) {
            return List.of();
        }
    }

    private static List<Item> sortAndLimit(List<Item> items, int limit) {
        if (items.isEmpty()) {
            return List.of();
        }
        List<Item> sorted = new ArrayList<>(items);
        sorted.sort(Comparator
            .comparing((Item it) -> isActiveStatus(it.status())).reversed()
            .thenComparing(it -> parseInstantSafe(it.updatedAt()), Comparator.reverseOrder())
            .thenComparing(Item::id, Comparator.reverseOrder()));
        return List.copyOf(sorted.subList(0, Math.min(limit, sorted.size())));
    }

    private static boolean isActiveStatus(String status) {
        return "QUEUED".equals(status) || "RUNNING".equals(status);
    }

    private static Instant parseInstantSafe(String iso) {
        if (iso == null || iso.isBlank()) {
            return Instant.EPOCH;
        }
        try {
            return Instant.parse(iso);
        } catch (RuntimeException ignored) {
            return Instant.EPOCH;
        }
    }

    static Item fileUploadItem(
        String sessionId,
        String sessionStatus,
        int entryOrdinal,
        String originalName,
        String entryState,
        int partCount,
        int storedParts,
        String failureMessage,
        Timestamp activityAt
    ) {
        String fileName = truncate(
            originalName != null && !originalName.isBlank() ? originalName.trim() : "未命名文件",
            240
        );
        String effectiveState = ("CANCELLED".equals(sessionStatus) || "EXPIRED".equals(sessionStatus))
            && !"AVAILABLE".equals(entryState) && !"SKIPPED".equals(entryState)
            ? sessionStatus
            : entryState;
        String status = switch (effectiveState) {
            case "PREPARED", "WAITING_FOR_CONFLICT" -> "QUEUED";
            case "UPLOADING", "RETRYING", "VERIFYING", "SCANNING", "COMMITTING" -> "RUNNING";
            case "AVAILABLE", "SKIPPED" -> "READY";
            case "FAILED" -> "FAILED";
            default -> "CANCELLED";
        };
        Integer progress = switch (status) {
            case "READY" -> 100;
            case "RUNNING" -> {
                if ("VERIFYING".equals(effectiveState) || "SCANNING".equals(effectiveState) || "COMMITTING".equals(effectiveState)) {
                    yield 99;
                }
                int ratio = partCount > 0 ? Math.min(98, Math.max(0, (int) ((storedParts * 100L) / partCount))) : 0;
                yield ratio;
            }
            default -> null;
        };
        String stageSuffix = switch (effectiveState) {
            case "PREPARED" -> "等待上传";
            case "WAITING_FOR_CONFLICT" -> "等待确认同名冲突";
            case "UPLOADING", "RETRYING" -> "文件上传中";
            case "VERIFYING", "SCANNING", "COMMITTING" -> "上传校验入库中";
            case "AVAILABLE" -> "文件已入库";
            case "SKIPPED" -> "已跳过同名文件";
            case "FAILED" -> "文件上传失败";
            case "EXPIRED" -> "上传会话已过期";
            default -> "文件上传已取消";
        };
        String title = truncate(fileName + "（" + stageSuffix + "）", 512);
        String message = switch (effectiveState) {
            case "UPLOADING", "RETRYING" -> partCount > 0
                ? String.format("已接收 %d / %d 个分片", Math.min(storedParts, partCount), partCount)
                : "正在上传文件分片";
            case "FAILED" -> truncate(
                failureMessage != null && !failureMessage.isBlank() ? failureMessage.trim() : "上传未完成，请在文件页重试。",
                1024
            );
            default -> title;
        };
        Instant when = activityAt == null ? Instant.EPOCH : activityAt.toInstant();
        return new Item("fup_" + sessionId + ":" + entryOrdinal, status, title, message, when.toString(), progress);
    }

    static Item fileTaskItem(
        String taskUuid,
        String taskType,
        String actionCode,
        String targetName,
        String state,
        long progressCurrent,
        long progressTotal,
        String failureMessage,
        Timestamp activityAt
    ) {
        String status = switch (state) {
            case "PENDING" -> "QUEUED";
            case "RUNNING" -> "RUNNING";
            case "SUCCEEDED" -> "READY";
            case "FAILED" -> "FAILED";
            default -> "CANCELLED";
        };
        Integer progress = switch (status) {
            case "READY" -> 100;
            case "RUNNING" -> progressTotal > 0
                ? Math.min(99, Math.max(0, (int) ((progressCurrent * 100L) / progressTotal)))
                : 0;
            default -> null;
        };
        String taskLabel = switch (taskType == null ? "" : taskType) {
            case "ZIP" -> "打包下载";
            case "DIRECTORY_COPY" -> "目录复制";
            case "BATCH" -> switch (actionCode == null ? "" : actionCode) {
                case "COPY" -> "批量复制";
                case "MOVE" -> "批量移动";
                case "TRASH" -> "批量移入回收站";
                case "RESTORE" -> "批量还原";
                default -> "批量文件处理";
            };
            default -> "文件后台任务";
        };
        String target = targetName != null && !targetName.isBlank() ? "：" + targetName.trim() : "";
        String stateLabel = switch (status) {
            case "QUEUED" -> "排队中";
            case "RUNNING" -> "处理中";
            case "READY" -> "已完成";
            case "FAILED" -> "失败";
            default -> "已取消";
        };
        String title = truncate(taskLabel + target + "（" + stateLabel + "）", 512);
        String message = "FAILED".equals(status) && failureMessage != null && !failureMessage.isBlank()
            ? truncate(failureMessage.trim(), 1024)
            : title;
        Instant when = activityAt == null ? Instant.EPOCH : activityAt.toInstant();
        return new Item("ftask_" + taskUuid, status, title, message, when.toString(), progress);
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private record BimJobRow(Long jobId, Item item) {
    }

    static Item publicationItem(PublicationRecord pub) {
        return publicationItem(pub, null);
    }

    static Item publicationItem(PublicationRecord pub, BimLwLiveProgressTracker tracker) {
        String status = switch (pub.stage()) {
            case QUEUED -> "QUEUED";
            case CONVERTING, UPLOADING_COS, VERIFYING_VIEWER -> "RUNNING";
            case PUBLISHED -> "READY";
            case FAILED -> "FAILED";
            case EXPIRED -> "CANCELLED";
        };
        BimLwLiveProgressTracker.Snapshot live = null;
        if (tracker != null) {
            if (pub.stage() == PublicationStage.UPLOADING_COS || pub.stage() == PublicationStage.VERIFYING_VIEWER) {
                live = tracker.getPublicationProgress(pub.publicationHandle()).orElse(null);
            } else if ((pub.stage() == PublicationStage.QUEUED || pub.stage() == PublicationStage.CONVERTING)
                && pub.bimLwJobId() != null) {
                live = tracker.getJobProgress(pub.bimLwJobId()).orElse(null);
            }
        }
        if (live != null && "QUEUED".equals(status)) {
            status = "RUNNING";
        }
        Integer progress = live != null
            ? live.percent()
            : switch (pub.stage()) {
                case QUEUED -> 5;
                case CONVERTING -> 15;
                case UPLOADING_COS -> 70;
                case VERIFYING_VIEWER -> 96;
                case PUBLISHED -> 100;
                case FAILED, EXPIRED -> null;
            };
        String stageTitle = switch (pub.stage()) {
            case QUEUED -> live != null ? pub.modelName() + "（本机轻量化中）" : pub.modelName() + "（等待轻量化）";
            case CONVERTING -> pub.modelName() + "（本机轻量化中）";
            case UPLOADING_COS -> pub.modelName() + "（上传 COS 中）";
            case VERIFYING_VIEWER -> pub.modelName() + "（校验 Viewer 版本）";
            case PUBLISHED -> pub.modelName() + "（已发布可预览）";
            case FAILED -> pub.modelName() + "（发布失败）";
            case EXPIRED -> pub.modelName() + "（已过期）";
        };
        String message = live != null && live.message() != null && !live.message().isBlank()
            ? live.message()
            : (pub.stageMessage() != null && !pub.stageMessage().isBlank() ? pub.stageMessage() : stageTitle);
        Instant effectiveUpdated = live != null && live.updatedAt() != null
            ? live.updatedAt()
            : Objects.requireNonNullElse(pub.updatedAt(), pub.createdAt());
        return new Item(
            pub.publicationHandle(),
            status,
            stageTitle,
            message,
            effectiveUpdated.toString(),
            progress
        );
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
}
