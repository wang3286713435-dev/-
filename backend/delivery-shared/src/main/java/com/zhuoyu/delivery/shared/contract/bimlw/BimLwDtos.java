package com.zhuoyu.delivery.shared.contract.bimlw;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Read-only transport contracts shared by DataHub, Collab and the miniapp. */
public final class BimLwDtos {

    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern OPAQUE_HANDLE = Pattern.compile(
        "[A-Za-z0-9_-]+"
    );
    private static final Pattern OPAQUE_ARTIFACT_HANDLE = Pattern.compile(
        "bimart_[0-9a-f]{64}"
    );
    private static final Pattern PLATFORM_CODE = Pattern.compile(
        "[A-Z0-9._-]+"
    );
    private static final Set<String> ACTIVE_CONVERSION_PHASES = Set.of(
        "QUEUED",
        "DOWNLOADING_SOURCE",
        "CONVERTING",
        "VALIDATING",
        "UPLOADING_ARTIFACTS",
        "PUBLISHING_READY",
        "PREPARING",
        "DOWNLOADING",
        "IFCOPENSHELL",
        "FRAGMENTS",
        "UPLOADING",
        "PUBLISHING"
    );

    private BimLwDtos() {
    }

    public enum ViewerAction {
        VIEW_MODEL,
        VIEW_COMPONENT_LIST,
        VIEW_COMPONENT_PROPERTIES,
        VIEW_MODEL_DRAWINGS
    }

    public enum ModelPreviewState {
        READY,
        QUEUED,
        RUNNING,
        FAILED,
        SOURCE_NOT_READY,
        UNSUPPORTED,
        QUEUE_PAUSED,
        WORKER_UNAVAILABLE
    }

    public enum ModelPreviewAction {
        VIEW_MODEL,
        SUBMIT_LIGHTWEIGHT,
        RETRY_LIGHTWEIGHT
    }

    public enum ProjectBimLwSourceFormat {
        IFC,
        RVT
    }

    public enum ProjectBimLwItemState {
        READY,
        QUEUED,
        RUNNING,
        FAILED,
        NOT_LIGHTWEIGHTED,
        SOURCE_NOT_READY,
        UNSUPPORTED,
        QUEUE_PAUSED
    }

    public enum PriorityClass {
        MANUAL_HIGH,
        AUTO_NORMAL,
        LEGACY
    }

    public enum RequestOrigin {
        MANUAL,
        AUTO,
        LEGACY
    }

    public enum WorkerNodeStatus {
        ACTIVE,
        PAUSED,
        DRAINING,
        OFFLINE
    }

    public enum AutomationPolicyScope {
        GLOBAL,
        PROJECT
    }

    public record AutomationPolicyView(
        boolean safetyEnabled,
        boolean globalEnabled,
        boolean projectEnabled,
        boolean effectiveEnabled,
        long globalRowVersion,
        long projectRowVersion,
        Set<AutomationPolicyScope> modifiableScopes
    ) {
        public AutomationPolicyView {
            if (effectiveEnabled != (safetyEnabled && globalEnabled && projectEnabled)) {
                throw new IllegalArgumentException(
                    "effectiveEnabled does not match policy gates"
                );
            }
            if (globalRowVersion < 0L || projectRowVersion < 0L) {
                throw new IllegalArgumentException(
                    "policy row versions must be non-negative"
                );
            }
            modifiableScopes = Set.copyOf(Objects.requireNonNull(
                modifiableScopes, "modifiableScopes"
            ));
        }
    }

    public record WorkerNodeView(
        String nodeHandle,
        String displayName,
        WorkerNodeStatus status,
        Set<String> sourceFormats,
        Instant lastHeartbeatAt,
        int maxConcurrency,
        int activeAttempts,
        String currentAttemptHandle
    ) {
        public WorkerNodeView {
            nodeHandle = requireOpaqueHandle("nodeHandle", nodeHandle, "bimnode_");
            displayName = requireText("displayName", displayName);
            status = Objects.requireNonNull(status, "status");
            if (lastHeartbeatAt == null) {
                throw new IllegalArgumentException(
                    status == WorkerNodeStatus.OFFLINE
                        ? "OFFLINE worker requires its last heartbeat"
                        : "lastHeartbeatAt is required"
                );
            }
            sourceFormats = Set.copyOf(Objects.requireNonNull(
                sourceFormats, "sourceFormats"
            ));
            if (sourceFormats.isEmpty() || sourceFormats.stream().anyMatch(String::isBlank)) {
                throw new IllegalArgumentException("sourceFormats must not be empty");
            }
            if (maxConcurrency < 1 || activeAttempts < 0
                || activeAttempts > maxConcurrency) {
                throw new IllegalArgumentException("worker concurrency is invalid");
            }
            currentAttemptHandle = requireOptionalOpaqueHandle(
                "currentAttemptHandle", currentAttemptHandle, "bimattempt_"
            );
            if (status == WorkerNodeStatus.OFFLINE
                && (activeAttempts != 0 || currentAttemptHandle != null)) {
                throw new IllegalArgumentException(
                    "OFFLINE worker cannot report active work"
                );
            }
            if (activeAttempts == 0 && currentAttemptHandle != null) {
                throw new IllegalArgumentException(
                    "current attempt requires active work"
                );
            }
        }
    }

