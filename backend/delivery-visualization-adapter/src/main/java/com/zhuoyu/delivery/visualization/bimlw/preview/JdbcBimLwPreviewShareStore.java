package com.zhuoyu.delivery.visualization.bimlw.preview;

import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ReadinessLevel;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcBimLwPreviewShareStore implements BimLwPreviewShareStore {

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcBimLwPreviewShareStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public long resolveModelId(long projectId, String modelReference) {
        String reference = requireReference(modelReference, "bmm_");
        Long numeric = numeric(reference);
        try {
            return jdbc.queryForObject("""
                SELECT model.id
                FROM data_model_integrations model
                WHERE model.project_id = :projectId
                  AND model.deleted = 0
                  AND model.archived_at IS NULL
                  AND ((:numericId IS NOT NULL AND model.id = :numericId)
                    OR CONCAT('bmm_', SHA2(CONCAT('model:', model.id), 256)) = :reference
                    OR CONCAT(
                        'bmm_',
                        SHA2(CONCAT(
                            'M:', model.project_id, ':', model.id, ':',
                            model.model_file_id, ':', model.published_revision_id
                        ), 256)
                    ) = :reference)
                LIMIT 1
                """, new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("numericId", numeric)
                .addValue("reference", reference), Long.class);
        } catch (EmptyResultDataAccessException exception) {
            throw modelNotFound();
        }
    }

    @Override
    public long resolveRevisionId(
        long projectId,
        long modelId,
        String revisionReference
    ) {
        String reference = requireReference(revisionReference, "bmr_");
        Long numeric = numeric(reference);
        try {
            return jdbc.queryForObject("""
                SELECT revision.id
                FROM data_model_integrations model
                JOIN data_file_revisions revision
                  ON revision.project_id = model.project_id
                 AND revision.file_id = model.model_file_id
                 AND revision.status = 'READY'
                WHERE model.project_id = :projectId
                  AND model.id = :modelId
                  AND model.deleted = 0
                  AND model.archived_at IS NULL
                  AND ((:numericId IS NOT NULL AND revision.id = :numericId)
                    OR CONCAT('bmr_', SHA2(CONCAT('revision:', revision.id), 256)) = :reference
                    OR CONCAT(
                        'bmr_',
                        SHA2(CONCAT(
                            'MR:', model.project_id, ':', model.id, ':', revision.id
                        ), 256)
                    ) = :reference)
                LIMIT 1
                """, new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("modelId", modelId)
                .addValue("numericId", numeric)
                .addValue("reference", reference), Long.class);
        } catch (EmptyResultDataAccessException exception) {
            throw modelNotFound();
        }
    }

    @Override
    public List<VersionRecord> listVersions(long projectId, long modelId) {
        return jdbc.query("""
            SELECT model.id AS model_id,
                   model.name AS model_name,
                   UPPER(CASE
                       WHEN LOWER(file.original_name) LIKE '%.ifc' THEN 'IFC'
                       WHEN LOWER(file.original_name) LIKE '%.rvt' THEN 'RVT'
                       ELSE 'UNKNOWN'
                   END) AS source_format,
                   revision.id AS revision_id,
                   revision.version_label,
                   CASE WHEN file.current_revision_id = revision.id THEN 1 ELSE 0 END
                       AS current_model_version,
                   artifact.id AS artifact_set_id,
                   artifact.ready_at,
                   CASE
                       WHEN artifact.id IS NULL THEN 'NOT_READY'
                       WHEN projection.status = 'COMPLETE'
                        AND projection.row_count > 0
                        AND (SELECT COUNT(*)
                             FROM visualization_bim_lw_artifact_slots slot
                             WHERE slot.artifact_set_id = artifact.id
                               AND slot.slot_code IN (
                                   'FRAGMENTS_MODEL', 'COMPONENT_INDEX',
                                   'PROPERTIES', 'RELATIONS'
                               )
                               AND slot.verification_status = 'VERIFIED') = 4
                         THEN 'INTERACTIVE_READY'
                       WHEN (SELECT COUNT(*)
                             FROM visualization_bim_lw_artifact_slots slot
                             WHERE slot.artifact_set_id = artifact.id
                               AND slot.slot_code = 'FRAGMENTS_MODEL'
                               AND slot.verification_status = 'VERIFIED') = 1
                         THEN 'GEOMETRY_READY'
                       ELSE 'NOT_READY'
                   END AS readiness
            FROM data_model_integrations model
            JOIN data_file_resources file
              ON file.project_id = model.project_id
             AND file.id = model.model_file_id
             AND file.deleted = 0
             AND file.delete_token = 0
            JOIN data_file_revisions revision
              ON revision.project_id = file.project_id
             AND revision.file_id = file.id
             AND revision.status = 'READY'
            LEFT JOIN visualization_bim_lw_ready_pointers pointer
              ON pointer.project_id = model.project_id
             AND pointer.model_id = model.id
             AND pointer.file_id = file.id
             AND pointer.revision_id = revision.id
             AND pointer.desired_profile = 'BIM_VIEW'
             AND pointer.readiness_level = 'VISUAL'
            LEFT JOIN visualization_bim_lw_artifact_sets artifact
              ON artifact.id = pointer.current_artifact_set_id
             AND artifact.status = 'READY'
             AND artifact.ready_at IS NOT NULL
            LEFT JOIN visualization_bim_lw_component_projection_headers projection
              ON projection.artifact_set_id = artifact.id
             AND projection.completed_at IS NOT NULL
            WHERE model.project_id = :projectId
              AND model.id = :modelId
              AND model.deleted = 0
              AND model.archived_at IS NULL
            ORDER BY revision.created_at, revision.id
            """, Map.of("projectId", projectId, "modelId", modelId), (rs, rowNum) ->
            new VersionRecord(
                rs.getLong("model_id"),
                rs.getString("model_name"),
                rs.getString("source_format"),
                rs.getLong("revision_id"),
                versionLabel(rs.getString("version_label"), rowNum + 1),
                rs.getBoolean("current_model_version"),
                ReadinessLevel.valueOf(rs.getString("readiness")),
                instant(rs, "ready_at"),
                nullableLong(rs, "artifact_set_id")
            ));
    }

    @Override
    public FixedReadyTarget requireFixedReady(
        long projectId,
        long modelId,
        long revisionId,
        ReadinessLevel minimum,
        boolean lock
    ) {
        String requiredSlots = minimum == ReadinessLevel.INTERACTIVE_READY
            ? "'FRAGMENTS_MODEL','COMPONENT_INDEX','PROPERTIES','RELATIONS'"
            : "'FRAGMENTS_MODEL'";
        int requiredCount = minimum == ReadinessLevel.INTERACTIVE_READY ? 4 : 1;
        String projectionJoin = minimum == ReadinessLevel.INTERACTIVE_READY ? """
            JOIN visualization_bim_lw_component_projection_headers projection
              ON projection.artifact_set_id = artifact.id
             AND projection.status = 'COMPLETE'
             AND projection.completed_at IS NOT NULL
             AND projection.row_count > 0
             AND projection.row_count = (
                 SELECT COUNT(*) FROM visualization_bim_lw_component_projection_rows row_item
                 WHERE row_item.artifact_set_id = artifact.id
             )
            """ : "";
        String query = """
            SELECT pointer.project_id, pointer.model_id, pointer.file_id,
                   pointer.revision_id, pointer.source_object_version_id,
                   pointer.pointer_epoch,
                   artifact.id AS artifact_set_id, artifact.artifact_set_digest,
                   model.name AS model_name, revision.version_label,
                   CASE WHEN LOWER(file.original_name) LIKE '%%.ifc' THEN 'IFC'
                        WHEN LOWER(file.original_name) LIKE '%%.rvt' THEN 'RVT'
                        ELSE 'UNKNOWN' END AS source_format,
                   artifact.ready_at
            FROM visualization_bim_lw_ready_pointers pointer
            JOIN visualization_bim_lw_artifact_sets artifact
              ON artifact.id = pointer.current_artifact_set_id
             AND artifact.project_id = pointer.project_id
             AND artifact.model_id = pointer.model_id
             AND artifact.file_id = pointer.file_id
             AND artifact.revision_id = pointer.revision_id
             AND artifact.source_object_version_id = pointer.source_object_version_id
             AND artifact.status = 'READY'
             AND artifact.ready_at IS NOT NULL
            JOIN visualization_bim_lw_jobs job
              ON job.id = artifact.job_id
             AND job.status = 'READY'
             AND job.project_id = artifact.project_id
             AND job.model_id = artifact.model_id
             AND job.file_id = artifact.file_id
             AND job.revision_id = artifact.revision_id
             AND job.source_object_version_id = artifact.source_object_version_id
            JOIN core_projects project
              ON project.id = pointer.project_id
             AND project.deleted = 0
             AND project.status = 'ACTIVE'
             AND COALESCE(project.asset_status, 'ACTIVE') <> 'ARCHIVED'
            JOIN data_model_integrations model
              ON model.project_id = pointer.project_id
             AND model.id = pointer.model_id
             AND model.model_file_id = pointer.file_id
             AND model.deleted = 0
             AND model.archived_at IS NULL
            JOIN data_file_resources file
              ON file.project_id = pointer.project_id
             AND file.id = pointer.file_id
             AND file.deleted = 0
             AND file.delete_token = 0
             AND file.logical_quarantine_record_id IS NULL
             AND file.source_state = 'SOURCE_ACTIVE'
             AND UPPER(COALESCE(file.process_status, 'ACTIVE')) NOT IN (
                'ARCHIVED','QUARANTINED','DELETED','DELETE_REQUESTED','PENDING_DELETE'
             )
            JOIN data_file_revisions revision
              ON revision.project_id = pointer.project_id
             AND revision.file_id = pointer.file_id
             AND revision.id = pointer.revision_id
             AND revision.status = 'READY'
            JOIN data_file_revision_objects binding
              ON binding.project_id = pointer.project_id
             AND binding.file_id = pointer.file_id
             AND binding.revision_id = pointer.revision_id
             AND binding.object_version_id = pointer.source_object_version_id
            JOIN data_file_object_versions source_version
              ON source_version.file_id = pointer.file_id
             AND source_version.id = pointer.source_object_version_id
             AND source_version.deleted = 0
             AND source_version.storage_state = 'OBJECT_STORED'
             AND source_version.checksum = job.source_checksum
             AND source_version.size_bytes = job.source_size_bytes
            JOIN data_storage_objects manifest
              ON manifest.id = artifact.manifest_storage_object_id
             AND manifest.deleted = 0
             AND manifest.storage_state = 'OBJECT_STORED'
             AND manifest.checksum = artifact.manifest_checksum
             AND manifest.size_bytes = artifact.manifest_size_bytes
            %s
            WHERE pointer.project_id = :projectId
              AND pointer.model_id = :modelId
              AND pointer.revision_id = :revisionId
              AND pointer.desired_profile = 'BIM_VIEW'
              AND pointer.readiness_level = 'VISUAL'
              AND (SELECT COUNT(*)
                   FROM visualization_bim_lw_artifact_slots slot
                   JOIN data_storage_objects object
                     ON object.id = slot.storage_object_id
                    AND object.deleted = 0
                    AND object.storage_state = 'OBJECT_STORED'
                    AND object.checksum = slot.checksum
                    AND object.size_bytes = slot.size_bytes
                   WHERE slot.artifact_set_id = artifact.id
                     AND slot.slot_code IN (%s)
                     AND slot.verification_status = 'VERIFIED'
                     AND slot.verified_at IS NOT NULL) = :requiredCount
            """.formatted(projectionJoin, requiredSlots) + (lock ? " FOR SHARE" : "");
        try {
            return jdbc.queryForObject(query, Map.of(
                    "projectId", projectId,
                    "modelId", modelId,
                    "revisionId", revisionId,
                    "requiredCount", requiredCount
                ), (rs, rowNum) -> fixedTarget(rs, minimum));
        } catch (EmptyResultDataAccessException exception) {
            String code = minimum == ReadinessLevel.INTERACTIVE_READY
                ? "BIM_LW_INTERACTIVE_NOT_READY" : "BIM_LW_GEOMETRY_NOT_READY";
            throw new BusinessException(
                code,
                minimum == ReadinessLevel.INTERACTIVE_READY
                    ? "该模型版本尚未生成完整构件树、搜索和属性。"
                    : "该模型版本尚未生成可读取的轻量化几何。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
    }

    @Override
    public Optional<ShareRecord> findActiveForUpdate(FixedReadyTarget target) {
        return jdbc.query(shareSelect() + """
            WHERE share.project_id = :projectId
              AND share.model_id = :modelId
              AND share.revision_id = :revisionId
              AND share.status = 'ACTIVE'
            LIMIT 1 FOR UPDATE
            """, targetParams(target), JdbcBimLwPreviewShareStore::shareRecord)
            .stream().findFirst();
    }

    @Override
    public Optional<ShareRecord> findActive(FixedReadyTarget target) {
        return jdbc.query(shareSelect() + """
            WHERE share.project_id = :projectId
              AND share.model_id = :modelId
              AND share.revision_id = :revisionId
              AND share.status = 'ACTIVE'
            LIMIT 1
            """, targetParams(target), JdbcBimLwPreviewShareStore::shareRecord)
            .stream().findFirst();
    }

    @Override
    public Optional<ShareRecord> findByHandle(long projectId, String shareHandle) {
        return jdbc.query(shareSelect() + """
            WHERE share.project_id = :projectId AND share.share_handle = :shareHandle
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("shareHandle", shareHandle), JdbcBimLwPreviewShareStore::shareRecord)
            .stream().findFirst();
    }

    @Override
    public Optional<ShareRecord> findByTokenHash(String tokenHash) {
        return jdbc.query(shareSelect() + """
            WHERE share.share_token_hash = :tokenHash LIMIT 1
            """, new MapSqlParameterSource("tokenHash", tokenHash),
            JdbcBimLwPreviewShareStore::shareRecord).stream().findFirst();
    }

    @Override
    public ShareRecord insertShare(
        FixedReadyTarget target,
        String shareHandle,
        String tokenHash,
        long createdBy,
        Instant expiresAt
    ) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update("""
            INSERT INTO visualization_bim_lw_preview_shares (
                share_handle, share_token_hash,
                project_id, model_id, file_id, revision_id,
                source_object_version_id, artifact_set_id, artifact_set_digest,
                readiness_level, version_label, model_name, status,
                created_by, expires_at
            ) VALUES (
                :shareHandle, :tokenHash,
                :projectId, :modelId, :fileId, :revisionId,
                :sourceObjectVersionId, :artifactSetId, :artifactSetDigest,
                'INTERACTIVE_READY', :versionLabel, :modelName, 'ACTIVE',
                :createdBy, :expiresAt
            )
            """, targetParams(target)
            .addValue("shareHandle", shareHandle)
            .addValue("tokenHash", tokenHash)
            .addValue("createdBy", createdBy)
            .addValue("expiresAt", Timestamp.from(expiresAt)), keys);
        return requireShare(Objects.requireNonNull(keys.getKey()).longValue());
    }

    @Override
    public ShareRecord extend(long shareId, long expectedRowVersion, Instant expiresAt) {
        int updated = jdbc.update("""
            UPDATE visualization_bim_lw_preview_shares
            SET expires_at = :expiresAt, row_version = row_version + 1
            WHERE id = :id AND status = 'ACTIVE' AND row_version = :rowVersion
            """, Map.of(
                "expiresAt", Timestamp.from(expiresAt),
                "id", shareId,
                "rowVersion", expectedRowVersion
            ));
        if (updated != 1) {
            throw concurrentChange();
        }
        return requireShare(shareId);
    }

    @Override
    public boolean revoke(
        long shareId,
        long expectedRowVersion,
        long revokedBy,
        String reason
    ) {
        int updated = jdbc.update("""
            UPDATE visualization_bim_lw_preview_shares
            SET status = 'REVOKED', revoked_at = CURRENT_TIMESTAMP,
                revoked_by = :revokedBy, revoke_reason = :reason,
                row_version = row_version + 1
            WHERE id = :id AND status = 'ACTIVE' AND row_version = :rowVersion
            """, Map.of(
                "id", shareId,
                "rowVersion", expectedRowVersion,
                "revokedBy", revokedBy,
                "reason", reason
            ));
        if (updated == 1) {
            invalidateSessions(shareId, "REVOKED");
        }
        return updated == 1;
    }

    @Override
    public void expire(long shareId) {
        jdbc.update("""
            UPDATE visualization_bim_lw_preview_shares
            SET status = 'EXPIRED', row_version = row_version + 1
            WHERE id = :id AND status = 'ACTIVE'
            """, Map.of("id", shareId));
        invalidateSessions(shareId, "EXPIRED");
    }

    @Override
    public SessionRecord insertSession(long shareId, String sessionHash, Instant expiresAt) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update("""
            INSERT INTO visualization_bim_lw_public_viewer_sessions (
                session_token_hash, share_id, status, expires_at
            ) VALUES (:sessionHash, :shareId, 'ACTIVE', :expiresAt)
            """, new MapSqlParameterSource()
            .addValue("sessionHash", sessionHash)
            .addValue("shareId", shareId)
            .addValue("expiresAt", Timestamp.from(expiresAt)), keys);
        return new SessionRecord(
            Objects.requireNonNull(keys.getKey()).longValue(), shareId, expiresAt
        );
    }

    @Override
    public Optional<SessionBinding> findSession(String sessionHash) {
        return jdbc.query("""
            SELECT session.id AS session_id, session.status AS session_status,
                   session.expires_at AS session_expires_at, share.*,
                   artifact.ready_at
            FROM visualization_bim_lw_public_viewer_sessions session
            JOIN visualization_bim_lw_preview_shares share ON share.id = session.share_id
            JOIN visualization_bim_lw_artifact_sets artifact
              ON artifact.id = share.artifact_set_id
            WHERE session.session_token_hash = :sessionHash LIMIT 1
            """, Map.of("sessionHash", sessionHash), (rs, rowNum) ->
            new SessionBinding(
                rs.getLong("session_id"),
                rs.getString("session_status"),
                instant(rs, "session_expires_at"),
                shareRecord(rs, rowNum)
            )).stream().findFirst();
    }

    @Override
    public void touchSession(long sessionId) {
        jdbc.update("""
            UPDATE visualization_bim_lw_public_viewer_sessions
            SET last_accessed_at = CURRENT_TIMESTAMP
            WHERE id = :id AND status = 'ACTIVE'
            """, Map.of("id", sessionId));
    }

    @Override
    public void invalidateSessions(long shareId, String status) {
        jdbc.update("""
            UPDATE visualization_bim_lw_public_viewer_sessions
            SET status = :status
            WHERE share_id = :shareId AND status = 'ACTIVE'
            """, Map.of("shareId", shareId, "status", status));
    }

    @Override
    public ComponentRows pageComponents(
        long artifactSetId,
        String parentLocalId,
        String normalizedSearch,
        long afterRowId,
        int pageSize
    ) {
        String like = "%" + normalizedSearch.replace("!", "!!")
            .replace("%", "!%").replace("_", "!_") + "%";
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("artifactSetId", artifactSetId)
            .addValue("parent", parentLocalId)
            .addValue("search", normalizedSearch)
            .addValue("like", like)
            .addValue("afterRowId", afterRowId)
            .addValue("limit", pageSize + 1);
        String predicate = """
            projection.artifact_set_id = :artifactSetId
            AND projection.id > :afterRowId
            AND ((:search = '' AND projection.parent_component_local_id <=> :parent)
              OR (:search <> '' AND (
                    LOWER(COALESCE(projection.component_name, '')) LIKE :like ESCAPE '!'
                 OR LOWER(COALESCE(projection.component_category, '')) LIKE :like ESCAPE '!'
                 OR LOWER(COALESCE(projection.component_type, '')) LIKE :like ESCAPE '!'
                 OR LOWER(COALESCE(projection.floor_name, '')) LIKE :like ESCAPE '!'
                 OR LOWER(projection.component_local_id) LIKE :like ESCAPE '!'
                 OR LOWER(COALESCE(projection.source_stable_id, '')) LIKE :like ESCAPE '!'
              )))
            """;
        List<ComponentRecord> fetched = jdbc.query("""
            SELECT projection.id, projection.component_ref,
                   projection.parent_component_local_id,
                   projection.component_local_id, projection.component_name,
                   projection.component_category, projection.component_discipline,
                   projection.floor_name,
                   COALESCE(projection.component_external_id, projection.source_stable_id)
                       AS component_external_id,
                   projection.bounds_min_x, projection.bounds_min_y, projection.bounds_min_z,
                   projection.bounds_max_x, projection.bounds_max_y, projection.bounds_max_z,
                   EXISTS (SELECT 1 FROM visualization_bim_lw_component_projection_rows child
                           WHERE child.artifact_set_id = projection.artifact_set_id
                             AND child.parent_component_local_id = projection.component_local_id)
                       AS has_children
            FROM visualization_bim_lw_component_projection_rows projection
            WHERE """ + " " + predicate + """
            ORDER BY projection.id LIMIT :limit
            """, parameters, JdbcBimLwPreviewShareStore::componentRecord);
        Long total = jdbc.queryForObject("""
            SELECT COUNT(*) FROM visualization_bim_lw_component_projection_rows projection
            WHERE """ + " " + predicate, parameters, Long.class);
        boolean hasMore = fetched.size() > pageSize;
        return new ComponentRows(
            List.copyOf(new ArrayList<>(fetched.subList(0, Math.min(pageSize, fetched.size())))),
            hasMore,
            total == null ? 0L : total
        );
    }

    @Override
    public Optional<ComponentRecord> findComponent(long artifactSetId, String componentRef) {
        return jdbc.query("""
            SELECT projection.id, projection.component_ref,
                   projection.parent_component_local_id,
                   projection.component_local_id, projection.component_name,
                   projection.component_category, projection.component_discipline,
                   projection.floor_name,
                   COALESCE(projection.component_external_id, projection.source_stable_id)
                       AS component_external_id,
                   projection.bounds_min_x, projection.bounds_min_y, projection.bounds_min_z,
                   projection.bounds_max_x, projection.bounds_max_y, projection.bounds_max_z,
                   EXISTS (SELECT 1 FROM visualization_bim_lw_component_projection_rows child
                           WHERE child.artifact_set_id = projection.artifact_set_id
                             AND child.parent_component_local_id = projection.component_local_id)
                       AS has_children
            FROM visualization_bim_lw_component_projection_rows projection
            WHERE projection.artifact_set_id = :artifactSetId
              AND projection.component_ref = :componentRef
            LIMIT 1
            """, Map.of("artifactSetId", artifactSetId, "componentRef", componentRef),
            JdbcBimLwPreviewShareStore::componentRecord).stream().findFirst();
    }

    private ShareRecord requireShare(long id) {
        return jdbc.query(shareSelect() + " WHERE share.id = :id", Map.of("id", id),
            JdbcBimLwPreviewShareStore::shareRecord).stream().findFirst().orElseThrow();
    }

    private static String shareSelect() {
        return """
            SELECT share.*, artifact.ready_at
            FROM visualization_bim_lw_preview_shares share
            JOIN visualization_bim_lw_artifact_sets artifact
              ON artifact.id = share.artifact_set_id
            """;
    }

    private static ShareRecord shareRecord(ResultSet rs, int rowNum) throws SQLException {
        FixedReadyTarget target = new FixedReadyTarget(
            rs.getLong("project_id"), rs.getLong("model_id"), rs.getLong("file_id"),
            rs.getLong("revision_id"), rs.getLong("source_object_version_id"),
            rs.getLong("artifact_set_id"), rs.getString("artifact_set_digest"),
            rs.getString("model_name"), rs.getString("version_label"), "IFC",
            ReadinessLevel.valueOf(rs.getString("readiness_level")),
            instant(rs, "ready_at"), 0L
        );
        return new ShareRecord(
            rs.getLong("id"), rs.getString("share_handle"),
            rs.getString("share_token_hash"), target, rs.getString("status"),
            rs.getLong("created_by"), instant(rs, "expires_at"),
            instant(rs, "created_at"), rs.getLong("row_version")
        );
    }

    private static FixedReadyTarget fixedTarget(
        ResultSet rs,
        ReadinessLevel readiness
    ) throws SQLException {
        return new FixedReadyTarget(
            rs.getLong("project_id"), rs.getLong("model_id"), rs.getLong("file_id"),
            rs.getLong("revision_id"), rs.getLong("source_object_version_id"),
            rs.getLong("artifact_set_id"), rs.getString("artifact_set_digest"),
            rs.getString("model_name"), versionLabel(rs.getString("version_label"), 1),
            rs.getString("source_format"), readiness, instant(rs, "ready_at"),
            rs.getLong("pointer_epoch")
        );
    }

    private static ComponentRecord componentRecord(ResultSet rs, int rowNum)
        throws SQLException {
        return new ComponentRecord(
            rs.getLong("id"), rs.getString("component_ref"),
            rs.getString("parent_component_local_id"), rs.getString("component_local_id"),
            first(rs.getString("component_name"), rs.getString("component_local_id")),
            rs.getString("component_category"), rs.getString("component_discipline"),
            rs.getString("floor_name"), rs.getString("component_external_id"),
            nullableDouble(rs, "bounds_min_x"), nullableDouble(rs, "bounds_min_y"),
            nullableDouble(rs, "bounds_min_z"), nullableDouble(rs, "bounds_max_x"),
            nullableDouble(rs, "bounds_max_y"), nullableDouble(rs, "bounds_max_z"),
            rs.getBoolean("has_children")
        );
    }

    private static MapSqlParameterSource targetParams(FixedReadyTarget target) {
        return new MapSqlParameterSource()
            .addValue("projectId", target.projectId())
            .addValue("modelId", target.modelId())
            .addValue("fileId", target.fileId())
            .addValue("revisionId", target.revisionId())
            .addValue("sourceObjectVersionId", target.sourceObjectVersionId())
            .addValue("artifactSetId", target.artifactSetId())
            .addValue("artifactSetDigest", target.artifactSetDigest())
            .addValue("versionLabel", target.versionLabel())
            .addValue("modelName", target.modelName());
    }

    private static String versionLabel(String value, int index) {
        return value == null || value.isBlank() ? "V" + index : value.trim();
    }

    private static String requireReference(String value, String prefix) {
        if (value == null || value.isBlank()) {
            throw modelNotFound();
        }
        String reference = value.trim();
        if (reference.matches("[1-9][0-9]{0,18}")) {
            return reference;
        }
        if (!reference.matches(java.util.regex.Pattern.quote(prefix) + "[0-9a-f]{64}")) {
            throw modelNotFound();
        }
        return reference;
    }

    private static Long numeric(String value) {
        if (!value.matches("[1-9][0-9]{0,18}")) {
            return null;
        }
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException exception) {
            throw modelNotFound();
        }
    }

    private static BusinessException modelNotFound() {
        return new BusinessException(
            "BIM_LW_PREVIEW_MODEL_NOT_FOUND",
            "模型不存在或无权访问。",
            HttpStatus.NOT_FOUND
        );
    }

    private static String first(String first, String fallback) {
        return first == null || first.isBlank() ? fallback : first;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Double nullableDouble(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    private static BusinessException concurrentChange() {
        return new BusinessException(
            "BIM_LW_PREVIEW_SHARE_CONFLICT",
            "分享状态已变化，请刷新后重试。",
            HttpStatus.CONFLICT
        );
    }
}
