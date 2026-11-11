package com.zhuoyu.delivery.visualization.bimlw.maintenance;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcBimLwV2IfcOnDemandNormalizationRepository
    implements BimLwV2IfcOnDemandNormalizationRepository {

    private final NamedParameterJdbcTemplate jdbc;
    private com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy temporaryPreview;

    @org.springframework.beans.factory.annotation.Autowired
    public void setTemporaryPreview(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy policy) {
        this.temporaryPreview = Objects.requireNonNull(policy);
    }

    public JdbcBimLwV2IfcOnDemandNormalizationRepository(
        NamedParameterJdbcTemplate jdbc
    ) {
        this.jdbc = jdbc;
    }

    @Override
    public void normalize(Command command) {
        MapSqlParameterSource parameters = parameters(command);
        boolean temporary = temporaryProject(command.projectId());
        if (temporary && !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Temporary IFC normalization requires its caller transaction");
        }
        String locking = temporary ? " FOR UPDATE OF model, file, revision, binding, source_version, source_object" : " FOR UPDATE";
        Map<String, Object> row;
        try {
            row = jdbc.queryForMap("""
                SELECT project.id AS project_id,
                       model.id AS model_id,
                       file.id AS file_id,
                       revision.id AS revision_id,
                       binding.id AS revision_object_id,
                       source_version.id AS object_version_id,
                       source_object.id AS storage_object_id,
                       file.file_kind,
                       file.original_name AS file_name,
                       revision.checksum,
                       revision.size_bytes,
                       file.mime_type AS file_mime,
                       revision.mime_type AS revision_mime,
                       source_version.content_type AS object_version_mime,
                       source_object.content_type AS storage_object_mime,
                       (SELECT COUNT(*) FROM data_file_object_versions reference_version
                         WHERE reference_version.storage_object_id = source_object.id)
                           AS physical_references,
                       CASE WHEN project.deleted = 0
                                  AND project.status = 'ACTIVE'
                                  AND project.asset_status = 'ACTIVE'
                                  AND model.deleted = 0
                                  AND model.status = 'PUBLISHED'
                                  AND model.model_file_id = file.id
                                  AND model.published_revision_id = revision.id
                                  AND file.deleted = 0
                                  AND file.delete_token = 0
                                  AND file.file_kind = 'MODEL'
                                  AND LOWER(file.original_name) LIKE '%.ifc'
                                  AND file.current_revision_id = revision.id
                                  AND revision.status = 'READY'
                                  AND binding.current_read = 1
                                  AND binding.retired_at IS NULL
                                  AND source_version.active = 1
                                  AND source_version.deleted = 0
                                  AND source_version.delete_token = 0
                                  AND source_version.storage_state = 'OBJECT_STORED'
                                  AND source_object.provider = 'MINIO'
                                  AND source_object.deleted = 0
                                  AND source_object.delete_token = 0
                                  AND source_object.storage_state = 'OBJECT_STORED'
                                  AND source_object.checksum = revision.checksum
                                  AND source_version.checksum = revision.checksum
                                  AND source_object.size_bytes = revision.size_bytes
                                  AND source_version.size_bytes = revision.size_bytes
                            THEN 1 ELSE 0 END AS canonical_active
                  FROM core_projects project
                  JOIN data_model_integrations model
                    ON model.project_id = project.id AND model.id = :modelId
                  JOIN data_file_resources file
                    ON file.project_id = project.id AND file.id = :fileId
                  JOIN data_file_revisions revision
                    ON revision.project_id = project.id AND revision.file_id = file.id
                   AND revision.id = :revisionId
                  JOIN data_file_revision_objects binding
                    ON binding.project_id = project.id AND binding.file_id = file.id
                   AND binding.revision_id = revision.id AND binding.id = :revisionObjectId
                  JOIN data_file_object_versions source_version
                    ON source_version.file_id = file.id
                   AND source_version.id = binding.object_version_id
                   AND source_version.id = :objectVersionId
                  JOIN data_storage_objects source_object
                    ON source_object.id = source_version.storage_object_id
                 WHERE project.id = :projectId
                """ + locking, parameters);
        } catch (EmptyResultDataAccessException missing) {
            throw rejected("exact IFC source does not exist");
        }
        validate(row, command);
        if (allIfcMime(row)) {
            return;
        }
        if (!allMime(row, "application/octet-stream")) {
            throw rejected("文件、修订、对象版本和物理对象的 MIME 不一致");
        }
        parameters.addValue("legacyMime", "application/octet-stream")
            .addValue("ifcMime", "application/ifc")
            .addValue("storageObjectId", number(row, "storage_object_id"));
        requireOne(jdbc.update("""
            UPDATE data_file_resources
               SET mime_type = :ifcMime, row_version = row_version + 1
             WHERE project_id = :projectId AND id = :fileId
               AND current_revision_id = :revisionId
               AND file_kind = 'MODEL' AND LOWER(original_name) LIKE '%.ifc'
               AND mime_type = :legacyMime
            """, parameters), "file");
        requireOne(jdbc.update("""
            UPDATE data_file_revisions
               SET mime_type = :ifcMime
             WHERE project_id = :projectId AND file_id = :fileId
               AND id = :revisionId AND status = 'READY'
               AND mime_type = :legacyMime
            """, parameters), "revision");
        requireOne(jdbc.update("""
            UPDATE data_file_object_versions
               SET content_type = :ifcMime
             WHERE file_id = :fileId AND id = :objectVersionId
               AND active = 1 AND content_type = :legacyMime
            """, parameters), "object version");
        requireOne(jdbc.update("""
            UPDATE data_storage_objects
               SET content_type = :ifcMime
             WHERE id = :storageObjectId AND provider = 'MINIO'
               AND content_type = :legacyMime
            """, parameters), "storage object");
    }

    private boolean temporaryProject(long projectId) {
        if (temporaryPreview != null) return temporaryPreview.isTemporaryProject(projectId);
        if (!jdbc.queryForList("SELECT id FROM core_projects WHERE id=:projectId AND asset_source='TEMPORARY'",
            Map.of("projectId", projectId), Long.class).isEmpty()) throw new IllegalStateException("Temporary preview policy is required");
        return false;
    }

    private static void validate(Map<String, Object> row, Command command) {
        if (number(row, "canonical_active") != 1L
            || number(row, "project_id") != command.projectId()
            || number(row, "model_id") != command.modelId()
            || number(row, "file_id") != command.fileId()
            || number(row, "revision_id") != command.revisionId()
            || number(row, "revision_object_id") != command.revisionObjectId()
            || number(row, "object_version_id") != command.objectVersionId()
            || !Objects.equals(text(row, "checksum"), command.checksum())
            || number(row, "size_bytes") != command.sizeBytes()) {
            throw rejected("canonical source binding drifted");
        }
        if (number(row, "physical_references") != 1L) {
            throw rejected("物理对象仍被共享或引用关系不明确");
        }
    }

    private static boolean allMime(Map<String, Object> row, String expected) {
        String normalized = normalizeMime(expected);
        return normalized.equals(normalizeMime(text(row, "file_mime")))
            && normalized.equals(normalizeMime(text(row, "revision_mime")))
            && normalized.equals(normalizeMime(text(row, "object_version_mime")))
            && normalized.equals(normalizeMime(text(row, "storage_object_mime")));
    }

    private static boolean allIfcMime(Map<String, Object> row) {
        return isIfcMime(text(row, "file_mime"))
            && isIfcMime(text(row, "revision_mime"))
            && isIfcMime(text(row, "object_version_mime"))
            && isIfcMime(text(row, "storage_object_mime"));
    }

    private static boolean isIfcMime(String value) {
        return java.util.Set.of(
            "application/ifc", "application/x-step", "model/ifc"
        ).contains(normalizeMime(value));
    }

    private static MapSqlParameterSource parameters(Command command) {
        return new MapSqlParameterSource()
            .addValue("projectId", command.projectId())
            .addValue("modelId", command.modelId())
            .addValue("fileId", command.fileId())
            .addValue("revisionId", command.revisionId())
            .addValue("revisionObjectId", command.revisionObjectId())
            .addValue("objectVersionId", command.objectVersionId());
    }

    private static long number(Map<String, Object> row, String key) {
        Object value = row.get(key);
        if (value instanceof Number number) return number.longValue();
        throw rejected("missing numeric source evidence");
    }

    private static String text(Map<String, Object> row, String key) {
        Object value = row.get(key);
        return value == null ? null : value.toString();
    }

    private static String normalizeMime(String value) {
        if (value == null) return "";
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        int parameter = normalized.indexOf(';');
        return parameter < 0 ? normalized : normalized.substring(0, parameter).trim();
    }

    private static void requireOne(int count, String layer) {
        if (count != 1) throw rejected("lost locked " + layer);
    }

    private static BusinessException rejected(String reason) {
        return new BusinessException(
            "BIM_LW_MIME_GOVERNANCE_REQUIRED",
            "IFC 元数据需要治理后才能轻量化：" + reason,
            HttpStatus.CONFLICT
        );
    }
}