    public record ProjectBimLwQueueSummary(
        long manualHighWaiting,
        long autoNormalWaiting,
        Instant nextManualQueuedAt,
        Instant nextAutoQueuedAt
    ) {
        public ProjectBimLwQueueSummary {
            if (manualHighWaiting < 0L || autoNormalWaiting < 0L) {
                throw new IllegalArgumentException("queue counts must be non-negative");
            }
            if ((manualHighWaiting == 0L) != (nextManualQueuedAt == null)
                || (autoNormalWaiting == 0L) != (nextAutoQueuedAt == null)) {
                throw new IllegalArgumentException(
                    "queue timestamps must match queue counts"
                );
            }
        }
    }

    public record AutomationPolicyUpdateRequest(
        boolean enabled,
        long expectedRowVersion,
        String reason
    ) {
        public AutomationPolicyUpdateRequest {
            if (expectedRowVersion < 0L) {
                throw new IllegalArgumentException(
                    "expectedRowVersion must be non-negative"
                );
            }
            reason = requireText("reason", reason);
            if (reason.length() > 512) {
                throw new IllegalArgumentException("reason is too long");
            }
        }
    }

    public record PriorityUpdateResult(
        FileModelPreviewResult preview,
        PriorityClass priorityClass,
        boolean promoted
    ) {
        public PriorityUpdateResult {
            preview = Objects.requireNonNull(preview, "preview");
            priorityClass = Objects.requireNonNull(priorityClass, "priorityClass");
            if (promoted && priorityClass != PriorityClass.MANUAL_HIGH) {
                throw new IllegalArgumentException(
                    "promoted work must be MANUAL_HIGH"
                );
            }
        }
    }

    public record ProjectBimLwSummary(
        long ifcTotal,
        long rvtTotal,
        long ready,
        long queued,
        long running,
        long failed,
        long notLightweighted,
        long sourceNotReady
    ) {
        public ProjectBimLwSummary {
            if (ifcTotal < 0L || rvtTotal < 0L || ready < 0L || queued < 0L
                || running < 0L || failed < 0L || notLightweighted < 0L
                || sourceNotReady < 0L) {
                throw new IllegalArgumentException("BIM-LW dashboard counts must be non-negative");
            }
        }
    }

