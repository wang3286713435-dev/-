package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.modelupload.application.ModelUploadTargetGateway;
import com.zhuoyu.delivery.masterdata.section.domain.SectionNode;
import com.zhuoyu.delivery.masterdata.section.repository.SectionNodeRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class ModelUploadTargetGatewayAdapter implements ModelUploadTargetGateway {

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final SectionNodeRepository sectionNodes;

    public ModelUploadTargetGatewayAdapter(
        NamedParameterJdbcTemplate jdbcTemplate,
        SectionNodeRepository sectionNodes
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.sectionNodes = sectionNodes;
    }

    @Override
    public void requireNewModelTarget(Long projectId, Long sectionNodeId) {
        Integer projectCount = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM core_projects
            WHERE id = :projectId AND deleted = 0
            """, new MapSqlParameterSource("projectId", projectId), Integer.class);
        if (projectCount == null || projectCount != 1) {
            throw notFound();
        }
        if (sectionNodeId == null) {
            return;
        }
        SectionNode node = sectionNodes.findByProjectAndId(projectId, sectionNodeId)
            .filter(candidate -> "ACTIVE".equalsIgnoreCase(candidate.status()))
            .filter(candidate -> !"ROOT".equalsIgnoreCase(candidate.code()))
            .orElseThrow(ModelUploadTargetGatewayAdapter::notFound);
        if (!Objects.equals(node.projectId(), projectId)) {
            throw notFound();
        }
    }

    @Override
    public ExistingModelTarget requireVersionTarget(Long projectId, Long modelId) {
        List<ExistingModelTarget> rows = jdbcTemplate.query("""
            SELECT model.project_id,
                   model.id AS model_id,
                   model.model_file_id AS file_id,
                   model.name AS model_name,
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
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("modelId", modelId), (rs, rowNum) -> new ExistingModelTarget(
                rs.getLong("project_id"),
                rs.getLong("model_id"),
                rs.getLong("file_id"),
                rs.getString("model_name"),
                rs.getObject("section_node_id", Long.class)
            ));
        return rows.stream().findFirst().orElseThrow(ModelUploadTargetGatewayAdapter::notFound);
    }

    private static BusinessException notFound() {
        return new BusinessException("COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问", HttpStatus.NOT_FOUND);
    }
}
