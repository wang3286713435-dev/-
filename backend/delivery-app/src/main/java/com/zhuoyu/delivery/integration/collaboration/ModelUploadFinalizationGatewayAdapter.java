package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.modelupload.application.ModelUploadFinalizationGateway;
import com.zhuoyu.delivery.collaboration.modelupload.application.ModelUploadTargetGateway;
import com.zhuoyu.delivery.collaboration.modelupload.domain.ModelUploadSession;
import com.zhuoyu.delivery.collaboration.modelupload.repository.JdbcModelUploadSessionRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.stagedupload.StagedUploadApplicationService;
import com.zhuoyu.delivery.datasteward.stagedupload.StagedUploadRepository;
import com.zhuoyu.delivery.masterdata.section.domain.SectionNode;
import com.zhuoyu.delivery.masterdata.section.repository.SectionNodeRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class ModelUploadFinalizationGatewayAdapter implements ModelUploadFinalizationGateway {

    private final JdbcModelUploadSessionRepository uploadSessions;
    private final WorkspaceAccessService workspaceAccess;
    private final StagedUploadApplicationService stagedUploads;
    private final StagedUploadRepository stagedUploadRepository;
    private final ControlledNasRepository files;
    private final SectionNodeRepository sectionNodes;
    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final ProjectAuditService audit;
    private final Clock clock;

    public ModelUploadFinalizationGatewayAdapter(
        JdbcModelUploadSessionRepository uploadSessions,
        WorkspaceAccessService workspaceAccess,
        StagedUploadApplicationService stagedUploads,
        StagedUploadRepository stagedUploadRepository,
        ControlledNasRepository files,
        SectionNodeRepository sectionNodes,
        NamedParameterJdbcTemplate jdbcTemplate,
        ProjectAuditService audit,
        Clock clock
    ) {
        this.uploadSessions = uploadSessions;
        this.workspaceAccess = workspaceAccess;
        this.stagedUploads = stagedUploads;
        this.stagedUploadRepository = stagedUploadRepository;
        this.files = files;
        this.sectionNodes = sectionNodes;
        this.jdbcTemplate = jdbcTemplate;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    @Transactional
    public FinalizedUpload finalizeNewModel(ModelUploadSession submitted) {
        ModelUploadSession session = lockAndAuthorize(submitted);
        if (session.status() == ModelUploadSession.Status.FINALIZED) {
            return findFinalized(session).orElseThrow(ModelUploadFinalizationGatewayAdapter::resultMissing);
        }
        requireNewModelDeclaration(session);
        StorageWorkspace workspace = requireObjectWorkspace(session.projectId());
        requireSectionNode(session.projectId(), session.sectionNodeId());
        requireNameAvailable(session.projectId(), workspace.rootDirectoryId(), session.modelName(),
            session.declaredName());

        StagedUploadRepository.StagingObject stagingObject = requireStagingObject(session);
        String assetUuid = UUID.randomUUID().toString();
        String logicalPath = session.declaredName().trim();
        Long fileId;
        Long modelId;
        try {
            fileId = files.insertObjectUploadedFile(
                assetUuid,
                session.projectId(),
                workspace.rootDirectoryId(),
                session.declaredName().trim(),
                "MODEL",
                session.declaredContentType(),
                session.declaredSizeBytes(),
                "object-primary://asset/" + assetUuid,
                logicalPath,
                stagingObject.checksum(),
                null,
                "V1",
                session.userId()
            );
            modelId = insertModel(session, fileId);
        } catch (DuplicateKeyException collision) {
            throw new BusinessException(
                "COLLAB_MODEL_NAME_CONFLICT",
                "当前项目已有同名模型或文件，请更换名称后重试",
                HttpStatus.CONFLICT
            );
        }

        StagedUploadApplicationService.FinalizeResult revision = finalizeStaged(session, fileId);
        audit.record(session.projectId(), session.userId(), ProjectAuditService.Action.MODEL_CREATE,
            ProjectAuditService.Target.MODEL_INTEGRATION, modelId,
            new ProjectAuditService.ChangeDetails(
                Map.of(),
                Map.of("fileId", fileId, "revisionId", revision.revisionId()),
                session.remark(),
                "COLLABORATION_MODEL_UPLOAD"
            ));
        recordVersionAudit(session, modelId, revision.revisionId(), revision.status());
        return requireFinalized(session);
    }

    @Override
    @Transactional
    public FinalizedUpload finalizeVersion(
        ModelUploadSession submitted,
        ModelUploadTargetGateway.ExistingModelTarget submittedTarget
    ) {
        ModelUploadSession session = lockAndAuthorize(submitted);
        if (session.status() == ModelUploadSession.Status.FINALIZED) {
            return findFinalized(session).orElseThrow(ModelUploadFinalizationGatewayAdapter::resultMissing);
        }
        LockedModel target = requireLockedModel(session.projectId(), session.modelId());
        requireSameTarget(session, submittedTarget, target);
        requireStagingObject(session);

        StagedUploadApplicationService.FinalizeResult revision = finalizeStaged(session, target.fileId());
        recordVersionAudit(session, target.modelId(), revision.revisionId(), revision.status());
        return requireFinalized(session);
    }

    @Override
    public Optional<FinalizedUpload> findFinalized(ModelUploadSession session) {
        if (session == null || session.id() == null || session.projectId() == null) {
            return Optional.empty();
        }
        List<FinalizedUpload> rows = jdbcTemplate.query("""
            SELECT upload.project_id,
                   model.model_file_id AS file_id,
                   model.id AS model_id,
                   revision.id AS revision_id,
                   revision.revision_no,
                   revision.source_upload_session_id
            FROM collab_model_upload_sessions upload
            JOIN data_file_revisions revision
              ON revision.project_id = upload.project_id
             AND revision.source_upload_session_id = upload.id
            JOIN data_model_integrations model
              ON model.project_id = revision.project_id
             AND model.model_file_id = revision.file_id
             AND model.deleted = 0
             AND model.delete_token = 0
            JOIN data_file_revision_objects binding
             ON binding.project_id = revision.project_id
             AND binding.file_id = revision.file_id
             AND binding.revision_id = revision.id
            JOIN data_file_object_versions object_version
              ON object_version.file_id = binding.file_id
             AND object_version.id = binding.object_version_id
             AND object_version.storage_object_id = upload.staging_object_id
             AND object_version.deleted = 0
            WHERE upload.project_id = :projectId
              AND upload.id = :sessionId
              AND upload.status = 'FINALIZED'
              AND (:modelId IS NULL OR model.id = :modelId)
            ORDER BY revision.id
            LIMIT 2
            """, new MapSqlParameterSource()
            .addValue("projectId", session.projectId())
            .addValue("sessionId", session.id())
            .addValue("modelId", session.modelId()),
            ModelUploadFinalizationGatewayAdapter::mapFinalized);
        return rows.size() == 1 ? Optional.of(rows.getFirst()) : Optional.empty();
    }

    private ModelUploadSession lockAndAuthorize(ModelUploadSession submitted) {
        if (submitted == null || submitted.projectId() == null || submitted.id() == null) {
            throw notFound();
        }
        ModelUploadSession session = uploadSessions
            .findByProjectAndIdForUpdate(submitted.projectId(), submitted.id())
            .orElseThrow(ModelUploadFinalizationGatewayAdapter::notFound);
        requireSameSession(submitted, session);
        if (session.status() != ModelUploadSession.Status.UPLOADED
            && session.status() != ModelUploadSession.Status.FINALIZED) {
            throw new BusinessException(
                "COLLAB_UPLOAD_NOT_UPLOADED",
                "上传内容尚未完成暂存",
                HttpStatus.CONFLICT
            );
        }
        if (session.status() == ModelUploadSession.Status.UPLOADED
            && !session.expiresAt().isAfter(clock.instant())) {
            throw new BusinessException(
                "COLLAB_UPLOAD_EXPIRED",
                "上传会话已过期，请重新上传",
                HttpStatus.GONE
            );
        }
        workspaceAccess.requireSessionAccess(
            session.workspaceSessionId(),
            session.userId(),
            session.projectId(),
            session.memberId(),
            session.memberAuthVersion(),
            session.requiredPermission()
        );
        return session;
    }

    private StorageWorkspace requireObjectWorkspace(Long projectId) {
        List<StorageWorkspace> rows = jdbcTemplate.query("""
            SELECT workspace.root_directory_id,
                   workspace.storage_mode,
                   workspace.workspace_status,
                   directory.directory_mode,
                   directory.status AS directory_status
            FROM data_project_storage_workspaces workspace
            JOIN data_nas_directory_records directory
              ON directory.project_id = workspace.project_id
             AND directory.id = workspace.root_directory_id
             AND directory.deleted = 0
             AND directory.root_node = 1
            JOIN core_projects project
              ON project.id = workspace.project_id
             AND project.deleted = 0
            WHERE workspace.project_id = :projectId
              AND workspace.deleted = 0
              AND workspace.delete_token = 0
            FOR UPDATE
            """, new MapSqlParameterSource("projectId", projectId), (rs, rowNum) -> new StorageWorkspace(
                rs.getLong("root_directory_id"),
                rs.getString("storage_mode"),
                rs.getString("workspace_status"),
                rs.getString("directory_mode"),
                rs.getString("directory_status")
            ));
        StorageWorkspace workspace = rows.stream().findFirst().orElseThrow(
            ModelUploadFinalizationGatewayAdapter::notFound);
        boolean supportedWorkspace =
            ("OBJECT_PRIMARY".equalsIgnoreCase(workspace.storageMode())
                && "READY".equalsIgnoreCase(workspace.workspaceStatus())
                && "LOGICAL_OBJECT".equalsIgnoreCase(workspace.directoryMode()))
            || ("LEGACY_HYBRID".equalsIgnoreCase(workspace.storageMode())
                && "LEGACY_COMPATIBLE".equalsIgnoreCase(workspace.workspaceStatus())
                && "LEGACY_NAS".equalsIgnoreCase(workspace.directoryMode()));
        if (!supportedWorkspace
            || !"ACTIVE".equalsIgnoreCase(workspace.directoryStatus())) {
            throw new BusinessException(
                "COLLAB_MODEL_OBJECT_WORKSPACE_NOT_READY",
                "当前项目对象存储工作区尚未就绪",
                HttpStatus.CONFLICT
            );
        }
        return workspace;
    }

    private void requireSectionNode(Long projectId, Long sectionNodeId) {
        if (sectionNodeId == null) {
            return;
        }
        SectionNode node = sectionNodes.findByProjectAndIdForUpdate(projectId, sectionNodeId)
            .filter(candidate -> "ACTIVE".equalsIgnoreCase(candidate.status()))
            .filter(candidate -> !"ROOT".equalsIgnoreCase(candidate.code()))
            .orElseThrow(ModelUploadFinalizationGatewayAdapter::notFound);
        if (!Objects.equals(projectId, node.projectId())) {
            throw notFound();
        }
    }

    private void requireNameAvailable(
        Long projectId,
        Long rootDirectoryId,
        String modelName,
        String fileName
    ) {
        List<Long> duplicateModels = jdbcTemplate.query("""
            SELECT id
            FROM data_model_integrations
            WHERE project_id = :projectId
              AND name = :modelName
              AND deleted = 0
              AND delete_token = 0
            LIMIT 1 FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("modelName", modelName.trim()), (rs, rowNum) -> rs.getLong("id"));
        if (!duplicateModels.isEmpty()) {
            throw nameConflict();
        }
        List<Long> duplicateFiles = jdbcTemplate.query("""
            SELECT id
            FROM data_file_resources
            WHERE project_id = :projectId
              AND logical_directory_id = :directoryId
              AND original_name = :fileName
              AND deleted = 0
              AND delete_token = 0
            LIMIT 1 FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("directoryId", rootDirectoryId)
            .addValue("fileName", fileName.trim()), (rs, rowNum) -> rs.getLong("id"));
        if (!duplicateFiles.isEmpty()) {
            throw nameConflict();
        }
    }

    private StagedUploadRepository.StagingObject requireStagingObject(ModelUploadSession session) {
        if (session.stagingObjectId() == null) {
            throw new BusinessException(
                "COLLAB_UPLOAD_STAGING_OBJECT_MISSING",
                "上传内容尚未完成暂存",
                HttpStatus.CONFLICT
            );
        }
        StagedUploadRepository.StagingObject object = stagedUploadRepository
            .requireStagingObject(session.stagingObjectId());
        if (object.deleted()
            || !"OBJECT_STORED".equals(object.storageState())
            || object.sizeBytes() == null
            || object.sizeBytes() != session.declaredSizeBytes()
            || object.checksum() == null
            || (session.clientChecksum() != null
                && !sameChecksum(session.clientChecksum(), object.checksum()))) {
            throw new BusinessException(
                "COLLAB_UPLOAD_STAGING_OBJECT_MISMATCH",
                "暂存对象与上传声明不一致",
                HttpStatus.CONFLICT
            );
        }
        return object;
    }

    private Long insertModel(ModelUploadSession session, Long fileId) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_model_integrations (
                project_id, name, model_file_id, section_node_id,
                version_no, status, component_count, created_by, updated_by
            ) VALUES (
                :projectId, :name, :fileId, :sectionNodeId,
                'V1', 'DRAFT', 0, :userId, :userId
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", session.projectId())
            .addValue("name", session.modelName().trim())
            .addValue("fileId", fileId)
            .addValue("sectionNodeId", session.sectionNodeId())
            .addValue("userId", session.userId()), keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    private StagedUploadApplicationService.FinalizeResult finalizeStaged(
        ModelUploadSession session,
        Long fileId
    ) {
        return stagedUploads.finalizeUpload(
            new StagedUploadApplicationService.FinalizeCommand(
                session.id(),
                session.projectId(),
                fileId,
                session.userId(),
                session.requestDigest(),
                session.remark()
            ),
            clock.instant(),
            "PROCESSING"
        );
    }

    private LockedModel requireLockedModel(Long projectId, Long modelId) {
        if (modelId == null || modelId <= 0) {
            throw notFound();
        }
        List<LockedModel> rows = jdbcTemplate.query("""
            SELECT model.project_id,
                   model.id AS model_id,
                   model.model_file_id AS file_id,
                   model.name,
                   model.section_node_id
            FROM data_model_integrations model
            JOIN data_file_resources file
              ON file.project_id = model.project_id
             AND file.id = model.model_file_id
             AND file.deleted = 0
             AND file.delete_token = 0
            WHERE model.project_id = :projectId
              AND model.id = :modelId
              AND model.deleted = 0
              AND model.delete_token = 0
              AND model.archived_at IS NULL
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("modelId", modelId), (rs, rowNum) -> new LockedModel(
                rs.getLong("project_id"),
                rs.getLong("model_id"),
                rs.getLong("file_id"),
                rs.getString("name"),
                rs.getObject("section_node_id", Long.class)
            ));
        return rows.stream().findFirst().orElseThrow(ModelUploadFinalizationGatewayAdapter::notFound);
    }

    private void requireSameTarget(
        ModelUploadSession session,
        ModelUploadTargetGateway.ExistingModelTarget submittedTarget,
        LockedModel lockedTarget
    ) {
        if (submittedTarget == null
            || !Objects.equals(session.projectId(), submittedTarget.resourceProjectId())
            || !Objects.equals(session.projectId(), lockedTarget.projectId())
            || !Objects.equals(session.modelId(), submittedTarget.modelId())
            || !Objects.equals(session.modelId(), lockedTarget.modelId())
            || !Objects.equals(submittedTarget.fileId(), lockedTarget.fileId())
            || !Objects.equals(session.modelName(), submittedTarget.modelName())
            || !Objects.equals(session.modelName(), lockedTarget.name())
            || !Objects.equals(session.sectionNodeId(), submittedTarget.sectionNodeId())
            || !Objects.equals(session.sectionNodeId(), lockedTarget.sectionNodeId())) {
            throw new BusinessException(
                "COLLAB_UPLOAD_TARGET_CHANGED",
                "模型或工程节点已变更，请重新 prepare",
                HttpStatus.CONFLICT
            );
        }
    }

    private void requireSameSession(ModelUploadSession submitted, ModelUploadSession stored) {
        if (!Objects.equals(submitted.id(), stored.id())
            || !Objects.equals(submitted.projectId(), stored.projectId())
            || !Objects.equals(submitted.modelId(), stored.modelId())
            || !Objects.equals(submitted.memberId(), stored.memberId())
            || !Objects.equals(submitted.userId(), stored.userId())
            || submitted.memberAuthVersion() != stored.memberAuthVersion()
            || !Objects.equals(submitted.workspaceSessionId(), stored.workspaceSessionId())
            || !Objects.equals(submitted.requestDigest(), stored.requestDigest())
            || !Objects.equals(submitted.modelName(), stored.modelName())
            || !Objects.equals(submitted.sectionNodeId(), stored.sectionNodeId())
            || !Objects.equals(submitted.declaredName(), stored.declaredName())
            || !Objects.equals(submitted.declaredContentType(), stored.declaredContentType())
            || submitted.declaredSizeBytes() != stored.declaredSizeBytes()
            || !Objects.equals(submitted.clientChecksum(), stored.clientChecksum())) {
            throw new BusinessException(
                "COLLAB_UPLOAD_SESSION_CHANGED",
                "上传会话状态已变化，请刷新后重试",
                HttpStatus.CONFLICT
            );
        }
    }

    private void requireNewModelDeclaration(ModelUploadSession session) {
        if (session.modelId() != null
            || session.modelName() == null
            || session.modelName().isBlank()
            || session.modelName().trim().length() > 128) {
            throw new BusinessException(
                "COLLAB_UPLOAD_DECLARATION_INVALID",
                "模型名称为空或超过 128 个字符",
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private FinalizedUpload requireFinalized(ModelUploadSession session) {
        return findFinalized(session).orElseThrow(ModelUploadFinalizationGatewayAdapter::resultMissing);
    }

    private void recordVersionAudit(
        ModelUploadSession session,
        Long modelId,
        Long revisionId,
        String revisionStatus
    ) {
        audit.record(session.projectId(), session.userId(),
            ProjectAuditService.Action.MODEL_VERSION_FINALIZE,
            ProjectAuditService.Target.FILE_REVISION,
            revisionId,
            new ProjectAuditService.ChangeDetails(
                Map.of(),
                Map.of("modelId", modelId, "status", revisionStatus),
                session.remark(),
                "COLLABORATION_MODEL_UPLOAD"
            ));
    }

    private static FinalizedUpload mapFinalized(ResultSet rs, int rowNum) throws SQLException {
        return new FinalizedUpload(
            rs.getLong("project_id"),
            rs.getLong("file_id"),
            rs.getLong("model_id"),
            rs.getLong("revision_id"),
            rs.getInt("revision_no"),
            rs.getString("source_upload_session_id")
        );
    }

    private static boolean sameChecksum(String left, String right) {
        return normalizeChecksum(left).equals(normalizeChecksum(right));
    }

    private static String normalizeChecksum(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("sha256:") ? normalized.substring(7) : normalized;
    }

    private static BusinessException nameConflict() {
        return new BusinessException(
            "COLLAB_MODEL_NAME_CONFLICT",
            "当前项目已有同名模型或文件，请更换名称后重试",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException notFound() {
        return new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException resultMissing() {
        return new BusinessException(
            "COLLAB_UPLOAD_FINALIZED_RESULT_MISSING",
            "已完成上传缺少不可变的模型版本结果",
            HttpStatus.CONFLICT
        );
    }

    private record StorageWorkspace(
        Long rootDirectoryId,
        String storageMode,
        String workspaceStatus,
        String directoryMode,
        String directoryStatus
    ) {
    }

    private record LockedModel(
        Long projectId,
        Long modelId,
        Long fileId,
        String name,
        Long sectionNodeId
    ) {
    }
}