    public record ProjectBimLwItem(
        String fileId,
        String fileName,
        ProjectBimLwSourceFormat sourceFormat,
        String sourceRevisionId,
        String sourceChecksum,
        long sourceSizeBytes,
        ProjectBimLwItemState state,
        String modelId,
        String revisionId,
        String jobId,
        String phase,
        Integer progressBasisPoints,
        Long completedUnits,
        Long totalUnits,
        Long loadedBytes,
        Long totalBytes,
        Instant progressUpdatedAt,
        Integer progressStaleAfterMs,
        String failureCode,
        String failureSummary,
        Set<ModelPreviewAction> allowedActions,
        Integer queuePosition,
        PriorityClass priorityClass,
        RequestOrigin requestOrigin,
        Instant firstQueuedAt,
        Long queuedForSeconds
    ) {
        public ProjectBimLwItem(
            String fileId,
            String fileName,
            ProjectBimLwSourceFormat sourceFormat,
            String sourceRevisionId,
            String sourceChecksum,
            long sourceSizeBytes,
            ProjectBimLwItemState state,
            String modelId,
            String revisionId,
            String jobId,
            String phase,
            Integer progressBasisPoints,
            Long completedUnits,
            Long totalUnits,
            Long loadedBytes,
            Long totalBytes,
            Instant progressUpdatedAt,
            Integer progressStaleAfterMs,
            String failureCode,
            String failureSummary,
            Set<ModelPreviewAction> allowedActions
        ) {
            this(
                fileId, fileName, sourceFormat, sourceRevisionId, sourceChecksum,
                sourceSizeBytes, state, modelId, revisionId, jobId, phase,
                progressBasisPoints, completedUnits, totalUnits, loadedBytes,
                totalBytes, progressUpdatedAt, progressStaleAfterMs, failureCode,
                failureSummary, allowedActions, null, null, null, null, null
            );
        }

        public ProjectBimLwItem {
            fileId = requireOneOfOpaqueHandles("fileId", fileId, "lfh_", "cfh_");
            fileName = requireText("fileName", fileName);
            sourceFormat = Objects.requireNonNull(sourceFormat, "sourceFormat");
            sourceRevisionId = sourceRevisionId == null ? null
                : requireOneOfOpaqueHandles(
                    "sourceRevisionId", sourceRevisionId, "lrh_", "crh_"
                );
            if (sourceChecksum != null) {
                sourceChecksum = sourceChecksum.toLowerCase(java.util.Locale.ROOT);
                if (!SHA_256.matcher(sourceChecksum).matches()) {
                    throw new IllegalArgumentException("sourceChecksum must be sha256");
                }
            }
            if (sourceSizeBytes < 0L) {
                throw new IllegalArgumentException("sourceSizeBytes must be non-negative");
            }
            state = Objects.requireNonNull(state, "state");
            modelId = requireOptionalOpaqueHandle("modelId", modelId, "bmm_");
            revisionId = requireOptionalOpaqueHandle("revisionId", revisionId, "bmr_");
            jobId = requireOptionalOpaqueHandle("jobId", jobId, "bmj_");
            phase = requireOptionalText("phase", phase);
            failureCode = requireOptionalText("failureCode", failureCode);
            failureSummary = requireOptionalText("failureSummary", failureSummary);
            allowedActions = Set.copyOf(
                Objects.requireNonNull(allowedActions, "allowedActions")
            );
            if (queuePosition != null && queuePosition < 1) {
                throw new IllegalArgumentException("queuePosition must be positive");
            }
            if (queuedForSeconds != null && queuedForSeconds < 0L) {
                throw new IllegalArgumentException("queuedForSeconds must be non-negative");
            }
            boolean hasQueueMetadata = queuePosition != null || priorityClass != null
                || requestOrigin != null || firstQueuedAt != null
                || queuedForSeconds != null;
            boolean queued = state == ProjectBimLwItemState.QUEUED
                || state == ProjectBimLwItemState.QUEUE_PAUSED;
            if (hasQueueMetadata && !queued) {
                throw new IllegalArgumentException(
                    "queue metadata is only valid for queued work"
                );
            }
            if (queued && hasQueueMetadata
                && (queuePosition == null || priorityClass == null
                    || requestOrigin == null || firstQueuedAt == null
                    || queuedForSeconds == null)) {
                throw new IllegalArgumentException(
                    "queued work requires complete queue metadata"
                );
            }

            boolean active = state == ProjectBimLwItemState.QUEUED
                || state == ProjectBimLwItemState.RUNNING;
            if (active) {
                requireDashboardTaskIdentity(modelId, revisionId, jobId);
                boolean hasProgress = phase != null
                    || progressBasisPoints != null || completedUnits != null
                    || totalUnits != null || loadedBytes != null
                    || totalBytes != null || progressUpdatedAt != null
                    || progressStaleAfterMs != null;
                if (hasProgress) {
                    if (phase == null || progressUpdatedAt == null) {
                        throw new IllegalArgumentException(
                            "persisted dashboard progress requires phase and time"
                        );
                    }
                    if (!ACTIVE_CONVERSION_PHASES.contains(phase)) {
                        throw new IllegalArgumentException(
                            "unsupported dashboard progress phase"
                        );
                    }
                    validateProgressNumbers(
                        progressBasisPoints,
                        completedUnits,
                        totalUnits,
                        loadedBytes,
                        totalBytes,
                        progressStaleAfterMs
                    );
                }
            } else if (phase != null || progressBasisPoints != null
                || completedUnits != null || totalUnits != null
                || loadedBytes != null || totalBytes != null
                || progressUpdatedAt != null || progressStaleAfterMs != null) {
                throw new IllegalArgumentException(
                    "dashboard progress is only valid while work is active"
                );
            }
            if (state == ProjectBimLwItemState.READY
                && (modelId == null || revisionId == null)) {
                throw new IllegalArgumentException("READY dashboard item requires model identity");
            }
            if (state == ProjectBimLwItemState.FAILED) {
                requireDashboardTaskIdentity(modelId, revisionId, jobId);
                failureCode = requireText("failureCode", failureCode);
                failureSummary = requireText("failureSummary", failureSummary);
            } else if (failureCode != null || failureSummary != null) {
                throw new IllegalArgumentException(
                    "failure details are only valid for FAILED"
                );
            }
        }

        private static void validateProgressNumbers(
            Integer progressBasisPoints,
            Long completedUnits,
            Long totalUnits,
            Long loadedBytes,
            Long totalBytes,
            Integer progressStaleAfterMs
        ) {
            if (progressBasisPoints != null
                && (progressBasisPoints < 0 || progressBasisPoints > 10_000)) {
                throw new IllegalArgumentException(
                    "progressBasisPoints must be between zero and 10000"
                );
            }
            validateDashboardProgressPair("units", completedUnits, totalUnits);
            validateDashboardProgressPair("bytes", loadedBytes, totalBytes);
            if (progressStaleAfterMs != null && progressStaleAfterMs < 8_001) {
                throw new IllegalArgumentException(
                    "progressStaleAfterMs must be greater than 8000"
                );
            }
        }

        private static void requireDashboardTaskIdentity(
            String modelId,
            String revisionId,
            String jobId
        ) {
            if (modelId == null || revisionId == null || jobId == null) {
                throw new IllegalArgumentException(
                    "active and failed dashboard work requires opaque task identity"
                );
            }
        }

        private static void validateDashboardProgressPair(
            String name,
            Long completed,
            Long total
        ) {
            if ((completed == null) != (total == null)) {
                throw new IllegalArgumentException(
                    name + " progress requires completed and total together"
                );
            }
            if (completed != null
                && (completed < 0L || total <= 0L || completed > total)) {
                throw new IllegalArgumentException(name + " progress is invalid");
            }
        }
    }

