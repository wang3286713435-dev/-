package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelGateway;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionApplicationService;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.masterdata.section.domain.SectionNode;
import com.zhuoyu.delivery.masterdata.section.repository.SectionNodeRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class CollaborationModelGatewayAdapter implements CollaborationModelGateway {

    private static final String MODEL_SELECT = """
        SELECT model.project_id,
               model.model_file_id AS file_id,
               model.id AS model_id,
               model.name AS model_name,
               model.section_node_id,
               model.archived_at,
               COALESCE(published_revision.id, current_revision.id) AS current_ready_revision_id,
               latest_revision.id AS latest_uploaded_revision_id
        FROM data_model_integrations model
        JOIN data_file_resources file
          ON file.project_id = model.project_id
         AND file.id = model.model_file_id
         AND file.deleted = 0
         AND file.delete_token = 0
        LEFT JOIN data_file_revisions published_revision
          ON published_revision.project_id = model.project_id
         AND published_revision.file_id = model.model_file_id
         AND published_revision.id = model.published_revision_id
         AND published_revision.status = 'READY'
        LEFT JOIN data_file_revisions current_revision
          ON current_revision.project_id = model.project_id
         AND current_revision.file_id = model.model_file_id
         AND current_revision.id = file.current_revision_id
         AND current_revision.status = 'READY'
        LEFT JOIN data_file_revisions latest_revision
          ON latest_revision.id = (
              SELECT revision.id
              FROM data_file_revisions revision
              WHERE revision.project_id = model.project_id
                AND revision.file_id = model.model_file_id
              ORDER BY revision.revision_no DESC, revision.id DESC
              LIMIT 1
          )
        WHERE model.project_id = :projectId
          AND model.deleted = 0
          AND model.delete_token = 0
        """;

    private static final String REVISION_SELECT = """
        SELECT revision.project_id,
               revision.file_id,
               model.id AS model_id,
               revision.id AS revision_id,
               revision.revision_no,
               revision.version_label,
               revision.original_name,
               revision.size_bytes,
               revision.remark,
               revision.status,
               revision.failure_code,
               revision.failure_message,
               revision.uploaded_by,
               NULLIF(TRIM(u.display_name), '') AS uploaded_by_name,
               revision.uploaded_at,
               revision.processed_at
        FROM data_model_integrations model
        JOIN data_file_resources file
          ON file.project_id = model.project_id
         AND file.id = model.model_file_id
         AND file.deleted = 0
         AND file.delete_token = 0
        JOIN data_file_revisions revision
          ON revision.project_id = model.project_id
         AND revision.file_id = model.model_file_id
        LEFT JOIN core_users u ON u.id = revision.uploaded_by
        WHERE model.project_id = :projectId
          AND model.id = :modelId
          AND model.deleted = 0
          AND model.delete_token = 0
        """;

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final FileRevisionApplicationService revisionService;
    private final FileRevisionRepository revisions;
    private final SectionNodeRepository sectionNodes;
    private final ProjectAuditService audit;

    public CollaborationModelGatewayAdapter(
        NamedParameterJdbcTemplate jdbcTemplate,
        FileRevisionApplicationService revisionService,
        FileRevisionRepository revisions,
        SectionNodeRepository sectionNodes,
        ProjectAuditService audit
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.revisionService = revisionService;
        this.revisions = revisions;
        this.sectionNodes = sectionNodes;
        this.audit = audit;
    }

    @Override
    public List<ModelRecord> findModels(Long projectId) {
        return queryModels(MODEL_SELECT + " ORDER BY model.archived_at IS NOT NULL, model.id DESC",
            modelParameters(projectId, null));
    }

    @Override
    public Optional<ModelRecord> findModel(Long projectId, Long modelId) {
        return queryModels(MODEL_SELECT + " AND model.id = :modelId LIMIT 1",
            modelParameters(projectId, modelId)).stream().findFirst();
    }

    @Override
    public List<RevisionRecord> findRevisions(Long projectId, Long modelId) {
        return queryRevisions(REVISION_SELECT +
            " ORDER BY revision.revision_no DESC, revision.id DESC",
            modelParameters(projectId, modelId));
    }

    @Override
    public Optional<RevisionRecord> findRevision(Long projectId, Long modelId, Long revisionId) {
        return queryRevisions(REVISION_SELECT + " AND revision.id = :revisionId LIMIT 1",
            modelParameters(projectId, modelId).addValue("revisionId", revisionId))
            .stream().findFirst();
    }

    @Override
    @Transactional
    public void addRevisionNote(
        Long userId,
        Long projectId,
        Long modelId,
        Long revisionId,
        String content
    ) {
        LockedModel model = requireLockedModel(projectId, modelId, false);
        revisionService.requireRevision(projectId, model.fileId(), revisionId);
        revisionService.appendNote(projectId, model.fileId(), revisionId, content, userId);
        audit.record(projectId, userId, ProjectAuditService.Action.MODEL_REVISION_NOTE,
            ProjectAuditService.Target.FILE_REVISION, revisionId);
    }

    @Override
    @Transactional
    public RevisionRecord retryProcessing(
        Long userId,
        Long projectId,
        Long modelId,
        Long revisionId
    ) {
        LockedModel model = requireLockedModel(projectId, modelId, false);
        revisions.lockRevision(projectId, model.fileId(), revisionId);
        FileRevisionRepository.RevisionRecord revision = revisionService.requireRevision(
            projectId, model.fileId(), revisionId);
        if (!"FAILED".equalsIgnoreCase(revision.status())) {
            throw new BusinessException("COLLAB_MODEL_REVISION_NOT_FAILED",
                "只有处理失败的模型版本才能重试", HttpStatus.CONFLICT);
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_file_revisions
            SET status = 'PROCESSING',
                failure_code = NULL,
                failure_message = NULL,
                processed_at = NULL
            WHERE project_id = :projectId
              AND file_id = :fileId
              AND id = :revisionId
              AND status = 'FAILED'
            """, revisionParameters(projectId, model.fileId(), revisionId));
        if (updated != 1) {
            throw changed();
        }
        audit.record(projectId, userId, ProjectAuditService.Action.MODEL_REVISION_RETRY,
            ProjectAuditService.Target.FILE_REVISION, revisionId);
        return findRevision(projectId, modelId, revisionId).orElseThrow(
            CollaborationModelGatewayAdapter::notFound);
    }

    @Override
    public ReadyViewerRecord requireReadyViewer(Long projectId, Long modelId, Long revisionId) {
        List<ReadyViewerRecord> rows = jdbcTemplate.query("""
            SELECT job.project_id,
                   job.file_id,
                   job.integration_id AS model_id,
                   job.source_revision_id AS revision_id,
                   job.id AS viewer_task_id
            FROM visualization_lightweight_jobs job
            JOIN data_model_integrations model
              ON model.project_id = job.project_id
             AND model.id = job.integration_id
             AND model.model_file_id = job.file_id
             AND model.deleted = 0
             AND model.delete_token = 0
             AND model.archived_at IS NULL
            JOIN data_file_revisions revision
              ON revision.project_id = job.project_id
             AND revision.file_id = job.file_id
             AND revision.id = job.source_revision_id
             AND revision.status = 'READY'
            WHERE job.project_id = :projectId
              AND job.integration_id = :modelId
              AND job.source_revision_id = :revisionId
              AND job.status = 'READY'
              AND job.viewer_available = 1
              AND job.model_access_address IS NOT NULL
              AND job.model_access_address <> ''
              AND job.deleted = 0
            ORDER BY job.id DESC
            LIMIT 2
            """, modelParameters(projectId, modelId).addValue("revisionId", revisionId),
            (rs, rowNum) -> new ReadyViewerRecord(
                rs.getLong("project_id"), rs.getLong("file_id"), rs.getLong("model_id"),
                rs.getLong("revision_id"), rs.getLong("viewer_task_id")));
        if (rows.size() != 1) {
            throw new BusinessException("COLLAB_MODEL_VIEWER_NOT_READY",
                "当前模型版本尚无可用预览", HttpStatus.CONFLICT);
        }
        return rows.getFirst();
    }

    @Override
    @Transactional
    public ModelRecord moveEngineeringNode(
        Long userId,
        Long projectId,
        Long modelId,
        Long sectionNodeId,
        String reason
    ) {
        LockedModel model = requireLockedModel(projectId, modelId, false);
        SectionNode node = requireActiveNode(projectId, sectionNodeId);
        int updated = jdbcTemplate.update("""
            UPDATE data_model_integrations
            SET section_node_id = :sectionNodeId,
                updated_by = :userId
            WHERE project_id = :projectId
              AND id = :modelId
              AND model_file_id = :fileId
              AND deleted = 0
              AND delete_token = 0
              AND archived_at IS NULL
            """, modelParameters(projectId, modelId)
            .addValue("fileId", model.fileId())
            .addValue("sectionNodeId", node.id())
            .addValue("userId", userId));
        if (updated != 1) {
            throw changed();
        }
        audit.record(projectId, userId, ProjectAuditService.Action.MODEL_NODE_MOVE,
            ProjectAuditService.Target.MODEL_INTEGRATION, modelId,
            new ProjectAuditService.ChangeDetails(
                Map.of("sectionNodeId", valueOrEmpty(model.sectionNodeId())),
                Map.of("sectionNodeId", node.id()),
                reason,
                "COLLABORATION_MODEL"
            ));
        return findModel(projectId, modelId).orElseThrow(CollaborationModelGatewayAdapter::notFound);
    }

    @Override
    @Transactional
    public ModelRecord archive(Long userId, Long projectId, Long modelId) {
        requireLockedModel(projectId, modelId, true);
        int updated = jdbcTemplate.update("""
            UPDATE data_model_integrations
            SET archived_at = CURRENT_TIMESTAMP,
                archived_by = :userId,
                updated_by = :userId
            WHERE project_id = :projectId
              AND id = :modelId
              AND deleted = 0
              AND delete_token = 0
              AND archived_at IS NULL
            """, modelParameters(projectId, modelId).addValue("userId", userId));
        if (updated != 1) {
            throw changed();
        }
        audit.record(projectId, userId, ProjectAuditService.Action.MODEL_ARCHIVE,
            ProjectAuditService.Target.MODEL_INTEGRATION, modelId);
        return findModel(projectId, modelId).orElseThrow(CollaborationModelGatewayAdapter::notFound);
    }

    @Override
    @Transactional
    public ModelRecord restore(Long userId, Long projectId, Long modelId) {
        requireLockedModel(projectId, modelId, true);
        int updated = jdbcTemplate.update("""
            UPDATE data_model_integrations
            SET archived_at = NULL,
                archived_by = NULL,
                updated_by = :userId
            WHERE project_id = :projectId
              AND id = :modelId
              AND deleted = 0
              AND delete_token = 0
              AND archived_at IS NOT NULL
            """, modelParameters(projectId, modelId).addValue("userId", userId));
        if (updated != 1) {
            throw changed();
        }
        audit.record(projectId, userId, ProjectAuditService.Action.MODEL_RESTORE,
            ProjectAuditService.Target.MODEL_INTEGRATION, modelId);
        return findModel(projectId, modelId).orElseThrow(CollaborationModelGatewayAdapter::notFound);
    }

    private LockedModel requireLockedModel(Long projectId, Long modelId, boolean includeArchived) {
        List<LockedModel> rows = jdbcTemplate.query("""
            SELECT model.model_file_id, model.section_node_id, model.name, model.archived_at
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
              AND (:includeArchived = 1 OR model.archived_at IS NULL)
            FOR UPDATE
            """, modelParameters(projectId, modelId)
            .addValue("includeArchived", includeArchived ? 1 : 0), (rs, rowNum) -> new LockedModel(
                rs.getLong("model_file_id"),
                rs.getObject("section_node_id", Long.class),
                rs.getString("name"),
                toInstant(rs.getTimestamp("archived_at"))
            ));
        return rows.stream().findFirst().orElseThrow(CollaborationModelGatewayAdapter::notFound);
    }

    private SectionNode requireActiveNode(Long projectId, Long sectionNodeId) {
        if (sectionNodeId == null || sectionNodeId <= 0) {
            throw new BusinessException("COLLAB_MODEL_SECTION_REQUIRED",
                "请选择有效的工程节点", HttpStatus.BAD_REQUEST);
        }
        SectionNode node = sectionNodes.findByProjectAndIdForUpdate(projectId, sectionNodeId)
            .filter(candidate -> "ACTIVE".equalsIgnoreCase(candidate.status()))
            .filter(candidate -> !"ROOT".equalsIgnoreCase(candidate.code()))
            .orElseThrow(CollaborationModelGatewayAdapter::notFound);
        if (!Objects.equals(node.projectId(), projectId)) {
            throw notFound();
        }
        return node;
    }

    private List<ModelRecord> queryModels(String sql, MapSqlParameterSource parameters) {
        return jdbcTemplate.query(sql, parameters, CollaborationModelGatewayAdapter::mapModel);
    }

    private List<RevisionRecord> queryRevisions(String sql, MapSqlParameterSource parameters) {
        return jdbcTemplate.query(sql, parameters, CollaborationModelGatewayAdapter::mapRevision);
    }

    private static ModelRecord mapModel(ResultSet rs, int rowNum) throws SQLException {
        Long projectId = rs.getLong("project_id");
        Long fileId = rs.getLong("file_id");
        Long modelId = rs.getLong("model_id");
        Long currentReady = rs.getObject("current_ready_revision_id", Long.class);
        Long latestUploaded = rs.getObject("latest_uploaded_revision_id", Long.class);
        return new ModelRecord(
            projectId,
            fileId,
            modelId,
            rs.getString("model_name"),
            rs.getObject("section_node_id", Long.class),
            currentReady == null ? null : new RevisionIdentity(projectId, fileId, modelId, currentReady),
            latestUploaded == null ? null : new RevisionIdentity(projectId, fileId, modelId, latestUploaded),
            rs.getTimestamp("archived_at") != null
        );
    }

    private static RevisionRecord mapRevision(ResultSet rs, int rowNum) throws SQLException {
        return new RevisionRecord(
            rs.getLong("project_id"),
            rs.getLong("file_id"),
            rs.getLong("model_id"),
            rs.getLong("revision_id"),
            rs.getInt("revision_no"),
            rs.getString("version_label"),
            rs.getString("original_name"),
            rs.getLong("size_bytes"),
            rs.getString("remark"),
            rs.getString("status"),
            rs.getString("failure_code"),
            rs.getString("failure_message"),
            rs.getObject("uploaded_by", Long.class),
            rs.getString("uploaded_by_name"),
            rs.getTimestamp("uploaded_at").toInstant(),
            toInstant(rs.getTimestamp("processed_at"))
        );
    }

    private static MapSqlParameterSource modelParameters(Long projectId, Long modelId) {
        return new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("modelId", modelId);
    }

    private static MapSqlParameterSource revisionParameters(
        Long projectId,
        Long fileId,
        Long revisionId
    ) {
        return new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("revisionId", revisionId);
    }

    private static Object valueOrEmpty(Long value) {
        return value == null ? "" : value;
    }

    private static Instant toInstant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private static BusinessException notFound() {
        return new BusinessException("COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问", HttpStatus.NOT_FOUND);
    }

    private static BusinessException changed() {
        return new BusinessException("COLLAB_MODEL_STATE_CHANGED",
            "模型状态已变化，请刷新后重试", HttpStatus.CONFLICT);
    }

    private record LockedModel(Long fileId, Long sectionNodeId, String name, Instant archivedAt) {
    }
}
