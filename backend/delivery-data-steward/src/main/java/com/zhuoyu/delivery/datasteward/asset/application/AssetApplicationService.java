package com.zhuoyu.delivery.datasteward.asset.application;

import com.zhuoyu.delivery.datasteward.maintenance.FileWork;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.storage.ResourceHandoff;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.project.application.ProjectContextApplicationService;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AccessTicketCreateRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AccessTicketResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AssetProjectArchiveRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AssetProjectArchiveResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AssetProjectCreateRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AssetProjectFavoriteRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AssetProjectIdentityUpdateRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AssetProjectResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AssetProjectUpdateRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.DisciplineResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetMetadataUpdateRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FilePreviewResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileDownloadStrategyResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileStorageStatusResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ImportResultResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ImportRowError;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.NasProjectDiscoveryRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.NasProjectDiscoveryResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.NasProjectDiscoveryRow;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.NonstandardDirectoryDiscoverRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.NonstandardDirectoryDiscoverResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.NonstandardDirectoryResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.NonstandardDirectoryUpdateRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PreviewArtifactResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectLifecycleCreateResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ReviewUpdateRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ScanCandidateResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ScanReportResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ScanTaskResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetDisciplineRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetImportJobRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetImportRowRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanCandidateRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanTaskRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.FileAccessTicketRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.NonstandardDirectoryRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.NasSourceStateRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.StorageRootRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.nas.initialization.NasProjectProvisioningPort;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.api.PageResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.preview.FilePreviewPolicy;
import com.zhuoyu.delivery.shared.preview.PreviewDecision;
import com.zhuoyu.delivery.shared.trace.TraceIdHolder;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.Base64;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@FileWork(FileWorkGate.Kind.NAS_SCAN)
public class AssetApplicationService {

    private static final String SOURCE_STATE_GATE_VERSION = "M3Y1_F1";

    private static final String MODULE_CODE = "data-steward";
    private static final String PERMISSION_FILE_PREVIEW = "DATA_STEWARD_FILE_PREVIEW";
    private static final String PERMISSION_FILE_DOWNLOAD = "DATA_STEWARD_FILE_DOWNLOAD";
    private static final String PERMISSION_COLLAB_ENTER_PROJECT = "COLLAB:ENTER:PROJECT";
    private static final String PERMISSION_PROJECT_IDENTITY_MANAGE = "CORE_PROJECT_IDENTITY_MANAGE";
    private static final long ACCELERATED_DOWNLOAD_THRESHOLD_BYTES = 50L * 1024L * 1024L;
    private static final String DOWNLOAD_METHOD_STANDARD = "STANDARD_FILE_ACCESS";
    private static final String DOWNLOAD_METHOD_ACCELERATED = "ACCELERATED_DOWNLOAD_CANDIDATE";
    private static final String DOWNLOAD_METHOD_CLOUD_CACHE = "CLOUD_CACHE_DOWNLOAD";
    private static final String DOWNLOAD_PROXY_CONTROLLED = "PLATFORM_CONTROLLED_RANGE_PROXY";
    private static final String DOWNLOAD_PROXY_CLOUD_CACHE = "CLOUD_EDGE_CACHE";
    private static final String DEFAULT_SCAN_EXTENSIONS = ".rvt,.dwg,.ifc,.nwd,.nwc,.dxf,.pdf,.doc,.docx,.wps,.xls,.xlsx,.ppt,.pptx,.glb,.gltf,.zip,.rar";
    private static final List<String> DEFAULT_SKIP_DIRECTORY_KEYWORDS = List.of(
        ".git", ".svn", ".hg", ".idea", ".vscode", "node_modules",
        "__MACOSX", ".TemporaryItems", ".Spotlight-V100", "$RECYCLE.BIN",
        "temp", "tmp", "cache", "临时", "临时文件", "新建文件夹", "转换"
    );
    private static final Pattern LEADING_PROJECT_NO = Pattern.compile("^(\\d{2,4})(?:[-_、\\s].*)?$");
    private static final List<String> DEFAULT_DEFERRED_PROJECT_CODES = List.of("95", "98", "99");
    private static final List<String> NONSTANDARD_STATUSES = List.of(
        "PENDING_AGENT", "HUMAN_REVIEW", "APPROVED_FOR_IMPORT", "IGNORED", "DEFERRED"
    );
    private static final List<String> NONSTANDARD_RISK_TYPES = List.of(
        "USER_DEFERRED", "DUPLICATE_CODE", "REFERENCE", "UNKNOWN_CODE", "TEMP", "MIXED_COLLECTION", "OTHER"
    );
    private static final List<String> FILE_KINDS = List.of(
        "MODEL", "DRAWING", "DOCUMENT", "SPREADSHEET", "PRESENTATION", "MODEL_VIEWER", "ARCHIVE", "OTHER"
    );
    private static final List<String> CONFIDENCE_LEVELS = List.of("HIGH", "MEDIUM", "LOW");
    private static final List<String> FILE_REVIEW_STATUSES = List.of("APPROVED", "PENDING", "REJECTED", "AUTO_INGESTED");

    private final BimAssetRepository bimAssetRepository;
    private final AssetPathMappingRepository pathMappingRepository;
    private final AssetScanTaskRepository scanTaskRepository;
    private final AssetScanCandidateRepository scanCandidateRepository;
    private final AssetDisciplineRepository disciplineRepository;
    private final AssetImportJobRepository importJobRepository;
    private final AssetImportRowRepository importRowRepository;
    private final NonstandardDirectoryRepository nonstandardDirectoryRepository;
    private final NasSourceStateRepository nasSourceStateRepository;
    private final StorageRootRepository storageRootRepository;
    private final FileAccessTicketRepository fileAccessTicketRepository;
    private final PermissionRepository permissionRepository;
    private final ProjectAuthorizationApplicationService projectAuthorization;
    private final JdbcTemplate jdbcTemplate;
    private final AuditLogApplicationService auditLogApplicationService;
    private final SecurityPrincipalAccessor securityPrincipalAccessor;
    private final ProjectContextApplicationService projectContextApplicationService;
    private final EventApplicationService eventApplicationService;
    private final StorageService storageService;
    private final LogicalDirectoryRepository logicalDirectoryRepository;
    private final DynamicNasSourceBindingService dynamicNasSourceBindingService;
    private final Environment environment;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final SystemRoleApplicationService systemRoles;

    @Value("${delivery.remote-download.enabled:false}")
    private boolean remoteDownloadEnabled;

    @Value("${delivery.remote-download.base-url:}")
    private String remoteDownloadBaseUrl;

    @Value("${delivery.remote-download.cache-secret:}")
    private String remoteDownloadCacheSecret;

    @Value("${delivery.remote-download.cache-public-prefix:/cache/files}")
    private String remoteDownloadCachePublicPrefix;

    @Value("${delivery.remote-download.cache-url-ttl-seconds:300}")
    private long remoteDownloadCacheUrlTtlSeconds;

    @Value("${delivery.remote-download.cache-head-timeout-ms:800}")
    private int remoteDownloadCacheHeadTimeoutMs;

    public AssetApplicationService(
        BimAssetRepository bimAssetRepository,
        AssetPathMappingRepository pathMappingRepository,
        AssetScanTaskRepository scanTaskRepository,
        AssetScanCandidateRepository scanCandidateRepository,
        AssetDisciplineRepository disciplineRepository,
        AssetImportJobRepository importJobRepository,
        AssetImportRowRepository importRowRepository,
        NonstandardDirectoryRepository nonstandardDirectoryRepository,
        NasSourceStateRepository nasSourceStateRepository,
        StorageRootRepository storageRootRepository,
        FileAccessTicketRepository fileAccessTicketRepository,
        PermissionRepository permissionRepository,
        ProjectAuthorizationApplicationService projectAuthorization,
        JdbcTemplate jdbcTemplate,
        AuditLogApplicationService auditLogApplicationService,
        SecurityPrincipalAccessor securityPrincipalAccessor,
        ProjectContextApplicationService projectContextApplicationService,
        EventApplicationService eventApplicationService,
        StorageService storageService,
        LogicalDirectoryRepository logicalDirectoryRepository,
        DynamicNasSourceBindingService dynamicNasSourceBindingService,
        Environment environment,
        ApplicationEventPublisher applicationEventPublisher,
        SystemRoleApplicationService systemRoles
    ) {
        this.bimAssetRepository = bimAssetRepository;
        this.pathMappingRepository = pathMappingRepository;
        this.scanTaskRepository = scanTaskRepository;
        this.scanCandidateRepository = scanCandidateRepository;
        this.disciplineRepository = disciplineRepository;
        this.importJobRepository = importJobRepository;
        this.importRowRepository = importRowRepository;
        this.nonstandardDirectoryRepository = nonstandardDirectoryRepository;
        this.nasSourceStateRepository = nasSourceStateRepository;
        this.storageRootRepository = storageRootRepository;
        this.fileAccessTicketRepository = fileAccessTicketRepository;
        this.permissionRepository = permissionRepository;
        this.projectAuthorization = projectAuthorization;
        this.jdbcTemplate = jdbcTemplate;
        this.auditLogApplicationService = auditLogApplicationService;
        this.securityPrincipalAccessor = securityPrincipalAccessor;
        this.projectContextApplicationService = projectContextApplicationService;
        this.eventApplicationService = eventApplicationService;
        this.storageService = storageService;
        this.logicalDirectoryRepository = logicalDirectoryRepository;
        this.dynamicNasSourceBindingService = dynamicNasSourceBindingService;
        this.environment = environment;
        this.applicationEventPublisher = applicationEventPublisher;
        this.systemRoles = systemRoles;
    }

    // ===== disciplines =====

    public List<DisciplineResponse> listDisciplines(Long userId, Long projectId) {
        if (projectId == null) {
            return disciplineRepository.listBuiltin();
        }
        requireProjectAccess(userId, projectId);
        return disciplineRepository.listByProject(projectId);
    }