    public record ProjectBimLwExecutionCapability(
        String route,
        String availability,
        Integer maxConcurrent
    ) {
    }

    public record ProjectBimLwDashboard(
        String projectId,
        ProjectBimLwSummary summary,
        List<ProjectBimLwItem> items,
        String nextCursor,
        boolean hasMore,
        AutomationPolicyView automation,
        List<WorkerNodeView> workers,
        ProjectBimLwQueueSummary queue,
        @com.fasterxml.jackson.annotation.JsonInclude(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL
        )
        ProjectBimLwExecutionCapability executionCapability
    ) {
        public ProjectBimLwDashboard(
            String projectId,
            ProjectBimLwSummary summary,
            List<ProjectBimLwItem> items,
            String nextCursor,
            boolean hasMore
        ) {
            this(projectId, summary, items, nextCursor, hasMore, null, List.of(), null, null);
        }

        public ProjectBimLwDashboard(
            String projectId,
            ProjectBimLwSummary summary,
            List<ProjectBimLwItem> items,
            String nextCursor,
            boolean hasMore,
            AutomationPolicyView automation,
            List<WorkerNodeView> workers,
            ProjectBimLwQueueSummary queue
        ) {
            this(projectId, summary, items, nextCursor, hasMore, automation, workers, queue, null);
        }

        public ProjectBimLwDashboard {
            projectId = requireText("projectId", projectId);
            summary = Objects.requireNonNull(summary, "summary");
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            nextCursor = requireOptionalText("nextCursor", nextCursor);
            if (hasMore != (nextCursor != null)) {
                throw new IllegalArgumentException(
                    "hasMore and nextCursor must describe the same page state"
                );
            }
            workers = List.copyOf(Objects.requireNonNull(workers, "workers"));
        }
    }

