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
import com.zhuoyu.delivery.shared.contract.workspace.ModelFileInventoryDtos.*;
import com.zhuoyu.delivery.core.auth.infrastructure.WebSessionSecrets;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy;

/** Project-scoped read model over the canonical DataHub and BIM-LW ledgers. */
@Component
public class DataHubBimLwV2ProjectDashboardReader {

    private static final int PROGRESS_STALE_AFTER_MS = 120_000;
    private static final String CURSOR_CONTEXT = "bim-lw-project-dashboard";

    private final NamedParameterJdbcTemplate jdbc;
    private final UnifiedFileOpaqueCodec codec;
    private final BimLwV2SubmissionProperties submission;
    private DataHubUnifiedFileQueryGatewayAdapter inventoryFiles;
    private BimLwV2TemporaryPreviewPolicy temporaryPreview;
    private BimLwMacManualRoute macRoute;
    @org.springframework.beans.factory.annotation.Value("${delivery.bim-lw.mac-manual-route.legacy-plain-ifc-enabled:false}")
    private boolean legacyPlainIfcEnabled;

    @org.springframework.beans.factory.annotation.Autowired
    public void setTemporaryPreview(BimLwV2TemporaryPreviewPolicy temporaryPreview) { this.temporaryPreview = temporaryPreview; }

    @org.springframework.beans.factory.annotation.Autowired
    public void setInventoryFiles(DataHubUnifiedFileQueryGatewayAdapter files) { this.inventoryFiles = files; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMacRoute(BimLwMacManualRoute macRoute) { this.macRoute = macRoute; }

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
        return readForActor(null, projectId, cursor, pageSize, grantedActions);
    }