    // ===== project assets =====

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetProjectResponse createProject(Long userId, AssetProjectCreateRequest request) {
        return createProjectLifecycle(userId, request).project();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProjectLifecycleCreateResponse createProjectLifecycle(Long userId, AssetProjectCreateRequest request) {
        requireSuperAdmin(userId);
        String code = normalizeProjectCode(request.code());
        String name = normalizeProjectName(request.name());
        assertProjectCodeAvailable(code);
        Long projectId = upsertProjectAndGrantFrozenSuperAdmins(
            code, name,
            defaultString(request.industryType(), "OTHER"), defaultString(request.projectStage(), "UNKNOWN"),
            blankToNull(request.projectManagerName()), blankToNull(request.ownerOrgName()),
            defaultString(request.assetSource(), "MANUAL"), userId);
        SectionRootInitializationResult sectionRoot = ensureSectionRoot(projectId, name, userId);
        initializeProjectStorageWorkspace(projectId, name, userId);
        auditLogApplicationService.record(projectId, MODULE_CODE, "asset.project.create",
            "PROJECT", String.valueOf(projectId), userId,
            Map.of(
                "code", code,
                "name", name,
                "storageWorkspaceStatus", "CREATED",
                "sectionRootStatus", sectionRoot.status()
            ));
        eventApplicationService.record("PROJECT", projectId, "PROJECT", String.valueOf(projectId),
            "project.create", userId, "API", "创建项目: " + code + " - " + name, null);
        AssetProjectResponse project = withCollaborationCapability(
            userId,
            projectCandidates(userId, null, null).stream()
                .filter(p -> p.projectId().equals(projectId)).findFirst().orElseThrow()
        );
        return new ProjectLifecycleCreateResponse(
            projectId,
            project.code(),
            project.name(),
            true,
            "CREATED",
            sectionRoot.status(),
            sectionRoot.nodeId(),
            project
        );
    }

    // Only the server-owned NAS admission coordinator calls this preparation step.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public NasProjectProvisioningPort.PreparedProject createPreparedNasProject(Long actor, String trustedName,
                                                                             String privateSourcePath, Long ownerUserId) {
        requireNasPreparationTransaction();
        requireSuperAdmin(actor);
        if (trustedName == null || trustedName.isBlank() || trustedName.length() > 255
            || trustedName.chars().anyMatch(Character::isISOControl) || privateSourcePath == null || privateSourcePath.length() > 2048) {
            throw new BusinessException("NAS_INITIALIZATION_REQUEST_INVALID", "项目来源参数无效", HttpStatus.BAD_REQUEST);
        }
        Path source;
        try { source = Path.of(privateSourcePath); }
        catch (java.nio.file.InvalidPathException invalid) {
            throw new BusinessException("NAS_INITIALIZATION_REQUEST_INVALID", "项目来源参数无效", HttpStatus.BAD_REQUEST);
        }
        if (!source.isAbsolute() || !source.normalize().equals(source) || source.getFileName() == null
            || !source.getFileName().toString().equals(trustedName)) {
            throw new BusinessException("NAS_INITIALIZATION_SOURCE_CHANGED", "项目目录已变化，请重新预检", HttpStatus.CONFLICT);
        }
        systemRoles.lockSuperAdminManagementWrite(actor, ownerUserId == null ? List.of() : List.of(ownerUserId));
        String ownerName = null;
        if (ownerUserId != null) {
            var names = jdbcTemplate.queryForList("""
                SELECT display_name FROM core_users WHERE id=? AND account_type='COMPANY' AND status='ACTIVE' AND deleted=0
                """, String.class, ownerUserId);
            if (names.size() != 1) throw new BusinessException("NAS_PROJECT_OWNER_INVALID", "请选择有效的公司员工账号", HttpStatus.CONFLICT);
            ownerName = names.getFirst();
        }
        Long projectId = upsertProjectAndGrantFrozenSuperAdmins("NAS-" + UUID.randomUUID(), trustedName,
            "OTHER", "UNKNOWN", ownerName, null, "NAS_INITIALIZATION", actor);
        if (ownerUserId != null) {
            jdbcTemplate.update("UPDATE core_projects SET project_manager_user_id=? WHERE id=?", ownerUserId, projectId);
            int granted = jdbcTemplate.update("""
                INSERT INTO core_user_project_roles(user_id,project_id,role_id,grant_source,created_by,updated_by)
                SELECT ?,?,id,'MANUAL',?,? FROM core_roles
                WHERE code='PROJECT_ADMIN' AND template_status='ACTIVE' AND deleted=0
                """, ownerUserId, projectId, actor, actor);
            if (granted != 1) throw new BusinessException("NAS_PROJECT_OWNER_ROLE_UNAVAILABLE", "项目管理员角色尚未就绪", HttpStatus.CONFLICT);
        }
        ensureSectionRoot(projectId, trustedName, actor);
        logicalDirectoryRepository.ensureLegacyNasWorkspace(projectId, trustedName, actor);
        Long mappingId = pathMappingRepository.insert(projectId, "NAS", privateSourcePath, "PREFIX", 0,
            "NAS initialization preparation", actor);
        auditLogApplicationService.record(projectId, MODULE_CODE, "asset.project.nas.prepare", "PROJECT", String.valueOf(projectId), actor,
            Map.of("ownerConfigured", ownerUserId != null, "source", "NAS_INITIALIZATION", "status", "PREPARED"));
        eventApplicationService.record("PROJECT", projectId, "PROJECT", String.valueOf(projectId), "project.create", actor,
            "NAS_INITIALIZATION", "NAS 项目准备完成", null);
        return new NasProjectProvisioningPort.PreparedProject(projectId, mappingId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void ensurePreparedNasInfrastructure(Long actor, Long projectId) {
        requireNasPreparationTransaction();
        requireSuperAdmin(actor);
        systemRoles.lockSuperAdminManagementWrite(actor, List.of());
        systemRoles.lockSuperAdminProjectMutation();
        systemRoles.lockAllExistingProjectsBeforeSuperAdminUsers();
        var project = requireActiveProject(projectId);
        var frozen = systemRoles.freezeActiveSuperAdminsAfterProjectLocked();
        systemRoles.materializeFrozenProjectGrant(frozen, projectId, actor);
        boolean missingWorkspace = logicalDirectoryRepository.findWorkspace(projectId).isEmpty();
        var section = ensureSectionRoot(projectId, project.name(), actor);
        logicalDirectoryRepository.ensureLegacyNasWorkspace(projectId, project.name(), actor);
        if (missingWorkspace || "CREATED".equals(section.status())) {
            auditLogApplicationService.record(projectId, MODULE_CODE, "asset.project.nas.infrastructure.prepare", "PROJECT", String.valueOf(projectId), actor,
                Map.of("rootWorkspaceCreated", missingWorkspace, "sectionRootStatus", section.status(), "status", "PREPARED"));
        }
    }

    private void requireNasPreparationTransaction() {
        if (!environment.getProperty("delivery.nas.initialization.enabled", Boolean.class, false)) {
            throw new BusinessException("NAS_INITIALIZATION_DISABLED", "NAS 初始化尚未启用", HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || !Integer.valueOf(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED)
                .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) {
            throw new BusinessException("NAS_INITIALIZATION_ISOLATION_REQUIRED", "NAS 项目准备必须使用受控事务", HttpStatus.CONFLICT);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetProjectArchiveResponse archiveProject(
        Long userId,
        Long projectId,
        AssetProjectArchiveRequest request
    ) {
        requireSuperAdmin(userId);
        systemRoles.lockSuperAdminManagementWrite(userId, List.of());
        ProjectCoreRecord project = requireActiveProject(projectId);
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException("ASSET_PROJECT_ARCHIVE_CONFIRM_REQUIRED",
                "归档项目必须二次确认", HttpStatus.BAD_REQUEST);
        }
        String confirmText = blankToNull(request.confirmText());
        if (confirmText == null
            || (!project.code().equalsIgnoreCase(confirmText) && !project.name().equals(confirmText))) {
            throw new BusinessException("ASSET_PROJECT_ARCHIVE_CONFIRM_TEXT_INVALID",
                "请输入项目编码或项目名称确认归档", HttpStatus.BAD_REQUEST);
        }
        jdbcTemplate.update("""
            UPDATE core_projects
            SET asset_status = 'ARCHIVED',
                status = 'INACTIVE',
                deleted = 1,
                updated_by = ?
            WHERE id = ?
              AND deleted = 0
            """, userId, projectId);
        releaseProjectSequenceAssignment(projectId, userId);
        auditLogApplicationService.record(projectId, MODULE_CODE, "asset.project.archive",
            "PROJECT", String.valueOf(projectId), userId,
            Map.of("code", project.code(), "name", project.name(), "archiveStatus", "ARCHIVED"));
        eventApplicationService.record("PROJECT", projectId, "PROJECT", String.valueOf(projectId),
            "project.archive", userId, "API", "归档项目: " + project.code() + " - " + project.name(), null);
        return new AssetProjectArchiveResponse(
            projectId,
            project.code(),
            project.name(),
            true,
            "ARCHIVED",
            false,
            false
        );
    }

    @Transactional
    public AssetProjectResponse updateProject(Long userId, Long projectId, AssetProjectUpdateRequest request) {
        if (request.assetStatus() != null) {
            String status = request.assetStatus().toUpperCase();
            if (!List.of("ACTIVE", "INACTIVE").contains(status)) {
                throw new BusinessException("ASSET_PROJECT_STATUS_INVALID", "项目资产状态只能是 ACTIVE 或 INACTIVE", HttpStatus.BAD_REQUEST);
            }
        }
        AssetProjectResponse existing = projectCandidates(userId, null, null).stream()
            .filter(p -> p.projectId().equals(projectId)).findFirst()
            .orElseThrow(() -> new BusinessException("CORE_PROJECT_NOT_FOUND", "项目不存在", HttpStatus.NOT_FOUND));
        bimAssetRepository.upsertProject(
            existing.code(), defaultString(request.name(), existing.name()),
            defaultString(request.industryType(), existing.industryType()),
            defaultString(request.projectStage(), existing.projectStage()),
            defaultString(request.projectManagerName(), existing.projectManagerName()),
            defaultString(request.ownerOrgName(), ""),
            defaultString(request.assetSource(), existing.assetSource()),
            userId);
        auditLogApplicationService.record(projectId, MODULE_CODE, "asset.project.update",
            "PROJECT", String.valueOf(projectId), userId, Map.of());
        eventApplicationService.record("PROJECT", projectId, "PROJECT", String.valueOf(projectId),
            "project.update", userId, "API", "更新项目: " + existing.code(), null);
        return withCollaborationCapability(
            userId,
            projectCandidates(userId, null, null).stream()
                .filter(p -> p.projectId().equals(projectId)).findFirst().orElseThrow()
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetProjectResponse updateProjectIdentity(
        Long userId,
        Long projectId,
        AssetProjectIdentityUpdateRequest request
    ) {
        requireProjectIdentityManage(userId, projectId);
        requireProjectSequenceAssigned(projectId);
        ProjectCoreRecord project = requireActiveProject(projectId);
        String prefix = normalizeProjectCodePrefix(request == null ? null : request.codePrefix());
        String previousPrefix = jdbcTemplate.queryForObject("""
            SELECT project_code_prefix
            FROM core_projects
            WHERE id = ?
              AND deleted = 0
            """, String.class, projectId);
        int updated = jdbcTemplate.update("""
            UPDATE core_projects
            SET project_code_prefix = ?,
                updated_by = ?
            WHERE id = ?
              AND deleted = 0
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            """, prefix, userId, projectId);
        if (updated != 1) {
            throw new BusinessException(
                "CORE_PROJECT_NOT_FOUND",
                "项目不存在或已失效",
                HttpStatus.NOT_FOUND
            );
        }
        auditLogApplicationService.record(
            projectId,
            MODULE_CODE,
            "asset.project.identity.update",
            "PROJECT",
            String.valueOf(projectId),
            userId,
            Map.of(
                "previousCodePrefix", valueOrDash(previousPrefix),
                "codePrefix", valueOrDash(prefix),
                "legacyCode", project.code()
            )
        );
        eventApplicationService.record(
            "PROJECT",
            projectId,
            "PROJECT",
            String.valueOf(projectId),
            "project.identity.update",
            userId,
            "API",
            "更新项目展示编码前缀",
            null
        );
        return withCollaborationCapability(
            userId,
            projectCandidates(userId, null, null).stream()
                .filter(item -> item.projectId().equals(projectId))
                .findFirst()
                .orElseThrow(() -> new BusinessException(
                    "CORE_PROJECT_NOT_FOUND",
                    "项目不存在或已失效",
                    HttpStatus.NOT_FOUND
                ))
        );
    }

    public List<AssetProjectResponse> listProjects(Long userId, String keyword) {
        return withCollaborationCapabilities(
            userId,
            projectCandidates(userId, keyword, null)
        );
    }

    public List<AssetProjectResponse> listProjects(Long userId, String keyword, String assetSource) {
        return withCollaborationCapabilities(
            userId,
            projectCandidates(userId, keyword, assetSource)
        );
    }

    private List<AssetProjectResponse> withCollaborationCapabilities(
        Long userId,
        List<AssetProjectResponse> projects
    ) {
        if (projectAuthorization.usesSimpleProjectMembership()) {
            var allowed = projectAuthorization.listAllowedProjectIds(userId,
                projects.stream().map(AssetProjectResponse::projectId).toList(), "CORE_PROJECT_SWITCH", "PROJECT");
            projects = projects.stream().filter(project -> allowed.contains(project.projectId())).toList();
        }
        if (projects.isEmpty()) { return projects; }
        List<Long> projectIds = projects.stream().map(AssetProjectResponse::projectId).toList();
        var collaborationProjectIds = projectAuthorization.listAllowedProjectIds(
            userId,
            projectIds,
            PERMISSION_COLLAB_ENTER_PROJECT,
            "PROJECT"
        );
        var identityManageProjectIds = projectAuthorization.listAllowedProjectIds(
            userId,
            projectIds,
            PERMISSION_PROJECT_IDENTITY_MANAGE,
            "PROJECT"
        );
        return projects.stream()
            .map(project -> project.withCapabilities(
                identityManageProjectIds.contains(project.projectId()),
                collaborationProjectIds.contains(project.projectId())
            ))
            .toList();
    }

    private AssetProjectResponse withCollaborationCapability(
        Long userId,
        AssetProjectResponse project
    ) {
        return withCollaborationCapabilities(userId, List.of(project)).getFirst();
    }

    @Transactional
    public AssetProjectResponse setProjectFavorite(Long userId, Long projectId, AssetProjectFavoriteRequest request) {
        if (!(projectAuthorization.usesSimpleProjectMembership()
            ? canAccessProject(userId, projectId) : bimAssetRepository.userCanAccessProject(userId, projectId))) {
            throw new BusinessException("ASSET_PROJECT_NOT_FOUND",
                "项目不存在或当前账号无权访问", HttpStatus.NOT_FOUND);
        }
        boolean favorite = Boolean.TRUE.equals(request.favorite());
        bimAssetRepository.setProjectFavorite(userId, projectId, favorite);
        auditLogApplicationService.record(projectId, MODULE_CODE,
            favorite ? "asset.project.favorite.add" : "asset.project.favorite.remove",
            "PROJECT", String.valueOf(projectId), userId, Map.of("favorite", favorite));
        return withCollaborationCapability(
            userId,
            projectCandidates(userId, null, null).stream()
                .filter(project -> project.projectId().equals(projectId))
                .findFirst()
                .orElseThrow(() -> new BusinessException("ASSET_PROJECT_NOT_FOUND",
                    "项目不存在或当前账号无权访问", HttpStatus.NOT_FOUND))
        );
    }

    private void requireSuperAdmin(Long userId) {
        if (!systemRoles.isSuperAdmin(userId)) {
            throw new BusinessException("ASSET_PROJECT_LIFECYCLE_FORBIDDEN",
                "仅超级管理员可以创建或归档项目", HttpStatus.FORBIDDEN);
        }
    }

    private void requireProjectIdentityManage(Long userId, Long projectId) {
        if (!projectAuthorization.isAllowed(
            userId,
            projectId,
            PERMISSION_PROJECT_IDENTITY_MANAGE,
            "PROJECT"
        )) {
            throw new BusinessException(
                "ASSET_PROJECT_IDENTITY_MANAGE_FORBIDDEN",
                "只有项目负责人、项目管理员或超级管理员可以维护项目展示编码",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private void requireProjectSequenceAssigned(Long projectId) {
        List<Integer> rows = jdbcTemplate.query("""
            SELECT project_sequence_no
            FROM core_projects
            WHERE id = ?
              AND deleted = 0
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            FOR UPDATE
            """, (rs, rowNum) -> (Integer) rs.getObject("project_sequence_no"), projectId);
        if (rows.isEmpty()) {
            throw new BusinessException(
                "CORE_PROJECT_NOT_FOUND",
                "项目不存在或已失效",
                HttpStatus.NOT_FOUND
            );
        }
        Integer sequence = rows.getFirst();
        if (sequence == null || sequence <= 0) {
            throw new BusinessException(
                "ASSET_PROJECT_SEQUENCE_NOT_READY",
                "项目展示编号尚未完成初始化",
                HttpStatus.CONFLICT
            );
        }
    }

    private String normalizeProjectCodePrefix(String value) {
        String normalized = blankToNull(value);
        if (normalized == null) {
            return null;
        }
        if (normalized.length() > 64) {
            throw new BusinessException(
                "ASSET_PROJECT_CODE_PREFIX_TOO_LONG",
                "项目编码前缀不能超过 64 个字符",
                HttpStatus.BAD_REQUEST
            );
        }
        if (normalized.contains("/") || normalized.contains("\\") || normalized.contains(":")) {
            throw new BusinessException(
                "ASSET_PROJECT_CODE_PREFIX_INVALID",
                "项目编码前缀不能包含路径分隔符",
                HttpStatus.BAD_REQUEST
            );
        }
        if (normalized.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException(
                "ASSET_PROJECT_CODE_PREFIX_INVALID",
                "项目编码前缀不能包含控制字符",
                HttpStatus.BAD_REQUEST
            );
        }
        return normalized;
    }

    private String normalizeProjectCode(String code) {
        String normalized = requireText(code, "ASSET_PROJECT_CODE_REQUIRED", "项目编码不能为空");
        if (normalized.length() > 64) {
            throw new BusinessException("ASSET_PROJECT_CODE_TOO_LONG",
                "项目编码不能超过 64 个字符", HttpStatus.BAD_REQUEST);
        }
        if (normalized.contains("/") || normalized.contains("\\") || normalized.contains(":")) {
            throw new BusinessException("ASSET_PROJECT_CODE_INVALID",
                "项目编码不能包含路径分隔符", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private String normalizeProjectName(String name) {
        String normalized = requireText(name, "ASSET_PROJECT_NAME_REQUIRED", "项目名称不能为空");
        if (normalized.length() > 255) {
            throw new BusinessException("ASSET_PROJECT_NAME_TOO_LONG",
                "项目名称不能超过 255 个字符", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private void assertProjectCodeAvailable(String code) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM core_projects
            WHERE code = ?
            """, Integer.class, code);
        if (count != null && count > 0) {
            throw new BusinessException("ASSET_PROJECT_CODE_DUPLICATED",
                "项目编码已存在，请更换编码", HttpStatus.CONFLICT);
        }
    }

    private void initializeProjectStorageWorkspace(Long projectId, String projectName, Long userId) {
        byte[] payload = ("delivery-project-workspace:" + projectId).getBytes(StandardCharsets.UTF_8);
        String assetUuid = UUID.nameUUIDFromBytes(("project-workspace:" + projectId).getBytes(StandardCharsets.UTF_8)).toString();
        StorageService.ObjectWriteResult writeResult = storageService.writeUploadToObject(
            projectId,
            assetUuid,
            ".workspace-keep",
            stableDigest(new String(payload, StandardCharsets.UTF_8)),
            "text/plain",
            (long) payload.length,
            new ByteArrayInputStream(payload),
            "MINIO"
        );
        registerRollbackCompensation(writeResult);
        Long markerObjectId = upsertUploadStorageObject(writeResult, userId);
        Long rootDirectoryId = logicalDirectoryRepository.insertDirectory(
            projectId,
            null,
            "",
            projectName,
            null,
            0,
            "LOGICAL_OBJECT",
            true,
            userId
        );
        logicalDirectoryRepository.insertObjectPrimaryWorkspace(
            projectId, rootDirectoryId, markerObjectId, userId);
    }

    private void registerRollbackCompensation(StorageService.ObjectWriteResult writeResult) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            storageService.removeUncommittedUploadObject(writeResult);
            throw new BusinessException("ASSET_PROJECT_TRANSACTION_REQUIRED",
                "项目对象存储工作区必须在受控事务中创建", HttpStatus.INTERNAL_SERVER_ERROR);
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != TransactionSynchronization.STATUS_COMMITTED) {
                    storageService.removeUncommittedUploadObject(writeResult);
                }
            }
        });
    }

    private Long upsertUploadStorageObject(StorageService.ObjectWriteResult writeResult, Long userId) {
        jdbcTemplate.update("""
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, etag, checksum, content_type, size_bytes,
                source_provider, source_uri_digest, source_path_digest,
                storage_state, migration_status, last_verified_at, created_by, updated_by
            ) VALUES (
                ?, ?, ?, ?, ?, ?, ?,
                'PLATFORM', ?, NULL,
                'OBJECT_STORED', 'COMPLETED', ?, ?, ?
            )
            ON DUPLICATE KEY UPDATE
                etag = VALUES(etag),
                checksum = VALUES(checksum),
                content_type = VALUES(content_type),
                size_bytes = VALUES(size_bytes),
                source_provider = 'PLATFORM',
                source_uri_digest = VALUES(source_uri_digest),
                storage_state = 'OBJECT_STORED',
                migration_status = 'COMPLETED',
                last_verified_at = VALUES(last_verified_at),
                updated_by = VALUES(updated_by),
                deleted = 0,
                delete_token = 0
            """,
            writeResult.provider(), writeResult.bucket(), writeResult.objectKey(), writeResult.etag(),
            writeResult.checksum(), writeResult.contentType(), writeResult.sizeBytes(),
            writeResult.sourceUriDigest(), timestamp(writeResult.verifiedAt()), userId, userId);
        List<Long> rows = jdbcTemplate.query("""
            SELECT id
            FROM data_storage_objects
            WHERE provider = ?
              AND bucket = ?
              AND object_key = ?
              AND deleted = 0
            ORDER BY id DESC
            LIMIT 1
            """, (rs, rowNum) -> rs.getLong("id"),
            writeResult.provider(), writeResult.bucket(), writeResult.objectKey());
        if (rows.isEmpty()) {
            throw new BusinessException("ASSET_PROJECT_WORKSPACE_RECORD_FAILED",
                "项目对象存储工作区记录写入失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
        return rows.getFirst();
    }

    private SectionRootInitializationResult ensureSectionRoot(Long projectId, String projectName, Long userId) {
        List<Long> existingRoot = jdbcTemplate.query("""
            SELECT id
            FROM masterdata_section_nodes
            WHERE project_id = ?
              AND parent_id IS NULL
              AND deleted = 0
            ORDER BY id
            LIMIT 1
            """, (rs, rowNum) -> rs.getLong("id"), projectId);
        if (!existingRoot.isEmpty()) {
            return new SectionRootInitializationResult("EXISTING", existingRoot.getFirst());
        }
        jdbcTemplate.update("""
            INSERT INTO masterdata_section_nodes (
                project_id, parent_id, code, name, level, path,
                sort_order, status, created_by, updated_by
            ) VALUES (
                ?, NULL, 'ROOT', ?, 1, '',
                0, 'ACTIVE', ?, ?
            )
            """, projectId, projectName, userId, userId);
        Long nodeId = jdbcTemplate.query("""
            SELECT id
            FROM masterdata_section_nodes
            WHERE project_id = ?
              AND code = 'ROOT'
              AND deleted = 0
            ORDER BY id
            LIMIT 1
            """, (rs, rowNum) -> rs.getLong("id"), projectId).stream()
            .findFirst()
            .orElseThrow(() -> new BusinessException("ASSET_PROJECT_SECTION_ROOT_FAILED",
                "工程树根节点初始化失败", HttpStatus.INTERNAL_SERVER_ERROR));
        jdbcTemplate.update("""
            UPDATE masterdata_section_nodes
            SET path = ?,
                updated_by = ?
            WHERE id = ?
            """, "/" + nodeId, userId, nodeId);
        return new SectionRootInitializationResult("CREATED", nodeId);
    }

    private ProjectCoreRecord requireActiveProject(Long projectId) {
        List<ProjectCoreRecord> rows = jdbcTemplate.query("""
            SELECT id, code, name
            FROM core_projects
            WHERE id = ?
              AND deleted = 0
            LIMIT 1
            """, (rs, rowNum) -> new ProjectCoreRecord(
            rs.getLong("id"),
            rs.getString("code"),
            rs.getString("name")
        ), projectId);
        if (rows.isEmpty()) {
            throw new BusinessException("CORE_PROJECT_NOT_FOUND", "项目不存在或已归档", HttpStatus.NOT_FOUND);
        }
        return rows.getFirst();
    }

    private record SectionRootInitializationResult(String status, Long nodeId) {
    }

    private record ProjectCoreRecord(Long projectId, String code, String name) {
    }

    // ===== path mappings =====

    @Transactional
    public Long createPathMapping(Long userId, Long projectId, String providerCode,
                                   String nasPath, String matchStrategy, Integer sortOrder, String remark) {
        if (projectId == null) {
            throw new BusinessException("ASSET_PROJECT_REQUIRED", "路径映射必须指定项目", HttpStatus.BAD_REQUEST);
        }
        requireProjectAccess(userId, projectId);
        requireText(nasPath, "ASSET_PATH_REQUIRED", "NAS路径不能为空");
        Long mappingId = pathMappingRepository.insert(projectId,
            defaultString(providerCode, "NAS"), nasPath,
            defaultString(matchStrategy, "PREFIX"),
            sortOrder == null ? 0 : sortOrder, remark, userId);
        auditLogApplicationService.record(projectId, MODULE_CODE, "asset.pathMapping.create",
            "PATH_MAPPING", String.valueOf(mappingId), userId,
            Map.of("nasPath", nasPath));
        eventApplicationService.record("MAPPING", projectId, "PATH_MAPPING", String.valueOf(mappingId),
            "mapping.create", userId, "API", "创建路径映射: " + nasPath, null);
        return mappingId;
    }

    @Transactional
    public void updatePathMapping(Long userId, Long mappingId, String nasPath,
                                   String matchStrategy, Boolean enabled, Integer sortOrder, String remark) {
        PathMappingResponse existing = pathMappingRepository.requireById(mappingId);
        requireProjectAccess(userId, existing.projectId());
        pathMappingRepository.update(mappingId, nasPath, matchStrategy, enabled, sortOrder, remark, userId);
        auditLogApplicationService.record(existing.projectId(), MODULE_CODE, "asset.pathMapping.update",
            "PATH_MAPPING", String.valueOf(mappingId), userId, Map.of());
        eventApplicationService.record("MAPPING", existing.projectId(), "PATH_MAPPING", String.valueOf(mappingId),
            "mapping.update", userId, "API", "更新路径映射", null);
    }

    @Transactional
    public void deletePathMapping(Long userId, Long mappingId) {
        PathMappingResponse existing = pathMappingRepository.requireById(mappingId);
        requireProjectAccess(userId, existing.projectId());
        pathMappingRepository.markDeleted(mappingId);
        auditLogApplicationService.record(existing.projectId(), MODULE_CODE, "asset.pathMapping.delete",
            "PATH_MAPPING", String.valueOf(mappingId), userId, Map.of());
        eventApplicationService.record("MAPPING", existing.projectId(), "PATH_MAPPING", String.valueOf(mappingId),
            "mapping.delete", userId, "API", "删除路径映射", null);
    }

    // ===== CSV import projects =====

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ImportResultResponse importProjectsFromCsv(Long userId, String sourceName, String csvText) {
        if (csvText == null || csvText.isBlank()) {
            throw new BusinessException("ASSET_IMPORT_CSV_EMPTY", "导入文本不能为空", HttpStatus.BAD_REQUEST);
        }
        String[] lines = csvText.strip().split("\\R");
        if (lines.length < 2) {
            throw new BusinessException("ASSET_IMPORT_CSV_NO_DATA", "CSV至少需要表头和一行数据", HttpStatus.BAD_REQUEST);
        }
        Long jobId = importJobRepository.insert("PROJECT_IMPORT", sourceName, "RUNNING", 0, 0, 0, null, userId);
        int totalCount = 0;
        int successCount = 0;
        int failureCount = 0;
        for (int i = 1; i < lines.length; i++) {
            totalCount++;
            String line = lines[i].strip();
            if (line.isEmpty()) continue;
            try {
                String[] parts = parseCsvLine(line);
                if (parts.length < 2) {
                    failureCount++;
                    importRowRepository.insert(jobId, i + 1, line, false, "PROJECT", null, "CSV_COLUMNS_INSUFFICIENT", "至少需要项目编码和名称两列");
                    continue;
                }
                String code = parts[0].strip();
                String name = parts.length > 1 ? parts[1].strip() : "";
                if (code.isEmpty() || name.isEmpty()) {
                    failureCount++;
                    importRowRepository.insert(jobId, i + 1, line, false, "PROJECT", null, "CSV_FIELD_EMPTY", "项目编码或名称不能为空");
                    continue;
                }
                Long projectId = upsertProjectAndGrantFrozenSuperAdmins(code, name,
                    parts.length > 2 ? blankToNull(parts[2]) : null,
                    parts.length > 3 ? blankToNull(parts[3]) : null,
                    parts.length > 4 ? blankToNull(parts[4]) : null,
                    parts.length > 5 ? blankToNull(parts[5]) : null,
                    parts.length > 6 ? blankToNull(parts[6]) : null,
                    userId);
                importRowRepository.insert(jobId, i + 1, line, true, "PROJECT", projectId, null, null);
                successCount++;
                auditLogApplicationService.record(projectId, MODULE_CODE, "asset.project.import",
                    "PROJECT", String.valueOf(projectId), userId, Map.of("code", code));
                eventApplicationService.record("PROJECT", projectId, "PROJECT", String.valueOf(projectId),
                    "project.import", userId, "API", "导入项目: " + code, null);
            } catch (Exception e) {
                failureCount++;
                importRowRepository.insert(jobId, i + 1, line, false, "PROJECT", null, "IMPORT_ROW_ERROR", truncate(e.getMessage(), 500));
            }
        }
        String status = failureCount > 0 ? "PARTIAL" : "SUCCESS";
        jdbcTemplate.update("UPDATE data_asset_import_jobs SET status=?, total_count=?, success_count=?, failure_count=? WHERE id=?",
            status, totalCount, successCount, failureCount, jobId);
        return buildImportResult(jobId, sourceName, status, totalCount, successCount, failureCount);
    }

    // ===== NAS scan =====

    @Transactional
    public ScanTaskResponse createScan(Long userId, String rootCode, String rootPath,
                                        Long projectId, String projectCode,
                                        Boolean recursive, List<String> extensions,
                                        Boolean skipLowValueDirectories,
                                        List<String> skipDirectoryKeywords) {
        if (projectId != null) {
            requireProjectAccess(userId, projectId);
        }
        String extensionsStr = extensions != null && !extensions.isEmpty()
            ? String.join(",", extensions) : DEFAULT_SCAN_EXTENSIONS;
        String skipDirectoryKeywordsStr = skipDirectoryKeywords != null && !skipDirectoryKeywords.isEmpty()
            ? String.join(",", skipDirectoryKeywords) : null;
        Long taskId = scanTaskRepository.insert(rootCode, rootPath, projectId,
            blankToNull(projectCode), Boolean.TRUE.equals(recursive), extensionsStr,
            Boolean.TRUE.equals(skipLowValueDirectories), skipDirectoryKeywordsStr, userId);
        auditLogApplicationService.record(projectId, MODULE_CODE, "asset.scan.create",
            "SCAN_TASK", String.valueOf(taskId), userId,
            Map.of("rootCode", rootCode, "rootPath", rootPath));
        eventApplicationService.record("SCAN", projectId, "SCAN_TASK", String.valueOf(taskId),
            "scan.create", userId, "API", "创建扫描任务: " + rootCode + " - " + rootPath, null);
        return scanTaskRepository.requireById(taskId);
    }

    public ScanTaskResponse runScan(Long userId, Long taskId) {
        ScanTaskResponse task = getScanForUser(userId, taskId);
        if ("RUNNING".equals(task.status())) {
            throw new BusinessException("ASSET_SCAN_ALREADY_RUNNING", "扫描任务正在运行", HttpStatus.BAD_REQUEST);
        }
        if ("SUCCEEDED".equals(task.status())) {
            throw new BusinessException("ASSET_SCAN_ALREADY_SUCCEEDED", "扫描任务已完成，如需重扫请创建新任务", HttpStatus.BAD_REQUEST);
        }
        scanTaskRepository.markRunning(taskId);
        auditLogApplicationService.record(task.projectId(), MODULE_CODE, "asset.scan.run",
            "SCAN_TASK", String.valueOf(taskId), userId, Map.of());
        eventApplicationService.record("SCAN", task.projectId(), "SCAN_TASK", String.valueOf(taskId),
            "scan.start", userId, "API", "开始扫描任务: " + task.rootCode(), null);

        java.util.Set<Long> allowedIds = accessibleProjectIds(userId);
        List<PathMappingResponse> scopedMappings;
        if (task.projectId() != null) {
            // scan pinned to one project — only that project's mappings
            if (!allowedIds.contains(task.projectId())) {
                throw new BusinessException("ASSET_PROJECT_ACCESS_DENIED", "无权访问该扫描任务的项目", HttpStatus.FORBIDDEN);
            }
            scopedMappings = pathMappingRepository.list(task.projectId(), true);
        } else {
            // global scan — only mappings belonging to user's projects
            scopedMappings = new java.util.ArrayList<>();
            for (Long pid : allowedIds) {
                scopedMappings.addAll(pathMappingRepository.list(pid, true));
            }
        }
        return executeScan(task, scopedMappings, userId, allowedIds);
    }

    public ScanTaskResponse createAndRunPatrolScan(Long systemUserId, PathMappingResponse mapping) {
        if (systemUserId == null || mapping == null || mapping.projectId() == null || mapping.nasPath() == null) {
            throw new BusinessException("ASSET_SCAN_PATROL_INVALID", "巡检扫描参数不完整", HttpStatus.BAD_REQUEST);
        }
        String rootCode = truncate("HOURLY_PATROL_" + valueOrDash(mapping.projectCode()), 64);
        Long taskId = scanTaskRepository.insert(rootCode, mapping.nasPath(), mapping.projectId(),
            blankToNull(mapping.projectCode()), true, DEFAULT_SCAN_EXTENSIONS,
            false, null, systemUserId);
        auditLogApplicationService.record(mapping.projectId(), MODULE_CODE, "asset.scan.patrol.create",
            "SCAN_TASK", String.valueOf(taskId), systemUserId,
            Map.of("pathMappingId", mapping.id(), "projectCode", valueOrDash(mapping.projectCode())));
        eventApplicationService.record("SCAN", mapping.projectId(), "SCAN_TASK", String.valueOf(taskId),
            "scan.patrol.create", systemUserId, "SYSTEM", "创建项目资产巡检任务: " + valueOrDash(mapping.projectCode()), null);

        scanTaskRepository.markRunning(taskId);
        ScanTaskResponse task = scanTaskRepository.requireById(taskId);
        auditLogApplicationService.record(mapping.projectId(), MODULE_CODE, "asset.scan.patrol.run",
            "SCAN_TASK", String.valueOf(taskId), systemUserId,
            Map.of("pathMappingId", mapping.id(), "projectCode", valueOrDash(mapping.projectCode())));
        eventApplicationService.record("SCAN", mapping.projectId(), "SCAN_TASK", String.valueOf(taskId),
            "scan.patrol.start", systemUserId, "SYSTEM", "开始项目资产巡检: " + valueOrDash(mapping.projectCode()), null);
        return executeScan(task, List.of(mapping), systemUserId, java.util.Set.of(mapping.projectId()));
    }

    private ScanTaskResponse executeScan(ScanTaskResponse task, List<PathMappingResponse> mappings,
                                           Long userId, java.util.Set<Long> allowedIds) {
        ScanCounters counters = new ScanCounters();
        Instant seenCutoff = Instant.now().minusSeconds(1);
        StringBuilder failureMsgs = new StringBuilder();
        try {
            String scanDir = task.rootPath();
            java.io.File dir = new java.io.File(scanDir);
            if (!dir.exists() || !dir.isDirectory()) {
                counters.failedCount++;
                failureMsgs.append("扫描目录不存在或不合法: ").append(scanDir);
            } else {
                updateScanProgress(task.id(), counters, "扫描目录: " + dir.getName());
                processScanDirectory(task, dir, mappings, userId, allowedIds, counters, failureMsgs,
                    parseSkipDirectoryKeywords(task), Boolean.TRUE.equals(task.recursive()));
            }
        } catch (Exception e) {
            counters.failedCount = Math.max(1, counters.failedCount);
            failureMsgs.append("扫描异常: ").append(e.getMessage());
        }
        if (counters.canceled) {
            String reportJson = buildScanReportJson(task, counters);
            scanTaskRepository.markCanceled(task.id(), counters.totalScanned, counters.autoIngested,
                counters.pendingReview, counters.failedCount, counters.skippedLowValue,
                counters.skippedDirectories, counters.lastScannedPath, reportJson);
            auditLogApplicationService.record(task.projectId(), MODULE_CODE, "asset.scan.cancel",
                "SCAN_TASK", String.valueOf(task.id()), userId,
                Map.of("totalScanned", counters.totalScanned));
            eventApplicationService.record("SCAN", task.projectId(), "SCAN_TASK", String.valueOf(task.id()),
                "scan.cancel", userId, "SYSTEM", "扫描取消: " + task.rootCode(), null);
            return scanTaskRepository.requireById(task.id());
        }
        boolean completeMappingScan = isCompleteMappingScan(task, mappings, counters);
        if (completeMappingScan) {
            try {
                counters.missingStateUpdates = nasSourceStateRepository.recordSuccessfulMappingScan(
                    mappings.getFirst(), seenCutoff, userId);
                counters.sourceStateGateApplied = true;
            } catch (BusinessException fenced) {
                if (!"NAS_INITIALIZATION_PROJECT_BUSY".equals(fenced.getCode())) throw fenced;
                completeMappingScan = false;
            }
        }
        String reportJson = buildScanReportJson(task, counters);
        scanTaskRepository.markCompleted(task.id(), counters.totalScanned, counters.autoIngested,
            counters.pendingReview, counters.failedCount, counters.skippedLowValue,
            counters.skippedDirectories, counters.lastScannedPath,
            failureMsgs.length() > 0 ? truncate(failureMsgs.toString(), 1000) : null, reportJson);
        if (completeMappingScan && counters.sourceStateGateApplied && counters.failedCount == 0) {
            nasSourceStateRepository.confirmObjectificationScanEvidence(task.id());
        }
        if (counters.failedCount > 0 || counters.skippedLowValue > 0 || counters.skippedDirectories > 0) {
            auditLogApplicationService.record(task.projectId(), MODULE_CODE, "asset.scan.failed",
                "SCAN_TASK", String.valueOf(task.id()), userId,
                Map.of("failedCount", counters.failedCount,
                    "ignoredLowValue", counters.skippedLowValue,
                    "skippedDirectories", counters.skippedDirectories,
                    "reason", truncate(failureMsgs.toString(), 500)));
        }
        String scanResultSummary = String.format("扫描完成: 共%d 自动入库%d 待审核%d 失败%d",
            counters.totalScanned, counters.autoIngested, counters.pendingReview, counters.failedCount);
        eventApplicationService.record("SCAN", task.projectId(), "SCAN_TASK", String.valueOf(task.id()),
            counters.failedCount > 0 ? "scan.fail" : "scan.success", userId, "SYSTEM", scanResultSummary, null);
        List<Long> scanProjectIds = mappings.stream()
            .map(PathMappingResponse::projectId)
            .filter(Objects::nonNull)
            .distinct()
            .toList();
        applicationEventPublisher.publishEvent(new NasScanCompletedEvent(
            task.id(), scanProjectIds, userId, Instant.now(), completeMappingScan, counters.failedCount == 0));
        return scanTaskRepository.requireById(task.id());
    }

    public ScanTaskResponse cancelScan(Long userId, Long taskId) {
        ScanTaskResponse task = getScanForUser(userId, taskId);
        if (!List.of("PENDING", "RUNNING").contains(task.status())) {
            throw new BusinessException("ASSET_SCAN_NOT_CANCELABLE", "只有待执行或运行中的扫描任务可以取消", HttpStatus.BAD_REQUEST);
        }
        scanTaskRepository.requestCancel(taskId);
        auditLogApplicationService.record(task.projectId(), MODULE_CODE, "asset.scan.cancelRequest",
            "SCAN_TASK", String.valueOf(taskId), userId, Map.of());
        eventApplicationService.record("SCAN", task.projectId(), "SCAN_TASK", String.valueOf(taskId),
            "scan.cancelRequest", userId, "API", "请求取消扫描: " + task.rootCode(), null);
        return scanTaskRepository.requireById(taskId);
    }

    public ScanTaskResponse resumeScan(Long userId, Long taskId) {
        ScanTaskResponse task = getScanForUser(userId, taskId);
        if (!List.of("CANCELED", "FAILED").contains(task.status())) {
            throw new BusinessException("ASSET_SCAN_NOT_RESUMABLE", "只有已取消或失败的扫描任务可以续扫", HttpStatus.BAD_REQUEST);
        }
        auditLogApplicationService.record(task.projectId(), MODULE_CODE, "asset.scan.resume",
            "SCAN_TASK", String.valueOf(taskId), userId, Map.of());
        eventApplicationService.record("SCAN", task.projectId(), "SCAN_TASK", String.valueOf(taskId),
            "scan.resume", userId, "API", "续扫任务: " + task.rootCode(), null);
        return runScan(userId, taskId);
    }

    public ScanReportResponse getScanReport(Long userId, Long taskId) {
        ScanTaskResponse task = getScanForUser(userId, taskId);
        return new ScanReportResponse(
            task.id(), task.rootCode(), task.rootPath(), task.projectId(), task.projectCode(),
            task.status(), task.progressCurrent(), task.progressTotal(), task.progressPercent(),
            task.progressMessage(), task.totalScanned(), task.autoIngested(), task.pendingReview(),
            task.failedCount(), task.skippedLowValue(), task.skippedDirectories(),
            task.lastScannedPath(), task.failureReason(), task.scanReportJson(),
            task.startedAt(), task.completedAt()
        );
    }

    // ===== review =====

    public List<ScanCandidateResponse> listReviewCandidates(Long userId, String reviewStatus) {
        List<ScanCandidateResponse> all = scanCandidateRepository.listPendingReview(
            reviewStatus != null ? reviewStatus : "PENDING", 200);
        return all.stream()
            .filter(c -> canAccessCandidate(userId, c))
            .toList();
    }

    @Transactional
    public ScanCandidateResponse updateReviewCandidate(Long userId, Long candidateId,
                                                        ReviewUpdateRequest request) {
        ScanCandidateResponse candidate = scanCandidateRepository.requireById(candidateId);
        if (!"PENDING".equals(candidate.reviewStatus())) {
            throw new BusinessException("ASSET_CANDIDATE_NOT_PENDING", "只能修改待审核的候选记录", HttpStatus.BAD_REQUEST);
        }
        requireCandidateAccess(userId, candidate);
        if (request.matchedProjectId() != null) {
            requireProjectAccess(userId, request.matchedProjectId());
        }
        scanCandidateRepository.updateReview(candidateId,
            request.matchedProjectId(), request.matchedProjectCode(),
            request.detectedFileKind(), request.detectedDiscipline(),
            request.detectedVersionNo(), request.reviewMessage(),
            "PENDING", userId, null);
        auditLogApplicationService.record(candidate.matchedProjectId(), MODULE_CODE,
            "asset.review.update", "SCAN_CANDIDATE", String.valueOf(candidateId), userId, Map.of());
        eventApplicationService.record("REVIEW", candidate.matchedProjectId(), "SCAN_CANDIDATE",
            String.valueOf(candidateId), "review.update", userId, "API",
            "更新待审核: " + candidate.fileName(), null);
        return scanCandidateRepository.requireById(candidateId);
    }

    @Transactional
    public ScanCandidateResponse approveCandidate(Long userId, Long candidateId) {
        ScanCandidateResponse candidate = scanCandidateRepository.requireById(candidateId);
        if (!"PENDING".equals(candidate.reviewStatus())) {
            throw new BusinessException("ASSET_CANDIDATE_NOT_PENDING", "只能审核待审核的候选记录", HttpStatus.BAD_REQUEST);
        }
        requireCandidateAccess(userId, candidate);
        if (candidate.matchedProjectId() == null) {
            throw new BusinessException("ASSET_CANDIDATE_NO_PROJECT", "候选记录未归属项目，无法入库", HttpStatus.BAD_REQUEST);
        }
        requireProjectAccess(userId, candidate.matchedProjectId());
        new com.zhuoyu.delivery.datasteward.nas.initialization.NasLegacyExecutionFence(
            new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbcTemplate))
            .requireLegacyAdmission(candidate.matchedProjectId());
        Long fileId = bimAssetRepository.insertFileAsset(
            candidate.matchedProjectId(), candidate.fileName(),
            candidate.detectedFileKind(), candidate.sizeBytes(),
            "nas://" + candidate.rawPath(), "NAS", candidate.rawPath(),
            null, candidate.detectedDiscipline(), candidate.detectedVersionNo(),
            "REVIEW", candidate.confidenceLevel(), userId);
        scanCandidateRepository.updateReview(candidateId,
            candidate.matchedProjectId(), candidate.matchedProjectCode(),
            candidate.detectedFileKind(), candidate.detectedDiscipline(),
            candidate.detectedVersionNo(), candidate.reviewMessage(),
            "APPROVED", userId, fileId);
        auditLogApplicationService.record(candidate.matchedProjectId(), MODULE_CODE,
            "asset.review.approve", "SCAN_CANDIDATE", String.valueOf(candidateId), userId,
            Map.of("fileId", fileId));
        eventApplicationService.record("REVIEW", candidate.matchedProjectId(), "SCAN_CANDIDATE",
            String.valueOf(candidateId), "review.approve", userId, "REVIEW",
            "审核通过: " + candidate.fileName(), null);
        eventApplicationService.record("FILE", candidate.matchedProjectId(), "FILE_RESOURCE",
            String.valueOf(fileId), "file.create", userId, "REVIEW",
            "审核入库: " + candidate.fileName(), null);
        return scanCandidateRepository.requireById(candidateId);
    }

    @Transactional
    public ScanCandidateResponse rejectCandidate(Long userId, Long candidateId, String reviewMessage) {
        ScanCandidateResponse candidate = scanCandidateRepository.requireById(candidateId);
        if (!"PENDING".equals(candidate.reviewStatus())) {
            throw new BusinessException("ASSET_CANDIDATE_NOT_PENDING", "只能审核待审核的候选记录", HttpStatus.BAD_REQUEST);
        }
        requireCandidateAccess(userId, candidate);
        scanCandidateRepository.updateReview(candidateId, null, null, null, null, null,
            reviewMessage, "REJECTED", userId, null);
        auditLogApplicationService.record(candidate.matchedProjectId(), MODULE_CODE,
            "asset.review.reject", "SCAN_CANDIDATE", String.valueOf(candidateId), userId,
            Map.of("reason", reviewMessage));
        eventApplicationService.record("REVIEW", candidate.matchedProjectId(), "SCAN_CANDIDATE",
            String.valueOf(candidateId), "review.reject", userId, "REVIEW",
            "审核驳回: " + candidate.fileName() + " - " + (reviewMessage != null ? reviewMessage : ""), null);
        return scanCandidateRepository.requireById(candidateId);
    }

    @Transactional
    public void bulkApproveCandidates(Long userId, List<Long> candidateIds) {
        List<String> failures = new java.util.ArrayList<>();
        for (Long id : candidateIds) {
            try {
                approveCandidate(userId, id);
            } catch (BusinessException e) {
                failures.add("candidate " + id + ": " + e.getCode() + " - " + e.getMessage());
            }
        }
        if (!failures.isEmpty()) {
            throw new BusinessException("ASSET_BULK_APPROVE_PARTIAL", "部分审批失败: " + String.join("; ", failures), HttpStatus.BAD_REQUEST);
        }
    }

    // ===== path mappings (permission-bounded) =====

    public List<PathMappingResponse> listPathMappingsForUser(Long userId, Long projectId, Boolean enabled) {
        if (projectId != null) {
            requireProjectAccess(userId, projectId);
            return pathMappingRepository.list(projectId, enabled);
        }
        // null projectId — only return mappings for user's accessible projects
        java.util.Set<Long> allowedIds = accessibleProjectIds(userId);
        List<PathMappingResponse> merged = new java.util.ArrayList<>();
        for (Long pid : allowedIds) {
            merged.addAll(pathMappingRepository.list(pid, enabled));
        }
        return merged;
    }

    public List<ScanTaskResponse> listScansForUser(Long userId) {
        java.util.Set<Long> allowedIds = accessibleProjectIds(userId);
        List<ScanTaskResponse> all = scanTaskRepository.listLatest(50);
        return all.stream()
            .filter(t -> canAccessScan(userId, allowedIds, t))
            .toList();
    }

    public ScanTaskResponse getScanForUser(Long userId, Long taskId) {
        ScanTaskResponse task = scanTaskRepository.requireById(taskId);
        if (!canAccessScan(userId, accessibleProjectIds(userId), task)) {
            throw new BusinessException("ASSET_SCAN_TASK_ACCESS_DENIED", "无权访问该扫描任务", HttpStatus.FORBIDDEN);
        }
        return task;
    }

    // ===== file asset queries =====

    public List<FileAssetResponse> listFileAssets(Long userId, Long projectId, String fileKind,
                                                   String discipline, String fileName, String fileExt,
                                                   String sourceType, String keyword, String qualityIssue) {
        requireSimpleFileRead(userId, projectId);
        return simpleAdministrator(userId)
            ? bimAssetRepository.listFiles(userId, projectId, fileKind, discipline,
                fileName, fileExt, sourceType, keyword, null, qualityIssue, 0, 200, true)
            : bimAssetRepository.listFiles(userId, projectId, fileKind, discipline,
                fileName, fileExt, sourceType, keyword, null, qualityIssue, 0, 200);
    }

    public List<FileAssetResponse> listFileAssetsForDisplay(Long userId, Long projectId, String fileKind,
                                                             String discipline, String fileName, String fileExt,
                                                             String sourceType, String keyword, String qualityIssue) {
        return maskStoragePathsForDisplay(listFileAssets(
            userId, projectId, fileKind, discipline, fileName, fileExt,
            sourceType, keyword, qualityIssue));
    }

    public PageResponse<FileAssetResponse> listFileAssetsPage(Long userId, Long projectId, String fileKind,
                                                              String discipline, String fileName, String fileExt,
                                                              String sourceType, String keyword, String assetSource,
                                                              String qualityIssue, Integer pageNo, Integer pageSize) {
        requireSimpleFileRead(userId, projectId);
        int safePageNo = pageNo == null ? 1 : Math.max(1, pageNo);
        int safePageSize = pageSize == null ? 50 : Math.max(1, Math.min(pageSize, 500));
        int offset = (safePageNo - 1) * safePageSize;
        boolean allActiveProjects = simpleAdministrator(userId);
        long total = allActiveProjects
            ? bimAssetRepository.countFiles(userId, projectId, fileKind, discipline,
                fileName, fileExt, sourceType, keyword, assetSource, qualityIssue, true)
            : bimAssetRepository.countFiles(userId, projectId, fileKind, discipline,
                fileName, fileExt, sourceType, keyword, assetSource, qualityIssue);
        List<FileAssetResponse> items = allActiveProjects
            ? bimAssetRepository.listFiles(userId, projectId, fileKind, discipline, fileName, fileExt,
                sourceType, keyword, assetSource, qualityIssue, offset, safePageSize, true)
            : bimAssetRepository.listFiles(userId, projectId, fileKind, discipline, fileName, fileExt,
                sourceType, keyword, assetSource, qualityIssue, offset, safePageSize);
        return new PageResponse<>(items, safePageNo, safePageSize, total);
    }

    public PageResponse<FileAssetResponse> listFileAssetsPageForDisplay(Long userId, Long projectId, String fileKind,
                                                                         String discipline, String fileName, String fileExt,
                                                                         String sourceType, String keyword, String assetSource,
                                                                         String qualityIssue, Integer pageNo, Integer pageSize) {
        PageResponse<FileAssetResponse> page = listFileAssetsPage(userId, projectId, fileKind, discipline,
            fileName, fileExt, sourceType, keyword, assetSource, qualityIssue, pageNo, pageSize);
        return new PageResponse<>(
            maskStoragePathsForDisplay(page.items()),
            page.pageNo(),
            page.pageSize(),
            page.total()
        );
    }

    public FileAssetResponse getFileById(Long userId, Long fileId) {
        List<FileAssetResponse> files = simpleAdministrator(userId)
            ? bimAssetRepository.listFileById(userId, fileId, true)
            : bimAssetRepository.listFileById(userId, fileId);
        if (files.isEmpty()) {
            throw new BusinessException("ASSET_FILE_NOT_FOUND", "文件不存在或无权访问", HttpStatus.NOT_FOUND);
        }
        requireSimpleFileRead(userId, files.getFirst().projectId());
        return files.getFirst();
    }

    public FileAssetResponse getFileByIdForDisplay(Long userId, Long fileId) {
        FileAssetResponse file = getFileById(userId, fileId);
        return maskStoragePathForDisplay(
            file,
            pathMappingRepository.list(file.projectId(), null)
        );
    }

    public FilePreviewResponse getFilePreview(Long userId, Long fileId) {
        FileAssetResponse file = getFileById(userId, fileId);
        String ext = normalizePreviewExt(file.fileExt(), file.fileName());
        String lifecycleStatus = file.lifecycleStatus() == null ? "" : file.lifecycleStatus().toUpperCase();
        boolean previewPermission = hasFilePermission(userId, file.projectId(), PERMISSION_FILE_PREVIEW);
        boolean downloadPermission = hasFilePermission(userId, file.projectId(), PERMISSION_FILE_DOWNLOAD);
        PreviewDecision decision;
        if (List.of("DELETED", "QUARANTINED").contains(lifecycleStatus)) {
            decision = new PreviewDecision(
                "BLOCKED",
                "NONE",
                false,
                "NOT_STARTED",
                false,
                "文件已停用或处于隔离状态，不能打开预览。",
                List.of("VIEW_AUDIT"),
                false,
                "文件不可用",
                "文件已停用或处于隔离状态，不能打开预览。",
                "DANGER"
            );
        } else {
            storageService.ensureReadable(file);
            decision = decidePreview(ext, file.fileKind());
        }
        String accessPolicyMessage = accessPolicyMessage(previewPermission, downloadPermission, decision);
        return new FilePreviewResponse(
            file.fileId(),
            file.projectId(),
            file.projectCode(),
            file.projectName(),
            file.fileName(),
            ext,
            file.fileKind(),
            decision.previewStatus(),
            decision.previewMode(),
            decision.previewAvailable(),
            decision.conversionStatus(),
            decision.conversionRequired(),
            decision.message(),
            decision.supportedActions(),
            decision.downloadOnly(),
            decision.statusLabel(),
            decision.actionHint(),
            decision.riskLevel(),
            previewPermission,
            downloadPermission,
            accessPolicyMessage,
            "/data-steward/assets/" + file.projectId() + "?fileId=" + file.fileId() + "&preview=1",
            file.updatedAt()
        );
    }

    public List<PreviewArtifactResponse> listPreviewArtifacts(Long userId, Long fileId) {
        FileAssetResponse file = getFileById(userId, fileId);
        PreviewDecision decision = decidePreview(normalizePreviewExt(file.fileExt(), file.fileName()), file.fileKind());
        ActiveObjectVersion activeObject = findActiveObjectVersion(file.fileId());
        String currentSourceClause = "BROWSER_NATIVE_PREVIEW".equals(artifactType(decision))
            ? " AND pa.source_object_version_id = ? AND pa.checksum = ?"
            : "";
        Object[] queryArgs = currentSourceClause.isEmpty()
            ? new Object[]{file.fileId()}
            : activeObject == null
                ? new Object[0]
                : new Object[]{file.fileId(), activeObject.objectVersionId(), activeObject.checksum()};
        if (!currentSourceClause.isEmpty() && activeObject == null) {
            return List.of(initialPreviewArtifact(file, decision, null));
        }
        List<PreviewArtifactResponse> rows = jdbcTemplate.query("""
            SELECT pa.file_id,
                   pa.artifact_type,
                   pa.preview_status,
                   pa.storage_state,
                   COALESCE(d.generation_status, 'NOT_STARTED') AS generation_status,
                   COALESCE(pa.content_type, d.content_type) AS content_type,
                   COALESCE(pa.size_bytes, d.size_bytes) AS size_bytes,
                   COALESCE(pa.last_verified_at, d.last_verified_at) AS last_verified_at
            FROM data_preview_artifacts pa
            LEFT JOIN data_file_derivatives d ON d.id = pa.derivative_id AND d.deleted = 0
            WHERE pa.file_id = ?
              AND pa.deleted = 0
            """ + currentSourceClause + """
            ORDER BY pa.updated_at DESC, pa.id DESC
            """, (rs, rowNum) -> new PreviewArtifactResponse(
            file.fileId(),
            file.assetUuid(),
            file.projectId(),
            rs.getString("artifact_type"),
            rs.getString("preview_status"),
            Boolean.TRUE.equals(decision.conversionRequired()),
            rs.getString("generation_status"),
            rs.getString("storage_state"),
            rs.getString("content_type"),
            nullableLong(rs.getObject("size_bytes")),
            instant(rs.getTimestamp("last_verified_at")),
            previewArtifactMessage(rs.getString("artifact_type"), rs.getString("preview_status"),
                rs.getString("storage_state"), rs.getString("generation_status"), decision)
        ), queryArgs);
        if (!rows.isEmpty()) {
            return rows;
        }
        return List.of(initialPreviewArtifact(file, decision, activeObject));
    }

    @Transactional
    public PreviewArtifactResponse preparePreviewArtifact(Long userId, Long fileId) {
        FileAssetResponse file = getFileById(userId, fileId);
        validateFileLifecycle(file);
        PreviewDecision decision = decidePreview(normalizePreviewExt(file.fileExt(), file.fileName()), file.fileKind());
        ActiveObjectVersion activeObject = findActiveObjectVersion(file.fileId());
        if ("BROWSER_NATIVE_PREVIEW".equals(artifactType(decision))) {
            activeObject = ensureReadableNativePreviewObject(file, activeObject, userId);
        }
        PreparedPreviewArtifact prepared = preparePreviewArtifactRecord(file, decision, activeObject, userId);
        if (!prepared.reused()) {
            auditLogApplicationService.record(file.projectId(), MODULE_CODE, "asset.file.preview_artifact.prepare",
                "FILE_RESOURCE", String.valueOf(file.fileId()), userId,
                Map.of(
                    "fileId", file.fileId(),
                    "artifactType", prepared.artifactType(),
                    "previewStatus", prepared.previewStatus(),
                    "storageState", prepared.storageState(),
                    "generationStatus", prepared.generationStatus()
                ));
        }
        return new PreviewArtifactResponse(
            file.fileId(),
            file.assetUuid(),
            file.projectId(),
            prepared.artifactType(),
            prepared.previewStatus(),
            Boolean.TRUE.equals(decision.conversionRequired()),
            prepared.generationStatus(),
            prepared.storageState(),
            prepared.contentType(),
            prepared.sizeBytes(),
            prepared.lastVerifiedAt(),
            prepared.message()
        );
    }

    public FileDownloadStrategyResponse getFileDownloadStrategy(Long userId, Long fileId) {
        FileAssetResponse file = getFileById(userId, fileId);
        boolean downloadable = hasFilePermission(userId, file.projectId(), PERMISSION_FILE_DOWNLOAD);
        validateFileLifecycle(file);
        if (!downloadable) {
            recordFileAccessAudit(file, "asset.file.download_strategy.denied", userId, "DOWNLOAD_FORBIDDEN");
            throw new BusinessException("ASSET_FILE_DOWNLOAD_FORBIDDEN", "当前账号没有下载该文件的权限", HttpStatus.FORBIDDEN);
        }
        PreparedAccessRead preparedRead;
        try {
            preparedRead = prepareAccessRead(file, "DOWNLOAD");
        } catch (BusinessException exception) {
            recordFileAccessAudit(file, "asset.file.download_strategy.failed", userId, exception.getCode());
            throw exception;
        }
        StorageService.ReadDecision readDecision = preparedRead.readDecision();
        boolean accelerated = preparedRead.legacyNasSnapshot() == null
            && isAcceleratedDownloadCandidate(file);
        CloudCacheLink cloudCacheLink = CloudCacheLink.miss();
        boolean cloudCacheHit = cloudCacheLink.hit();
        return new FileDownloadStrategyResponse(
            file.fileId(),
            file.fileName(),
            safeSizeBytes(file),
            ACCELERATED_DOWNLOAD_THRESHOLD_BYTES,
            readDecision.storageStatus(),
            readDecision.readSource(),
            readDecision.objectReadable(),
            downloadable,
            accelerated,
            cloudCacheHit ? DOWNLOAD_METHOD_CLOUD_CACHE : recommendedDownloadMethod(accelerated),
            cloudCacheHit ? DOWNLOAD_PROXY_CLOUD_CACHE : DOWNLOAD_PROXY_CONTROLLED,
            cloudCacheHit,
            currentTraceId(),
            cloudCacheHit ? "该文件已有云端缓存，可使用高速下载。" : "该文件走平台受控下载。"
        );
    }

    public AccessTicketResponse createFileAccessTicket(Long userId, Long fileId, AccessTicketCreateRequest request) {
        String action = normalizeAccessAction(request == null ? null : request.action());
        return createFileAccessTicket(userId, fileId, action, "STANDARD", false);
    }

    public AccessTicketResponse createAcceleratedDownloadTicket(Long userId, Long fileId) {
        return createFileAccessTicket(userId, fileId, "DOWNLOAD", "ACCELERATED", true);
    }

    @Transactional
    public FixedRevisionDownloadTicket createFileRevisionDownloadTicket(
        Long userId,
        Long projectId,
        Long fileId,
        Long revisionId,
        Long objectVersionId
    ) {
        FileAssetResponse file = getFileById(userId, fileId);
        validateFileLifecycle(file);
        if (!Objects.equals(projectId, file.projectId())
            || !hasFilePermission(userId, projectId, PERMISSION_FILE_DOWNLOAD)) {
            throw new BusinessException(
                "ASSET_FILE_DOWNLOAD_FORBIDDEN",
                "当前账号没有下载该文件的权限",
                HttpStatus.FORBIDDEN
            );
        }
        Integer exactSourceCount = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
              FROM data_file_revisions revision
              JOIN data_file_revision_objects binding
                ON binding.project_id = revision.project_id
               AND binding.file_id = revision.file_id
               AND binding.revision_id = revision.id
               AND binding.object_version_id = ?
               AND binding.current_read = 1
               AND binding.retired_at IS NULL
              JOIN data_file_object_versions object_version
                ON object_version.id = binding.object_version_id
               AND object_version.file_id = revision.file_id
              JOIN data_storage_objects storage_object
                ON storage_object.id = object_version.storage_object_id
             WHERE revision.project_id = ?
               AND revision.file_id = ?
               AND revision.id = ?
               AND revision.status = 'READY'
               AND object_version.deleted = 0
               AND object_version.delete_token = 0
               AND object_version.storage_state = 'OBJECT_STORED'
               AND object_version.checksum REGEXP '^[0-9a-f]{64}$'
               AND object_version.size_bytes > 0
               AND storage_object.deleted = 0
               AND storage_object.delete_token = 0
               AND storage_object.provider = 'MINIO'
               AND storage_object.storage_state = 'OBJECT_STORED'
               AND storage_object.checksum = object_version.checksum
               AND storage_object.size_bytes = object_version.size_bytes
            """, Integer.class, objectVersionId, projectId, fileId, revisionId);
        if (!Objects.equals(exactSourceCount, 1)) {
            throw new BusinessException(
                "FILE_ACCESS_TARGET_CHANGED",
                "文件或版本状态已变化，请刷新后重试",
                HttpStatus.CONFLICT
            );
        }
        Instant expiresAt = Instant.now().plus(5, ChronoUnit.MINUTES);
        String ticket = UUID.randomUUID().toString().replace("-", "");
        Long ticketId = fileAccessTicketRepository.insert(
            ticket, fileId, projectId, userId, "DOWNLOAD", currentTraceId(),
            "STANDARD", objectVersionId, expiresAt
        );
        recordFileAccessAudit(
            file, "asset.file.fixed_revision_download.ticket.create", userId,
            "ticket=" + ticketId + ",revision=" + revisionId
        );
        return new FixedRevisionDownloadTicket(
            ticketAccessUrl(ticket, "STANDARD"), expiresAt
        );
    }

    public record FixedRevisionDownloadTicket(String accessUrl, Instant expiresAt) {
    }

    private AccessTicketResponse createFileAccessTicket(
        Long userId,
        Long fileId,
        String action,
        String downloadMode,
        boolean requireAcceleratedCandidate
    ) {
        FileAssetResponse file = getFileById(userId, fileId);
        boolean previewable = isBrowserNativePreview(file);
        boolean downloadable = hasFilePermission(userId, file.projectId(), PERMISSION_FILE_DOWNLOAD);
        validateFileLifecycle(file);

        if ("PREVIEW".equals(action)) {
            if (!hasFilePermission(userId, file.projectId(), PERMISSION_FILE_PREVIEW)) {
                recordFileAccessAudit(file, "asset.file.access.denied", userId, "PREVIEW_FORBIDDEN");
                throw new BusinessException("ASSET_FILE_PREVIEW_FORBIDDEN", "当前账号没有预览该文件的权限", HttpStatus.FORBIDDEN);
            }
            if (!previewable) {
                recordFileAccessAudit(file, "asset.file.access.denied", userId, "PREVIEW_UNSUPPORTED");
                PreviewDecision decision = decidePreview(normalizePreviewExt(file.fileExt(), file.fileName()), file.fileKind());
                String message = decision.actionHint() != null && !decision.actionHint().isBlank()
                    ? decision.actionHint()
                    : "当前文件格式暂不支持直接预览";
                throw new BusinessException("ASSET_FILE_PREVIEW_UNSUPPORTED", message, HttpStatus.PRECONDITION_FAILED);
            }
        } else if (!downloadable) {
            recordFileAccessAudit(file, "asset.file.access.denied", userId, "DOWNLOAD_FORBIDDEN");
            throw new BusinessException("ASSET_FILE_DOWNLOAD_FORBIDDEN", "当前账号没有下载该文件的权限", HttpStatus.FORBIDDEN);
        }
        boolean acceleratedCandidate = isAcceleratedDownloadCandidate(file);
        CloudCacheLink cloudCacheLink = CloudCacheLink.miss();
        boolean cloudCacheHit = cloudCacheLink.hit();
        if (requireAcceleratedCandidate && !acceleratedCandidate && !cloudCacheHit) {
            recordFileAccessAudit(file, "asset.file.accelerated_download.denied", userId, "NOT_LARGE_FILE");
            throw new BusinessException("ASSET_ACCELERATED_DOWNLOAD_NOT_REQUIRED",
                "当前文件不属于大文件下载候选，请使用普通受控下载。", HttpStatus.PRECONDITION_FAILED);
        }

        PreparedAccessRead preparedRead;
        try {
            preparedRead = prepareAccessRead(file, action);
        } catch (BusinessException exception) {
            recordFileAccessAudit(file, "asset.file.access.failed", userId, exception.getCode());
            throw exception;
        }
        if (requireAcceleratedCandidate && preparedRead.legacyNasSnapshot() != null) {
            throw new BusinessException(
                "ASSET_ACCELERATED_DOWNLOAD_OBJECT_REQUIRED",
                "文件尚未对象化，仅支持普通受控下载。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        acceleratedCandidate = preparedRead.legacyNasSnapshot() == null && acceleratedCandidate;
        StorageService.ReadDecision readDecision = preparedRead.readDecision();

        Instant expiresAt = Instant.now().plus(5, ChronoUnit.MINUTES);
        String ticket = UUID.randomUUID().toString().replace("-", "");
        String traceId = currentTraceId();
        Long ticketId;
        if (preparedRead.legacyNasSnapshot() == null) {
            ticketId = fileAccessTicketRepository.insert(
                ticket,
                file.fileId(),
                file.projectId(),
                userId,
                action,
                traceId,
                downloadMode,
                readDecision.objectVersionId(),
                expiresAt
            );
        } else {
            StorageService.LegacyNasDownloadSnapshot legacy = preparedRead.legacyNasSnapshot();
            ticketId = fileAccessTicketRepository.insertLegacyNas(
                ticket,
                file.fileId(),
                file.projectId(),
                userId,
                traceId,
                downloadMode,
                legacy.sourceBindingId(),
                legacy.sourceBindingRowVersion(),
                legacy.sizeBytes(),
                legacy.sourceMtimeMillis(),
                expiresAt
            );
        }
        recordFileAccessAudit(file,
            cloudCacheHit ? "asset.file.cloud_cache_download.ticket.create" : ticketActionCode(action, downloadMode),
            userId, "ticket=" + ticketId, readDecision);
        return new AccessTicketResponse(
            ticketId,
            ticket,
            cloudCacheHit ? cloudCacheLink.url() : ticketAccessUrl(ticket, downloadMode),
            expiresAt,
            action,
            traceId,
            file.fileId(),
            file.fileName(),
            safeSizeBytes(file),
            ACCELERATED_DOWNLOAD_THRESHOLD_BYTES,
            preparedRead.legacyNasSnapshot() == null && previewable,
            downloadable,
            acceleratedCandidate,
            cloudCacheHit ? DOWNLOAD_METHOD_CLOUD_CACHE : ("DOWNLOAD".equals(action) ? recommendedDownloadMethod(acceleratedCandidate) : DOWNLOAD_METHOD_STANDARD),
            cloudCacheHit ? DOWNLOAD_PROXY_CLOUD_CACHE : DOWNLOAD_PROXY_CONTROLLED,
            cloudCacheHit,
            readDecision.storageStatus(),
            readDecision.readSource(),
            readDecision.fallbackUsed(),
            readDecision.fallbackReason(),
            readDecision.storageHealth(),
            readDecision.objectReadable(),
            readDecision.userMessage(),
            cloudCacheHit ? "高速下载票据已创建，5分钟内有效。" : ticketMessage(action, downloadMode)
        );
    }

    public FileAccessResource openFileAccessTicket(String ticket) {
        String normalizedTicket = requireText(ticket, "ASSET_FILE_ACCESS_TICKET_REQUIRED", "访问票据不能为空");
        var row = fileAccessTicketRepository.findByTicket(normalizedTicket)
            .orElseThrow(() -> new BusinessException("ASSET_FILE_ACCESS_TICKET_NOT_FOUND", "访问票据不存在", HttpStatus.NOT_FOUND));
        if (!"ACTIVE".equalsIgnoreCase(row.status())) {
            throw new BusinessException("ASSET_FILE_ACCESS_TICKET_INVALID", "访问票据已失效", HttpStatus.FORBIDDEN);
        }
        if (row.expiresAt() == null || row.expiresAt().isBefore(Instant.now())) {
            fileAccessTicketRepository.markExpired(row.id());
            throw new BusinessException("ASSET_FILE_ACCESS_TICKET_EXPIRED", "访问票据已过期", HttpStatus.FORBIDDEN);
        }

        FileAssetResponse file = getFileById(row.userId(), row.fileId());
        validateFileLifecycle(file);
        if (!Objects.equals(file.projectId(), row.projectId())) {
            throw new BusinessException(
                "ASSET_FILE_ACCESS_FORBIDDEN",
                "访问票据与文件项目不一致",
                HttpStatus.FORBIDDEN
            );
        }
        if (!hasFilePermission(row.userId(), file.projectId(),
            "PREVIEW".equalsIgnoreCase(row.action()) ? PERMISSION_FILE_PREVIEW : PERMISSION_FILE_DOWNLOAD)) {
            recordFileAccessAudit(file, "asset.file.access.denied", row.userId(), row.action() + "_PERMISSION_REVOKED");
            throw new BusinessException("ASSET_FILE_ACCESS_FORBIDDEN", "当前票据对应账号已无文件访问权限", HttpStatus.FORBIDDEN);
        }
        if ("PREVIEW".equalsIgnoreCase(row.action()) && !isBrowserNativePreview(file)) {
            recordFileAccessAudit(file, "asset.file.access.denied", row.userId(), "PREVIEW_UNSUPPORTED");
            throw new BusinessException("ASSET_FILE_PREVIEW_UNSUPPORTED", "当前文件格式暂不支持直接预览", HttpStatus.PRECONDITION_FAILED);
        }

        StorageService.StoredResource storedResource;
        try {
            if ("OBJECT_VERSION_PINNED".equalsIgnoreCase(row.readPolicy())) {
                storedResource = storageService.openExactObjectVersion(
                    file.fileId(),
                    row.sourceObjectVersionId(),
                    row.sourceObjectChecksum(),
                    null
                );
            } else if ("LEGACY_NAS_PINNED".equalsIgnoreCase(row.readPolicy())) {
                if (!"DOWNLOAD".equalsIgnoreCase(row.action())) {
                    throw new BusinessException(
                        "LEGACY_NAS_DOWNLOAD_NOT_ALLOWED",
                        "遗留 NAS 来源仅允许受控下载。",
                        HttpStatus.PRECONDITION_FAILED
                    );
                }
                storedResource = storageService.openPinnedLegacyNas(
                    row.projectId(),
                    row.fileId(),
                    row.sourceBindingId(),
                    row.sourceBindingRowVersion(),
                    row.sourceSnapshotSizeBytes(),
                    row.sourceSnapshotMtimeMillis(),
                    file.fileName()
                );
            } else {
                storedResource = storageService.openReadable(file);
            }
        } catch (BusinessException exception) {
            recordFileAccessAudit(file, "asset.file.access.failed", row.userId(), exception.getCode());
            throw exception;
        }
        return ResourceHandoff.complete(storedResource.resource(), () -> {
            fileAccessTicketRepository.markUsed(row.id());
            String actionCode = accessOpenActionCode(row.action(), row.downloadMode());
            recordFileAccessAudit(file, actionCode, row.userId(), "ticket=" + row.id(), storedResource);
            return new FileAccessResource(
                storedResource.resource(),
                storedResource.contentType(),
                "PREVIEW".equalsIgnoreCase(row.action()) ? "inline" : "attachment",
                file.fileName(),
                storedResource.contentLength(),
                row.traceId(),
                row.downloadMode(),
                storedResource.storageStatus(),
                storedResource.readSource(),
                storedResource.fallbackUsed(),
                storedResource.fallbackReason(),
                storedResource.storageHealth(),
                storedResource.objectReadable()
            );
        });
    }

    private PreparedAccessRead prepareAccessRead(FileAssetResponse file, String action) {
        try {
            return new PreparedAccessRead(storageService.ensureReadable(file), null);
        } catch (BusinessException exception) {
            if (!"DOWNLOAD".equalsIgnoreCase(action)
                || !"FILE_NOT_OBJECTIFIED".equals(exception.getCode())) {
                throw exception;
            }
            StorageService.LegacyNasDownloadSnapshot legacy = storageService
                .prepareLegacyNasDownload(file.projectId(), file.fileId());
            return new PreparedAccessRead(legacy.readDecision(), legacy);
        }
    }

    private record PreparedAccessRead(
        StorageService.ReadDecision readDecision,
        StorageService.LegacyNasDownloadSnapshot legacyNasSnapshot
    ) {
    }

    public FileStorageStatusResponse getFileStorageStatus(Long userId, Long fileId) {
        FileAssetResponse file = getFileById(userId, fileId);
        return storageService.fileStorageStatus(file);
    }

    private PreviewArtifactResponse initialPreviewArtifact(
        FileAssetResponse file,
        PreviewDecision decision,
        ActiveObjectVersion activeObject
    ) {
        String artifactType = artifactType(decision);
        boolean browserNativeReady = "BROWSER_NATIVE_PREVIEW".equals(artifactType) && activeObject != null;
        String previewStatus = browserNativeReady ? "AVAILABLE" : initialPreviewStatus(decision);
        String storageState = browserNativeReady ? "OBJECT_STORED" : initialStorageState(decision);
        String generationStatus = "UNSUPPORTED".equals(decision.previewStatus()) ? "SKIPPED" : "NOT_STARTED";
        return new PreviewArtifactResponse(
            file.fileId(),
            file.assetUuid(),
            file.projectId(),
            artifactType,
            previewStatus,
            Boolean.TRUE.equals(decision.conversionRequired()),
            generationStatus,
            storageState,
            activeObject == null ? null : activeObject.contentType(),
            activeObject == null ? null : activeObject.sizeBytes(),
            activeObject == null ? null : activeObject.lastVerifiedAt(),
            previewArtifactMessage(artifactType, previewStatus, storageState, generationStatus, decision)
        );
    }

    private PreparedPreviewArtifact preparePreviewArtifactRecord(
        FileAssetResponse file,
        PreviewDecision decision,
        ActiveObjectVersion activeObject,
        Long userId
    ) {
        String artifactType = artifactType(decision);
        if ("BROWSER_NATIVE_PREVIEW".equals(artifactType) && activeObject != null) {
            PreparedPreviewArtifact reusable = findReusablePreviewArtifact(file.fileId(), artifactType, activeObject, decision);
            if (reusable != null) {
                return reusable;
            }
            Long derivativeId = upsertPreviewDerivative(file.fileId(), activeObject.objectVersionId(),
                activeObject.storageObjectId(), artifactType,
                activeObject.provider(), activeObject.contentType(), activeObject.checksum(), activeObject.sizeBytes(),
                "OBJECT_STORED", "COMPLETED", activeObject.lastVerifiedAt(), userId);
            upsertPreviewArtifact(file.fileId(), derivativeId, activeObject.objectVersionId(),
                activeObject.storageObjectId(), artifactType,
                activeObject.provider(), activeObject.contentType(), activeObject.checksum(), activeObject.sizeBytes(),
                "AVAILABLE", "OBJECT_STORED", activeObject.lastVerifiedAt(), userId);
            return new PreparedPreviewArtifact(artifactType, "AVAILABLE", "COMPLETED", "OBJECT_STORED",
                activeObject.contentType(), activeObject.sizeBytes(), activeObject.lastVerifiedAt(),
                previewArtifactMessage(artifactType, "AVAILABLE", "OBJECT_STORED", "COMPLETED", decision), false);
        }

        String previewStatus = initialPreviewStatus(decision);
        String storageState = initialStorageState(decision);
        String generationStatus = "UNSUPPORTED".equals(decision.previewStatus()) ? "SKIPPED" : "NOT_STARTED";
        Long derivativeId = upsertPreviewDerivative(file.fileId(), null, null, artifactType, null, null, null, null,
            storageState, generationStatus, null, userId);
        upsertPreviewArtifact(file.fileId(), derivativeId, null, null, artifactType, null, null, null, null,
            previewStatus, storageState, null, userId);
        return new PreparedPreviewArtifact(artifactType, previewStatus, generationStatus, storageState,
            null, null, null, previewArtifactMessage(artifactType, previewStatus, storageState, generationStatus, decision), false);
    }

    private PreparedPreviewArtifact findReusablePreviewArtifact(
        Long fileId,
        String artifactType,
        ActiveObjectVersion activeObject,
        PreviewDecision decision
    ) {
        List<ReusablePreviewArtifact> rows = jdbcTemplate.query("""
            SELECT pa.source_object_version_id,
                   pa.preview_status,
                   pa.storage_state,
                   COALESCE(d.generation_status, 'NOT_STARTED') AS generation_status,
                   pa.checksum,
                   COALESCE(pa.content_type, d.content_type) AS content_type,
                   COALESCE(pa.size_bytes, d.size_bytes) AS size_bytes,
                   COALESCE(pa.last_verified_at, d.last_verified_at) AS last_verified_at
            FROM data_preview_artifacts pa
            LEFT JOIN data_file_derivatives d ON d.id = pa.derivative_id AND d.deleted = 0
            WHERE pa.file_id = ?
              AND pa.artifact_type = ?
              AND pa.deleted = 0
            ORDER BY pa.updated_at DESC, pa.id DESC
            LIMIT 1
            """, (rs, rowNum) -> new ReusablePreviewArtifact(
            nullableLong(rs.getObject("source_object_version_id")),
            rs.getString("preview_status"),
            rs.getString("storage_state"),
            rs.getString("generation_status"),
            rs.getString("checksum"),
            rs.getString("content_type"),
            nullableLong(rs.getObject("size_bytes")),
            instant(rs.getTimestamp("last_verified_at"))
        ), fileId, artifactType);
        if (rows.isEmpty()) {
            return null;
        }
        ReusablePreviewArtifact row = rows.getFirst();
        if (!PreviewArtifactReusePolicy.canReuse(
            row.sourceObjectVersionId(), activeObject.objectVersionId(), row.previewStatus(), row.storageState(),
            row.generationStatus(), row.checksum(), activeObject.checksum())) {
            return null;
        }
        return new PreparedPreviewArtifact(
            artifactType,
            row.previewStatus(),
            row.generationStatus(),
            row.storageState(),
            row.contentType(),
            row.sizeBytes(),
            row.lastVerifiedAt(),
            previewArtifactMessage(artifactType, row.previewStatus(), row.storageState(), row.generationStatus(), decision),
            true
        );
    }

    private ActiveObjectVersion ensureReadableNativePreviewObject(
        FileAssetResponse file,
        ActiveObjectVersion activeObject,
        Long userId
    ) {
        if (activeObject == null) {
            throw new BusinessException(
                "FILE_NOT_OBJECTIFIED",
                "文件尚未对象化，当前不能创建预览或转换任务。",
                HttpStatus.PRECONDITION_FAILED);
        }
        storageService.ensureReadable(file);
        return activeObject;
    }

    private Long upsertStorageObject(StorageService.ObjectMirrorResult mirror, Long userId) {
        jdbcTemplate.update("""
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, etag, checksum, content_type, size_bytes,
                source_provider, source_uri_digest, source_path_digest,
                storage_state, migration_status, last_verified_at, created_by, updated_by
            ) VALUES (
                ?, ?, ?, ?, ?, ?, ?,
                ?, ?, ?,
                'OBJECT_STORED', 'COMPLETED', ?, ?, ?
            )
            ON DUPLICATE KEY UPDATE
                etag = VALUES(etag),
                checksum = VALUES(checksum),
                content_type = VALUES(content_type),
                size_bytes = VALUES(size_bytes),
                source_provider = VALUES(source_provider),
                source_uri_digest = VALUES(source_uri_digest),
                source_path_digest = VALUES(source_path_digest),
                storage_state = 'OBJECT_STORED',
                migration_status = 'COMPLETED',
                last_verified_at = VALUES(last_verified_at),
                updated_by = VALUES(updated_by),
                deleted = 0,
                delete_token = 0
            """,
            mirror.provider(), mirror.bucket(), mirror.objectKey(), mirror.etag(), mirror.checksum(),
            mirror.contentType(), mirror.sizeBytes(), mirror.sourceProvider(), mirror.sourceUriDigest(),
            mirror.sourcePathDigest(), timestamp(mirror.verifiedAt()), userId, userId);
        List<Long> rows = jdbcTemplate.query("""
            SELECT id
            FROM data_storage_objects
            WHERE provider = ?
              AND bucket = ?
              AND object_key = ?
              AND deleted = 0
            ORDER BY id DESC
            LIMIT 1
            """, (rs, rowNum) -> rs.getLong("id"), mirror.provider(), mirror.bucket(), mirror.objectKey());
        if (rows.isEmpty()) {
            throw new BusinessException("ASSET_PREVIEW_OBJECT_RECORD_FAILED",
                "预览对象存储记录写入失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
        return rows.getFirst();
    }

    private void upsertFileObjectVersion(
        FileAssetResponse file,
        Long objectId,
        StorageService.ObjectMirrorResult mirror,
        Long userId
    ) {
        Integer existing = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_file_object_versions
            WHERE file_id = ?
              AND storage_object_id = ?
              AND active = 1
              AND deleted = 0
            """, Integer.class, file.fileId(), objectId);
        if (existing != null && existing > 0) {
            return;
        }
        jdbcTemplate.update("""
            UPDATE data_file_object_versions
            SET active = 0,
                updated_by = ?
            WHERE file_id = ?
              AND active = 1
              AND deleted = 0
            """, userId, file.fileId());
        jdbcTemplate.update("""
            INSERT INTO data_file_object_versions (
                file_id, storage_object_id, version_no, active,
                storage_state, migration_status, checksum, content_type, size_bytes,
                last_verified_at, created_by, updated_by
            ) VALUES (
                ?, ?, ?, 1,
                'OBJECT_STORED', 'COMPLETED', ?, ?, ?,
                ?, ?, ?
            )
            """, file.fileId(), objectId, file.versionNo(), mirror.checksum(), mirror.contentType(),
            mirror.sizeBytes(), timestamp(mirror.verifiedAt()), userId, userId);
    }

    private void updateFileChecksum(Long fileId, String checksum, Long userId) {
        jdbcTemplate.update("""
            UPDATE data_file_resources
            SET checksum = ?,
                last_verified_at = CURRENT_TIMESTAMP,
                updated_by = ?
            WHERE id = ?
              AND deleted = 0
            """, checksum, userId, fileId);
    }

    private Long upsertPreviewDerivative(
        Long fileId,
        Long sourceObjectVersionId,
        Long storageObjectId,
        String derivativeType,
        String provider,
        String contentType,
        String checksum,
        Long sizeBytes,
        String storageState,
        String generationStatus,
        Instant lastVerifiedAt,
        Long userId
    ) {
        jdbcTemplate.update("""
            INSERT INTO data_file_derivatives (
                file_id, source_object_version_id, storage_object_id, derivative_type, provider, content_type, checksum, size_bytes,
                storage_state, generation_status, last_verified_at, created_by, updated_by
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
                source_object_version_id = VALUES(source_object_version_id),
                storage_object_id = VALUES(storage_object_id),
                provider = VALUES(provider),
                content_type = VALUES(content_type),
                checksum = VALUES(checksum),
                size_bytes = VALUES(size_bytes),
                storage_state = VALUES(storage_state),
                generation_status = VALUES(generation_status),
                last_verified_at = VALUES(last_verified_at),
                updated_by = VALUES(updated_by),
                deleted = 0,
                delete_token = 0
            """, fileId, sourceObjectVersionId, storageObjectId, derivativeType, provider, contentType, checksum, sizeBytes,
            storageState, generationStatus, timestamp(lastVerifiedAt), userId, userId);
        List<Long> rows = jdbcTemplate.query("""
            SELECT id
            FROM data_file_derivatives
            WHERE file_id = ?
              AND derivative_type = ?
              AND deleted = 0
            ORDER BY id DESC
            LIMIT 1
            """, (rs, rowNum) -> rs.getLong("id"), fileId, derivativeType);
        if (rows.isEmpty()) {
            throw new BusinessException("ASSET_PREVIEW_DERIVATIVE_RECORD_FAILED",
                "预览衍生产物记录写入失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
        return rows.getFirst();
    }

    private void upsertPreviewArtifact(
        Long fileId,
        Long derivativeId,
        Long sourceObjectVersionId,
        Long storageObjectId,
        String artifactType,
        String provider,
        String contentType,
        String checksum,
        Long sizeBytes,
        String previewStatus,
        String storageState,
        Instant lastVerifiedAt,
        Long userId
    ) {
        List<Long> existing = jdbcTemplate.query("""
            SELECT id
            FROM data_preview_artifacts
            WHERE file_id = ?
              AND artifact_type = ?
              AND deleted = 0
            ORDER BY id DESC
            LIMIT 1
            """, (rs, rowNum) -> rs.getLong("id"), fileId, artifactType);
        if (existing.isEmpty()) {
            jdbcTemplate.update("""
                INSERT INTO data_preview_artifacts (
                    file_id, derivative_id, source_object_version_id, storage_object_id, artifact_type, provider, content_type,
                    checksum, size_bytes, preview_status, storage_state, last_verified_at, created_by, updated_by
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, fileId, derivativeId, sourceObjectVersionId, storageObjectId, artifactType, provider, contentType,
                checksum, sizeBytes, previewStatus, storageState, timestamp(lastVerifiedAt), userId, userId);
            return;
        }
        jdbcTemplate.update("""
            UPDATE data_preview_artifacts
            SET derivative_id = ?,
                source_object_version_id = ?,
                storage_object_id = ?,
                provider = ?,
                content_type = ?,
                checksum = ?,
                size_bytes = ?,
                preview_status = ?,
                storage_state = ?,
                last_verified_at = ?,
                updated_by = ?
            WHERE id = ?
            """, derivativeId, sourceObjectVersionId, storageObjectId, provider, contentType, checksum, sizeBytes,
            previewStatus, storageState, timestamp(lastVerifiedAt), userId, existing.getFirst());
    }

    private ActiveObjectVersion findActiveObjectVersion(Long fileId) {
        List<ActiveObjectVersion> rows = jdbcTemplate.query("""
            SELECT fov.id AS object_version_id,
                   so.id AS storage_object_id,
                   so.provider,
                   COALESCE(fov.content_type, so.content_type) AS content_type,
                   COALESCE(fov.checksum, so.checksum) AS checksum,
                   COALESCE(fov.size_bytes, so.size_bytes) AS size_bytes,
                   COALESCE(fov.last_verified_at, so.last_verified_at) AS last_verified_at
            FROM data_file_object_versions fov
            JOIN data_storage_objects so ON so.id = fov.storage_object_id AND so.deleted = 0
            WHERE fov.file_id = ?
              AND fov.active = 1
              AND fov.deleted = 0
              AND fov.storage_state = 'OBJECT_STORED'
            ORDER BY fov.id DESC
            LIMIT 1
            """, (rs, rowNum) -> new ActiveObjectVersion(
            rs.getLong("object_version_id"),
            rs.getLong("storage_object_id"),
            rs.getString("provider"),
            rs.getString("content_type"),
            rs.getString("checksum"),
            nullableLong(rs.getObject("size_bytes")),
            instant(rs.getTimestamp("last_verified_at"))
        ), fileId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private String artifactType(PreviewDecision decision) {
        return switch (decision.previewMode()) {
            case "BROWSER_NATIVE" -> "BROWSER_NATIVE_PREVIEW";
            case "OFFICE_CONVERSION" -> "OFFICE_PREVIEW_PLACEHOLDER";
            case "CAD_CONVERSION" -> "CAD_PREVIEW_PLACEHOLDER";
            case "BIM_LIGHTWEIGHT" -> "BIM_LIGHTWEIGHT_PLACEHOLDER";
            case "DOWNLOAD_ONLY" -> "DOWNLOAD_ONLY_PLACEHOLDER";
            default -> "UNSUPPORTED_PREVIEW_PLACEHOLDER";
        };
    }

    private String initialPreviewStatus(PreviewDecision decision) {
        if ("AVAILABLE".equals(decision.previewStatus())) {
            return "NOT_STARTED";
        }
        return decision.previewStatus();
    }

    private String initialStorageState(PreviewDecision decision) {
        if ("UNSUPPORTED".equals(decision.previewStatus())) {
            return "NOT_REQUIRED";
        }
        return "PENDING";
    }

    private String previewArtifactMessage(
        String artifactType,
        String previewStatus,
        String storageState,
        String generationStatus,
        PreviewDecision decision
    ) {
        if ("BROWSER_NATIVE_PREVIEW".equals(artifactType) && "AVAILABLE".equals(previewStatus)
            && "OBJECT_STORED".equals(storageState)) {
            return "浏览器原生预览产物已对象化；实际打开仍通过平台受控预览票据。";
        }
        if ("BROWSER_NATIVE_PREVIEW".equals(artifactType)) {
            return "源文件尚未完成对象存储镜像，预览产物保持待准备；平台不会读取文件正文。";
        }
        if (Boolean.TRUE.equals(decision.conversionRequired())) {
            return decision.actionHint() + " 当前仅登记转换占位，不读取文件正文，不生成转换产物。";
        }
        if ("UNSUPPORTED".equals(previewStatus) || "SKIPPED".equals(generationStatus)) {
            return "当前格式不支持在线预览，未生成对象化预览产物。";
        }
        return decision.message();
    }

    private static Long nullableLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        return Long.valueOf(value.toString());
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    @Transactional
    public FileAssetResponse updateFileMetadata(Long userId, Long fileId, FileAssetMetadataUpdateRequest request) {
        FileAssetResponse existing = getFileById(userId, fileId);
        String fileKind = normalizeOptionalEnum(
            request == null ? null : request.fileKind(),
            FILE_KINDS,
            "ASSET_FILE_KIND_INVALID",
            "文件类型不合法"
        );
        String confidenceLevel = normalizeOptionalEnum(
            request == null ? null : request.confidenceLevel(),
            CONFIDENCE_LEVELS,
            "ASSET_FILE_CONFIDENCE_INVALID",
            "置信度只能是 HIGH、MEDIUM 或 LOW"
        );
        String reviewStatus = normalizeOptionalEnum(
            request == null ? null : request.reviewStatus(),
            FILE_REVIEW_STATUSES,
            "ASSET_FILE_REVIEW_STATUS_INVALID",
            "审核状态不合法"
        );
        String discipline = blankToNull(request == null ? null : request.discipline());
        if (discipline != null) {
            discipline = discipline.toUpperCase();
        }
        String versionNo = blankToNull(request == null ? null : request.versionNo());

        bimAssetRepository.updateFileMetadata(fileId, fileKind, discipline, versionNo,
            confidenceLevel, reviewStatus, userId);
        FileAssetResponse updated = getFileById(userId, fileId);
        auditLogApplicationService.record(updated.projectId(), MODULE_CODE, "asset.file.metadata.update",
            "FILE_RESOURCE", String.valueOf(fileId), userId,
            Map.of(
                "fileKind", valueOrDash(fileKind),
                "discipline", valueOrDash(discipline),
                "versionNo", valueOrDash(versionNo),
                "confidenceLevel", valueOrDash(confidenceLevel),
                "reviewStatus", valueOrDash(reviewStatus)
            ));
        eventApplicationService.record("FILE", updated.projectId(), "FILE_RESOURCE", String.valueOf(fileId),
            "file.metadata.update", userId, "API", "人工更新文件元数据: " + updated.fileName(), null);
        return updated;
    }

    // ===== permission helpers =====

    private java.util.Set<Long> accessibleProjectIds(Long userId) {
        var ids = projectCandidates(userId, null, null).stream().map(AssetProjectResponse::projectId).toList();
        return projectAuthorization.usesSimpleProjectMembership()
            ? projectAuthorization.listAllowedProjectIds(userId, ids, "CORE_PROJECT_SWITCH", "PROJECT")
            : new java.util.HashSet<>(ids);
    }

    private boolean simpleAdministrator(Long userId) {
        return projectAuthorization != null && projectAuthorization.usesSimpleProjectMembership()
            && systemRoles != null && systemRoles.isSuperAdmin(userId);
    }

    private List<AssetProjectResponse> projectCandidates(Long userId, String keyword, String assetSource) {
        if (simpleAdministrator(userId)) {
            return bimAssetRepository.listProjects(userId, keyword, assetSource, true);
        }
        return assetSource == null ? bimAssetRepository.listProjects(userId, keyword)
            : bimAssetRepository.listProjects(userId, keyword, assetSource);
    }

    private void requireSimpleFileRead(Long userId, Long projectId) {
        if (projectAuthorization != null && projectAuthorization.usesSimpleProjectMembership()) {
            // No project means a global catalog; only the system administrator has global abilities.
            projectAuthorization.requireAllowed(userId, projectId, "DATA_STEWARD_FILE_READ", "PROJECT");
        }
    }

    private void requireProjectAccess(Long userId, Long projectId) {
        if (projectId == null) return;
        if (!canAccessProject(userId, projectId)) {
            throw new BusinessException("ASSET_PROJECT_ACCESS_DENIED", "无权访问该项目", HttpStatus.FORBIDDEN);
        }
    }

    private boolean canAccessProject(Long userId, Long projectId) {
        if (projectId == null) return false;
        if (projectAuthorization.usesSimpleProjectMembership()) {
            return projectAuthorization.isAllowed(userId, projectId, "CORE_PROJECT_SWITCH", "PROJECT");
        }
        return accessibleProjectIds(userId).contains(projectId);
    }

    private String normalizeOptionalEnum(String value, List<String> allowed, String code, String message) {
        String normalized = blankToNull(value);
        if (normalized == null) return null;
        normalized = normalized.toUpperCase();
        if (!allowed.contains(normalized)) {
            throw new BusinessException(code, message, HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private String valueOrDash(String value) {
        return value == null ? "-" : value;
    }

    private List<FileAssetResponse> maskStoragePathsForDisplay(List<FileAssetResponse> files) {
        if (files == null || files.isEmpty()) {
            return List.of();
        }
        Map<Long, List<PathMappingResponse>> mappingsByProject = new HashMap<>();
        for (PathMappingResponse mapping : pathMappingRepository.list(null, null)) {
            mappingsByProject.computeIfAbsent(mapping.projectId(), ignored -> new java.util.ArrayList<>())
                .add(mapping);
        }
        return files.stream()
            .map(file -> maskStoragePathForDisplay(
                file,
                mappingsByProject.getOrDefault(file.projectId(), List.of())
            ))
            .toList();
    }

    private FileAssetResponse maskStoragePathForDisplay(
        FileAssetResponse file,
        List<PathMappingResponse> mappings
    ) {
        if (file == null) {
            return file;
        }
        return new FileAssetResponse(
            file.fileId(),
            file.assetUuid(),
            file.projectId(),
            file.projectCode(),
            file.projectName(),
            file.fileName(),
            file.fileExt(),
            file.fileKind(),
            file.discipline(),
            file.versionNo(),
            file.sizeBytes(),
            file.checksum(),
            file.storageProvider(),
            null,
            safeDisplayLogicalPath(file, mappings),
            file.sourceType(),
            file.processStatus(),
            file.reviewStatus(),
            file.confidenceLevel(),
            file.createdAt(),
            file.updatedAt(),
            file.permissionTags(),
            file.projectScope(),
            file.confidentialityLevel(),
            file.lastSeenAt(),
            file.lifecycleStatus(),
            file.indexEligibility(),
            file.contentSafety()
        );
    }

    private String safeDisplayLogicalPath(
        FileAssetResponse file,
        List<PathMappingResponse> mappings
    ) {
        String logicalPath = normalizeDisplayPath(file.logicalPath());
        if (logicalPath == null) {
            return file.fileName();
        }
        for (PathMappingResponse mapping : mappings == null ? List.<PathMappingResponse>of() : mappings) {
            String mappingRoot = normalizeDisplayPath(mapping.nasPath());
            if (mappingRoot == null) {
                continue;
            }
            if (logicalPath.equals(mappingRoot)) {
                return file.fileName();
            }
            if (logicalPath.startsWith(mappingRoot + "/")) {
                String relative = logicalPath.substring(mappingRoot.length() + 1);
                return relative.isBlank() ? file.fileName() : relative;
            }
        }
        String storagePath = normalizeDisplayPath(file.storagePath());
        if (storagePath != null && storagePath.equals(logicalPath)) {
            return file.fileName();
        }
        if (looksLikePhysicalDisplayPath(logicalPath)) {
            return file.fileName();
        }
        return trimLeadingDisplaySlash(logicalPath);
    }

    private String normalizeDisplayPath(String value) {
        String normalized = blankToNull(value);
        if (normalized == null) {
            return null;
        }
        normalized = normalized.replace('\\', '/');
        if (normalized.regionMatches(true, 0, "nas://", 0, "nas://".length())) {
            normalized = normalized.substring("nas://".length());
        }
        while (normalized.contains("//")) {
            normalized = normalized.replace("//", "/");
        }
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private boolean looksLikePhysicalDisplayPath(String value) {
        String normalized = value.toLowerCase();
        return normalized.startsWith("/volumes/")
            || normalized.startsWith("/users/")
            || normalized.startsWith("/tmp/")
            || normalized.startsWith("/private/")
            || normalized.startsWith("/var/")
            || normalized.startsWith("/mnt/")
            || normalized.startsWith("/data/")
            || normalized.startsWith("smb:/")
            || normalized.matches("^[a-z]:/.*");
    }

    private String trimLeadingDisplaySlash(String value) {
        String normalized = value;
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return normalized.isBlank() ? null : normalized;
    }

    private boolean hasFilePermission(Long userId, Long projectId, String permissionCode) {
        if (userId == null || projectId == null || permissionCode == null) {
            return false;
        }
        if (projectAuthorization != null && projectAuthorization.usesSimpleProjectMembership()) {
            return projectAuthorization.isAllowed(userId, projectId, permissionCode, "PROJECT");
        }
        return permissionRepository.findByUserAndProject(userId, projectId).stream()
            .anyMatch(permission -> permissionCode.equals(permission.code()));
    }

    private String accessPolicyMessage(boolean previewAllowed, boolean downloadAllowed, PreviewDecision decision) {
        if (!previewAllowed && !downloadAllowed) {
            return "当前账号只能查看文件元数据，不能预览或下载。";
        }
        if (previewAllowed && !downloadAllowed) {
            if (Boolean.TRUE.equals(decision.previewAvailable())) {
                return "当前账号可预览文件，但没有下载权限。";
            }
            return Boolean.TRUE.equals(decision.conversionRequired())
                ? "当前账号有预览权限；在线预览需要后续转换服务。"
                : "当前账号有预览权限；当前格式暂不支持在线预览。";
        }
        if (!previewAllowed) {
            return "当前账号可下载文件，但没有在线预览权限。";
        }
        return "当前账号具备预览和下载权限。";
    }

    private String normalizeAccessAction(String action) {
        String normalized = blankToNull(action);
        if (normalized == null) {
            throw new BusinessException("ASSET_FILE_ACCESS_ACTION_REQUIRED", "访问动作不能为空", HttpStatus.BAD_REQUEST);
        }
        normalized = normalized.toUpperCase();
        if (!List.of("PREVIEW", "DOWNLOAD").contains(normalized)) {
            throw new BusinessException("ASSET_FILE_ACCESS_ACTION_INVALID", "访问动作只能是 PREVIEW 或 DOWNLOAD", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private boolean isAcceleratedDownloadCandidate(FileAssetResponse file) {
        Long sizeBytes = safeSizeBytes(file);
        return sizeBytes != null && sizeBytes >= ACCELERATED_DOWNLOAD_THRESHOLD_BYTES;
    }

    private Long safeSizeBytes(FileAssetResponse file) {
        return file == null || file.sizeBytes() == null ? 0L : file.sizeBytes();
    }

    private String recommendedDownloadMethod(boolean acceleratedCandidate) {
        return acceleratedCandidate ? DOWNLOAD_METHOD_ACCELERATED : DOWNLOAD_METHOD_STANDARD;
    }

    private String ticketAccessUrl(String ticket, String downloadMode) {
        String path = "/api/data-steward/assets/file-access/" + ticket;
        String baseUrl = effectiveRemoteDownloadBaseUrl();
        if ("ACCELERATED".equalsIgnoreCase(downloadMode) && hasText(baseUrl)) {
            return trimTrailingSlash(baseUrl) + path;
        }
        return path;
    }

    private String ticketActionCode(String action, String downloadMode) {
        if ("PREVIEW".equals(action)) {
            return "asset.file.preview.ticket.create";
        }
        if ("ACCELERATED".equalsIgnoreCase(downloadMode)) {
            return "asset.file.accelerated_download.ticket.create";
        }
        return "asset.file.download.ticket.create";
    }

    private String ticketMessage(String action, String downloadMode) {
        if ("PREVIEW".equals(action)) {
            return "预览票据已创建，5分钟内有效。";
        }
        if ("ACCELERATED".equalsIgnoreCase(downloadMode)) {
            return "加速下载票据已创建，5分钟内有效；下载仍通过平台受控代理，不暴露 NAS 或对象存储地址。";
        }
        return "下载票据已创建，5分钟内有效。";
    }

    private String accessOpenActionCode(String action, String downloadMode) {
        if ("PREVIEW".equalsIgnoreCase(action)) {
            return "asset.file.preview.open";
        }
        if ("ACCELERATED".equalsIgnoreCase(downloadMode)) {
            return "asset.file.accelerated_download.open";
        }
        return "asset.file.download.open";
    }

    private String currentTraceId() {
        String traceId = TraceIdHolder.getTraceId();
        return traceId == null || traceId.isBlank() ? UUID.randomUUID().toString().replace("-", "") : traceId;
    }

    private CloudCacheLink resolveCloudCacheLink(FileAssetResponse file) {
        if (!isRemoteDownloadConfigured() || file == null || file.fileId() == null) {
            return CloudCacheLink.miss();
        }
        String path = cloudCachePath(file);
        String url = signedCloudCacheUrl(path);
        if (!cloudCacheExists(url)) {
            return CloudCacheLink.miss();
        }
        return new CloudCacheLink(true, url);
    }

    private boolean isRemoteDownloadConfigured() {
        return hasText(effectiveRemoteDownloadBaseUrl()) && hasText(effectiveRemoteDownloadCacheSecret());
    }

    private String cloudCachePath(FileAssetResponse file) {
        String prefix = effectiveRemoteDownloadCachePublicPrefix();
        prefix = "/" + trimSlashes(prefix);
        return prefix + "/" + file.fileId() + "/" + cloudCacheFileName(file);
    }

    private String cloudCacheFileName(FileAssetResponse file) {
        String ext = normalizePreviewExt(file.fileExt(), file.fileName());
        if (hasText(ext) && ext.startsWith(".")) {
            ext = ext.substring(1);
        }
        String suffix = hasText(ext) ? "." + ext.toLowerCase() : ".bin";
        return "file-" + file.fileId() + suffix;
    }

    private String signedCloudCacheUrl(String path) {
        long expires = Instant.now().plus(Math.max(60L, effectiveRemoteDownloadCacheUrlTtlSeconds()), ChronoUnit.SECONDS).getEpochSecond();
        String signature = secureLinkSignature(path, expires);
        return trimTrailingSlash(effectiveRemoteDownloadBaseUrl()) + path + "?e=" + expires + "&st=" + signature;
    }

    private String secureLinkSignature(String path, long expires) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] raw = digest.digest((expires + path + " " + effectiveRemoteDownloadCacheSecret()).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        } catch (NoSuchAlgorithmException exception) {
            throw new BusinessException("REMOTE_DOWNLOAD_SIGNATURE_UNAVAILABLE", "高速下载签名不可用", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private boolean cloudCacheExists(String signedUrl) {
        if (cloudCacheRequestAvailable(signedUrl, "HEAD")) {
            return true;
        }
        return cloudCacheRequestAvailable(signedUrl, "GET");
    }

    private boolean cloudCacheRequestAvailable(String signedUrl, String method) {
        try {
            HttpURLConnection connection = (HttpURLConnection) URI.create(signedUrl).toURL().openConnection();
            connection.setRequestMethod(method);
            if ("GET".equals(method)) {
                connection.setRequestProperty("Range", "bytes=0-0");
            }
            int timeout = Math.max(200, effectiveRemoteDownloadCacheHeadTimeoutMs());
            connection.setConnectTimeout(timeout);
            connection.setReadTimeout(timeout);
            connection.setInstanceFollowRedirects(false);
            int status = connection.getResponseCode();
            return status >= 200 && status < 300;
        } catch (IOException | IllegalArgumentException ignored) {
            return false;
        }
    }

    private String trimTrailingSlash(String value) {
        String normalized = value == null ? "" : value.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private boolean effectiveRemoteDownloadEnabled() {
        return remoteDownloadEnabled || Boolean.parseBoolean(environment.getProperty("delivery.remote-download.enabled", "false"));
    }

    private String effectiveRemoteDownloadBaseUrl() {
        return firstNonBlank(remoteDownloadBaseUrl, environment.getProperty("delivery.remote-download.base-url", ""));
    }

    private String effectiveRemoteDownloadCacheSecret() {
        return firstNonBlank(remoteDownloadCacheSecret, environment.getProperty("delivery.remote-download.cache-secret", ""));
    }

    private String effectiveRemoteDownloadCachePublicPrefix() {
        return firstNonBlank(remoteDownloadCachePublicPrefix, environment.getProperty("delivery.remote-download.cache-public-prefix", "/cache/files"));
    }

    private long effectiveRemoteDownloadCacheUrlTtlSeconds() {
        String configured = environment.getProperty("delivery.remote-download.cache-url-ttl-seconds");
        if (configured != null && !configured.isBlank()) {
            try {
                return Long.parseLong(configured.trim());
            } catch (NumberFormatException ignored) {
                return remoteDownloadCacheUrlTtlSeconds;
            }
        }
        return remoteDownloadCacheUrlTtlSeconds;
    }

    private int effectiveRemoteDownloadCacheHeadTimeoutMs() {
        String configured = environment.getProperty("delivery.remote-download.cache-head-timeout-ms");
        if (configured != null && !configured.isBlank()) {
            try {
                return Integer.parseInt(configured.trim());
            } catch (NumberFormatException ignored) {
                return remoteDownloadCacheHeadTimeoutMs;
            }
        }
        return remoteDownloadCacheHeadTimeoutMs;
    }

    private String firstNonBlank(String first, String second) {
        return hasText(first) ? first : second;
    }

    private String trimSlashes(String value) {
        String normalized = value == null ? "" : value.trim();
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private record CloudCacheLink(boolean hit, String url) {
        static CloudCacheLink miss() {
            return new CloudCacheLink(false, null);
        }
    }

    private boolean isBrowserNativePreview(FileAssetResponse file) {
        if ("ARCHIVE_ONLY".equalsIgnoreCase(file.processStatus())) return false;
        if (!FilePreviewPolicy.isBrowserNative(normalizePreviewExt(file.fileExt(), file.fileName()))) {
            return false;
        }
        ActiveObjectVersion activeObject = findActiveObjectVersion(file.fileId());
        if (activeObject == null || activeObject.contentType() == null) {
            return false;
        }
        String trustedMime = activeObject.contentType().trim().toLowerCase(java.util.Locale.ROOT);
        return "application/pdf".equals(trustedMime) || trustedMime.startsWith("image/");
    }

    private void validateFileLifecycle(FileAssetResponse file) {
        String lifecycleStatus = file.lifecycleStatus() == null ? "" : file.lifecycleStatus().toUpperCase();
        String processStatus = file.processStatus() == null ? "" : file.processStatus().toUpperCase();
        if (List.of("DELETED", "QUARANTINED", "DELETED_CANDIDATE").contains(lifecycleStatus)
            || List.of("DELETE_REQUESTED", "DELETED", "PENDING_DELETE", "QUARANTINED", "CONTENT_VERIFICATION_PENDING").contains(processStatus)) {
            throw new BusinessException("ASSET_FILE_ACCESS_BLOCKED", "文件已停用或处于隔离状态，不能访问。", HttpStatus.PRECONDITION_FAILED);
        }
    }

    private Path resolveReadablePath(FileAssetResponse file) {
        String storagePath = blankToNull(file.storagePath());
        if (storagePath == null) {
            throw new BusinessException("ASSET_FILE_PATH_INVALID", "文件缺少存储路径", HttpStatus.PRECONDITION_FAILED);
        }
        String rawPath;
        if (storagePath.startsWith("nas://")) {
            rawPath = storagePath.substring("nas://".length());
            if (!rawPath.startsWith("/")) {
                rawPath = "/" + rawPath;
            }
        } else if (storagePath.startsWith("minio://") || storagePath.startsWith("s3://") || storagePath.startsWith("oss://")) {
            throw new BusinessException("STORAGE_PROVIDER_UNSUPPORTED", "当前存储提供方尚未接入受控读取", HttpStatus.PRECONDITION_FAILED);
        } else if (storagePath.startsWith("/")) {
            rawPath = storagePath;
        } else {
            throw new BusinessException("ASSET_FILE_PATH_INVALID", "存储路径格式不受支持", HttpStatus.PRECONDITION_FAILED);
        }
        Path path = Paths.get(rawPath).normalize().toAbsolutePath();
        if (!Files.exists(path) || !Files.isRegularFile(path) || !Files.isReadable(path)) {
            throw new BusinessException("ASSET_FILE_NOT_READABLE", "文件不存在或不可读取", HttpStatus.PRECONDITION_FAILED);
        }
        return path;
    }

    private String detectContentType(Path path, FileAssetResponse file) {
        try {
            String probed = Files.probeContentType(path);
            if (probed != null && !probed.isBlank()) {
                return probed;
            }
        } catch (IOException ignored) {
            // Fall back by extension below.
        }
        return switch (normalizePreviewExt(file.fileExt(), file.fileName())) {
            case ".pdf" -> "application/pdf";
            case ".png" -> "image/png";
            case ".jpg", ".jpeg" -> "image/jpeg";
            case ".webp" -> "image/webp";
            case ".gif" -> "image/gif";
            case ".bmp" -> "image/bmp";
            case ".svg" -> "image/svg+xml";
            default -> "application/octet-stream";
        };
    }

    private Long readableSize(Path path) {
        try {
            return Files.size(path);
        } catch (IOException exception) {
            throw new BusinessException("ASSET_FILE_NOT_READABLE", "文件大小读取失败", HttpStatus.PRECONDITION_FAILED);
        }
    }

    private void recordFileAccessAudit(FileAssetResponse file, String actionCode, Long userId, String reason) {
        auditLogApplicationService.record(file.projectId(), MODULE_CODE, actionCode,
            "FILE_RESOURCE", String.valueOf(file.fileId()), userId,
            Map.of(
                "fileName", valueOrDash(file.fileName()),
                "reason", valueOrDash(reason)
            ));
    }

    private void recordFileAccessAudit(
        FileAssetResponse file,
        String actionCode,
        Long userId,
        String reason,
        StorageService.ReadDecision decision
    ) {
        auditLogApplicationService.record(file.projectId(), MODULE_CODE, actionCode,
            "FILE_RESOURCE", String.valueOf(file.fileId()), userId,
            Map.of(
                "fileName", valueOrDash(file.fileName()),
                "reason", valueOrDash(reason),
                "storageStatus", valueOrDash(decision == null ? null : decision.storageStatus()),
                "readSource", valueOrDash(decision == null ? null : decision.readSource()),
                "fallbackUsed", Boolean.TRUE.equals(decision != null && Boolean.TRUE.equals(decision.fallbackUsed())),
                "fallbackReason", valueOrDash(decision == null ? null : decision.fallbackReason())
            ));
    }

    private void recordFileAccessAudit(
        FileAssetResponse file,
        String actionCode,
        Long userId,
        String reason,
        StorageService.StoredResource resource
    ) {
        auditLogApplicationService.record(file.projectId(), MODULE_CODE, actionCode,
            "FILE_RESOURCE", String.valueOf(file.fileId()), userId,
            Map.of(
                "fileName", valueOrDash(file.fileName()),
                "reason", valueOrDash(reason),
                "storageStatus", valueOrDash(resource == null ? null : resource.storageStatus()),
                "readSource", valueOrDash(resource == null ? null : resource.readSource()),
                "fallbackUsed", Boolean.TRUE.equals(resource != null && Boolean.TRUE.equals(resource.fallbackUsed())),
                "fallbackReason", valueOrDash(resource == null ? null : resource.fallbackReason())
            ));
    }

    private boolean canAccessScan(Long userId, java.util.Set<Long> allowedIds, ScanTaskResponse task) {
        if (task.projectId() != null) {
            return allowedIds.contains(task.projectId());
        }
        return task.createdBy() != null && task.createdBy().equals(userId);
    }

    private boolean canAccessCandidate(Long userId, ScanCandidateResponse candidate) {
        try {
            requireCandidateAccess(userId, candidate);
            return true;
        } catch (BusinessException e) {
            return false;
        }
    }

    private void requireCandidateAccess(Long userId, ScanCandidateResponse candidate) {
        if (candidate.matchedProjectId() != null) {
            requireProjectAccess(userId, candidate.matchedProjectId());
            return;
        }
        ScanTaskResponse task = scanTaskRepository.requireById(candidate.scanTaskId());
        if (task.createdBy() == null || !task.createdBy().equals(userId)) {
            throw new BusinessException("ASSET_CANDIDATE_ACCESS_DENIED", "无权访问该待审核候选", HttpStatus.FORBIDDEN);
        }
    }

    private void processScanDirectory(ScanTaskResponse task, File dir, List<PathMappingResponse> mappings,
                                       Long userId, java.util.Set<Long> allowedIds, ScanCounters counters,
                                       StringBuilder failureMsgs, List<String> skipDirectoryKeywords,
                                       boolean recursive) {
        if (counters.canceled || scanTaskRepository.isCancelRequested(task.id())) {
            counters.canceled = true;
            return;
        }
        File[] entries = dir.listFiles();
        if (entries == null) {
            counters.failedCount++;
            failureMsgs.append("目录不可读取: ").append(dir.getName()).append("; ");
            return;
        }
        for (File entry : entries) {
            if (counters.canceled || scanTaskRepository.isCancelRequested(task.id())) {
                counters.canceled = true;
                return;
            }
            if (entry.isDirectory()) {
                if (!recursive) {
                    continue;
                }
                if (Boolean.TRUE.equals(task.skipLowValueDirectories())
                    && shouldSkipDirectory(entry.getName(), skipDirectoryKeywords)) {
                    counters.skippedDirectories++;
                    counters.lastScannedPath = entry.getAbsolutePath();
                    updateScanProgress(task.id(), counters, "跳过低价值目录: " + entry.getName());
                    continue;
                }
                processScanDirectory(task, entry, mappings, userId, allowedIds, counters,
                    failureMsgs, skipDirectoryKeywords, true);
            } else if (entry.isFile()) {
                processScanFile(task, entry, mappings, userId, allowedIds, counters, failureMsgs);
            }
        }
    }

    private void processScanFile(ScanTaskResponse task, File file, List<PathMappingResponse> mappings,
                                  Long userId, java.util.Set<Long> allowedIds, ScanCounters counters,
                                  StringBuilder failureMsgs) {
        var mapping = mappings.stream().filter(m -> m.projectId() != null && allowedIds.contains(m.projectId())
            && isPathInsideMapping(file.getAbsolutePath(), m.nasPath()))
            .max(Comparator.comparingInt(m -> m.nasPath().length())).orElse(null);
        if (mapping == null) {
            processAdmittedScanFile(task, file, mappings, userId, allowedIds, counters, failureMsgs);
            return;
        }
        try {
            dynamicNasSourceBindingService.withLegacyScan(mapping.projectId(),
                () -> processAdmittedScanFile(task, file, mappings, userId, allowedIds, counters, failureMsgs));
        } catch (BusinessException fenced) {
            if (!"NAS_INITIALIZATION_PROJECT_BUSY".equals(fenced.getCode())) throw fenced;
            counters.intakeFenced = true;
        }
    }

    private void processAdmittedScanFile(ScanTaskResponse task, File file, List<PathMappingResponse> mappings,
                                  Long userId, java.util.Set<Long> allowedIds, ScanCounters counters,
                                  StringBuilder failureMsgs) {
        counters.totalScanned++;
        counters.lastScannedPath = file.getAbsolutePath();
        String name = file.getName();
        String filePath = file.getAbsolutePath();
        long fileSize = file.length();
        long fileMtime = file.lastModified();
        DynamicNasSourceBindingService.Observation sourceObservation = null;
        Long observedFileId = null;

        PathMappingResponse directMapping = mappings.stream()
            .filter(mapping -> mapping.projectId() != null
                && allowedIds.contains(mapping.projectId())
                && isPathInsideMapping(filePath, mapping.nasPath()))
            .max(Comparator.comparingInt(mapping -> mapping.nasPath().length()))
            .orElse(null);
        boolean readable = Files.isReadable(file.toPath());
        try {
            if (directMapping != null) {
                if (!readable) {
                    observedFileId = dynamicNasSourceBindingService.recordUnreadable(
                        directMapping, file.toPath(), userId);
                    maybeUpdateScanProgress(task.id(), counters, "文件当前不可读: " + name);
                    return;
                }
                sourceObservation = dynamicNasSourceBindingService.observe(
                    directMapping, file.toPath(), fileSize, fileMtime, userId);
                observedFileId = sourceObservation.fileId();
            }

            if (isLowValueFile(name, fileSize)) {
                counters.skippedLowValue++;
                maybeUpdateScanProgress(task.id(), counters, "跳过低价值文件: " + name);
                return;
            }

            String ext = extensionOf(name);
            if (!isAllowedExtension(ext, task.extensions())) {
                maybeUpdateScanProgress(task.id(), counters, "扫描中: " + name);
                return;
            }

            if (scanCandidateRepository.existsByScanTaskAndRawPath(task.id(), filePath)) {
                counters.skippedExisting++;
                maybeUpdateScanProgress(task.id(), counters, "续扫跳过已处理文件: " + name);
                return;
            }

            try {
                String detectedKind = classifyFileKind(ext);
                String detectedVersion = detectVersionFromName(name);
                String detectedDiscipline = null;
                Long matchedProjectId = null;
                String matchedProjectCode = null;
                String confidence = "LOW";
                if (directMapping != null) {
                    matchedProjectId = directMapping.projectId();
                    matchedProjectCode = directMapping.projectCode();
                    confidence = "HIGH";
                }
                if (confidence.equals("LOW")) {
                    for (PathMappingResponse m : mappings) {
                        if (m.projectCode() != null && matchesProjectCodeInPath(filePath, m.projectCode())) {
                            matchedProjectId = m.projectId();
                            matchedProjectCode = m.projectCode();
                            confidence = "HIGH";
                            break;
                        }
                    }
                }
                if ("HIGH".equals(confidence) && matchedProjectId != null && !allowedIds.contains(matchedProjectId)) {
                    confidence = "LOW";
                }
                if ("HIGH".equals(confidence) && isTempDirectory(filePath)) {
                    confidence = "LOW";
                }
                if ("LOW".equals(confidence) && matchedProjectId != null && isHighConfidenceDirectory(filePath)) {
                    confidence = "HIGH";
                }
                boolean sourceGovernanceRequired =
                    directMapping == null
                        || (sourceObservation != null && sourceObservation.governanceRequired());
                String reviewStatus = "HIGH".equals(confidence) && !sourceGovernanceRequired
                    ? "AUTO_INGESTED" : "PENDING";
                Long candidateId = scanCandidateRepository.insert(
                    task.id(), matchedProjectId, matchedProjectCode,
                    filePath, name, ext, fileSize,
                    fileMtime, detectedKind, detectedDiscipline,
                    detectedVersion, confidence, reviewStatus, userId);
                if ("HIGH".equals(confidence) && !sourceGovernanceRequired) {
                    Long fileId;
                    boolean existingSourceBinding =
                        sourceObservation != null && sourceObservation.existingAsset();
                    if (existingSourceBinding) {
                        fileId = sourceObservation.fileId();
                    } else {
                        fileId = bimAssetRepository.insertFileAsset(
                            matchedProjectId, name, detectedKind, fileSize,
                            "nas://" + filePath, "NAS",
                            filePath,
                            sourceObservation == null ? null : sourceObservation.pathDigest(),
                            detectedDiscipline, detectedVersion,
                            "NAS_SCAN", "HIGH", userId);
                        FileAssetResponse inserted = bimAssetRepository.getFileByIdPlain(fileId)
                            .orElseThrow(() -> new BusinessException(
                                "ASSET_SCAN_FILE_CREATE_FAILED",
                                "扫描文件入库后无法读取。",
                                HttpStatus.INTERNAL_SERVER_ERROR));
                        sourceObservation = dynamicNasSourceBindingService.bindNew(
                            fileId, inserted.assetUuid(), directMapping, file.toPath(),
                            fileSize, fileMtime, sourceObservation, userId);
                    }
                    observedFileId = fileId;
                    scanCandidateRepository.updateReview(
                        candidateId, matchedProjectId, matchedProjectCode,
                        detectedKind, detectedDiscipline, detectedVersion,
                        "自动入库", "AUTO_INGESTED", userId, fileId);
                    counters.autoIngested++;
                    auditLogApplicationService.record(matchedProjectId, MODULE_CODE,
                        "asset.scan.autoIngest", "FILE_RESOURCE",
                        String.valueOf(fileId), userId,
                        Map.of(
                            "candidateId", candidateId,
                            "sourcePathDigest", valueOrDash(sourceObservation.pathDigest()),
                            "sourceBindingOutcome", valueOrDash(sourceObservation.outcome())));
                    eventApplicationService.record("FILE", matchedProjectId, "FILE_RESOURCE",
                        String.valueOf(fileId),
                        existingSourceBinding ? "file.source.observe" : "file.create",
                        userId, "SCAN",
                        existingSourceBinding ? "更新 NAS 来源绑定观测" : "自动入库: " + name,
                        null);
                } else {
                    counters.pendingReview++;
                }
            } catch (Exception e) {
                counters.failedCount++;
                failureMsgs.append(file.getName()).append(": ").append(e.getMessage()).append("; ");
            }
            maybeUpdateScanProgress(task.id(), counters, "扫描中: " + name);
        } finally {
            if (directMapping != null && observedFileId != null) {
                boolean stable = readable
                    && sourceObservation != null
                    && sourceObservation.stable()
                    && fileSize == file.length()
                    && fileMtime == file.lastModified();
                nasSourceStateRepository.recordObjectificationScanObservation(
                    task.id(), observedFileId, directMapping.projectId(),
                    fileSize, fileMtime, readable, stable);
            }
        }
    }

    private void maybeUpdateScanProgress(Long taskId, ScanCounters counters, String message) {
        long now = System.currentTimeMillis();
        if (counters.totalScanned % 100 == 0 || now - counters.lastProgressAtMs > 2000) {
            updateScanProgress(taskId, counters, message);
            counters.lastProgressAtMs = now;
        }
    }

    private void updateScanProgress(Long taskId, ScanCounters counters, String message) {
        scanTaskRepository.updateProgress(taskId, counters.totalScanned, 0,
            counters.totalScanned, counters.autoIngested, counters.pendingReview,
            counters.failedCount, counters.skippedLowValue, counters.skippedDirectories,
            counters.lastScannedPath, message);
    }

    private List<String> parseSkipDirectoryKeywords(ScanTaskResponse task) {
        java.util.ArrayList<String> keywords = new java.util.ArrayList<>(DEFAULT_SKIP_DIRECTORY_KEYWORDS);
        if (task.skipDirectoryKeywords() != null && !task.skipDirectoryKeywords().isBlank()) {
            for (String kw : task.skipDirectoryKeywords().split(",")) {
                String trimmed = kw.trim();
                if (!trimmed.isEmpty()) {
                    keywords.add(trimmed);
                }
            }
        }
        return keywords;
    }

    private boolean shouldSkipDirectory(String dirName, List<String> keywords) {
        if (dirName == null || dirName.isBlank()) return false;
        String lower = dirName.toLowerCase();
        for (String keyword : keywords) {
            if (keyword == null || keyword.isBlank()) continue;
            String kw = keyword.toLowerCase();
            if (lower.equals(kw) || lower.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private String buildScanReportJson(ScanTaskResponse task, ScanCounters counters) {
        return "{"
            + "\"scanTaskId\":" + task.id()
            + ",\"rootCode\":\"" + jsonEscape(task.rootCode()) + "\""
            + ",\"projectCode\":\"" + jsonEscape(task.projectCode()) + "\""
            + ",\"totalScanned\":" + counters.totalScanned
            + ",\"autoIngested\":" + counters.autoIngested
            + ",\"pendingReview\":" + counters.pendingReview
            + ",\"failedCount\":" + counters.failedCount
            + ",\"skippedLowValue\":" + counters.skippedLowValue
            + ",\"skippedDirectories\":" + counters.skippedDirectories
            + ",\"skippedExisting\":" + counters.skippedExisting
            + ",\"missingStateUpdates\":" + counters.missingStateUpdates
            + ",\"sourceStateGateVersion\":\"" + SOURCE_STATE_GATE_VERSION + "\""
            + ",\"sourceStateGateApplied\":" + counters.sourceStateGateApplied
            + ",\"canceled\":" + counters.canceled
            + ",\"lastScannedPath\":\"" + jsonEscape(counters.lastScannedPath) + "\""
            + "}";
    }

    private String jsonEscape(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private boolean isCompleteMappingScan(
        ScanTaskResponse task,
        List<PathMappingResponse> mappings,
        ScanCounters counters
    ) {
        if (mappings.size() != 1 || counters.canceled || counters.intakeFenced || counters.failedCount > 0
            || counters.skippedDirectories > 0 || !Boolean.TRUE.equals(task.recursive())
            || Boolean.TRUE.equals(task.skipLowValueDirectories())) {
            return false;
        }
        PathMappingResponse mapping = mappings.getFirst();
        return mapping.projectId() != null
            && mapping.projectId().equals(task.projectId())
            && sameNormalizedPath(task.rootPath(), mapping.nasPath());
    }

    private boolean isPathInsideMapping(String path, String mappingRoot) {
        if (path == null || mappingRoot == null) {
            return false;
        }
        String normalizedRoot = stripTrailingSeparators(mappingRoot);
        return path.equals(normalizedRoot) || path.startsWith(normalizedRoot + File.separator);
    }

    private boolean sameNormalizedPath(String left, String right) {
        return left != null && right != null
            && stripTrailingSeparators(left).equals(stripTrailingSeparators(right));
    }

    private String stripTrailingSeparators(String value) {
        String normalized = value == null ? "" : value;
        while (normalized.length() > 1
            && (normalized.endsWith("/") || normalized.endsWith("\\"))) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    // ===== helpers =====

    private static final class ScanCounters {
        private boolean intakeFenced;
        private int totalScanned;
        private int autoIngested;
        private int pendingReview;
        private int failedCount;
        private int skippedLowValue;
        private int skippedDirectories;
        private int skippedExisting;
        private int missingStateUpdates;
        private boolean sourceStateGateApplied;
        private boolean canceled;
        private String lastScannedPath;
        private long lastProgressAtMs;
    }

    static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot >= 0 ? "." + fileName.substring(dot + 1).toLowerCase() : "";
    }

    private String normalizePreviewExt(String ext, String fileName) {
        String next = blankToNull(ext);
        if (next == null) {
            return fileName == null ? "" : extensionOf(fileName);
        }
        next = next.toLowerCase();
        return next.startsWith(".") ? next : "." + next;
    }

    private static PreviewDecision decidePreview(String ext, String fileKind) {
        return FilePreviewPolicy.decide(ext, fileKind);
    }

    public record FileAccessResource(
        Resource resource,
        String contentType,
        String dispositionType,
        String fileName,
        Long contentLength,
        String traceId,
        String downloadMode,
        String storageStatus,
        String readSource,
        Boolean fallbackUsed,
        String fallbackReason,
        String storageHealth,
        Boolean objectReadable
    ) {
    }

    private record ActiveObjectVersion(
        Long objectVersionId,
        Long storageObjectId,
        String provider,
        String contentType,
        String checksum,
        Long sizeBytes,
        Instant lastVerifiedAt
    ) {
    }

    private record PreparedPreviewArtifact(
        String artifactType,
        String previewStatus,
        String generationStatus,
        String storageState,
        String contentType,
        Long sizeBytes,
        Instant lastVerifiedAt,
        String message,
        boolean reused
    ) {
    }

    private record ReusablePreviewArtifact(
        Long sourceObjectVersionId,
        String previewStatus,
        String storageState,
        String generationStatus,
        String checksum,
        String contentType,
        Long sizeBytes,
        Instant lastVerifiedAt
    ) {
    }

    static boolean isAllowedExtension(String ext, String extensions) {
        if (ext.isEmpty()) return false;
        if (extensions == null || extensions.isBlank()) {
            return List.of(".rvt", ".dwg", ".ifc", ".nwd", ".nwc", ".dxf", ".pdf",
                ".doc", ".docx", ".wps", ".xls", ".xlsx", ".ppt", ".pptx",
                ".glb", ".gltf", ".zip", ".rar").contains(ext);
        }
        for (String e : extensions.split(",")) {
            if (ext.equalsIgnoreCase(e.trim())) return true;
        }
        return false;
    }

    static String classifyFileKind(String ext) {
        return switch (ext) {
            case ".rvt", ".ifc", ".nwd", ".nwc" -> "MODEL";
            case ".dwg", ".dxf", ".pdf" -> "DRAWING";
            case ".doc", ".docx", ".wps" -> "DOCUMENT";
            case ".xls", ".xlsx" -> "SPREADSHEET";
            case ".ppt", ".pptx" -> "PRESENTATION";
            case ".glb", ".gltf" -> "MODEL_VIEWER";
            case ".zip", ".rar" -> "ARCHIVE";
            default -> "OTHER";
        };
    }

    static boolean isLowValueFile(String fileName, long sizeBytes) {
        if (sizeBytes == 0) return true;
        String name = fileName != null ? fileName : "";
        if (name.equals(".DS_Store") || name.equals("Thumbs.db") || name.equals("desktop.ini")) return true;
        if (name.startsWith("~$")) return true;
        return false;
    }

    static boolean isTempDirectory(String filePath) {
        if (filePath == null) return false;
        java.io.File current = new java.io.File(filePath);
        java.io.File dir = current.isDirectory() ? current : current.getParentFile();
        while (dir != null) {
            String dirPath = dir.getAbsolutePath();
            // Skip system temp root directories to avoid false positives
            // (e.g. /tmp, /private/tmp on macOS, /var/tmp on Linux)
            if (!isSystemTempRoot(dirPath)) {
                String dirName = dir.getName().toLowerCase();
                for (String kw : TEMP_KEYWORDS) {
                    if (dirName.equals(kw.toLowerCase())) return true;
                }
            }
            dir = dir.getParentFile();
        }
        return false;
    }

    private static boolean isSystemTempRoot(String path) {
        return "/tmp".equals(path) || "/private/tmp".equals(path) || "/var/tmp".equals(path);
    }

    static boolean matchesProjectCodeInPath(String filePath, String projectCode) {
        if (filePath == null || projectCode == null || projectCode.isEmpty()) return false;
        String code = projectCode;
        int codeLen = code.length();
        String[] segments = filePath.replace('\\', '/').split("/");
        for (String seg : segments) {
            if (seg.isEmpty()) continue;
            if (seg.equals(code)) return true;
            if (seg.length() > codeLen && seg.startsWith(code)) {
                char next = seg.charAt(codeLen);
                if (next == '-' || next == '_' || next == '.') return true;
            }
        }
        return false;
    }

    static boolean isHighConfidenceDirectory(String filePath) {
        if (filePath == null) return false;
        String lower = filePath.toLowerCase().replace('\\', '/');
        for (String kw : java.util.List.of("05_发布文件", "06_归档文件", "成果文件", "发布文件", "归档文件")) {
            if (lower.contains("/" + kw + "/") || lower.contains("/" + kw)
                || lower.endsWith("/" + kw)) {
                return true;
            }
        }
        return false;
    }

    static String detectVersionFromName(String fileName) {
        String base = fileName.replaceFirst("\\.[^.]+$", "");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
            "([Vv](\\d+(\\.\\d+)?))|(Rev[A-Za-z])|(R(\\d+))").matcher(base);
        if (m.find()) {
            return m.group().toUpperCase();
        }
        return "V1";
    }

    private String requireText(String value, String code, String message) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(code, message, HttpStatus.BAD_REQUEST);
        }
        return value.trim();
    }

    private String defaultString(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }

    private void collectFiles(java.io.File dir, java.util.List<java.io.File> out, boolean recursive) {
        java.io.File[] entries = dir.listFiles();
        if (entries == null) return;
        for (java.io.File f : entries) {
            if (f.isFile()) {
                out.add(f);
            } else if (f.isDirectory() && recursive) {
                collectFiles(f, out, true);
            }
        }
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private Long upsertProjectAndGrantFrozenSuperAdmins(
        String code,
        String name,
        String industryType,
        String projectStage,
        String projectManagerName,
        String ownerOrgName,
        String assetSource,
        Long operatorId
    ) {
        systemRoles.lockSuperAdminManagementWrite(operatorId, List.of());
        systemRoles.lockSuperAdminProjectMutation();
        systemRoles.lockAllExistingProjectsBeforeSuperAdminUsers();
        Long projectId = bimAssetRepository.upsertProject(
            code,
            name,
            industryType,
            projectStage,
            projectManagerName,
            ownerOrgName,
            assetSource,
            operatorId
        );
        ensureProjectSequenceAssignment(projectId, operatorId);
        var frozen = systemRoles.freezeActiveSuperAdminsAfterProjectLocked();
        if (!frozen.userIds().contains(operatorId)) {
            throw new BusinessException(
                "CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN",
                "仅超级管理员可执行该操作",
                HttpStatus.FORBIDDEN
            );
        }
        systemRoles.materializeFrozenProjectGrant(frozen, projectId, operatorId);
        return projectId;
    }

    private void ensureProjectSequenceAssignment(Long projectId, Long operatorId) {
        lockProjectSequenceAllocator();
        List<Integer> current = jdbcTemplate.query("""
            SELECT project_sequence_no
            FROM core_projects
            WHERE id = ?
              AND deleted = 0
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            FOR UPDATE
            """, (rs, rowNum) -> (Integer) rs.getObject("project_sequence_no"), projectId);
        if (current.isEmpty()) {
            throw new BusinessException(
                "CORE_PROJECT_NOT_FOUND",
                "项目不存在或已失效",
                HttpStatus.NOT_FOUND
            );
        }
        if (current.getFirst() != null) {
            return;
        }
        List<Integer> activeSequences = jdbcTemplate.queryForList("""
            SELECT active_project_sequence_no
            FROM core_projects
            WHERE active_project_sequence_no IS NOT NULL
            ORDER BY active_project_sequence_no
            """, Integer.class);
        int candidate = 1;
        for (Integer sequence : activeSequences) {
            if (sequence == null || sequence < candidate) {
                continue;
            }
            if (sequence > candidate) {
                break;
            }
            candidate += 1;
        }
        int updated = jdbcTemplate.update("""
            UPDATE core_projects
            SET project_sequence_no = ?,
                updated_by = ?
            WHERE id = ?
              AND project_sequence_no IS NULL
              AND deleted = 0
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            """, candidate, operatorId, projectId);
        if (updated != 1) {
            throw new BusinessException(
                "ASSET_PROJECT_SEQUENCE_ASSIGNMENT_CONFLICT",
                "项目展示编号分配发生并发冲突，请重试",
                HttpStatus.CONFLICT
            );
        }
        jdbcTemplate.update("""
            INSERT INTO core_project_sequence_assignments (
                project_id, assignment_version, sequence_no,
                assignment_status, created_by
            )
            SELECT ?, COALESCE(MAX(assignment_version), 0) + 1, ?, 'ACTIVE', ?
            FROM core_project_sequence_assignments
            WHERE project_id = ?
            """, projectId, candidate, operatorId, projectId);
        jdbcTemplate.update("""
            UPDATE core_project_sequence_allocator
            SET row_version = row_version + 1
            WHERE id = 1
            """);
    }

    private void releaseProjectSequenceAssignment(Long projectId, Long operatorId) {
        lockProjectSequenceAllocator();
        jdbcTemplate.update("""
            UPDATE core_project_sequence_assignments
            SET assignment_status = 'RELEASED',
                released_at = CURRENT_TIMESTAMP(6),
                released_by = ?
            WHERE project_id = ?
              AND assignment_status = 'ACTIVE'
              AND released_at IS NULL
            """, operatorId, projectId);
        jdbcTemplate.update("""
            UPDATE core_projects
            SET project_sequence_no = NULL,
                updated_by = ?
            WHERE id = ?
              AND (status <> 'ACTIVE' OR COALESCE(asset_status, 'ACTIVE') = 'ARCHIVED' OR deleted = 1)
            """, operatorId, projectId);
        jdbcTemplate.update("""
            UPDATE core_project_sequence_allocator
            SET row_version = row_version + 1
            WHERE id = 1
            """);
    }

    private void lockProjectSequenceAllocator() {
        Long lock = jdbcTemplate.queryForObject("""
            SELECT row_version
            FROM core_project_sequence_allocator
            WHERE id = 1
            FOR UPDATE
            """, Long.class);
        if (lock == null) {
            throw new BusinessException(
                "ASSET_PROJECT_SEQUENCE_ALLOCATOR_UNAVAILABLE",
                "项目展示编号分配器未就绪",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    private String[] parseCsvLine(String line) {
        // simple CSV: split by comma, trim quotes
        java.util.List<String> parts = new java.util.ArrayList<>();
        boolean inQuotes = false;
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                inQuotes = !inQuotes;
            } else if (c == ',' && !inQuotes) {
                parts.add(current.toString().trim());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        parts.add(current.toString().trim());
        return parts.toArray(new String[0]);
    }

    private String truncate(String value, int maxLen) {
        if (value == null) return null;
        return value.length() <= maxLen ? value : value.substring(0, maxLen - 3) + "...";
    }

    private ImportResultResponse buildImportResult(Long jobId, String sourceName, String status,
                                                     int totalCount, int successCount, int failureCount) {
        List<ImportRowError> errors = importRowRepository.findErrorsByJobId(jobId);
        return new ImportResultResponse(jobId, "PROJECT_IMPORT", sourceName, status,
            totalCount, successCount, failureCount, errors);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ImportResultResponse importPathMappingsFromCsv(Long userId, String sourceName, String csvText) {
        if (csvText == null || csvText.isBlank()) {
            throw new BusinessException("ASSET_IMPORT_CSV_EMPTY", "导入文本不能为空", HttpStatus.BAD_REQUEST);
        }
        String[] lines = csvText.strip().split("\\R");
        if (lines.length < 2) {
            throw new BusinessException("ASSET_IMPORT_CSV_NO_DATA", "CSV至少需要表头和一行数据", HttpStatus.BAD_REQUEST);
        }
        Long jobId = importJobRepository.insert("PATH_MAPPING_IMPORT", sourceName, "RUNNING", 0, 0, 0, null, userId);
        int totalCount = 0, successCount = 0, failureCount = 0;
        for (int i = 1; i < lines.length; i++) {
            totalCount++;
            String line = lines[i].strip();
            if (line.isEmpty()) continue;
            try {
                String[] parts = parseCsvLine(line);
                if (parts.length < 3) {
                    failureCount++;
                    importRowRepository.insert(jobId, i + 1, line, false, "PATH_MAPPING", null, "CSV_COLUMNS_INSUFFICIENT", "至少需要项目编码、项目名称和NAS路径三列");
                    continue;
                }
                String projectCode = parts[0].strip();
                String projectName = parts.length > 1 ? parts[1].strip() : "";
                String nasPath = parts.length > 2 ? parts[2].strip() : "";
                if (projectCode.isEmpty() || nasPath.isEmpty()) {
                    failureCount++;
                    importRowRepository.insert(jobId, i + 1, line, false, "PATH_MAPPING", null, "CSV_FIELD_EMPTY", "项目编码或NAS路径不能为空");
                    continue;
                }
                Long projectId = upsertProjectAndGrantFrozenSuperAdmins(projectCode, projectName,
                    null, null, null, null, null, userId);
                requireProjectAccess(userId, projectId);
                Long mappingId = pathMappingRepository.insert(projectId, "NAS", nasPath, "PREFIX", 0, null, userId);
                importRowRepository.insert(jobId, i + 1, line, true, "PATH_MAPPING", mappingId, null, null);
                successCount++;
                auditLogApplicationService.record(projectId, MODULE_CODE, "asset.pathMapping.import",
                    "PATH_MAPPING", String.valueOf(mappingId), userId, Map.of("nasPath", nasPath));
            } catch (Exception e) {
                failureCount++;
                importRowRepository.insert(jobId, i + 1, line, false, "PATH_MAPPING", null, "IMPORT_ROW_ERROR", truncate(e.getMessage(), 500));
            }
        }
        String status = failureCount > 0 ? "PARTIAL" : "SUCCESS";
        jdbcTemplate.update("UPDATE data_asset_import_jobs SET status=?, total_count=?, success_count=?, failure_count=? WHERE id=?",
            status, totalCount, successCount, failureCount, jobId);
        List<ImportRowError> errors = importRowRepository.findErrorsByJobId(jobId);
        return new ImportResultResponse(jobId, "PATH_MAPPING_IMPORT", sourceName, status,
            totalCount, successCount, failureCount, errors);
    }

    private Optional<String> leadingProjectNo(String directoryName) {
        Matcher matcher = LEADING_PROJECT_NO.matcher(directoryName);
        return matcher.matches() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    private String deriveProjectCode(String directoryName, Map<String, Long> leadingCodeCounts) {
        Optional<String> leadingCode = leadingProjectNo(directoryName);
        if (leadingCode.isPresent() && leadingCodeCounts.getOrDefault(leadingCode.get(), 0L) == 1L) {
            return leadingCode.get();
        }
        String prefix = leadingCode.orElse("NAS");
        return truncate(prefix + "-" + stableDigest(directoryName).substring(0, 8), 64);
    }

    private String canonicalPath(File file) {
        try {
            return file.getCanonicalPath();
        } catch (java.io.IOException e) {
            return file.getAbsolutePath();
        }
    }

    private String stableDigest(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : bytes) {
                out.append(String.format("%02x", b));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    // ===== NAS project discovery =====

    private static final java.util.Set<String> STANDARD_FOLDERS = java.util.Set.of(
        "00_工作进度", "01_文件收发", "02_项目资源", "03_过程文件",
        "04_共享文件", "05_发布文件", "06_归档文件", "07_浏览动画"
    );

    private static final java.util.Set<String> REFERENCE_KEYWORDS = java.util.Set.of(
        "投标", "参考", "样板", "标准", "专题", "综合", "资料"
    );

    private static final java.util.Set<String> TEMP_KEYWORDS = java.util.Set.of(
        "新建文件夹", "临时文件", "临时", "转换", "temp", "tmp"
    );

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public NasProjectDiscoveryResponse discoverNasProjects(Long userId, NasProjectDiscoveryRequest request) {
        String rootPath = requireText(request.rootPath(), "ASSET_NAS_ROOT_REQUIRED", "NAS根路径不能为空");
        File rootDir = new File(rootPath);
        if (!rootDir.exists() || !rootDir.isDirectory()) {
            throw new BusinessException("ASSET_NAS_ROOT_INVALID", "NAS根路径不存在或不是目录", HttpStatus.BAD_REQUEST);
        }
        File[] entries = rootDir.listFiles(File::isDirectory);
        if (entries == null) {
            entries = new File[0];
        }
        List<File> directories = java.util.Arrays.stream(entries)
            .sorted(Comparator.comparing(File::getName))
            .toList();
        Map<String, Long> leadingCodeCounts = directories.stream()
            .map(dir -> leadingProjectNo(dir.getName()))
            .filter(Optional::isPresent)
            .map(Optional::get)
            .collect(java.util.stream.Collectors.groupingBy(code -> code, java.util.stream.Collectors.counting()));

        boolean dryRun = Boolean.TRUE.equals(request.dryRun());
        boolean createProjects = request.createMissingProjects() == null || Boolean.TRUE.equals(request.createMissingProjects());
        boolean createMappings = request.createPathMappings() == null || Boolean.TRUE.equals(request.createPathMappings());
        String providerCode = defaultString(request.providerCode(), "NAS");
        String industryType = defaultString(request.industryType(), "BUILDING_MEP");
        String projectStage = defaultString(request.projectStage(), "UNKNOWN");
        String assetSource = defaultString(request.assetSource(), "NAS_DISCOVERY");

        Long jobId = null;
        if (!dryRun) {
            jobId = importJobRepository.insert("NAS_PROJECT_DISCOVERY", rootDir.getName(), "RUNNING", 0, 0, 0, null, userId);
        }

        List<NasProjectDiscoveryRow> rows = new java.util.ArrayList<>();
        int createdProjects = 0;
        int updatedProjects = 0;
        int createdMappings = 0;
        int existingMappings = 0;
        int pendingCodeReview = 0;
        int rowNo = 1;

        for (File dir : directories) {
            String directoryName = dir.getName();
            String nasPath = dir.getAbsolutePath();
            String dirType = classifyDirectoryType(directoryName);
            List<String> standardFolders = detectStandardFolders(dir);
            Optional<String> leadingCode = leadingProjectNo(directoryName);
            long sameCodeCount = leadingCode.map(leadingCodeCounts::get).orElse(0L);

            String projectCode;
            String suggestedProjectCode = null;
            String status;
            boolean requiresManualReview = false;
            String reviewReason = null;
            String message;

            // Determine status and project code
            if ("TEMP".equals(dirType)) {
                projectCode = deriveProjectCode(directoryName, leadingCodeCounts);
                suggestedProjectCode = null;
                status = "IGNORED";
                requiresManualReview = false;
                reviewReason = "临时目录，不自动创建项目";
                message = "临时目录，已跳过";
            } else if ("REFERENCE".equals(dirType)) {
                projectCode = deriveProjectCode(directoryName, leadingCodeCounts);
                suggestedProjectCode = null;
                status = "REFERENCE";
                requiresManualReview = true;
                reviewReason = "参考/投标/样板/资料目录，需人工确认是否创建项目";
                message = "参考/投标/样板/资料目录";
            } else if ("UNKNOWN".equals(dirType)) {
                projectCode = deriveProjectCode(directoryName, leadingCodeCounts);
                suggestedProjectCode = null;
                status = "NEEDS_CODE_REVIEW";
                requiresManualReview = true;
                reviewReason = "目录名称不包含有效项目编号";
                message = "目录未包含前置编号，已生成临时代码，建议人工确认";
                pendingCodeReview++;
            } else if (leadingCode.isPresent() && sameCodeCount > 1) {
                // Duplicate leading code — conflict
                String code = leadingCode.get();
                projectCode = code + "-" + stableDigest(directoryName).substring(0, 6);
                suggestedProjectCode = code;
                status = "CONFLICT";
                requiresManualReview = true;
                reviewReason = "编号 " + code + " 存在 " + sameCodeCount + " 个目录，需人工分配唯一项目编码";
                message = "编号冲突: " + code + " 被 " + sameCodeCount + " 个目录使用";
                pendingCodeReview++;
            } else if (leadingCode.isPresent()) {
                projectCode = leadingCode.get();
                suggestedProjectCode = null;
                status = "READY";
                requiresManualReview = false;
                reviewReason = null;
                message = "目录编号已识别";
            } else {
                projectCode = deriveProjectCode(directoryName, leadingCodeCounts);
                suggestedProjectCode = null;
                status = "NEEDS_CODE_REVIEW";
                requiresManualReview = true;
                reviewReason = "目录名称不包含有效项目编号";
                message = "目录未包含前置编号，已生成临时代码，建议人工确认";
                pendingCodeReview++;
            }

            Long projectId = null;
            Long mappingId = null;
            boolean projectCreated = false;
            boolean mappingCreated = false;

            try {
                if (!dryRun && "READY".equals(status) && createProjects) {
                    Optional<Long> existingProjectId = bimAssetRepository.findProjectIdByCode(projectCode);
                    projectId = upsertProjectAndGrantFrozenSuperAdmins(projectCode, directoryName,
                        industryType, projectStage, null, null, assetSource, userId);
                    projectCreated = existingProjectId.isEmpty();
                    if (projectCreated) {
                        createdProjects++;
                    } else {
                        updatedProjects++;
                    }
                    if (createMappings) {
                        PathMappingResponse existingMapping = pathMappingRepository.findByProjectAndNasPath(projectId, nasPath);
                        if (existingMapping == null) {
                            mappingId = pathMappingRepository.insert(projectId, providerCode, nasPath,
                                "PREFIX", 0, "NAS目录发现自动生成", userId);
                            mappingCreated = true;
                            createdMappings++;
                        } else {
                            mappingId = existingMapping.id();
                            existingMappings++;
                        }
                    }
                    auditLogApplicationService.record(projectId, MODULE_CODE, "asset.nasProject.discover",
                        "PROJECT", String.valueOf(projectId), userId,
                        Map.of("directoryName", directoryName, "nasPath", nasPath, "status", status));
                    eventApplicationService.record("PROJECT", projectId, "PROJECT", String.valueOf(projectId),
                        projectCreated ? "project.create" : "project.update", userId, "NAS_DISCOVERY",
                        "NAS目录发现" + (projectCreated ? "创建" : "更新") + "项目: " + projectCode, null);
                } else if (!dryRun) {
                    if (leadingCode.isPresent()) {
                        projectId = bimAssetRepository.findProjectIdByCode(projectCode).orElse(null);
                    }
                    // For CONFLICT, try to find by suggested code
                    if (projectId == null && suggestedProjectCode != null) {
                        projectId = bimAssetRepository.findProjectIdByCode(projectCode).orElse(null);
                    }
                } else {
                    if (leadingCode.isPresent() && "READY".equals(status)) {
                        projectId = bimAssetRepository.findProjectIdByCode(projectCode).orElse(null);
                    }
                }
                if (!dryRun && jobId != null) {
                    importRowRepository.insert(jobId, rowNo, directoryName + "," + nasPath,
                        true, "NAS_PROJECT", projectId, null, null);
                }
            } catch (Exception e) {
                status = "FAILED";
                message = truncate(e.getMessage(), 500);
                requiresManualReview = true;
                reviewReason = "处理异常: " + message;
                if (!dryRun && jobId != null) {
                    importRowRepository.insert(jobId, rowNo, directoryName + "," + nasPath,
                        false, "NAS_PROJECT", null, "NAS_DISCOVERY_ROW_ERROR", message);
                }
            }
            rows.add(new NasProjectDiscoveryRow(directoryName, nasPath, projectCode,
                suggestedProjectCode, directoryName, projectId, mappingId,
                projectCreated, mappingCreated, status, message, requiresManualReview,
                reviewReason, dirType, standardFolders));
            rowNo++;
        }

        if (!dryRun && jobId != null) {
            int failures = (int) rows.stream().filter(row -> "FAILED".equals(row.status())).count();
            String status = failures > 0 ? "PARTIAL" : "SUCCESS";
            jdbcTemplate.update("UPDATE data_asset_import_jobs SET status=?, total_count=?, success_count=?, failure_count=? WHERE id=?",
                status, rows.size(), rows.size() - failures, failures, jobId);
        }

        return new NasProjectDiscoveryResponse(rootDir.getAbsolutePath(), dryRun, rows.size(),
            createdProjects, updatedProjects, createdMappings, existingMappings,
            pendingCodeReview, rows);
    }

    public List<NonstandardDirectoryResponse> listNonstandardDirectories(
        Long userId,
        String governanceStatus,
        String riskType,
        String keyword,
        Integer limit
    ) {
        String normalizedStatus = normalizeOptional(governanceStatus, NONSTANDARD_STATUSES,
            "ASSET_NONSTANDARD_STATUS_INVALID", "治理状态不合法");
        String normalizedRisk = normalizeOptional(riskType, NONSTANDARD_RISK_TYPES,
            "ASSET_NONSTANDARD_RISK_INVALID", "风险类型不合法");
        return nonstandardDirectoryRepository.list(userId, normalizedStatus, normalizedRisk, keyword,
            limit != null ? limit : 200);
    }

    @Transactional
    public NonstandardDirectoryDiscoverResponse discoverNonstandardDirectories(
        Long userId,
        NonstandardDirectoryDiscoverRequest request
    ) {
        String rootPath = requireText(request.rootPath(), "ASSET_NAS_ROOT_REQUIRED", "NAS根路径不能为空");
        File rootDir = new File(rootPath);
        if (!rootDir.exists() || !rootDir.isDirectory()) {
            throw new BusinessException("ASSET_NAS_ROOT_INVALID", "NAS根路径不存在或不是目录", HttpStatus.BAD_REQUEST);
        }

        File[] entries = rootDir.listFiles(File::isDirectory);
        if (entries == null) {
            entries = new File[0];
        }
        List<File> directories = java.util.Arrays.stream(entries)
            .sorted(Comparator.comparing(File::getName))
            .toList();
        Map<String, Long> leadingCodeCounts = directories.stream()
            .map(dir -> leadingProjectNo(dir.getName()))
            .filter(Optional::isPresent)
            .map(Optional::get)
            .collect(java.util.stream.Collectors.groupingBy(code -> code, java.util.stream.Collectors.counting()));

        List<String> deferredCodes = request.deferredProjectCodes() == null || request.deferredProjectCodes().isEmpty()
            ? DEFAULT_DEFERRED_PROJECT_CODES
            : request.deferredProjectCodes().stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
        String providerCode = defaultString(request.providerCode(), "NAS");
        String canonicalRootPath = canonicalPath(rootDir);
        List<NonstandardDirectoryResponse> rows = new java.util.ArrayList<>();

        for (File dir : directories) {
            String directoryName = dir.getName();
            Optional<String> leadingCode = leadingProjectNo(directoryName);
            String dirType = classifyDirectoryType(directoryName);
            long sameCodeCount = leadingCode.map(leadingCodeCounts::get).orElse(0L);
            boolean userDeferred = leadingCode.isPresent() && deferredCodes.contains(leadingCode.get());
            String riskType = nonstandardRiskType(dirType, leadingCode.orElse(null), sameCodeCount, userDeferred);
            if (riskType == null) {
                continue;
            }

            String suggestedProjectCode = leadingCode.orElseGet(() -> deriveProjectCode(directoryName, leadingCodeCounts));
            String duplicateBaseCode = sameCodeCount > 1 ? leadingCode.orElse(null) : null;
            String governanceStatus = "TEMP".equals(riskType) ? "IGNORED" : "PENDING_AGENT";
            String reviewReason = nonstandardReviewReason(riskType, directoryName, duplicateBaseCode);
            List<String> standardFolders = detectStandardFolders(dir);
            Long id = nonstandardDirectoryRepository.upsert(
                providerCode,
                canonicalRootPath,
                directoryName,
                canonicalPath(dir),
                dirType,
                riskType,
                governanceStatus,
                suggestedProjectCode,
                directoryName,
                duplicateBaseCode,
                toJsonArray(standardFolders),
                reviewReason,
                blankToNull(request.ownerName()),
                userId
            );
            NonstandardDirectoryResponse saved = nonstandardDirectoryRepository.requireForUser(userId, id);
            rows.add(saved);
            auditLogApplicationService.record(null, MODULE_CODE, "asset.nonstandardDirectory.discover",
                "NONSTANDARD_DIRECTORY", String.valueOf(id), userId,
                Map.of("directoryName", directoryName, "nasPath", saved.nasPath(), "riskType", riskType));
            eventApplicationService.record("GOVERNANCE", null, "NONSTANDARD_DIRECTORY", String.valueOf(id),
                "nonstandard.discover", userId, "NAS_DISCOVERY",
                "发现非标准目录: " + directoryName, null);
        }
        return new NonstandardDirectoryDiscoverResponse(canonicalRootPath, rows.size(), rows.size(), rows);
    }

    @Transactional
    public NonstandardDirectoryResponse updateNonstandardDirectory(
        Long userId,
        Long id,
        NonstandardDirectoryUpdateRequest request
    ) {
        nonstandardDirectoryRepository.requireForUser(userId, id);
        String normalizedStatus = normalizeOptional(request.governanceStatus(), NONSTANDARD_STATUSES,
            "ASSET_NONSTANDARD_STATUS_INVALID", "治理状态不合法");
        String normalizedRisk = normalizeOptional(request.riskType(), NONSTANDARD_RISK_TYPES,
            "ASSET_NONSTANDARD_RISK_INVALID", "风险类型不合法");
        nonstandardDirectoryRepository.update(
            userId,
            id,
            normalizedStatus,
            normalizedRisk,
            request.suggestedProjectCode(),
            request.suggestedProjectName(),
            request.reviewReason(),
            request.agentSuggestion(),
            request.manualDecision(),
            request.decisionReason(),
            request.ownerName()
        );
        NonstandardDirectoryResponse updated = nonstandardDirectoryRepository.requireForUser(userId, id);
        auditLogApplicationService.record(null, MODULE_CODE, "asset.nonstandardDirectory.update",
            "NONSTANDARD_DIRECTORY", String.valueOf(id), userId,
            Map.of("governanceStatus", updated.governanceStatus(), "riskType", updated.riskType()));
        eventApplicationService.record("GOVERNANCE", null, "NONSTANDARD_DIRECTORY", String.valueOf(id),
            "nonstandard.update", userId, "API",
            "更新非标准目录治理状态: " + updated.directoryName(), null);
        return updated;
    }

    private String nonstandardRiskType(String dirType, String leadingCode, long sameCodeCount, boolean userDeferred) {
        if (sameCodeCount > 1) return "DUPLICATE_CODE";
        if (userDeferred) return "USER_DEFERRED";
        if ("REFERENCE".equals(dirType)) return "REFERENCE";
        if ("TEMP".equals(dirType)) return "TEMP";
        if ("UNKNOWN".equals(dirType)) return "UNKNOWN_CODE";
        return null;
    }

    private String nonstandardReviewReason(String riskType, String directoryName, String duplicateBaseCode) {
        return switch (riskType) {
            case "USER_DEFERRED" -> "用户裁决暂缓入库，等待 agent 辅助治理和人工确认";
            case "DUPLICATE_CODE" -> "编号 " + duplicateBaseCode + " 存在重复目录，需人工确认唯一项目编码";
            case "REFERENCE" -> "参考/投标/样板/资料目录，需确认是否属于正式交付项目";
            case "UNKNOWN_CODE" -> "目录名称不包含有效项目编号，需人工确认项目归属";
            case "TEMP" -> "临时目录或中间资料，不进入正式资产库";
            default -> "非标准目录需治理: " + directoryName;
        };
    }

    private String normalizeOptional(String value, List<String> allowed, String errorCode, String errorMessage) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toUpperCase();
        if (!allowed.contains(normalized)) {
            throw new BusinessException(errorCode, errorMessage, HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private String toJsonArray(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "[]";
        }
        return values.stream()
            .map(value -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
            .collect(java.util.stream.Collectors.joining(",", "[", "]"));
    }

    private String classifyDirectoryType(String directoryName) {
        String lower = directoryName.toLowerCase().trim();

        // Temp directories
        for (String kw : TEMP_KEYWORDS) {
            if (lower.contains(kw)) return "TEMP";
        }

        // Reference/bidding/template directories
        for (String kw : REFERENCE_KEYWORDS) {
            if (lower.contains(kw)) return "REFERENCE";
        }

        // Check for leading project number
        if (leadingProjectNo(directoryName).isPresent()) {
            // It has a number prefix — check if the rest looks like a project name
            String afterNum = directoryName.replaceFirst("^\\d{2,4}[-_、\\s]*", "");
            if (afterNum.length() >= 1 && !afterNum.matches("^[\\d\\s\\-_、]+$")) {
                return "PROJECT";
            }
            return "UNKNOWN";
        }

        return "UNKNOWN";
    }

    private List<String> detectStandardFolders(File projectDir) {
        File[] children = projectDir.listFiles(File::isDirectory);
        if (children == null) return List.of();
        return java.util.Arrays.stream(children)
            .map(File::getName)
            .filter(STANDARD_FOLDERS::contains)
            .sorted()
            .toList();
    }
}