    public record FileModelPreviewResult(
        String projectId,
        String fileId,
        String sourceRevisionId,
        ModelPreviewState state,
        Set<ModelPreviewAction> allowedActions,
        String modelId,
        String revisionId,
        String jobId,
        Integer pollAfterMs,
        String phase,
        Integer progressBasisPoints,
        Long completedUnits,
        Long totalUnits,
        Long loadedBytes,
        Long totalBytes,
        Instant progressUpdatedAt,
        Integer progressStaleAfterMs,
        String failureCode,
        String failureSummary,
        ViewerLaunch viewerLaunch
    ) {
        public FileModelPreviewResult {
            projectId = requireText("projectId", projectId);
            fileId = requireOneOfOpaqueHandles("fileId", fileId, "lfh_", "cfh_");
            state = Objects.requireNonNull(state, "state");
            if (sourceRevisionId == null
                && state != ModelPreviewState.SOURCE_NOT_READY
                && state != ModelPreviewState.UNSUPPORTED) {
                throw new IllegalArgumentException(
                    "sourceRevisionId is required once an exact source exists"
                );
            }
            if (sourceRevisionId != null) {
                sourceRevisionId = requireOneOfOpaqueHandles(
                    "sourceRevisionId", sourceRevisionId, "lrh_", "crh_"
                );
            }
            allowedActions = Set.copyOf(
                Objects.requireNonNull(allowedActions, "allowedActions")
            );
            if (allowedActions.isEmpty()) {
                throw new IllegalArgumentException(
                    "allowedActions must not be empty"
                );
            }
            modelId = requireOptionalOpaqueHandle("modelId", modelId, "bmm_");
            revisionId = requireOptionalOpaqueHandle(
                "revisionId", revisionId, "bmr_"
            );
            jobId = requireOptionalOpaqueHandle("jobId", jobId, "bmj_");
            phase = requireOptionalText("phase", phase);
            failureCode = requireOptionalText("failureCode", failureCode);
            failureSummary = requireOptionalText("failureSummary", failureSummary);

            validateProgress(
                state,
                phase,
                progressBasisPoints,
                completedUnits,
                totalUnits,
                loadedBytes,
                totalBytes,
                progressUpdatedAt,
                progressStaleAfterMs
            );

            if (viewerLaunch != null && state != ModelPreviewState.READY) {
                throw new IllegalArgumentException(
                    "viewerLaunch is only valid for READY"
                );
            }
            if (state == ModelPreviewState.READY
                && (modelId == null || revisionId == null)) {
                throw new IllegalArgumentException(
                    "READY requires opaque model and revision handles"
                );
            }
            if (viewerLaunch != null
                && (!projectId.equals(viewerLaunch.projectId())
                    || !modelId.equals(viewerLaunch.modelId())
                    || !revisionId.equals(viewerLaunch.revisionId()))) {
                throw new IllegalArgumentException(
                    "viewerLaunch binding must match file preview binding"
                );
            }
            if (state == ModelPreviewState.QUEUED
                || state == ModelPreviewState.WORKER_UNAVAILABLE
                || state == ModelPreviewState.RUNNING) {
                if (pollAfterMs == null || pollAfterMs < 2_000) {
                    throw new IllegalArgumentException(
                        "pollAfterMs must be at least 2000 while work is active"
                    );
                }
                requireActiveTaskIdentity(modelId, revisionId, jobId);
            } else if (pollAfterMs != null) {
                throw new IllegalArgumentException(
                    "pollAfterMs is only valid while work is active"
                );
            }
            if (state == ModelPreviewState.FAILED) {
                requireActiveTaskIdentity(modelId, revisionId, jobId);
                failureCode = requireText("failureCode", failureCode);
                failureSummary = requireText("failureSummary", failureSummary);
            } else if (failureCode != null || failureSummary != null) {
                throw new IllegalArgumentException(
                    "failure details are only valid for FAILED"
                );
            }
        }

        private static void requireActiveTaskIdentity(
            String modelId,
            String revisionId,
            String jobId
        ) {
            if (modelId == null || revisionId == null || jobId == null) {
                throw new IllegalArgumentException(
                    "active and failed work requires opaque model, revision and job handles"
                );
            }
        }

        private static void validateProgress(
            ModelPreviewState state,
            String phase,
            Integer progressBasisPoints,
            Long completedUnits,
            Long totalUnits,
            Long loadedBytes,
            Long totalBytes,
            Instant progressUpdatedAt,
            Integer progressStaleAfterMs
        ) {
            boolean active = state == ModelPreviewState.QUEUED
                || state == ModelPreviewState.WORKER_UNAVAILABLE
                || state == ModelPreviewState.RUNNING;
            if (!active) {
                if (phase != null || progressBasisPoints != null
                    || completedUnits != null || totalUnits != null
                    || loadedBytes != null || totalBytes != null
                    || progressUpdatedAt != null || progressStaleAfterMs != null) {
                    throw new IllegalArgumentException(
                        "conversion progress is only valid while work is active"
                    );
                }
                return;
            }
            boolean hasProgress = phase != null
                || progressBasisPoints != null || completedUnits != null
                || totalUnits != null || loadedBytes != null
                || totalBytes != null || progressUpdatedAt != null
                || progressStaleAfterMs != null;
            if (!hasProgress) return;
            if (phase == null || progressUpdatedAt == null) {
                throw new IllegalArgumentException(
                    "persisted progress requires phase and progressUpdatedAt"
                );
            }
            if (!ACTIVE_CONVERSION_PHASES.contains(phase)) {
                throw new IllegalArgumentException(
                    "phase is not a supported active conversion phase"
                );
            }
            if (progressBasisPoints != null
                && (progressBasisPoints < 0 || progressBasisPoints > 10_000)) {
                throw new IllegalArgumentException(
                    "progressBasisPoints must be between zero and 10000"
                );
            }
            validateProgressPair("units", completedUnits, totalUnits);
            validateProgressPair("bytes", loadedBytes, totalBytes);
            if (progressStaleAfterMs != null && progressStaleAfterMs < 8_001) {
                throw new IllegalArgumentException(
                    "progressStaleAfterMs must be greater than 8000"
                );
            }
        }

        private static void validateProgressPair(
            String name,
            Long completed,
            Long total
        ) {
            if ((completed == null) != (total == null)) {
                throw new IllegalArgumentException(
                    name + " progress requires completed and total together"
                );
            }
            if (completed != null
                && (completed < 0L || total <= 0L || completed > total)) {
                throw new IllegalArgumentException(name + " progress is invalid");
            }
        }
    }