    @Transactional(readOnly = true)
    public ProjectBimLwDashboard readForActor(Long actorUserId, long projectId, String cursor, int pageSize,
        Set<ModelPreviewAction> grantedActions) {
        Workspace workspace = requireWorkspace(projectId);
        ReadRoute route = readRoute(projectId);
        int offset = decodeOffset(workspace.namespace(), cursor);
        List<ProjectBimLwItem> all = jdbc.query(
            dashboardSql(false, route == ReadRoute.MAC && legacyPlainIfcEnabled),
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
                    nullable("version_mime", row.getObject("version_mime")),
                    nullable("version_active", row.getObject("version_active")),
                    nullable("storage_object_id", row.getObject("storage_object_id")),
                    nullable("object_provider", row.getObject("object_provider")),
                    nullable("object_checksum", row.getObject("object_checksum")),
                    nullable("object_size_bytes", row.getObject("object_size_bytes")),
                    nullable("object_storage_state", row.getObject("object_storage_state")),
                    nullable("object_mime", row.getObject("object_mime")),
                    nullable("model_id", row.getObject("model_id")),
                    nullable("model_count", row.getObject("model_count")),
                    nullable("job_id", row.getObject("job_id")),
                    nullable("job_status", row.getObject("job_status")),
                    nullable("priority_class", row.getObject("priority_class")),
                    nullable("request_origin", row.getObject("request_origin")),
                    nullable("first_queued_at", row.getTimestamp("first_queued_at")),
                    nullable("queue_position", row.getObject("queue_position")),
                    nullable("job_updated_at", row.getTimestamp("job_updated_at")),
                    nullable("attempt_status", row.getObject("attempt_status")),
                    nullable("detail_phase", row.getObject("detail_phase")),
                    nullable("progress_basis_points", row.getObject("progress_basis_points")),
                    nullable("progress_completed_units", row.getObject("progress_completed_units")),
                    nullable("progress_total_units", row.getObject("progress_total_units")),
                    nullable("progress_loaded_bytes", row.getObject("progress_loaded_bytes")),
                    nullable("progress_total_bytes", row.getObject("progress_total_bytes")),
                    nullable("progress_updated_at", row.getTimestamp("progress_updated_at")),
                    nullable("failure_code", row.getObject("failure_code")),
                    nullable("ready_id", row.getObject("ready_id")),
                    nullable("admission_status", row.getObject("admission_status")),
                    nullable("cohort_status", row.getObject("cohort_status")),
                    nullable("project_rollout_status", row.getObject("project_rollout_status"))
                ),
                grantedActions, actorUserId, route, rowNumber >= offset && rowNumber - offset < pageSize
            )
        );
        ProjectBimLwSummary summary = summarize(all, route);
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

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public ModelFileInventoryPage readInventory(long projectId, String cursor, int pageSize, String query,
        String format, Set<ModelPreviewAction> actions) {
        return readInventoryForActor(null, projectId, cursor, pageSize, query, format, actions);
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public ModelFileInventoryPage readInventoryForActor(Long actorUserId, long projectId, String cursor, int pageSize,
        String query, String format, Set<ModelPreviewAction> actions) {
        if (pageSize < 1 || pageSize > 100 || query.length() > 100 || !format.matches("[A-Z0-9]{0,12}")) {
            throw new BusinessException("MODEL_FILE_INVENTORY_QUERY_INVALID", "模型查询范围无效", HttpStatus.BAD_REQUEST);
        }
        Workspace workspace = requireWorkspace(projectId);
        ReadRoute route = readRoute(projectId);
        String context = "model-files-v1:" + WebSessionSecrets.sha256Base64Url(query + "\u0000" + format);
        int offset;
        try { offset = cursor == null || cursor.isBlank() ? 0 : codec.cursorOffset(workspace.namespace(), context, cursor); }
        catch (IllegalArgumentException invalid) {
            throw new BusinessException("MODEL_FILE_INVENTORY_CURSOR_INVALID", "模型列表游标无效", HttpStatus.BAD_REQUEST);
        }
        var rows = jdbc.queryForList("SELECT inventory.* FROM (" + dashboardSql(true, route == ReadRoute.MAC && legacyPlainIfcEnabled) + """
            ) inventory
            WHERE (:query='' OR LOCATE(LOWER(:query), LOWER(inventory.file_name))>0)
                AND (:format='' OR UPPER(SUBSTRING_INDEX(COALESCE(inventory.revision_name, inventory.file_name),'.',-1))=:format)
            ORDER BY LOWER(inventory.file_name), inventory.file_id LIMIT 10001
            """, new MapSqlParameterSource("projectId", projectId).addValue("query", query).addValue("format", format));
        if (rows.size() > 10000) throw new BusinessException("MODEL_FILE_INVENTORY_LIMIT", "请缩小查询范围后重试", HttpStatus.UNPROCESSABLE_ENTITY);
        var formats = new java.util.TreeMap<String, Long>();
        var states = new java.util.EnumMap<ModelFileInventoryState, Long>(ModelFileInventoryState.class);
        for (var state : ModelFileInventoryState.values()) states.put(state, 0L);
        var conversions = new java.util.HashMap<String, ProjectBimLwItem>();
        var fileStates = new java.util.HashMap<String, ModelFileInventoryState>();
        var fileFormats = new java.util.HashMap<String, String>();
        long notLightweighted = 0L;
        int start = Math.min(offset, rows.size());
        int end = Math.min(start + pageSize, rows.size());
        for (int index = 0; index < rows.size(); index++) {
            var row = rows.get(index);
            String extension = com.zhuoyu.delivery.datasteward.stagedupload.TemporaryModelUploadPolicy.extension(
                firstText(text(row, "revision_name"), text(row, "file_name"))).toUpperCase(Locale.ROOT);
            formats.merge(extension, 1L, Long::sum);
            String handle = codec.fileHandle(text(row, "asset_uuid"), workspace.identityMode());
            fileFormats.put(handle, extension);
            ModelFileInventoryState state = exactSource(row)
                ? ModelFileInventoryState.UNSUPPORTED : ModelFileInventoryState.SOURCE_NOT_READY;
            if ("IFC".equals(extension) || "RVT".equals(extension)) {
                ProjectBimLwItem item = mapItem(projectId, workspace, row, actions, actorUserId,
                    route, index >= start && index < end);
                conversions.put(handle, item);
                state = switch (item.state()) {
                    case READY -> ModelFileInventoryState.READY;
                    case RUNNING -> ModelFileInventoryState.RUNNING;
                    case QUEUED -> ModelFileInventoryState.QUEUED;
                    case FAILED -> ModelFileInventoryState.FAILED;
                    case SOURCE_NOT_READY -> ModelFileInventoryState.SOURCE_NOT_READY;
                    case UNSUPPORTED -> ModelFileInventoryState.UNSUPPORTED;
                    case QUEUE_PAUSED, NOT_LIGHTWEIGHTED -> route == ReadRoute.MAC || item.jobId() == null
                        ? ModelFileInventoryState.NOT_LIGHTWEIGHTED : ModelFileInventoryState.QUEUED;
                };
            }
            if ("IFC".equals(extension) && state != ModelFileInventoryState.READY) notLightweighted++;
            fileStates.put(handle, state);
            states.merge(state, 1L, Long::sum);
        }
        var handles = rows.subList(start, end).stream()
            .map(row -> codec.fileHandle(text(row, "asset_uuid"), workspace.identityMode())).toList();
        var entries = inventoryFiles.modelFileEntries(projectId, handles).stream().collect(java.util.stream.Collectors.toMap(
            entry -> entry.access().identity().fileId(), entry -> entry));
        var items = handles.stream().map(handle -> {
            var entry = entries.get(handle);
            if (entry == null) throw notFound();
            String extension = fileFormats.get(handle);
            return new ModelFileInventoryItem(entry, extension, "IFC".equals(extension), fileStates.get(handle), conversions.get(handle));
        }).toList();
        long ifc = formats.getOrDefault("IFC", 0L), rvt = formats.getOrDefault("RVT", 0L);
        return new ModelFileInventoryPage(Long.toString(projectId), new ModelFileInventorySummary(rows.size(), ifc, rvt,
            rows.size()-ifc-rvt, notLightweighted, Map.copyOf(formats), Map.copyOf(states)), items,
            end < rows.size() ? codec.cursor(workspace.namespace(), context, end) : null, end < rows.size());
    }

    private ReadRoute readRoute(long projectId) {
        if (macRoute != null && macRoute.assignedTo(projectId)) return ReadRoute.MAC;
        return temporaryPreview != null && temporaryPreview.isTemporaryProject(projectId)
            ? ReadRoute.LEGACY_TEMPORARY : ReadRoute.STANDARD;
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
        Set<ModelPreviewAction> grantedActions,
        Long actorUserId,
        ReadRoute route,
        boolean onPage
    ) {
        long fileId = positive(row.get("file_id"));
        Long revisionId = nullablePositive(row.get("revision_id"));
        Long modelId = nullablePositive(row.get("model_id"));
        Long jobId = nullablePositive(row.get("job_id"));
        String name = firstText(text(row, "revision_name"), text(row, "file_name"));
        ProjectBimLwSourceFormat format = format(name);
        boolean legacyShape = legacyPlainIfcEnabled && route == ReadRoute.MAC && jobId == null
            && format == ProjectBimLwSourceFormat.IFC && (("MODEL".equals(text(row, "file_kind"))
                || "DOCUMENT".equals(text(row, "file_kind")))
            && "text/plain".equals(text(row, "file_mime_type")) && "text/plain".equals(text(row, "revision_mime_type"))
            && "text/plain".equals(text(row, "version_mime")) && "text/plain".equals(text(row, "object_mime"))
            || DataHubBimLwV2FilePreviewSourceResolver.canonicalIfcDocument(text(row, "file_kind"), name,
                text(row, "file_mime_type"), text(row, "revision_mime_type"), text(row, "version_mime"), text(row, "object_mime")));
        boolean unsupportedMacIfc = route == ReadRoute.MAC && format == ProjectBimLwSourceFormat.IFC
            && !legacyShape
            && !DataHubBimLwV2FilePreviewSourceResolver.supportedIfc(text(row, "file_kind"), name,
                firstText(text(row, "revision_mime_type"), text(row, "file_mime_type")));
        boolean exact = format == ProjectBimLwSourceFormat.IFC && exactSource(row)
            && (route != ReadRoute.MAC || !unsupportedMacIfc && value(row.get("model_count")) <= 1L);
        boolean ready = present(row.get("ready_id"));
        String effectiveJobStatus = effectiveStatus(
            text(row, "job_status"), text(row, "attempt_status")
        );
        boolean admitted = "APPROVED".equals(text(row, "admission_status"))
            && "APPROVED".equals(text(row, "cohort_status"))
            && "ALLOWED".equals(text(row, "project_rollout_status"));
        boolean intakeAllowed = submission.isEnabled();
        if (route == ReadRoute.MAC) {
            boolean pending = jobId != null && ("PENDING".equals(effectiveJobStatus) || "QUEUED".equals(effectiveJobStatus));
            intakeAllowed = false;
            if (actorUserId != null && actorUserId > 0 && exact && !ready
                && grantedActions.contains(ModelPreviewAction.VIEW_MODEL)) {
                // Only a displayed, new candidate needs a submit action. Persisted queue counts also need job ownership.
                boolean checkIntake = pending ? macRoute.ownsJob(projectId, jobId)
                    : onPage && jobId == null && grantedActions.contains(ModelPreviewAction.SUBMIT_LIGHTWEIGHT);
                if (checkIntake) {
                    var source = new BimLwV2TemporaryPreviewPolicy.Source(projectId, fileId, revisionId,
                        positive(row.get("revision_object_id")), positive(row.get("object_version_id")),
                        normalizeChecksum(text(row, "revision_checksum")), value(row.get("revision_size_bytes")));
                    intakeAllowed = pending ? macRoute.queuedForPickup(jobId)
                        : legacyShape
                        ? macRoute.legacyCandidate(actorUserId, source, false)
                            .filter(candidate -> candidate.storageObjectId() == positive(row.get("storage_object_id"))).isPresent()
                        : macRoute.assess(actorUserId, source, false).decision() == BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED;
                }
            }
            admitted = pending && intakeAllowed;
        } else if (route == ReadRoute.LEGACY_TEMPORARY) {
            intakeAllowed = actorUserId != null && exact
                && temporaryPreview.assess(actorUserId, new BimLwV2TemporaryPreviewPolicy.Source(
                    projectId, fileId, revisionId, positive(row.get("revision_object_id")),
                    positive(row.get("object_version_id")), text(row, "revision_checksum"),
                    value(row.get("revision_size_bytes"))), false) == BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED;
            if (intakeAllowed && jobId != null && "PENDING".equals(effectiveJobStatus)) {
                var scope = temporaryPreview.intakeScope().orElseThrow();
                admitted = temporaryPreview.assessJob(jobId, scope.nodeHandle(), true, false)
                    == BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED;
            }
        }
        ProjectBimLwItemState state = unsupportedMacIfc ? ProjectBimLwItemState.UNSUPPORTED
            : state(format, exact, ready, effectiveJobStatus, admitted, intakeAllowed);
        if (route == ReadRoute.LEGACY_TEMPORARY && state != ProjectBimLwItemState.READY
            && "PENDING".equals(effectiveJobStatus) && !intakeAllowed) state = ProjectBimLwItemState.QUEUE_PAUSED;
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
        // The existing rank includes legacy jobs; it is not a Mac queue position.
        boolean queued = route != ReadRoute.MAC && (state == ProjectBimLwItemState.QUEUED
            || state == ProjectBimLwItemState.QUEUE_PAUSED);
        Integer queuePosition = queued
            ? integerValue(row.get("queue_position")) : null;
        PriorityClass priorityClass = queued
            ? enumValue(PriorityClass.class, text(row, "priority_class")) : null;
        RequestOrigin requestOrigin = queued
            ? enumValue(RequestOrigin.class, text(row, "request_origin")) : null;
        Instant firstQueuedAt = queued
            ? instantOrNull(row.get("first_queued_at")) : null;
        Long queuedForSeconds = firstQueuedAt == null ? null
            : Math.max(0L, Duration.between(firstQueuedAt, Instant.now()).toSeconds());
        // Legacy retries may lack queue timing; omit the tuple instead of inventing it.
        if (queued && (queuePosition == null || priorityClass == null
            || requestOrigin == null || firstQueuedAt == null)) {
            queuePosition = null;
            priorityClass = null;
            requestOrigin = null;
            firstQueuedAt = null;
            queuedForSeconds = null;
        }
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
            active ? text(row, "detail_phase") : null,
            active ? nonNegativeInteger(row.get("progress_basis_points")) : null,
            active ? nonNegativeLong(row.get("progress_completed_units")) : null,
            active ? nonNegativeLong(row.get("progress_total_units")) : null,
            active ? nonNegativeLong(row.get("progress_loaded_bytes")) : null,
            active ? nonNegativeLong(row.get("progress_total_bytes")) : null,
            active ? instantOrNull(row.get("progress_updated_at")) : null,
            active && text(row, "detail_phase") != null
                ? PROGRESS_STALE_AFTER_MS : null,
            failed ? safeFailureCode(text(row, "failure_code")) : null,
            failed ? (route != ReadRoute.STANDARD ? "模型轻量化失败，请打开原模型文件查看可用操作。" : "模型轻量化失败，可在确认来源版本后重试") : null,
            allowedActions(state, state != ProjectBimLwItemState.READY && route != ReadRoute.STANDARD && !intakeAllowed
                ? Set.of() : grantedActions, route != ReadRoute.STANDARD),
            queuePosition,
            priorityClass,
            requestOrigin,
            firstQueuedAt,
            queuedForSeconds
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
        Set<ModelPreviewAction> granted,
        boolean temporary
    ) {
        ModelPreviewAction required = switch (state) {
            case READY -> ModelPreviewAction.VIEW_MODEL;
            case NOT_LIGHTWEIGHTED -> ModelPreviewAction.SUBMIT_LIGHTWEIGHT;
            case FAILED -> ModelPreviewAction.RETRY_LIGHTWEIGHT;
            default -> null;
        };
        return required != null && granted.contains(required)
            && !(temporary && required == ModelPreviewAction.RETRY_LIGHTWEIGHT)
            ? Set.of(required)
            : Set.of();
    }

    private static ProjectBimLwSummary summarize(List<ProjectBimLwItem> items, ReadRoute route) {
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
                    if (route == ReadRoute.MAC || item.jobId() == null) notLightweighted++; else queued++;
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

    private static String dashboardSql(boolean inventory, boolean legacyCandidates) {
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
                   version.content_type AS version_mime,
                   version.active AS version_active,
                   object.id AS storage_object_id,
                   object.provider AS object_provider,
                   object.checksum AS object_checksum,
                   object.size_bytes AS object_size_bytes,
                   object.storage_state AS object_storage_state,
                   object.content_type AS object_mime,
                   model.id AS model_id,
                   COALESCE(model_scope.model_count, 0) AS model_count,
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
                   attempt.detail_phase,
                   attempt.progress_basis_points,
                   attempt.progress_completed_units,
                   attempt.progress_total_units,
                   attempt.progress_loaded_bytes,
                   attempt.progress_total_bytes,
                   attempt.progress_updated_at,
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
              AND (file.file_kind='MODEL' %s)
              AND %s
              AND UPPER(COALESCE(file.process_status, 'ACTIVE')) NOT IN (
                  'ARCHIVED', 'QUARANTINED', 'DELETED',
                  'DELETE_REQUESTED', 'PENDING_DELETE', 'CONTENT_VERIFICATION_PENDING'
              )
            ORDER BY LOWER(COALESCE(revision.original_name, file.original_name)), file.id
            """.formatted(legacyCandidates ? """
                OR (file.file_kind='DOCUMENT' AND file.mime_type='text/plain' AND revision.mime_type='text/plain'
                    AND version.content_type='text/plain' AND object.content_type='text/plain'
                    AND LOWER(COALESCE(NULLIF(revision.original_name,''),file.original_name)) LIKE '%.ifc')
                OR (file.file_kind='DOCUMENT' AND file.mime_type='application/ifc' AND revision.mime_type='application/ifc'
                    AND version.content_type='application/ifc' AND object.content_type='application/ifc'
                    AND LOWER(COALESCE(NULLIF(revision.original_name,''),file.original_name)) LIKE '%.ifc')
                """ : "", inventory ? "1=1" : "(LOWER(COALESCE(revision.original_name, file.original_name)) LIKE '%.ifc' OR LOWER(COALESCE(revision.original_name, file.original_name)) LIKE '%.rvt')");
    }

    private static ProjectBimLwSourceFormat format(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).endsWith(".rvt")
            ? ProjectBimLwSourceFormat.RVT
            : ProjectBimLwSourceFormat.IFC;
    }

    private static String effectiveStatus(String job, String attempt) {
        return "PENDING".equals(job) || attempt == null ? job : attempt;
    }

    private static Instant instantOrNull(Object value) {
        if (value instanceof Timestamp timestamp) return timestamp.toInstant();
        if (value instanceof Instant instant) return instant;
        return null;
    }

    private static Integer integerValue(Object value) {
        return value instanceof Number number && number.intValue() > 0
            ? number.intValue() : null;
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String value) {
        if (value == null) return null;
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static Integer nonNegativeInteger(Object value) {
        return value instanceof Number number && number.intValue() >= 0
            ? number.intValue() : null;
    }

    private static Long nonNegativeLong(Object value) {
        return value instanceof Number number && number.longValue() >= 0L
            ? number.longValue() : null;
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

    private enum ReadRoute { STANDARD, LEGACY_TEMPORARY, MAC }

    private enum NullValue { INSTANCE }

    private record Workspace(
        String namespace,
        FileDirectoryIdentityMode identityMode
    ) {}
}
