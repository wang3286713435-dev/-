package com.zhuoyu.delivery.datasteward.asset.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.ContentSafety;
import com.zhuoyu.delivery.shared.api.PageResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public final class AssetDtos {

    private AssetDtos() {
    }

    // ===== project import =====

    public record ProjectBatchImportRequest(
        String sourceName,
        String csvText,
        @Valid
        List<ProjectImportRow> rows
    ) {
    }

    public record ProjectImportRow(
        @NotBlank(message = "项目编码不能为空")
        String code,
        @NotBlank(message = "项目名称不能为空")
        String name,
        String industryType,
        String projectStage,
        String projectManagerName,
        String ownerOrgName,
        String assetSource
    ) {
    }

    public record ImportResultResponse(
        Long jobId,
        String jobType,
        String sourceName,
        String status,
        int totalCount,
        int successCount,
        int failureCount,
        List<ImportRowError> rowErrors
    ) {
    }

    public record ImportRowError(
        int rowNo,
        String rawPreview,
        String errorCode,
        String errorMessage
    ) {
    }

    // ===== project asset =====

    public record AssetProjectCreateRequest(
        @NotBlank(message = "项目编码不能为空")
        String code,
        @NotBlank(message = "项目名称不能为空")
        String name,
        String industryType,
        String projectStage,
        String projectManagerName,
        String ownerOrgName,
        String assetSource
    ) {
    }

    public record ProjectLifecycleCreateResponse(
        Long projectId,
        String projectCode,
        String projectName,
        Boolean projectAdminGranted,
        String storageWorkspaceStatus,
        String sectionRootStatus,
        Long sectionRootNodeId,
        AssetProjectResponse project
    ) {
    }

    public record AssetProjectArchiveRequest(
        Boolean confirmed,
        String confirmText
    ) {
    }

    public record AssetProjectArchiveResponse(
        Long projectId,
        String projectCode,
        String projectName,
        Boolean archived,
        String archiveStatus,
        Boolean objectStorageDeleted,
        Boolean nasTouched
    ) {
    }

    public record AssetProjectUpdateRequest(
        String name,
        String industryType,
        String projectStage,
        String projectManagerName,
        String ownerOrgName,
        String assetSource,
        String assetStatus
    ) {
    }

    public record AssetProjectIdentityUpdateRequest(
        String codePrefix
    ) {
    }

    public record AssetProjectResponse(
        Long projectId,
        String code,
        Integer sequenceNo,
        String codePrefix,
        String displayCode,
        String name,
        String industryType,
        String projectStage,
        String projectManagerName,
        String assetStatus,
        String assetSource,
        Integer modelCount,
        Long totalSizeBytes,
        Instant lastModelUpdatedAt,
        String projectSource,
        String projectCategory,
        String onboardingStatus,
        Integer fileCount,
        List<String> dominantFileKinds,
        Instant lastScanAt,
        Boolean hasMasterData,
        Boolean hasDeliveryStandard,
        Boolean governanceReady,
        List<String> permissionTags,
        String projectScope,
        String confidentialityLevel,
        Instant lastSeenAt,
        String lifecycleStatus,
        String indexEligibility,
        ProjectBusinessProfileSummaryResponse businessProfile,
        ProjectMembersSummaryResponse membersSummary,
        Boolean favorite,
        boolean canManageIdentity,
        boolean canEnterCollaboration
    ) {
        public AssetProjectResponse withCapabilities(
            boolean identityManageAllowed,
            boolean collaborationAllowed
        ) {
            return new AssetProjectResponse(
                projectId,
                code,
                sequenceNo,
                codePrefix,
                displayCode,
                name,
                industryType,
                projectStage,
                projectManagerName,
                assetStatus,
                assetSource,
                modelCount,
                totalSizeBytes,
                lastModelUpdatedAt,
                projectSource,
                projectCategory,
                onboardingStatus,
                fileCount,
                dominantFileKinds,
                lastScanAt,
                hasMasterData,
                hasDeliveryStandard,
                governanceReady,
                permissionTags,
                projectScope,
                confidentialityLevel,
                lastSeenAt,
                lifecycleStatus,
                indexEligibility,
                businessProfile,
                membersSummary,
                favorite,
                identityManageAllowed,
                collaborationAllowed
            );
        }

        public AssetProjectResponse withCanEnterCollaboration(boolean allowed) {
            return withCapabilities(canManageIdentity, allowed);
        }
    }

    public record AssetProjectFavoriteRequest(
        Boolean favorite
    ) {
    }

    public record ProjectBusinessProfileSummaryResponse(
        BigDecimal budgetAmount,
        BigDecimal contractAmount,
        BigDecimal receivedAmount,
        BigDecimal paymentProgressPercent,
        String contractClientName,
        BigDecimal projectProgressPercent,
        BigDecimal sourcePaymentProgressPercent,
        String paymentStatus,
        LocalDate plannedDeliveryDate,
        String currencyCode,
        String profileSource,
        LocalDateTime lastSyncedAt,
        Boolean financialVisible
    ) {
    }

    public record ProjectMembersSummaryResponse(
        Integer memberCount,
        Integer projectAdminCount,
        Integer deliveryEngineerCount,
        Integer viewerCount
    ) {
    }

    public sealed interface ProjectBusinessProfileView
        permits ProjectBusinessProfileResponse, ProjectBusinessProfilePublicResponse {
    }

    public record ProjectBusinessProfilePublicResponse(
        Long projectId,
        String projectCode,
        String projectName,
        ProjectMembersSummaryResponse membersSummary
    ) implements ProjectBusinessProfileView {
    }

    public record ProjectBusinessProfileResponse(
        Long projectId,
        String projectCode,
        String projectName,
        BigDecimal budgetAmount,
        BigDecimal contractAmount,
        BigDecimal receivedAmount,
        BigDecimal paymentProgressPercent,
        String contractClientName,
        BigDecimal projectProgressPercent,
        BigDecimal sourcePaymentProgressPercent,
        String paymentStatus,
        LocalDate expectedPaymentDate,
        LocalDate plannedStartDate,
        LocalDate plannedDeliveryDate,
        LocalDate actualDeliveryDate,
        String currencyCode,
        String businessRemark,
        String stagePaymentSummaryJson,
        String feishuRecordId,
        LocalDateTime feishuLastModifiedAt,
        String profileSource,
        String lastSyncDirection,
        LocalDateTime lastSyncedAt,
        ProjectMembersSummaryResponse membersSummary,
        Boolean editable,
        Boolean financialVisible,
        Long rowVersion
    ) implements ProjectBusinessProfileView {
    }

    public record ProjectBusinessProfileUpdateRequest(
        Long expectedVersion,
        BigDecimal budgetAmount,
        BigDecimal contractAmount,
        BigDecimal receivedAmount,
        String contractClientName,
        BigDecimal projectProgressPercent,
        BigDecimal sourcePaymentProgressPercent,
        String paymentStatus,
        LocalDate expectedPaymentDate,
        LocalDate plannedStartDate,
        LocalDate plannedDeliveryDate,
        LocalDate actualDeliveryDate,
        String currencyCode,
        String businessRemark,
        String stagePaymentSummaryJson,
        String feishuRecordId
    ) {
    }

    public record ProjectBusinessProfileImportRequest(
        String sourceName,
        String csvText,
        Boolean confirmed
    ) {
    }

    public record ProjectBusinessProfileFeishuSyncRequest(
        Integer maxRecords,
        Boolean confirmed
    ) {
    }

    public record ProjectBusinessProfileFeishuBindingRequest(
        String feishuRecordId,
        Long projectId,
        Boolean confirmed
    ) {
    }

    public record ProjectBusinessProfileFeishuSyncHealthResponse(
        Boolean enabled,
        Boolean configured,
        String status,
        String baseUrl,
        Boolean appCredentialConfigured,
        Boolean bitableAppConfigured,
        Boolean tableIdConfigured,
        Boolean viewIdConfigured,
        Integer pageSize,
        Integer maxRecords,
        String unavailableReason
    ) {
    }

    public record ProjectBusinessProfileFeishuSyncResponse(
        String sourceName,
        Boolean applied,
        Boolean feishuConfigured,
        Integer feishuRecordCount,
        Integer maxRecords,
        ProjectBusinessProfileImportResponse importPreview
    ) {
    }

    public record ProjectBusinessProfileFeishuBindingListResponse(
        String sourceName,
        Boolean feishuConfigured,
        Integer feishuRecordCount,
        Integer maxRecords,
        List<ProjectBusinessProfileFeishuBindingRow> rows
    ) {
    }

    public record ProjectBusinessProfileFeishuBindingResponse(
        String feishuRecordId,
        Long projectId,
        String projectCode,
        String projectName,
        String bindingStatus
    ) {
    }

    public record ProjectBusinessProfileFeishuBindingRow(
        String feishuRecordId,
        String projectCode,
        String projectName,
        Long boundProjectId,
        String boundProjectCode,
        String boundProjectName,
        String bindingStatus,
        String matchStatus,
        String action,
        String errorCode,
        String errorMessage
    ) {
    }

    public record ProjectBusinessProfileFeishuWritebackResponse(
        String sourceName,
        Boolean applied,
        Boolean feishuConfigured,
        Integer feishuRecordCount,
        Integer maxRecords,
        Integer totalCount,
        Integer changedCount,
        Integer appliedCount,
        Integer failedCount,
        List<ProjectBusinessProfileFeishuWritebackRow> rows,
        List<ProjectBusinessProfilePaymentRiskReminder> reminders
    ) {
    }

    public record ProjectBusinessProfileFeishuWritebackRow(
        Long projectId,
        String projectCode,
        String projectName,
        String feishuRecordId,
        String action,
        List<String> changes,
        String riskLevel,
        String riskMessage,
        String notificationPlaceholder,
        String errorCode,
        String errorMessage
    ) {
    }

    public record ProjectBusinessProfilePaymentRiskReminder(
        Long projectId,
        String projectCode,
        String projectName,
        LocalDate expectedPaymentDate,
        Integer daysUntilDue,
        BigDecimal contractAmount,
        BigDecimal receivedAmount,
        BigDecimal paymentProgressPercent,
        String paymentStatus,
        String riskLevel,
        String reminderMessage,
        String notificationPlaceholder
    ) {
    }

    public record ProjectBusinessProfileImportResponse(
        String sourceName,
        Boolean applied,
        int totalCount,
        int matchedCount,
        int unmatchedCount,
        int invalidCount,
        int changedCount,
        int unchangedCount,
        int appliedCount,
        List<ProjectBusinessProfileImportRowPreview> rows
    ) {
    }

    public record ProjectBusinessProfileImportRowPreview(
        int rowNo,
        String projectCode,
        String projectName,
        Long matchedProjectId,
        String matchedProjectCode,
        String matchedProjectName,
        String matchStatus,
        String action,
        String errorCode,
        String errorMessage,
        BigDecimal contractAmount,
        BigDecimal receivedAmount,
        BigDecimal paymentProgressPercent,
        BigDecimal projectProgressPercent,
        String contractClientName,
        String stagePaymentSummaryJson,
        String feishuRecordId,
        String paymentStatus,
        String currencyCode,
        LocalDate expectedPaymentDate,
        LocalDate plannedDeliveryDate,
        String businessRemark,
        List<String> changes
    ) {
    }

    // ===== path mapping =====

    public record PathMappingRequest(
        @NotNull(message = "项目ID不能为空")
        Long projectId,
        @NotBlank(message = "NAS路径不能为空")
        String nasPath,
        String providerCode,
        String matchStrategy,
        Integer sortOrder,
        String remark
    ) {
    }

    public record PathMappingUpdateRequest(
        String nasPath,
        String matchStrategy,
        Boolean enabled,
        Integer sortOrder,
        String remark
    ) {
    }

    public record PathMappingResponse(
        Long id,
        Long projectId,
        String projectCode,
        String projectName,
        String providerCode,
        String nasPath,
        String matchStrategy,
        Boolean enabled,
        Integer sortOrder,
        String remark,
        Instant createdAt
    ) {
    }

    // ===== NAS project discovery =====

    public record NasProjectDiscoveryRequest(
        @NotBlank(message = "NAS 根路径不能为空")
        String rootPath,
        String providerCode,
        String industryType,
        String projectStage,
        String assetSource,
        Boolean createMissingProjects,
        Boolean createPathMappings,
        Boolean dryRun
    ) {
    }

    public record NasProjectDiscoveryResponse(
        String rootPath,
        Boolean dryRun,
        Integer totalDirectories,
        Integer createdProjects,
        Integer updatedProjects,
        Integer createdMappings,
        Integer existingMappings,
        Integer pendingCodeReview,
        List<NasProjectDiscoveryRow> rows
    ) {
    }

    public record NasProjectDiscoveryRow(
        String directoryName,
        String nasPath,
        String projectCode,
        String suggestedProjectCode,
        String projectName,
        Long projectId,
        Long mappingId,
        Boolean projectCreated,
        Boolean mappingCreated,
        String status,
        String message,
        Boolean requiresManualReview,
        String reviewReason,
        String directoryType,
        List<String> matchedStandardFolders
    ) {
    }

    // ===== nonstandard NAS directory governance =====

    public record NonstandardDirectoryDiscoverRequest(
        @NotBlank(message = "NAS 根路径不能为空")
        String rootPath,
        String providerCode,
        List<String> deferredProjectCodes,
        String ownerName
    ) {
    }

    public record NonstandardDirectoryDiscoverResponse(
        String rootPath,
        Integer discoveredCount,
        Integer createdOrUpdatedCount,
        List<NonstandardDirectoryResponse> rows
    ) {
    }

    public record NonstandardDirectoryUpdateRequest(
        String governanceStatus,
        String riskType,
        String suggestedProjectCode,
        String suggestedProjectName,
        String reviewReason,
        String agentSuggestion,
        String manualDecision,
        String decisionReason,
        String ownerName
    ) {
    }

    public record NonstandardDirectoryResponse(
        Long id,
        String providerCode,
        String rootPath,
        String directoryName,
        String nasPath,
        String directoryType,
        String riskType,
        String governanceStatus,
        String suggestedProjectCode,
        String suggestedProjectName,
        String duplicateBaseCode,
        String standardFoldersJson,
        String reviewReason,
        String agentSuggestion,
        String manualDecision,
        String decisionReason,
        String ownerName,
        Long decidedBy,
        Instant decidedAt,
        Instant createdAt,
        Instant updatedAt,
        Long createdBy
    ) {
    }

    // ===== NAS scan =====

    public record NasScanRequest(
        @NotBlank(message = "存储根编码不能为空")
        String rootCode,
        @NotBlank(message = "NAS 根路径不能为空")
        String rootPath,
        Long projectId,
        String projectCode,
        Boolean recursive,
        List<String> extensions,
        Boolean skipLowValueDirectories,
        List<String> skipDirectoryKeywords,
        String versionNo,
        String discipline,
        String sourceName
    ) {
    }

    public record ScanTaskResponse(
        Long id,
        String rootCode,
        String rootPath,
        Long projectId,
        String projectCode,
        Boolean recursive,
        String extensions,
        Boolean skipLowValueDirectories,
        String skipDirectoryKeywords,
        String status,
        String progressMessage,
        Integer progressCurrent,
        Integer progressTotal,
        BigDecimal progressPercent,
        Boolean cancelRequested,
        Integer totalScanned,
        Integer autoIngested,
        Integer pendingReview,
        Integer failedCount,
        Integer skippedLowValue,
        Integer skippedDirectories,
        String lastScannedPath,
        String failureReason,
        String scanReportJson,
        Instant startedAt,
        Instant completedAt,
        Instant createdAt,
        Instant updatedAt,
        Long createdBy
    ) {
    }

    public record ScanReportResponse(
        Long scanTaskId,
        String rootCode,
        String rootPath,
        Long projectId,
        String projectCode,
        String status,
        Integer progressCurrent,
        Integer progressTotal,
        BigDecimal progressPercent,
        String progressMessage,
        Integer totalScanned,
        Integer autoIngested,
        Integer pendingReview,
        Integer failedCount,
        Integer skippedLowValue,
        Integer skippedDirectories,
        String lastScannedPath,
        String failureReason,
        String scanReportJson,
        Instant startedAt,
        Instant completedAt
    ) {
    }

    // ===== scan candidate / review =====

    public record ScanCandidateResponse(
        Long id,
        Long scanTaskId,
        Long matchedProjectId,
        String matchedProjectCode,
        String rawPath,
        String fileName,
        String fileExt,
        Long sizeBytes,
        Instant lastModifiedAt,
        String detectedFileKind,
        String detectedDiscipline,
        String detectedVersionNo,
        String confidenceLevel,
        String reviewStatus,
        String reviewMessage,
        String reviewedBy,
        Instant reviewedAt,
        Long createdFileResourceId
    ) {
    }

    public record ReviewUpdateRequest(
        Long matchedProjectId,
        String matchedProjectCode,
        String detectedFileKind,
        String detectedDiscipline,
        String detectedVersionNo,
        String reviewMessage
    ) {
    }

    // ===== file asset =====

    public record FileAssetResponse(
        Long fileId,
        String assetUuid,
        Long projectId,
        String projectCode,
        String projectName,
        String fileName,
        String fileExt,
        String fileKind,
        String discipline,
        String versionNo,
        Long sizeBytes,
        String checksum,
        String storageProvider,
        String storagePath,
        String logicalPath,
        String sourceType,
        String processStatus,
        String reviewStatus,
        String confidenceLevel,
        Instant createdAt,
        Instant updatedAt,
        List<String> permissionTags,
        String projectScope,
        String confidentialityLevel,
        Instant lastSeenAt,
        String lifecycleStatus,
        String indexEligibility,
        ContentSafety contentSafety
    ) {
        public FileAssetResponse {
            if (contentSafety == null) contentSafety = ContentSafety.unknown();
        }
        public FileAssetResponse(Long fileId, String assetUuid, Long projectId, String projectCode, String projectName,
            String fileName, String fileExt, String fileKind, String discipline, String versionNo, Long sizeBytes,
            String checksum, String storageProvider, String storagePath, String logicalPath, String sourceType,
            String processStatus, String reviewStatus, String confidenceLevel, Instant createdAt, Instant updatedAt,
            List<String> permissionTags, String projectScope, String confidentialityLevel, Instant lastSeenAt,
            String lifecycleStatus, String indexEligibility) {
            this(fileId, assetUuid, projectId, projectCode, projectName, fileName, fileExt, fileKind, discipline,
                versionNo, sizeBytes, checksum, storageProvider, storagePath, logicalPath, sourceType, processStatus,
                reviewStatus, confidenceLevel, createdAt, updatedAt, permissionTags, projectScope, confidentialityLevel,
                lastSeenAt, lifecycleStatus, indexEligibility, null);
        }
    }

    public record FileAssetMetadataUpdateRequest(
        String fileKind,
        String discipline,
        String versionNo,
        String confidenceLevel,
        String reviewStatus
    ) {
    }

    public record FilePreviewResponse(
        Long fileId,
        Long projectId,
        String projectCode,
        String projectName,
        String fileName,
        String fileExt,
        String fileKind,
        String previewStatus,
        String previewMode,
        Boolean previewAvailable,
        String conversionStatus,
        Boolean conversionRequired,
        String message,
        List<String> supportedActions,
        Boolean downloadOnly,
        String statusLabel,
        String actionHint,
        String riskLevel,
        Boolean previewAllowed,
        Boolean downloadAllowed,
        String accessPolicyMessage,
        String viewerRoute,
        Instant updatedAt
    ) {
    }

    public record PreviewArtifactResponse(
        Long fileId,
        String assetUuid,
        Long projectId,
        String artifactType,
        String previewStatus,
        Boolean conversionRequired,
        String generationStatus,
        String storageState,
        String contentType,
        Long sizeBytes,
        Instant lastVerifiedAt,
        String message
    ) {
    }

    // ===== model asset (existing, keep) =====

    public record ModelAssetResponse(
        Long fileId,
        String assetUuid,
        Long projectId,
        String projectCode,
        String projectName,
        String originalName,
        Long sizeBytes,
        String versionNo,
        String processStatus,
        String storageProvider,
        String logicalPath,
        String discipline,
        String sourceType,
        Instant lastVerifiedAt,
        String accessUrl,
        List<String> permissionTags,
        String projectScope,
        String confidentialityLevel,
        Instant lastSeenAt,
        String lifecycleStatus,
        String indexEligibility
    ) {
    }

    // ===== capacity =====

    public record CapacityDashboardResponse(
        Integer projectCount,
        Integer modelFileCount,
        Long totalSizeBytes,
        List<CapacityByDiscipline> byDiscipline,
        List<CapacityByProject> topProjects
    ) {
    }

    public record CapacityByDiscipline(
        String discipline,
        Integer fileCount,
        Long totalSizeBytes
    ) {
    }

    public record CapacityByProject(
        Long projectId,
        String projectCode,
        String projectName,
        Integer fileCount,
        Long totalSizeBytes
    ) {
    }

    // ===== discipline =====

    public record DisciplineResponse(
        Long id,
        String code,
        String name,
        Long projectId,
        String scope,
        Integer sortOrder
    ) {
    }

    // ===== import job =====

    public record ImportJobResponse(
        Long id,
        String jobType,
        String sourceName,
        String status,
        Integer totalCount,
        Integer successCount,
        Integer failureCount,
        String reportJson,
        Instant createdAt
    ) {
    }

    // ===== storage =====

    public record StorageAccessResponse(
        Long fileId,
        String providerCode,
        String accessUrl,
        Boolean downloadable,
        String message
    ) {
    }

    public record StorageRoot(
        @NotNull
        Long id,
        String providerCode,
        String rootCode,
        String displayName,
        String rootPath
    ) {
    }

    public record StorageRootRequest(
        @NotBlank(message = "存储提供方编码不能为空")
        String providerCode,
        @NotBlank(message = "根编码不能为空")
        String rootCode,
        @NotBlank(message = "显示名称不能为空")
        String displayName,
        @NotBlank(message = "根路径不能为空")
        String rootPath
    ) {
    }

    // ===== batch 2: jobs =====

    public record JobCreateRequest(
        @NotBlank(message = "任务类型不能为空")
        String jobType,
        Long projectId,
        String targetType,
        Long targetId,
        String requestPayload
    ) {
    }

    public record JobResponse(
        Long id,
        String jobType,
        String status,
        Long projectId,
        String targetType,
        Long targetId,
        String requestPayload,
        Integer progressCurrent,
        Integer progressTotal,
        java.math.BigDecimal progressPercent,
        String progressMessage,
        String failureReason,
        Integer retryCount,
        Integer maxRetries,
        Long createdBy,
        java.time.Instant startedAt,
        java.time.Instant completedAt,
        java.time.Instant createdAt,
        java.time.Instant updatedAt
    ) {
    }

    // ===== batch 2: checksum =====

    public record ChecksumJobRequest(
        @NotNull(message = "文件资产ID不能为空")
        Long fileId
    ) {
    }

    public record BatchChecksumRequest(
        @NotNull(message = "项目ID不能为空")
        Long projectId
    ) {
    }

    // ===== batch 2: capacity statistics =====

    public record CapacityStatisticsResponse(
        Integer projectCount,
        Integer fileCount,
        Integer modelFileCount,
        Integer drawingFileCount,
        Long totalSizeBytes,
        java.util.List<CapacityByFileKind> byFileKind,
        java.util.List<CapacityByDiscipline> byDiscipline,
        java.util.List<CapacityByProject> topProjects,
        java.time.Instant lastUpdatedAt
    ) {
    }

    public record CapacityByFileKind(
        String fileKind,
        Integer fileCount,
        Long totalSizeBytes
    ) {
    }

    // ===== asset quality overview =====

    public record AssetQualityOverviewResponse(
        Long riskSignalCount,
        Long pendingReviewCount,
        Long failedScanCount,
        Long runningScanCount,
        Long missingChecksumCount,
        Long missingConfidenceCount,
        Long missingDisciplineCount,
        Long missingVersionCount,
        Long missingStoragePathCount,
        Long zeroSizeFileCount,
        Long nonstandardPendingCount,
        Long nonstandardApprovedCount,
        java.time.Instant latestAssetUpdatedAt,
        java.time.Instant latestEventAt,
        java.util.List<AssetQualityMetric> metrics,
        java.util.List<AssetQualityProjectRisk> topRiskProjects,
        java.util.List<EventResponse> recentEvents
    ) {
    }

    public record AssetQualityMetric(
        String code,
        String label,
        String severity,
        Long count,
        String description
    ) {
    }

    public record AssetQualityProjectRisk(
        Long projectId,
        String projectCode,
        String projectName,
        Long missingChecksumCount,
        Long missingConfidenceCount,
        Long missingDisciplineCount,
        Long missingVersionCount,
        Long missingStoragePathCount,
        Long zeroSizeFileCount,
        Long pendingReviewCount,
        Long failedScanCount,
        Long totalRiskCount
    ) {
    }

    // ===== batch 2: events =====

    public record EventQueryRequest(
        Long afterEventId,
        java.time.Instant fromTime,
        java.time.Instant toTime,
        Long projectId,
        String eventType,
        String actionCode,
        Integer limit
    ) {
    }

    public record EventResponse(
        Long id,
        String eventType,
        Long projectId,
        String aggregateType,
        String aggregateId,
        String actionCode,
        Long operatorId,
        String sourceType,
        String summary,
        String payloadJson,
        String traceId,
        java.time.Instant createdAt,
        List<String> permissionTags,
        String projectScope,
        String confidentialityLevel,
        java.time.Instant lastSeenAt,
        String lifecycleStatus,
        String indexEligibility
    ) {
    }

    // ===== batch 3: agent API key =====

    public record AgentApiKeyCreateRequest(
        @NotBlank(message = "Key名称不能为空")
        String keyName,
        @NotBlank(message = "授权范围不能为空")
        String scopeType,
        java.util.List<Long> projectIds,
        java.time.Instant expiresAt,
        String remark
    ) {
    }

    public record AgentApiKeyResponse(
        Long id,
        String keyName,
        String keyPrefix,
        String status,
        String scopeType,
        java.util.List<Long> projectIds,
        java.time.Instant expiresAt,
        java.time.Instant lastUsedAt,
        String lastUsedIp,
        Long createdBy,
        Long revokedBy,
        java.time.Instant revokedAt,
        String remark,
        java.time.Instant createdAt,
        java.time.Instant updatedAt
    ) {
    }

    public record AgentApiKeyCreateResponse(
        Long id,
        String keyName,
        String keyPrefix,
        String plainApiKey,
        String status,
        String scopeType,
        java.util.List<Long> projectIds,
        java.time.Instant expiresAt,
        String remark,
        java.time.Instant createdAt
    ) {
    }

    // ===== batch 3: agent annotation =====

    public record AgentAnnotationRequest(
        @NotNull(message = "项目ID不能为空")
        Long projectId,
        @NotBlank(message = "目标类型不能为空")
        String targetType,
        @NotNull(message = "目标ID不能为空")
        Long targetId,
        @NotBlank(message = "标注内容不能为空")
        String content
    ) {
    }

    public record AgentAnnotationResponse(
        Long id,
        Long apiKeyId,
        Long projectId,
        String targetType,
        Long targetId,
        String content,
        String status,
        java.time.Instant createdAt
    ) {
    }

    // ===== batch 3: agent query params =====

    public record AgentFileQueryParams(
        Long projectId,
        String fileKind,
        String discipline,
        String fileName,
        String fileExt,
        String sourceType,
        String keyword
    ) {
    }

    public record AgentEventQueryParams(
        Long afterEventId,
        java.time.Instant fromTime,
        java.time.Instant toTime,
        Long projectId,
        String eventType,
        String actionCode,
        Integer limit
    ) {
    }

    public record AgentJobQueryParams(
        Long projectId,
        String jobType,
        String status
    ) {
    }

    // ===== batch 3: delete request =====

    public record DeleteRequestCreateRequest(
        @NotNull(message = "项目ID不能为空")
        Long projectId,
        @NotNull(message = "文件ID不能为空")
        Long fileId,
        @NotBlank(message = "删除类型不能为空")
        String deleteType,
        @NotBlank(message = "删除原因不能为空")
        String reason
    ) {
    }

    public record DeleteRequestResponse(
        Long id,
        String requestNo,
        Long projectId,
        Long fileId,
        String deleteType,
        String reason,
        String status,
        String requestedByType,
        Long requestedBy,
        Long approvedBy,
        java.time.Instant approvedAt,
        Long rejectedBy,
        java.time.Instant rejectedAt,
        Long executedBy,
        java.time.Instant executedAt,
        String failureReason,
        java.time.Instant createdAt,
        java.time.Instant updatedAt
    ) {
    }

    public record DeleteApprovalRequest(
        String comment
    ) {
    }

    // ===== batch 3: quarantine record =====

    public record QuarantineRecordResponse(
        Long id,
        Long deleteRequestId,
        Long projectId,
        Long fileId,
        String originalPath,
        String quarantinePath,
        String status,
        java.time.Instant quarantineUntil,
        String requestedByType,
        Long requestedBy,
        Long approvedBy,
        Long executedBy,
        Long restoredBy,
        Long permanentDeletedBy,
        String failureReason,
        java.time.Instant createdAt,
        java.time.Instant updatedAt
    ) {
    }

    // ===== phase2 batch1: readonly catalog =====

    public record CatalogProjectResponse(
        Long projectId,
        String projectCode,
        String projectName,
        String projectStage,
        String assetSource,
        Integer fileCount,
        Long totalSizeBytes,
        String confidenceLevel
    ) {
    }

    public record CatalogDirectoryResponse(
        String directoryPath,
        Long projectId,
        String projectCode,
        Integer fileCount,
        Long totalSizeBytes,
        String directoryName,
        Boolean hasChildren,
        Boolean physicalDirectory
    ) {
    }

    public record CatalogDirectoryChildrenResponse(
        Long projectId,
        String projectCode,
        String directoryPath,
        List<CatalogDirectoryResponse> directories,
        PageResponse<CatalogFileResponse> files
    ) {
    }

    public record CatalogFileResponse(
        Long fileId,
        String assetUuid,
        Long projectId,
        String projectCode,
        String projectName,
        String fileName,
        String fileExt,
        String fileKind,
        String disciplineCode,
        String disciplineName,
        String version,
        Long sizeBytes,
        String checksum,
        String status,
        String confidenceLevel,
        String storageProvider,
        String storageState,
        String accessSource,
        String logicalPath,
        Boolean storagePathVisible,
        String storagePathVisibilityReason,
        List<String> qualityFlags,
        java.time.Instant lastVerifiedAt,
        java.time.Instant updatedAt,
        Boolean agentReadable,
        String agentReadReason,
        List<String> agentContractView,
        String ownershipStatus,
        String ownershipType,
        String ownershipNodeKey,
        String ownershipNodeLabel,
        String ownershipNodePath,
        String ownershipConfidence,
        String ownershipSource,
        Boolean registered,
        String registrationStatus,
        FileCapabilityResponse capabilities,
        ContentSafety contentSafety
    ) {
        public CatalogFileResponse {
            if (contentSafety == null) contentSafety = ContentSafety.unknown();
            capabilities = contentCapabilities(capabilities, contentSafety);
        }
        public CatalogFileResponse(Long fileId, String assetUuid, Long projectId, String projectCode, String projectName,
            String fileName, String fileExt, String fileKind, String disciplineCode, String disciplineName,
            String version, Long sizeBytes, String checksum, String status, String confidenceLevel, String storageProvider,
            String storageState, String accessSource, String logicalPath, Boolean storagePathVisible,
            String storagePathVisibilityReason, List<String> qualityFlags, Instant lastVerifiedAt, Instant updatedAt,
            Boolean agentReadable, String agentReadReason, List<String> agentContractView, String ownershipStatus,
            String ownershipType, String ownershipNodeKey, String ownershipNodeLabel, String ownershipNodePath,
            String ownershipConfidence, String ownershipSource, Boolean registered, String registrationStatus,
            FileCapabilityResponse capabilities) {
            this(fileId, assetUuid, projectId, projectCode, projectName, fileName, fileExt, fileKind, disciplineCode,
                disciplineName, version, sizeBytes, checksum, status, confidenceLevel, storageProvider, storageState,
                accessSource, logicalPath, storagePathVisible, storagePathVisibilityReason, qualityFlags, lastVerifiedAt,
                updatedAt, agentReadable, agentReadReason, agentContractView, ownershipStatus, ownershipType,
                ownershipNodeKey, ownershipNodeLabel, ownershipNodePath, ownershipConfidence, ownershipSource,
                registered, registrationStatus, capabilities, null);
        }
    }

    public record FileCapabilityResponse(
        java.util.Set<FileAction> allowedActions,
        String disabledReason
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CatalogFileDetailResponse(
        Long fileId,
        String assetUuid,
        Long projectId,
        String projectCode,
        String projectName,
        String fileName,
        String fileExt,
        String fileKind,
        String disciplineCode,
        String disciplineName,
        String version,
        Long sizeBytes,
        String checksum,
        String status,
        String confidenceLevel,
        String storageProvider,
        String storageState,
        String accessSource,
        String logicalPath,
        String storagePath,
        Boolean storagePathVisible,
        String storagePathVisibilityReason,
        List<String> qualityFlags,
        java.time.Instant lastVerifiedAt,
        java.time.Instant updatedAt,
        Boolean agentReadable,
        String agentReadReason,
        List<String> agentContractView,
        String ownershipStatus,
        String ownershipType,
        String ownershipNodeKey,
        String ownershipNodeLabel,
        String ownershipNodePath,
        String ownershipConfidence,
        String ownershipSource,
        Boolean registered,
        String registrationStatus,
        FileCapabilityResponse capabilities,
        ContentSafety contentSafety
    ) {
        public CatalogFileDetailResponse {
            if (contentSafety == null) contentSafety = ContentSafety.unknown();
            capabilities = contentCapabilities(capabilities, contentSafety);
        }
        public CatalogFileDetailResponse(Long fileId, String assetUuid, Long projectId, String projectCode, String projectName,
            String fileName, String fileExt, String fileKind, String disciplineCode, String disciplineName,
            String version, Long sizeBytes, String checksum, String status, String confidenceLevel, String storageProvider,
            String storageState, String accessSource, String logicalPath, String storagePath, Boolean storagePathVisible,
            String storagePathVisibilityReason, List<String> qualityFlags, Instant lastVerifiedAt, Instant updatedAt,
            Boolean agentReadable, String agentReadReason, List<String> agentContractView, String ownershipStatus,
            String ownershipType, String ownershipNodeKey, String ownershipNodeLabel, String ownershipNodePath,
            String ownershipConfidence, String ownershipSource, Boolean registered, String registrationStatus,
            FileCapabilityResponse capabilities) {
            this(fileId, assetUuid, projectId, projectCode, projectName, fileName, fileExt, fileKind, disciplineCode,
                disciplineName, version, sizeBytes, checksum, status, confidenceLevel, storageProvider, storageState,
                accessSource, logicalPath, storagePath, storagePathVisible, storagePathVisibilityReason, qualityFlags,
                lastVerifiedAt, updatedAt, agentReadable, agentReadReason, agentContractView, ownershipStatus, ownershipType,
                ownershipNodeKey, ownershipNodeLabel, ownershipNodePath, ownershipConfidence, ownershipSource,
                registered, registrationStatus, capabilities, null);
        }
    }

    private static FileCapabilityResponse contentCapabilities(FileCapabilityResponse capabilities, ContentSafety safety) {
        if (capabilities == null || capabilities.allowedActions() == null || !safety.blocksSharing()) return capabilities;
        return new FileCapabilityResponse(capabilities.allowedActions().stream().filter(action -> action != FileAction.SHARE)
            .collect(java.util.stream.Collectors.toUnmodifiableSet()), capabilities.disabledReason());
    }

    public record CatalogSearchRequest(
        String query,
        @JsonAlias({"project_filters", "project_ids"})
        List<String> projectFilters,
        @JsonAlias("project_scope")
        @Valid
        CatalogSearchProjectScope projectScope,
        @Valid
        CatalogSearchFilters filters,
        @Valid
        CatalogSearchPage page
    ) {
        public List<String> untrustedProjectFilters() {
            if (projectFilters != null && !projectFilters.isEmpty()) {
                return projectFilters;
            }
            return projectScope == null ? null : projectScope.projectIds();
        }

        public boolean legacyProjectScopeProvided() {
            return projectScope != null;
        }
    }

    public record CatalogSearchProjectScope(
        String type,
        @JsonAlias("project_ids")
        List<String> projectIds
    ) {
    }

    public record CatalogSearchFilters(
        @JsonAlias("asset_kind")
        List<String> assetKind,
        @JsonAlias("file_ext")
        List<String> fileExt,
        @JsonAlias("lifecycle_status")
        List<String> lifecycleStatus,
        @JsonAlias("index_eligibility")
        List<String> indexEligibility
    ) {
    }

    public record CatalogSearchPage(
        Integer limit,
        String cursor
    ) {
    }

    public record CatalogSearchResponse(
        String queryId,
        String traceId,
        Boolean assetCatalogOnly,
        String permissionDecision,
        String evidenceMode,
        List<CatalogSearchResult> results,
        String nextCursor,
        CatalogSearchSafety safety,
        CatalogAuthorityHealth authorityHealth
    ) {
    }

    public record CatalogAuthorityHealth(
        String safetyHealth,
        String capabilityHealth,
        String architectureAuthorityHealth,
        String mode
    ) {
    }

    public record CatalogSearchResult(
        String assetRef,
        String assetKind,
        String sourceView,
        Long fileId,
        String assetUuid,
        Long modelId,
        Long projectId,
        String projectCode,
        String projectName,
        String fileName,
        String displayPath,
        String pathHint,
        String fileExt,
        String disciplineCode,
        String version,
        String sizeBucket,
        String lifecycleStatus,
        String indexEligibility,
        Boolean contentEvidenceAvailable,
        List<String> missingEvidence,
        java.time.Instant updatedAt
    ) {
    }

    public record CatalogSearchSafety(
        Boolean rawRowsOutput,
        Boolean trueNasPathOutput,
        Boolean secretPrinted
    ) {
    }

    public record AuditContextResponse(
        Long fileId,
        Integer totalEventCount,
        List<CatalogEventSummary> recentEvents
    ) {
    }

    public record CatalogEventSummary(
        Long eventId,
        String eventType,
        String actionCode,
        String summary,
        java.time.Instant createdAt
    ) {
    }

    // ===== phase2 batch1: permission proof =====

    public record PermissionProofResponse(
        Boolean allowed,
        String decision,
        String actorType,
        String projectScope,
        String reasonCode,
        String reasonText,
        List<PermissionEvidence> evidence,
        String traceId,
        java.time.Instant checkedAt
    ) {
    }

    public record PermissionEvidence(
        String type,
        String label,
        String value,
        Boolean sensitive
    ) {
    }

    public record PermissionProofCheckRequest(
        @NotNull(message = "文件ID列表不能为空")
        List<Long> fileIds,
        String actorType
    ) {
    }

    // ===== M2I: file ownership governance =====

    public record FileOwnershipCoverageResponse(
        Long projectId,
        String projectCode,
        String projectName,
        Integer totalFiles,
        Integer assignedFiles,
        Integer confirmedFiles,
        Integer suggestedFiles,
        Integer rejectedFiles,
        Integer unassignedFiles,
        BigDecimal assignmentCoverageRate,
        List<FileOwnershipTypeSummary> byOwnershipType,
        List<FileOwnershipStatusSummary> byStatus
    ) {
    }

    public record FileOwnershipTypeSummary(
        String ownershipType,
        String label,
        Integer fileCount
    ) {
    }

    public record FileOwnershipStatusSummary(
        String status,
        String label,
        Integer fileCount
    ) {
    }

    public record FileOwnershipTreeResponse(
        Long projectId,
        String projectCode,
        String projectName,
        Integer totalFiles,
        Integer assignedFiles,
        Integer unassignedFiles,
        List<FileOwnershipTreeNode> nodes
    ) {
    }

    public record FileOwnershipFileRow(
        Long fileId,
        String fileName,
        String fileKind,
        String fileExt,
        String disciplineCode,
        String version,
        String displayPath,
        String ownershipStatus,
        String ownershipType,
        String ownershipNodeKey,
        String ownershipNodeLabel,
        String ownershipNodePath,
        String ownershipConfidence,
        String ownershipSource,
        String reason,
        String evidenceSummary
    ) {
    }

    public record FileOwnershipTreeNode(
        String nodeKey,
        String nodeLabel,
        String nodePath,
        String ownershipType,
        String status,
        String source,
        Long sectionNodeId,
        Integer fileCount,
        Integer confirmedFileCount,
        Integer suggestedFileCount,
        Integer unassignedFileCount,
        Integer deliveryRequiredCount,
        Integer deliveryBoundCount,
        Integer deliveryMissingCount,
        List<FileOwnershipTreeNode> children
    ) {
    }

    public record FileOwnershipRecommendationRequest(
        Integer limit,
        Boolean includeAssigned,
        List<Long> fileIds,
        String source
    ) {
    }

    public record FileOwnershipRecommendationResponse(
        Long projectId,
        Integer totalCount,
        List<FileOwnershipRecommendationRow> rows
    ) {
    }

    public record FileOwnershipRecommendationRow(
        String recommendationId,
        Long fileId,
        String fileName,
        String fileKind,
        String fileExt,
        String disciplineCode,
        String version,
        String displayPath,
        String suggestedNodeKey,
        String suggestedNodeLabel,
        String suggestedNodePath,
        String ownershipType,
        String confidence,
        String source,
        String reason,
        String evidenceSummary,
        Boolean metadataGovernanceRequired,
        List<String> risks
    ) {
    }

    public record FileOwnershipApplyRequest(
        Boolean confirmed,
        Boolean applyAllUnassigned,
        List<FileOwnershipRecommendationRow> recommendations,
        List<FileOwnershipAssignmentInput> items,
        String source
    ) {
    }

    public record FileOwnershipBatchReviewRequest(
        @NotNull(message = "确认标记不能为空")
        Boolean confirmed,
        @NotNull(message = "文件ID列表不能为空")
        List<Long> fileIds,
        @NotBlank(message = "复核动作不能为空")
        String action,
        String ownershipType,
        String nodeKey,
        String nodeLabel,
        String nodePath,
        String reason
    ) {
    }

    public record FileOwnershipAssignmentInput(
        @NotNull(message = "文件ID不能为空")
        Long fileId,
        Long sectionNodeId,
        @NotBlank(message = "节点编码不能为空")
        String nodeKey,
        @NotBlank(message = "节点名称不能为空")
        String nodeLabel,
        @NotBlank(message = "节点路径不能为空")
        String nodePath,
        String ownershipType,
        String confidence,
        String source,
        String reason,
        String evidenceSummary
    ) {
    }

    public record FileOwnershipApplyResponse(
        Long projectId,
        Integer requestedCount,
        Integer createdCount,
        Integer updatedCount,
        Integer skippedCount,
        Integer failedCount,
        List<FileOwnershipApplyRowResult> rows
    ) {
    }

    public record FileOwnershipApplyRowResult(
        Long fileId,
        String fileName,
        String status,
        String message,
        String nodeKey,
        String nodeLabel
    ) {
    }

    public record FileOwnershipTreeDraftResponse(
        Long projectId,
        String projectCode,
        String projectName,
        Boolean draftOnly,
        Boolean formalTreeOverwritten,
        String evidenceMode,
        String analysisBoundary,
        Integer totalFiles,
        Integer nodeCount,
        List<FileOwnershipTreeDraftNode> nodes
    ) {
    }

    public record FileOwnershipTreeDraftNode(
        String nodeKey,
        String nodeLabel,
        String suggestedNodePath,
        Integer fileCount,
        Integer drawingCount,
        Integer modelCount,
        Integer confirmedOwnershipCount,
        Integer pendingReviewCount,
        Integer formalDeliveryCandidateCount,
        Integer currentMissingDeliverableCount,
        String recommendationReason,
        List<String> riskHints
    ) {
    }

    public record FileOwnershipTreeDraftApplyRequest(
        Boolean confirmed,
        List<String> nodeKeys
    ) {
    }

    public record FileOwnershipTreeDraftApplyResponse(
        Long projectId,
        Boolean confirmed,
        Boolean formalTreeOverwritten,
        Integer requestedNodeCount,
        Integer appliedNodeCount,
        Integer assignmentUpdatedCount,
        String message
    ) {
    }

    public record ModelDrawingGapResponse(
        Long projectId,
        String projectCode,
        String projectName,
        String evidenceMode,
        String analysisBoundary,
        Integer totalNodeCount,
        Integer hasModelAndDrawingCount,
        Integer drawingMissingModelCount,
        Integer modelMissingDrawingCount,
        Integer processOnlyCount,
        Integer needsReviewCount,
        List<ModelDrawingGapRow> rows
    ) {
    }

    public record ModelDrawingGapRow(
        String nodeKey,
        String nodeLabel,
        String nodePath,
        String gapStatus,
        Integer fileCount,
        Integer modelCount,
        Integer drawingCount,
        Integer processCount,
        Integer pendingReviewCount,
        List<Long> sampleFileIds,
        List<String> sampleFileNames,
        String recommendation,
        String evidenceMode,
        String missingEvidenceReason
    ) {
    }

    // ===== phase2 batch4: file access tickets =====

    public record AccessTicketCreateRequest(
        @NotBlank(message = "动作不能为空")
        String action
    ) {
    }

    public record AccessTicketResponse(
        Long ticketId,
        String ticket,
        String accessUrl,
        java.time.Instant expiresAt,
        String action,
        String traceId,
        Long fileId,
        String fileName,
        Long fileSizeBytes,
        Long largeFileThresholdBytes,
        Boolean previewable,
        Boolean downloadable,
        Boolean acceleratedDownloadCandidate,
        String recommendedDownloadMethod,
        String downloadProxyMode,
        Boolean cloudCacheHit,
        String storageStatus,
        String readSource,
        Boolean fallbackUsed,
        String fallbackReason,
        String storageHealth,
        Boolean objectReadable,
        String userMessage,
        String message
    ) {
    }

    public record FileDownloadStrategyResponse(
        Long fileId,
        String fileName,
        Long fileSizeBytes,
        Long largeFileThresholdBytes,
        String storageStatus,
        String readSource,
        Boolean objectReadable,
        Boolean downloadable,
        Boolean acceleratedDownloadCandidate,
        String recommendedDownloadMethod,
        String downloadProxyMode,
        Boolean cloudCacheHit,
        String traceId,
        String message
    ) {
    }

    // ===== M3A: storage service foundation =====

    public record StorageProviderHealthResponse(
        String providerCode,
        String displayName,
        Boolean configured,
        Boolean available,
        Boolean readonly,
        Boolean writable,
        String unavailableReason
    ) {
    }

    public record FileStorageStatusResponse(
        Long fileId,
        String assetUuid,
        Long projectId,
        String storageState,
        String activeProvider,
        Boolean objectStored,
        Boolean checksumAvailable,
        Instant lastVerifiedAt,
        String migrationStatus,
        String readSource,
        Boolean fallbackUsed,
        String fallbackReason,
        String storageHealth,
        Boolean objectReadable,
        String userMessage,
        String message
    ) {
    }

    public record StorageReadPolicyResponse(
        Boolean objectFirstEnabled,
        Boolean nasFallbackEnabled,
        Long totalFileCount,
        Long objectStoredCount,
        Long nasOnlyCount,
        Long migrationPendingCount,
        Long migrationFailedCount,
        Long objectUnreadableCount,
        Long recentObjectReadFailureCount,
        Long recentNasFallbackCount,
        String policyMessage
    ) {
    }

    // ===== M3B: object storage mirror migration trial =====

    public record StorageMigrationTaskCreateRequest(
        @NotNull(message = "文件ID列表不能为空")
        List<Long> fileIds,
        String targetProvider
    ) {
    }

    public record StorageMigrationTaskListItemResponse(
        Long taskId,
        Long projectId,
        String targetProvider,
        String taskStatus,
        String storageState,
        Integer totalCount,
        Integer successCount,
        Integer failureCount,
        Integer skippedCount,
        String message,
        Instant startedAt,
        Instant completedAt,
        Instant createdAt,
        Instant updatedAt
    ) {
    }

    public record StorageMigrationTaskDetailResponse(
        Long taskId,
        Long projectId,
        String targetProvider,
        String taskStatus,
        String storageState,
        Integer totalCount,
        Integer successCount,
        Integer failureCount,
        Integer skippedCount,
        String message,
        Instant startedAt,
        Instant completedAt,
        Instant createdAt,
        Instant updatedAt,
        List<StorageMigrationTaskRowResponse> rows
    ) {
    }

    public record StorageMigrationSummaryResponse(
        Long projectId,
        Long totalFileCount,
        Long objectStoredCount,
        Long nasOnlyCount,
        Long runningTaskCount,
        Long failedTaskCount,
        Long latestTaskId,
        Instant latestTaskUpdatedAt,
        Integer maxFilesPerTask,
        Long maxFileSizeBytes,
        String policyMessage
    ) {
    }

    // ===== M3G-1: NAS-side MinIO readiness and objectification planning =====

    public record StorageProviderReadinessResponse(
        String providerCode,
        Boolean configured,
        Boolean reachable,
        Boolean readable,
        Boolean writable,
        String endpointType,
        String readinessStatus,
        String message
    ) {
    }

    public record StorageObjectificationInventoryResponse(
        Boolean allProjects,
        Long projectId,
        String projectCode,
        String projectName,
        Long totalProjects,
        Long totalFiles,
        Long totalBytes,
        Long objectStoredFiles,
        Long objectStoredBytes,
        Long nasOnlyFiles,
        Long migrationPendingFiles,
        Long migrationFailedFiles,
        BigDecimal objectificationCoverageRate,
        List<ProjectStorageObjectificationInventoryResponse> projects
    ) {
    }

    public record StorageObjectificationCoverageReportResponse(
        Boolean dryRun,
        String reportCode,
        StorageObjectificationCoverageSummaryResponse summary,
        StorageObjectificationClosureAssessmentResponse closureAssessment,
        List<ProjectStorageObjectificationCoverageResponse> projects
    ) {
    }

    public record StorageObjectificationCoverageSummaryResponse(
        Long totalProjects,
        Long completedProjects,
        Long partialProjects,
        Long nasOnlyProjects,
        Long failedOrGovernanceProjects,
        Long excludedProjects,
        Long totalFiles,
        Long objectStoredFiles,
        Long nasOnlyFiles,
        Long failedFiles,
        BigDecimal overallObjectificationRate,
        Long totalSizeBytes,
        Long objectStoredSizeBytes,
        BigDecimal checksumCoverageRate
    ) {
    }

    public record StorageObjectificationClosureAssessmentResponse(
        Boolean m3ClosureReady,
        List<String> blockingReasons,
        List<String> warnings,
        List<String> nextActions
    ) {
    }

    public record ProjectStorageObjectificationCoverageResponse(
        Long projectId,
        String projectCode,
        String projectName,
        String projectStage,
        String assetSource,
        String projectCategory,
        String onboardingStatus,
        Long totalFiles,
        Long objectStoredCount,
        Long nasOnlyCount,
        Long migrationFailedCount,
        Long governanceCount,
        Long unreadableCount,
        BigDecimal checksumCoverageRate,
        BigDecimal objectificationCoverageRate,
        Long totalSizeBytes,
        Long objectStoredSizeBytes,
        Instant lastObjectifiedAt,
        String readStrategySummary,
        String status,
        List<StorageObjectificationFailureSummary> failureSummary,
        List<String> warnings,
        List<String> nextActions
    ) {
    }

    public record ProjectStorageObjectificationInventoryResponse(
        Long projectId,
        String projectCode,
        String projectName,
        String projectStage,
        String assetSource,
        String projectCategory,
        Boolean realNasProject,
        Long totalFiles,
        Long totalBytes,
        Long objectStoredFiles,
        Long objectStoredBytes,
        Long nasOnlyFiles,
        Long nasOnlyBytes,
        Long estimatedObjectificationBytes,
        Long migrationPendingFiles,
        Long migrationFailedFiles,
        Long checksumCoveredFiles,
        BigDecimal checksumCoverageRate,
        Long modelFiles,
        Long drawingFiles,
        Long documentFiles,
        Long largeFileCount,
        Long unreadablePathFiles,
        BigDecimal objectificationCoverageRate,
        String riskLevel,
        List<String> riskMessages,
        List<StorageObjectificationDistributionItem> fileKindDistribution,
        List<StorageObjectificationDistributionItem> extensionDistribution
    ) {
    }

    public record StorageObjectificationDistributionItem(
        String code,
        Long fileCount,
        Long totalBytes
    ) {
    }

    public record StorageObjectificationPlanDryRunRequest(
        String directoryPath,
        List<String> fileKinds,
        List<String> extensions,
        Long minSizeBytes,
        Long maxSizeBytes,
        String checksumState,
        String storageState,
        Integer limit,
        Long maxTotalBytes
    ) {
    }

    public record StorageObjectificationPlanDryRunResponse(
        Boolean dryRun,
        Boolean migrationStarted,
        Long projectId,
        Long selectedFileCount,
        Long selectedTotalBytes,
        Long objectStoredSkipCount,
        Long missingChecksumCount,
        Long oversizedCount,
        Long unreadableRiskCount,
        Long estimatedBatches,
        List<String> riskMessages,
        List<StorageObjectificationPlanSampleItem> sampleItems
    ) {
    }

    public record StorageObjectificationFullPlanRequest(
        String directoryPath,
        List<String> fileKinds,
        List<String> extensions,
        Long minSizeBytes,
        Long maxSizeBytes,
        String checksumState,
        Integer batchFileLimit,
        Long batchBytesLimit
    ) {
    }

    public record StorageObjectificationFullPlanResponse(
        Boolean dryRun,
        Boolean migrationStarted,
        Long projectId,
        String projectCode,
        String projectName,
        Long totalFileCount,
        Long totalBytes,
        Long objectStoredCount,
        Long objectStoredBytes,
        Long nasOnlyCount,
        Long nasOnlyBytes,
        Long migrationPendingCount,
        Long migrationFailedCount,
        Long skippedCount,
        Long checksumCoveredFiles,
        BigDecimal checksumCoverageRate,
        BigDecimal objectificationCoverageRate,
        Long eligibleRemainingCount,
        Long eligibleRemainingBytes,
        Integer maxFilesPerTask,
        Long maxFileSizeBytes,
        Integer batchFileLimit,
        Long batchBytesLimit,
        Long nextBatchFileCount,
        Long nextBatchTotalBytes,
        Boolean hasNextBatch,
        Long estimatedRemainingBatches,
        Long latestTaskId,
        String latestTaskStatus,
        Integer latestTaskSuccessCount,
        Integer latestTaskSkippedCount,
        Integer latestTaskFailureCount,
        Instant latestTaskUpdatedAt,
        List<StorageObjectificationFailureSummary> failureReasons,
        List<String> riskMessages,
        List<String> nextBatchSuggestions,
        List<StorageObjectificationPlanSampleItem> nextBatchItems,
        List<StorageObjectificationPlanSampleItem> governanceItems
    ) {
    }

    public record StorageObjectificationLongRunRequest(
        Integer batchFileLimit,
        Long batchBytesLimit,
        Long maxFileSizeBytes,
        Integer maxContinuousBatches,
        Boolean continueOnFailure,
        Boolean confirmed,
        String targetProvider
    ) {
    }

    public record StorageObjectificationLongRunResponse(
        Boolean dryRun,
        Boolean executionStarted,
        Long projectId,
        String projectCode,
        String projectName,
        String runState,
        Boolean paused,
        Long totalFileCount,
        Long totalBytes,
        Long objectStoredCount,
        Long objectStoredBytes,
        Long nasOnlyCount,
        Long nasOnlyBytes,
        Long migrationFailedCount,
        Long skippedCount,
        Long checksumCoveredFiles,
        BigDecimal checksumCoverageRate,
        BigDecimal objectificationCoverageRate,
        Long eligibleRemainingCount,
        Long eligibleRemainingBytes,
        Long governanceItemCount,
        Integer batchFileLimit,
        Long batchBytesLimit,
        Long maxFileSizeBytes,
        Integer maxContinuousBatches,
        Boolean continueOnFailure,
        Integer processedBatchCount,
        Long processedFileCount,
        Integer createdTaskCount,
        List<Long> createdTaskIds,
        Integer createdCount,
        Integer skippedThisRun,
        Integer failedCount,
        Instant lastRunAt,
        String lastFailureReason,
        Long latestTaskId,
        String latestTaskStatus,
        Integer latestTaskSuccessCount,
        Integer latestTaskSkippedCount,
        Integer latestTaskFailureCount,
        List<StorageObjectificationFailureSummary> failureReasons,
        List<StorageObjectificationFailureSummary> governanceReasons,
        List<String> warnings,
        List<String> nextBatchSuggestions,
        List<StorageObjectificationPlanSampleItem> governanceItems,
        List<MultiProjectStorageObjectificationExecutionProject> batchResults
    ) {
    }

    public record StorageObjectificationIntegrityResponse(
        Long projectId,
        Long totalObjectStoredCount,
        Long verifiedObjectCount,
        Long missingObjectCount,
        Long unreadableObjectCount,
        Long checksumMismatchCount,
        Long sampleCheckedCount,
        Long governanceItemCount,
        Boolean fullyVerified,
        String latestFailureReason,
        List<StorageObjectificationIntegrityIssue> sampleIssues,
        List<String> warnings
    ) {
    }

    public record StorageObjectificationIntegrityIssue(
        Long fileId,
        String assetUuid,
        String fileName,
        String fileKind,
        String issueCode,
        String issueMessage,
        Boolean repairable
    ) {
    }

    public record StorageObjectificationIntegrityRepairRequest(
        Boolean confirmed,
        Integer batchFileLimit,
        Long batchBytesLimit,
        Long maxFileSizeBytes,
        String targetProvider
    ) {
    }

    public record StorageObjectificationIntegrityRepairResponse(
        Boolean repairStarted,
        Long projectId,
        Long checkedCount,
        Long missingBeforeCount,
        Long repairedCount,
        Long skippedCount,
        Long failedCount,
        Long governanceItemCount,
        Long totalObjectStoredCount,
        Long verifiedObjectCount,
        Long missingObjectCount,
        Long unreadableObjectCount,
        Long checksumMismatchCount,
        String latestFailureReason,
        List<StorageObjectificationIntegrityIssue> results,
        List<String> warnings
    ) {
    }

    public record StorageObjectificationWaveCandidatesResponse(
        Boolean dryRun,
        String waveCode,
        Integer maxProjectCount,
        Integer maxTotalFiles,
        Long maxTotalBytes,
        Integer maxFilesPerProject,
        Long maxBytesPerProject,
        Long maxFileSizeBytes,
        List<String> warnings,
        List<StorageObjectificationWaveProject> candidates,
        List<StorageObjectificationWaveProject> excludedProjects
    ) {
    }

    public record StorageObjectificationWaveProject(
        Long projectId,
        String projectCode,
        String projectName,
        String projectCategory,
        Boolean realNasProject,
        Boolean executable,
        String waveStatus,
        String exclusionReason,
        Long totalFiles,
        Long totalBytes,
        Long objectStoredFiles,
        Long nasOnlyFiles,
        Long nasOnlyBytes,
        Long migrationFailedFiles,
        Long unreadablePathFiles,
        Long recommendedFileCount,
        Long recommendedBytes,
        BigDecimal objectificationCoverageRate,
        BigDecimal checksumCoverageRate,
        List<String> riskMessages
    ) {
    }

    public record StorageObjectificationWaveDryRunRequest(
        List<Long> projectIds,
        Integer maxProjects,
        Integer limit,
        Long maxTotalBytes,
        Integer maxFilesPerProject,
        Long maxBytesPerProject,
        List<String> extensions
    ) {
    }

    public record StorageObjectificationWaveExecuteRequest(
        List<Long> projectIds,
        List<Long> fileIds,
        Boolean confirmed,
        String targetProvider,
        Integer limit,
        Long maxTotalBytes,
        Integer maxFilesPerProject,
        Long maxBytesPerProject
    ) {
    }

    public record StorageObjectificationWaveReportsResponse(
        Boolean allProjects,
        String waveCode,
        Integer projectCount,
        Long totalFiles,
        Long objectStoredFiles,
        Long nasOnlyFiles,
        Long migrationFailedFiles,
        BigDecimal objectificationCoverageRate,
        List<String> warnings,
        List<StorageObjectificationWaveProject> projects
    ) {
    }

    public record StorageObjectificationRunOverviewResponse(
        Boolean dryRun,
        String runCode,
        String runState,
        Boolean paused,
        Long totalFiles,
        Long objectStoredFiles,
        Long nasOnlyFiles,
        Long migrationFailedFiles,
        Long governanceItemCount,
        Long checksumCoveredFiles,
        BigDecimal objectificationCoverageRate,
        BigDecimal checksumCoverageRate,
        Integer executableProjectCount,
        Integer governanceProjectCount,
        Integer completedProjectCount,
        Integer skippedProjectCount,
        Integer maxProjectCount,
        Integer maxTotalFiles,
        Long maxTotalBytes,
        Integer maxFilesPerProject,
        Long maxBytesPerProject,
        Long maxFileSizeBytes,
        Integer maxContinuousBatches,
        List<String> warnings,
        List<StorageObjectificationRunProject> projects
    ) {
    }

    public record StorageObjectificationRunProjectsResponse(
        String runCode,
        Integer executableProjectCount,
        Integer governanceProjectCount,
        Integer completedProjectCount,
        Integer skippedProjectCount,
        List<String> warnings,
        List<StorageObjectificationRunProject> projects
    ) {
    }

    public record StorageObjectificationRunProject(
        Long projectId,
        String projectCode,
        String projectName,
        String projectCategory,
        String queueStatus,
        String queueReason,
        Boolean realNasProject,
        Boolean executable,
        Long totalFiles,
        Long totalBytes,
        Long objectStoredFiles,
        Long nasOnlyFiles,
        Long nasOnlyBytes,
        Long migrationFailedFiles,
        Long unreadablePathFiles,
        Long governanceItemCount,
        Long checksumCoveredFiles,
        BigDecimal objectificationCoverageRate,
        BigDecimal checksumCoverageRate,
        List<String> riskMessages
    ) {
    }

    public record StorageObjectificationRunRequest(
        List<Long> projectIds,
        Integer maxProjects,
        Integer maxTotalFiles,
        Long maxTotalBytes,
        Integer maxFilesPerProject,
        Long maxBytesPerProject,
        Long maxFileSizeBytes,
        Integer maxContinuousBatches,
        Long rateLimitBytesPerMinute,
        Boolean continueOnFailure,
        Boolean confirmed,
        String targetProvider
    ) {
    }

    public record StorageObjectificationQueueJobRequest(
        String jobName,
        String scopeType,
        List<Long> projectIds,
        Integer maxTotalFiles,
        Long maxTotalBytes,
        Integer maxFilesPerTick,
        Long maxBytesPerTick,
        Long maxFileSizeBytes,
        Boolean continueOnFailure,
        Boolean confirmed,
        String targetProvider
    ) {
    }

    public record StorageObjectificationQueueOverviewResponse(
        String queueCode,
        String queueState,
        Long totalFiles,
        Long objectStoredFiles,
        Long nasOnlyFiles,
        Long migrationFailedFiles,
        Long governanceItemCount,
        BigDecimal objectificationCoverageRate,
        Long queuedJobCount,
        Long runningJobCount,
        Long pausedJobCount,
        Long failedJobCount,
        Long completedJobCount,
        Long completedWithFailuresJobCount,
        Long circuitOpenJobCount,
        Long retryWaitItemCount,
        List<String> warnings,
        List<StorageObjectificationQueueProjectProgress> projects,
        List<StorageObjectificationQueueJobSummary> activeJobs,
        List<StorageObjectificationQueueJobItemResponse> recentItems,
        List<StorageObjectificationQueueJobItemResponse> failedItems
    ) {
    }

    public record StorageObjectificationQueueProjectProgress(
        Long projectId,
        String projectCode,
        String projectName,
        Long totalFiles,
        Long objectStoredFiles,
        Long nasOnlyFiles,
        Long migrationFailedFiles,
        Long queuedFiles,
        Long runningFiles,
        Long failedQueueFiles,
        BigDecimal objectificationCoverageRate,
        String queueStatus
    ) {
    }

    public record StorageObjectificationQueueJobSummary(
        Long jobId,
        String jobCode,
        String jobName,
        String scopeType,
        String jobStatus,
        String targetProvider,
        Long totalFiles,
        Long processedFiles,
        Long successFiles,
        Long failedFiles,
        Long skippedFiles,
        Long totalBytes,
        Long processedBytes,
        Integer maxFilesPerTick,
        Long maxBytesPerTick,
        Long maxFileSizeBytes,
        Boolean continueOnFailure,
        Long parentJobId,
        Long continuationRootId,
        Integer continuationSequence,
        Integer consecutiveFailedBatches,
        String dominantFailureCategory,
        String circuitState,
        String terminalReason,
        Boolean leaseActive,
        Instant workerHeartbeatAt,
        Instant startedAt,
        Instant pausedAt,
        Instant finishedAt,
        Instant updatedAt,
        String progressMessage
    ) {
    }

    public record StorageObjectificationQueueJobDetailResponse(
        StorageObjectificationQueueJobSummary job,
        List<StorageObjectificationQueueJobItemResponse> items,
        List<StorageObjectificationQueueJobItemResponse> failedItems,
        List<String> warnings
    ) {
    }

    public record StorageObjectificationQueueJobItemResponse(
        Long itemId,
        Long jobId,
        Long projectId,
        String projectCode,
        String projectName,
        Long fileId,
        String fileName,
        String itemStatus,
        String failureReason,
        String failureCode,
        String failureCategory,
        String retryDisposition,
        Integer retryCount,
        Integer autoRetryCount,
        Instant nextRetryAt,
        Instant lastFailedAt,
        Long sizeBytes,
        Long migrationTaskId,
        Boolean objectStored,
        Instant startedAt,
        Instant completedAt,
        Instant updatedAt
    ) {
    }

    public record StorageObjectificationFailurePoolResponse(
        Integer pageNo,
        Integer pageSize,
        Long totalCount,
        List<StorageObjectificationQueueJobItemResponse> items
    ) {
    }

    public record StorageObjectificationFailureRetryRequest(
        List<Long> itemIds,
        Boolean confirmed
    ) {
    }

    public record StorageObjectificationFailureRetryResponse(
        Integer requestedCount,
        Integer retriedCount,
        Integer skippedCount,
        List<Long> affectedJobIds
    ) {
    }

    public record StorageObjectificationCircuitResetRequest(
        Boolean confirmed
    ) {
    }

    public record StorageObjectificationQueueDryRunResponse(
        Boolean dryRun,
        Boolean jobCreated,
        String queueCode,
        String scopeType,
        Long selectedFileCount,
        Long selectedTotalBytes,
        Integer plannedProjectCount,
        Integer maxFilesPerTick,
        Long maxBytesPerTick,
        Long maxFileSizeBytes,
        List<String> warnings,
        List<MultiProjectStorageObjectificationPlanProject> projects
    ) {
    }

    public record StorageObjectificationAutopilotCommandRequest(
        Boolean confirmed
    ) {
    }

    public record StorageObjectificationAutopilotStatusResponse(
        String autopilotStatus,
        String configuredStatus,
        Boolean enabled,
        Boolean objectStoreReady,
        String objectStoreStatus,
        Boolean databaseReady,
        Boolean nasMounted,
        Boolean capacitySafe,
        Long availableCapacityBytes,
        Long eligibleCandidateCount,
        Long totalFiles,
        Long objectStoredFiles,
        Long nasOnlyFiles,
        Long failurePoolFiles,
        Long governanceItemCount,
        BigDecimal objectificationCoverageRate,
        StorageObjectificationAutopilotProject currentProject,
        StorageObjectificationAutopilotProject nextProject,
        Long activeJobId,
        StorageObjectificationAutopilotCurrentTask currentTask,
        Instant lastScanCompletedAt,
        Instant lastTickAt,
        Instant lastHeartbeatAt,
        StorageObjectificationAutopilotRecentMetrics recentHour,
        String lastOutcomeCode,
        String lastOutcomeMessage,
        String lastErrorReason,
        String recommendedAction,
        List<String> warnings,
        List<StorageObjectificationAutopilotProject> projects
    ) {
    }

    public record StorageObjectificationAutopilotCurrentTask(
        Long jobId,
        Long projectId,
        String projectCode,
        String projectName,
        Long fileId,
        String fileName,
        Long sizeBytes,
        String itemStatus,
        Instant startedAt
    ) {
    }

    public record StorageObjectificationAutopilotRecentMetrics(
        Long processedFiles,
        Long successfulFiles,
        Long failedFiles,
        Long processedBytes,
        BigDecimal successRate,
        Long averageBytesPerSecond,
        Long estimatedRemainingSeconds,
        Boolean dynamicEstimate,
        Instant windowStartedAt,
        Instant calculatedAt
    ) {
    }

    public record StorageObjectificationAutopilotProject(
        Long projectId,
        String projectCode,
        String projectName,
        Long totalFiles,
        Long objectStoredFiles,
        Long nasOnlyFiles,
        Long eligibleCandidateFiles,
        Long failurePoolFiles,
        Long sourceUnavailableFiles,
        Long ambiguousGovernanceFiles,
        Long governanceItemCount,
        BigDecimal objectificationCoverageRate,
        String status,
        Long activeJobId,
        Integer priorityRank
    ) {
    }

    public record NasLedgerHealthResponse(
        String status,
        Long enabledMappingCount,
        Long reachableMappingCount,
        Long unreachableMappingCount,
        Long parentReachableMappingCount,
        Long totalFiles,
        Long objectStoredFiles,
        Long nasOnlyFiles,
        Long failedObjectificationItems,
        Instant checkedAt,
        List<String> warnings,
        List<NasLedgerProjectHealthResponse> projects
    ) {
    }

    public record NasLedgerProjectHealthResponse(
        Long projectId,
        String projectCode,
        String projectName,
        String status,
        Long mappingCount,
        Long reachableMappingCount,
        Long unreachableMappingCount,
        Long parentReachableMappingCount,
        Long totalFiles,
        Long objectStoredFiles,
        Long nasOnlyFiles,
        Long failedObjectificationItems,
        String actionRequired
    ) {
    }

    public record StorageObjectificationFailureSummary(
        String reasonCode,
        String message,
        Long fileCount
    ) {
    }

    public record MultiProjectStorageObjectificationPlanDryRunRequest(
        List<Long> projectIds,
        List<Long> fileIds,
        Boolean realProjectsOnly,
        String directoryPath,
        List<String> fileKinds,
        List<String> extensions,
        Long minSizeBytes,
        Long maxSizeBytes,
        String checksumState,
        String storageState,
        Integer limit,
        Long maxTotalBytes,
        Integer maxFilesPerProject,
        Long maxBytesPerProject,
        Integer concurrencyLimit,
        Long rateLimitBytesPerMinute
    ) {
    }

    public record MultiProjectStorageObjectificationExecuteRequest(
        List<Long> projectIds,
        List<Long> fileIds,
        Boolean realProjectsOnly,
        String directoryPath,
        List<String> fileKinds,
        List<String> extensions,
        Long minSizeBytes,
        Long maxSizeBytes,
        String checksumState,
        String storageState,
        Integer limit,
        Long maxTotalBytes,
        Integer maxFilesPerProject,
        Long maxBytesPerProject,
        Integer concurrencyLimit,
        Long rateLimitBytesPerMinute,
        Boolean confirmed,
        String targetProvider
    ) {
    }

    public record MultiProjectStorageObjectificationPlanDryRunResponse(
        Boolean dryRun,
        Boolean migrationStarted,
        String taskSource,
        Integer requestedProjectCount,
        Integer plannedProjectCount,
        Long selectedFileCount,
        Long selectedTotalBytes,
        Long objectStoredSkipCount,
        Long missingChecksumCount,
        Long oversizedCount,
        Long unreadableRiskCount,
        Long estimatedBatches,
        Integer maxFilesPerTask,
        Long maxFileSizeBytes,
        Long maxTotalBytes,
        Integer maxFilesPerProject,
        Long maxBytesPerProject,
        Integer concurrencyLimit,
        Long rateLimitBytesPerMinute,
        List<String> riskMessages,
        List<MultiProjectStorageObjectificationPlanProject> projects
    ) {
    }

    public record MultiProjectStorageObjectificationExecuteResponse(
        Boolean dryRun,
        Boolean executionStarted,
        String taskSource,
        Integer selectedProjectCount,
        Long selectedFileCount,
        Long selectedTotalBytes,
        Long maxTotalBytes,
        Integer maxFilesPerProject,
        Long maxBytesPerProject,
        Integer createdTaskCount,
        List<Long> createdTaskIds,
        Integer createdCount,
        Integer skippedCount,
        Integer failedCount,
        List<String> failureReasons,
        List<String> warnings,
        List<MultiProjectStorageObjectificationExecutionProject> projectResults
    ) {
    }

    public record MultiProjectStorageObjectificationExecutionProject(
        Long projectId,
        String projectCode,
        String projectName,
        Long selectedFileCount,
        Long selectedTotalBytes,
        Long taskId,
        String taskStatus,
        Integer successCount,
        Integer skippedCount,
        Integer failureCount,
        String failureReason,
        List<Long> fileIds
    ) {
    }

    public record MultiProjectStorageObjectificationPlanProject(
        Long projectId,
        String projectCode,
        String projectName,
        String assetSource,
        String projectCategory,
        Boolean realNasProject,
        Long selectedFileCount,
        Long selectedTotalBytes,
        Long objectStoredSkipCount,
        Long missingChecksumCount,
        Long oversizedCount,
        Long unreadableRiskCount,
        Long estimatedBatches,
        List<String> riskMessages,
        List<StorageObjectificationPlanSampleItem> sampleItems
    ) {
    }

    public record StorageObjectificationPlanSampleItem(
        Long fileId,
        String assetUuid,
        String fileName,
        String fileKind,
        String extension,
        Long sizeBytes,
        String checksumStatus,
        String storageStatus,
        String reason
    ) {
    }

    public record StorageMigrationTaskRowResponse(
        Long rowId,
        Long fileId,
        String assetUuid,
        String fileName,
        String fileKind,
        Long sizeBytes,
        String migrationStatus,
        String storageState,
        String resultCode,
        String message,
        Boolean objectStored,
        Instant startedAt,
        Instant completedAt,
        Instant lastVerifiedAt
    ) {
    }
}