    public enum ViewerArtifactCode {
        FRAGMENTS_MODEL,
        PROPERTIES,
        RELATIONS,
        COMPONENT_INDEX,
        MODEL_METADATA,
        QUALITY_REPORT,
        THUMBNAIL_IMAGE,
        PREVIEW_IMAGE,
        MANIFEST
    }

    public enum StandardMappingStatus {
        UNMAPPED,
        MAPPED,
        AMBIGUOUS
    }

    public record ReadyModelSummary(
        String modelId,
        String revisionId,
        String modelName,
        String revisionLabel,
        String originalName,
        long componentCount,
        String artifactSetDigest,
        Instant readyAt
    ) {
        public ReadyModelSummary {
            modelId = requireText("modelId", modelId);
            revisionId = requireText("revisionId", revisionId);
            modelName = requireText("modelName", modelName);
            revisionLabel = requireText("revisionLabel", revisionLabel);
            originalName = requireText("originalName", originalName);
            if (componentCount < 0L) {
                throw new IllegalArgumentException(
                    "componentCount must not be negative"
                );
            }
            artifactSetDigest = requireSha256(
                "artifactSetDigest",
                artifactSetDigest
            );
            readyAt = Objects.requireNonNull(readyAt, "readyAt");
        }
    }

    public record ReadyModelPage(
        String projectId,
        List<ReadyModelSummary> items,
        String nextCursor,
        boolean hasMore,
        long total
    ) {
        public ReadyModelPage {
            projectId = requireText("projectId", projectId);
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            if (total < 0L) {
                throw new IllegalArgumentException("total must not be negative");
            }
            if (hasMore && !isOpaqueReadyModelCursor(nextCursor)) {
                throw new IllegalArgumentException(
                    "nextCursor must be an opaque ready-model cursor when hasMore is true"
                );
            }
            if (!hasMore && nextCursor != null) {
                throw new IllegalArgumentException(
                    "nextCursor must be null when hasMore is false"
                );
            }
        }
    }

    public record ViewerLaunch(
        String launchCode,
        String projectId,
        String modelId,
        String revisionId,
        String artifactSetDigest,
        Instant expiresAt,
        Set<ViewerAction> allowedActions
    ) {
        public ViewerLaunch {
            launchCode = requireOpaqueHandle(
                "launchCode",
                launchCode,
                "bimlaunch_"
            );
            projectId = requireText("projectId", projectId);
            modelId = requireText("modelId", modelId);
            revisionId = requireText("revisionId", revisionId);
            artifactSetDigest = requireSha256(
                "artifactSetDigest",
                artifactSetDigest
            );
            expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
            allowedActions = requireActions(allowedActions);
        }
    }

    public record ViewerLaunchExchangeRequest(String launchCode) {
        public ViewerLaunchExchangeRequest {
            launchCode = requireOpaqueHandle(
                "launchCode",
                launchCode,
                "bimlaunch_"
            );
        }
    }

    public record ViewerSession(
        String sessionHandle,
        String projectId,
        String modelId,
        String revisionId,
        String artifactSetDigest,
        Instant expiresAt,
        Set<ViewerAction> allowedActions
    ) {
        public ViewerSession {
            sessionHandle = requireOpaqueHandle(
                "sessionHandle",
                sessionHandle,
                "bimsession_"
            );
            projectId = requireText("projectId", projectId);
            modelId = requireText("modelId", modelId);
            revisionId = requireText("revisionId", revisionId);
            artifactSetDigest = requireSha256(
                "artifactSetDigest",
                artifactSetDigest
            );
            expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
            allowedActions = requireActions(allowedActions);
        }
    }

