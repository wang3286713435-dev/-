package com.zhuoyu.delivery.datasteward.model;

import com.zhuoyu.delivery.datasteward.dto.DataStewardDtos.ModelIntegrationResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.http.HttpStatus;

@Repository
public class ModelIntegrationRepository {

    private static final RowMapper<ModelIntegrationResponse> ROW_MAPPER = ModelIntegrationRepository::map;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ModelIntegrationRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Long insert(
        Long projectId,
        String name,
        Long modelFileId,
        String versionNo,
        Integer componentCount,
        String adapterPayloadJson,
        Long operatorId
    ) {
        String sql = """
            INSERT INTO data_model_integrations (
                project_id, name, model_file_id, version_no, component_count,
                adapter_payload_json, created_by, updated_by
            ) VALUES (
                :projectId, :name, :modelFileId, :versionNo, :componentCount,
                :adapterPayloadJson, :operatorId, :operatorId
            )
            """;
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(sql, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("name", name)
            .addValue("modelFileId", modelFileId)
            .addValue("versionNo", versionNo)
            .addValue("componentCount", componentCount)
            .addValue("adapterPayloadJson", adapterPayloadJson)
            .addValue("operatorId", operatorId), keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public Long ensureProcessingUploadModel(
        Long projectId,
        Long fileId,
        String preferredName,
        String versionLabel,
        Long operatorId
    ) {
        Long existing = findActiveIdByFile(projectId, fileId);
        if (existing != null) {
            updateUploadedVersion(existing, projectId, versionLabel, operatorId);
            return existing;
        }
        try {
            return insertProcessingUploadModel(
                projectId, fileId, normalizedModelName(preferredName, fileId, false), versionLabel, operatorId
            );
        } catch (DuplicateKeyException nameCollision) {
            existing = findActiveIdByFile(projectId, fileId);
            if (existing != null) {
                updateUploadedVersion(existing, projectId, versionLabel, operatorId);
                return existing;
            }
            return insertProcessingUploadModel(
                projectId, fileId, normalizedModelName(preferredName, fileId, true), versionLabel, operatorId
            );
        }
    }

    private Long findActiveIdByFile(Long projectId, Long fileId) {
        List<Long> rows = jdbcTemplate.query("""
            SELECT id
            FROM data_model_integrations
            WHERE project_id = :projectId
              AND model_file_id = :fileId
              AND deleted = 0
              AND delete_token = 0
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId), (rs, rowNum) -> rs.getLong("id"));
        return rows.stream().findFirst().orElse(null);
    }

    private Long insertProcessingUploadModel(
        Long projectId,
        Long fileId,
        String name,
        String versionLabel,
        Long operatorId
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_model_integrations (
                project_id, name, model_file_id, version_no, status,
                component_count, created_by, updated_by
            ) VALUES (
                :projectId, :name, :fileId, :versionLabel, 'PROCESSING',
                0, :operatorId, :operatorId
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("name", name)
            .addValue("fileId", fileId)
            .addValue("versionLabel", versionLabel)
            .addValue("operatorId", operatorId), keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    private void updateUploadedVersion(Long id, Long projectId, String versionLabel, Long operatorId) {
        jdbcTemplate.update("""
            UPDATE data_model_integrations
            SET version_no = :versionLabel,
                status = CASE WHEN published_revision_id IS NULL THEN 'PROCESSING' ELSE status END,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND id = :id
              AND deleted = 0
              AND delete_token = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("id", id)
            .addValue("versionLabel", versionLabel)
            .addValue("operatorId", operatorId));
    }

    private static String normalizedModelName(String preferredName, Long fileId, boolean disambiguate) {
        String normalized = preferredName == null || preferredName.isBlank() ? "模型" : preferredName.trim();
        String suffix = disambiguate ? "（文件" + fileId + "）" : "";
        int maxBaseLength = Math.max(1, 128 - suffix.length());
        if (normalized.length() > maxBaseLength) {
            normalized = normalized.substring(0, maxBaseLength);
        }
        return normalized + suffix;
    }

    public PublicationResult publishCurrentReadyRevision(Long projectId, Long integrationId, Long operatorId) {
        PublicationState state = jdbcTemplate.query("""
            SELECT mi.published_revision_id, f.current_revision_id, r.status AS revision_status
            FROM data_model_integrations mi
            JOIN data_file_resources f
              ON f.project_id = mi.project_id
             AND f.id = mi.model_file_id
             AND f.deleted = 0
            LEFT JOIN data_file_revisions r
              ON r.project_id = f.project_id
             AND r.file_id = f.id
             AND r.id = f.current_revision_id
            WHERE mi.project_id = :projectId
              AND mi.id = :integrationId
              AND mi.deleted = 0
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("integrationId", integrationId), (rs, rowNum) -> new PublicationState(
                rs.getObject("published_revision_id", Long.class),
                rs.getObject("current_revision_id", Long.class),
                rs.getString("revision_status")
            )).stream().findFirst().orElseThrow(() -> new BusinessException(
                "DATA_MODEL_NOT_FOUND", "模型集成不存在", HttpStatus.NOT_FOUND));

        if (state.currentRevisionId() == null) {
            if (state.publishedRevisionId() != null) {
                throw new BusinessException("MODEL_REVISION_ROUTE_CONFLICT",
                    "模型已进入业务版本发布路线，不能改用旧版发布方式", HttpStatus.CONFLICT);
            }
            int updated = jdbcTemplate.update("""
                UPDATE data_model_integrations mi
                JOIN data_file_resources f
                  ON f.project_id = mi.project_id AND f.id = mi.model_file_id
                SET mi.status = 'PUBLISHED',
                    mi.published_revision_id = NULL,
                    mi.published_at = CURRENT_TIMESTAMP,
                    mi.published_by = :operatorId,
                    mi.updated_by = :operatorId
                WHERE mi.project_id = :projectId
                  AND mi.id = :integrationId
                  AND mi.deleted = 0
                  AND mi.published_revision_id IS NULL
                  AND f.current_revision_id IS NULL
                """, new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("integrationId", integrationId)
                .addValue("operatorId", operatorId));
            requirePublished(updated);
            return new PublicationResult(null, true);
        }
        if (!"READY".equalsIgnoreCase(state.revisionStatus())) {
            throw new BusinessException("MODEL_REVISION_NOT_READY",
                "当前模型业务版本尚未准备完成，不能发布", HttpStatus.PRECONDITION_FAILED);
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_model_integrations
            SET status = 'PUBLISHED',
                published_revision_id = :revisionId,
                published_at = CURRENT_TIMESTAMP,
                published_by = :operatorId,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND id = :integrationId
              AND model_file_id = (
                  SELECT id FROM data_file_resources
                  WHERE project_id = :projectId
                    AND current_revision_id = :revisionId
                    AND deleted = 0
                  LIMIT 1
              )
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("integrationId", integrationId)
            .addValue("revisionId", state.currentRevisionId())
            .addValue("operatorId", operatorId));
        requirePublished(updated);
        return new PublicationResult(state.currentRevisionId(), false);
    }

    private void requirePublished(int updated) {
        if (updated != 1) {
            throw new BusinessException("MODEL_REVISION_CHANGED",
                "模型业务版本已变化，请刷新后重新发布", HttpStatus.CONFLICT);
        }
    }

    public List<ModelIntegrationResponse> findByProject(Long projectId) {
        String sql = """
            SELECT id, project_id, name, model_file_id, version_no, status,
                   component_count, published_at, published_by, adapter_payload_json
            FROM data_model_integrations
            WHERE project_id = :projectId AND deleted = 0
            ORDER BY id DESC
            """;
        return jdbcTemplate.query(sql, new MapSqlParameterSource("projectId", projectId), ROW_MAPPER);
    }

    public Optional<ModelIntegrationResponse> findByProjectAndId(Long projectId, Long integrationId) {
        String sql = """
            SELECT id, project_id, name, model_file_id, version_no, status,
                   component_count, published_at, published_by, adapter_payload_json
            FROM data_model_integrations
            WHERE project_id = :projectId AND id = :integrationId AND deleted = 0
            """;
        List<ModelIntegrationResponse> rows = jdbcTemplate.query(sql, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("integrationId", integrationId), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public int countPublishedByProject(Long projectId) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_model_integrations
            WHERE project_id = :projectId AND status = 'PUBLISHED' AND deleted = 0
            """, new MapSqlParameterSource("projectId", projectId), Integer.class);
        return count == null ? 0 : count;
    }

    public int countByProject(Long projectId) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_model_integrations
            WHERE project_id = :projectId AND deleted = 0
            """, new MapSqlParameterSource("projectId", projectId), Integer.class);
        return count == null ? 0 : count;
    }

    private static ModelIntegrationResponse map(ResultSet rs, int rowNum) throws SQLException {
        Timestamp publishedAt = rs.getTimestamp("published_at");
        Long publishedBy = rs.getObject("published_by") == null ? null : rs.getLong("published_by");
        return new ModelIntegrationResponse(
            rs.getLong("id"),
            rs.getLong("project_id"),
            rs.getString("name"),
            rs.getLong("model_file_id"),
            rs.getString("version_no"),
            rs.getString("status"),
            rs.getInt("component_count"),
            publishedAt == null ? null : publishedAt.toInstant(),
            publishedBy,
            rs.getString("adapter_payload_json")
        );
    }

    private record PublicationState(
        Long publishedRevisionId,
        Long currentRevisionId,
        String revisionStatus
    ) {
    }

    public record PublicationResult(Long revisionId, boolean legacy) {
    }
}