    public record ArtifactRangeDescriptor(
        String artifactHandle,
        String projectId,
        String modelId,
        String revisionId,
        String artifactSetDigest,
        BimArtifactPayloadSlot payloadSlot,
        String contentType,
        long sizeBytes,
        boolean rangeSupported
    ) {
        public ArtifactRangeDescriptor {
            artifactHandle = requireArtifactHandle(artifactHandle);
            projectId = requireText("projectId", projectId);
            modelId = requireText("modelId", modelId);
            revisionId = requireText("revisionId", revisionId);
            artifactSetDigest = requireSha256(
                "artifactSetDigest",
                artifactSetDigest
            );
            payloadSlot = Objects.requireNonNull(payloadSlot, "payloadSlot");
            if (!payloadSlot.defaultMimeType().equals(contentType)) {
                throw new IllegalArgumentException(
                    "contentType must match the payload slot contract"
                );
            }
            if (sizeBytes <= 0L) {
                throw new IllegalArgumentException("sizeBytes must be positive");
            }
        }
    }

    public record ViewerArtifact(
        String artifactHandle,
        ViewerArtifactCode artifactCode,
        String contentType,
        long sizeBytes,
        String checksum,
        boolean rangeSupported
    ) {
        public ViewerArtifact {
            artifactHandle = requireArtifactHandle(artifactHandle);
            artifactCode = Objects.requireNonNull(artifactCode, "artifactCode");
            contentType = requireText("contentType", contentType);
            if (sizeBytes <= 0L) {
                throw new IllegalArgumentException("sizeBytes must be positive");
            }
            checksum = requireSha256("checksum", checksum);
        }
    }

    public record ViewerArtifactCatalog(
        String projectId,
        String modelId,
        String revisionId,
        String artifactSetDigest,
        List<ViewerArtifact> artifacts
    ) {
        public ViewerArtifactCatalog {
            projectId = requireText("projectId", projectId);
            modelId = requireText("modelId", modelId);
            revisionId = requireText("revisionId", revisionId);
            artifactSetDigest = requireSha256(
                "artifactSetDigest",
                artifactSetDigest
            );
            artifacts = List.copyOf(Objects.requireNonNull(artifacts, "artifacts"));
            Set<ViewerArtifactCode> codes = artifacts.stream()
                .map(ViewerArtifact::artifactCode)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
            if (codes.size() != artifacts.size()) {
                throw new IllegalArgumentException("artifact codes must be unique");
            }
            if (!codes.equals(Set.of(ViewerArtifactCode.FRAGMENTS_MODEL))
                && codes.size() != ViewerArtifactCode.values().length) {
                throw new IllegalArgumentException(
                    "artifacts must be geometry-only or contain the exact eight payloads and manifest"
                );
            }
        }
    }

    public record ComponentRow(
        String componentUuid,
        String platformComponentLocator,
        String componentLocalId,
        String componentName,
        String componentCategory,
        String componentType,
        String floorName,
        String componentLocalCode,
        String sourceNativeId,
        StandardMappingStatus standardMappingStatus
    ) {
        public ComponentRow {
            componentUuid = requireOptionalText("componentUuid", componentUuid);
            platformComponentLocator = requireOptionalText(
                "platformComponentLocator",
                platformComponentLocator
            );
            componentLocalId = requireText("componentLocalId", componentLocalId);
            componentName = requireText("componentName", componentName);
            componentCategory = requireOptionalText(
                "componentCategory",
                componentCategory
            );
            componentType = requireOptionalText("componentType", componentType);
            floorName = requireOptionalText("floorName", floorName);
            componentLocalCode = requireOptionalPlatformCode(
                "componentLocalCode",
                componentLocalCode
            );
            sourceNativeId = requireOptionalText("sourceNativeId", sourceNativeId);
            standardMappingStatus = Objects.requireNonNull(
                standardMappingStatus,
                "standardMappingStatus"
            );
            if (standardMappingStatus == StandardMappingStatus.MAPPED) {
                componentUuid = requireText("componentUuid", componentUuid);
                componentLocalCode = requirePlatformCode(
                    "componentLocalCode",
                    componentLocalCode
                );
            } else if (componentUuid != null
                || componentLocalCode != null
                || platformComponentLocator != null) {
                throw new IllegalArgumentException(
                    "unmapped components must not expose invented platform identity"
                );
            }
        }
    }

    public record ComponentPage(
        String projectId,
        String modelId,
        String revisionId,
        String filePlatformCode,
        List<ComponentRow> items,
        String nextCursor,
        boolean hasMore,
        long total
    ) {
        public ComponentPage {
            projectId = requireText("projectId", projectId);
            modelId = requireText("modelId", modelId);
            revisionId = requireText("revisionId", revisionId);
            filePlatformCode = requireOptionalPlatformCode(
                "filePlatformCode",
                filePlatformCode
            );
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            for (ComponentRow item : items) {
                String expectedLocator = filePlatformCode == null
                    || item.componentLocalCode() == null
                    ? null
                    : filePlatformCode + "/" + item.componentLocalCode();
                if (!Objects.equals(
                    expectedLocator,
                    item.platformComponentLocator()
                )) {
                    throw new IllegalArgumentException(
                        "platformComponentLocator must equal "
                            + "filePlatformCode/componentLocalCode"
                    );
                }
            }
            if (total < 0L) {
                throw new IllegalArgumentException("total must not be negative");
            }
            if (hasMore && !isOpaqueComponentCursor(nextCursor)) {
                throw new IllegalArgumentException(
                    "nextCursor must be an opaque component cursor when hasMore is true"
                );
            }
            if (!hasMore && nextCursor != null) {
                throw new IllegalArgumentException(
                    "nextCursor must be null when hasMore is false"
                );
            }
        }
    }

    private static boolean isOpaqueComponentCursor(String cursor) {
        return cursor != null
            && cursor.startsWith("bimcompcur_")
            && cursor.length() > "bimcompcur_".length()
            && OPAQUE_HANDLE.matcher(cursor).matches();
    }

    private static boolean isOpaqueReadyModelCursor(String cursor) {
        return cursor != null
            && cursor.startsWith("bimreadycur_")
            && cursor.length() > "bimreadycur_".length()
            && OPAQUE_HANDLE.matcher(cursor).matches();
    }

    private static String requireOpaqueHandle(
        String fieldName,
        String value,
        String prefix
    ) {
        if (value == null
            || !value.startsWith(prefix)
            || value.length() <= prefix.length()
            || !OPAQUE_HANDLE.matcher(value).matches()) {
            throw new IllegalArgumentException(
                fieldName + " must be an opaque " + prefix + " handle"
            );
        }
        return value;
    }

    private static String requireOptionalOpaqueHandle(
        String fieldName,
        String value,
        String prefix
    ) {
        return value == null ? null : requireOpaqueHandle(fieldName, value, prefix);
    }

    private static String requireOneOfOpaqueHandles(
        String fieldName,
        String value,
        String... prefixes
    ) {
        for (String prefix : prefixes) {
            try {
                return requireOpaqueHandle(fieldName, value, prefix);
            } catch (IllegalArgumentException ignored) {
                // Try the next frozen handle family.
            }
        }
        throw new IllegalArgumentException(
            fieldName + " must use one of the approved opaque handle families"
        );
    }

    private static String requireArtifactHandle(String value) {
        if (value == null || !OPAQUE_ARTIFACT_HANDLE.matcher(value).matches()) {
            throw new IllegalArgumentException(
                "artifactHandle must be an opaque bimart_ handle"
            );
        }
        return value;
    }

    private static Set<ViewerAction> requireActions(
        Set<ViewerAction> allowedActions
    ) {
        Set<ViewerAction> copy = Set.copyOf(
            Objects.requireNonNull(allowedActions, "allowedActions")
        );
        if (copy.isEmpty()) {
            throw new IllegalArgumentException(
                "allowedActions must not be empty"
            );
        }
        return copy;
    }

    private static String requireText(String fieldName, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value.trim();
    }

    private static String requireOptionalText(
        String fieldName,
        String value
    ) {
        return value == null ? null : requireText(fieldName, value);
    }

    private static String requirePlatformCode(String fieldName, String value) {
        value = requireText(fieldName, value);
        if (!PLATFORM_CODE.matcher(value).matches()) {
            throw new IllegalArgumentException(
                fieldName + " must use uppercase platform-code characters"
            );
        }
        return value;
    }

    private static String requireOptionalPlatformCode(
        String fieldName,
        String value
    ) {
        return value == null ? null : requirePlatformCode(fieldName, value);
    }

    private static String requireSha256(String fieldName, String value) {
        value = requireText(fieldName, value);
        if (!SHA_256.matcher(value).matches()) {
            throw new IllegalArgumentException(
                fieldName + " must be lowercase SHA-256"
            );
        }
        return value;
    }
}
