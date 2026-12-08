package com.zhuoyu.delivery.visualization.bimlw.viewer;

import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCode;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class JdbcBimLwV2ViewerStore implements BimLwV2ViewerStore {

    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public JdbcBimLwV2ViewerStore(
        NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager transactionManager
    ) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Override
    public ReadyTarget requireReady(long projectId, long modelId, long revisionId) {
        return readReady(projectId, modelId, revisionId, true);
    }

    @Override
    public ReadyTarget peekReady(long projectId, long modelId, long revisionId) {
        return readReady(projectId, modelId, revisionId, false);
    }

    private ReadyTarget readReady(
        long projectId,
        long modelId,
        long revisionId,
        boolean lock
    ) {
        try {
            return jdbc.queryForObject("""
                SELECT pointer.project_id,
                       pointer.model_id,
                       pointer.file_id,
                       pointer.revision_id,
                       pointer.source_object_version_id,
                       pointer.current_artifact_set_id,
                       artifact.artifact_set_digest,
                       pointer.pointer_epoch
                FROM visualization_bim_lw_ready_pointers pointer
                JOIN visualization_bim_lw_artifact_sets artifact
                  ON artifact.id = pointer.current_artifact_set_id
                 AND artifact.project_id = pointer.project_id
                 AND artifact.model_id = pointer.model_id
                 AND artifact.file_id = pointer.file_id
                 AND artifact.revision_id = pointer.revision_id
                 AND artifact.source_object_version_id = pointer.source_object_version_id
                 AND artifact.desired_profile = pointer.desired_profile
                 AND artifact.status = 'READY'
                 AND artifact.ready_at IS NOT NULL
                JOIN visualization_bim_lw_jobs job
                  ON job.id = artifact.job_id
                 AND job.project_id = pointer.project_id
                 AND job.model_id = pointer.model_id
                 AND job.file_id = pointer.file_id
                 AND job.revision_id = pointer.revision_id
                 AND job.source_object_version_id = pointer.source_object_version_id
                 AND job.desired_profile = pointer.desired_profile
                 AND job.target_generation = pointer.current_target_generation
                 AND job.status = 'READY'
                JOIN data_model_integrations model
                  ON model.project_id = pointer.project_id
                 AND model.id = pointer.model_id
                 AND model.model_file_id = pointer.file_id
                 AND model.published_revision_id = pointer.revision_id
                 AND model.deleted = 0
                 AND model.archived_at IS NULL
                JOIN data_file_resources file
                  ON file.project_id = pointer.project_id
                 AND file.id = pointer.file_id
                 AND file.current_revision_id = pointer.revision_id
                 AND file.deleted = 0
                 AND file.delete_token = 0
                 AND file.logical_quarantine_record_id IS NULL
                 AND UPPER(COALESCE(file.process_status, 'ACTIVE')) NOT IN (
                     'ARCHIVED', 'QUARANTINED', 'DELETED',
                     'DELETE_REQUESTED', 'PENDING_DELETE'
                 )
                 AND file.source_state = 'SOURCE_ACTIVE'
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
                 AND binding.current_read = 1
                 AND binding.retired_at IS NULL
                JOIN data_file_object_versions source_version
                  ON source_version.file_id = pointer.file_id
                 AND source_version.id = pointer.source_object_version_id
                 AND source_version.active = 1
                 AND source_version.deleted = 0
                 AND source_version.storage_state = 'OBJECT_STORED'
                 AND source_version.checksum = job.source_checksum
                 AND source_version.size_bytes = job.source_size_bytes
                JOIN data_storage_objects manifest_object
                  ON manifest_object.id = artifact.manifest_storage_object_id
                 AND manifest_object.deleted = 0
                 AND manifest_object.storage_state = 'OBJECT_STORED'
                 AND manifest_object.checksum = artifact.manifest_checksum
                 AND manifest_object.size_bytes = artifact.manifest_size_bytes
                JOIN visualization_bim_lw_component_projection_headers projection
                  ON projection.artifact_set_id = artifact.id
                 AND projection.status = 'COMPLETE'
                 AND projection.completed_at IS NOT NULL
                 AND projection.artifact_set_digest = artifact.artifact_set_digest
                 AND projection.row_count = (
                     SELECT COUNT(*)
                     FROM visualization_bim_lw_component_projection_rows row_item
                     WHERE row_item.artifact_set_id = artifact.id
                 )
                WHERE pointer.project_id = :projectId
                  AND pointer.model_id = :modelId
                  AND pointer.revision_id = :revisionId
                  AND pointer.desired_profile = 'BIM_VIEW'
                  AND pointer.readiness_level = 'VISUAL'
                  AND (
                      SELECT COUNT(*)
                      FROM visualization_bim_lw_artifact_slots slot
                      JOIN data_storage_objects slot_object
                        ON slot_object.id = slot.storage_object_id
                       AND slot_object.deleted = 0
                       AND slot_object.storage_state = 'OBJECT_STORED'
                       AND slot_object.checksum = slot.checksum
                       AND slot_object.size_bytes = slot.size_bytes
                      WHERE slot.artifact_set_id = artifact.id
                        AND slot.verification_status = 'VERIFIED'
                        AND slot.verified_at IS NOT NULL
                  ) = 8
                  AND projection.component_index_digest = (
                      SELECT slot.checksum
                      FROM visualization_bim_lw_artifact_slots slot
                      WHERE slot.artifact_set_id = artifact.id
                        AND slot.slot_code = 'COMPONENT_INDEX'
                        AND slot.verification_status = 'VERIFIED'
                  )
                  AND projection.properties_digest = (
                      SELECT slot.checksum
                      FROM visualization_bim_lw_artifact_slots slot
                      WHERE slot.artifact_set_id = artifact.id
                        AND slot.slot_code = 'PROPERTIES'
                        AND slot.verification_status = 'VERIFIED'
                  )
                  AND projection.relations_digest = (
                      SELECT slot.checksum
                      FROM visualization_bim_lw_artifact_slots slot
                      WHERE slot.artifact_set_id = artifact.id
                        AND slot.slot_code = 'RELATIONS'
                        AND slot.verification_status = 'VERIFIED'
                  )
                """ + (lock ? " FOR SHARE" : ""), Map.of(
                    "projectId", projectId,
                    "modelId", modelId,
                    "revisionId", revisionId
                ), (rs, rowNum) -> new ReadyTarget(
                    rs.getLong("project_id"),
                    rs.getLong("model_id"),
                    rs.getLong("file_id"),
                    rs.getLong("revision_id"),
                    rs.getLong("source_object_version_id"),
                    rs.getLong("current_artifact_set_id"),
                    rs.getString("artifact_set_digest"),
                    rs.getLong("pointer_epoch")
                ));
        } catch (EmptyResultDataAccessException exception) {
            throw new BusinessException(
                "BIM_LW_VIEWER_NOT_READY",
                "当前模型尚无完整可用的轻量化版本",
                HttpStatus.PRECONDITION_FAILED
            );
        }
    }

    @Override
    public List<ReadyModelRecord> listReadyModels(
        long projectId,
        long afterModelId,
        int limit
    ) {
        return jdbc.query(readyModelCatalogSql() + """
            AND pointer.model_id > :afterModelId
            ORDER BY pointer.model_id
            LIMIT :limit
            """, Map.of(
                "projectId", projectId,
                "afterModelId", afterModelId,
                "limit", limit
            ), (rs, rowNum) -> new ReadyModelRecord(
                rs.getLong("model_id"),
                rs.getLong("revision_id"),
                rs.getString("model_name"),
                rs.getString("version_label"),
                rs.getString("original_name"),
                rs.getLong("component_count"),
                rs.getString("artifact_set_digest"),
                rs.getTimestamp("ready_at").toInstant()
            ));
    }

    @Override
    public long countReadyModels(long projectId) {
        Long count = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM (
            """ + readyModelCatalogSql() + """
            ) ready_models
            """, Map.of("projectId", projectId), Long.class);
        return count == null ? 0L : count;
    }

    private static String readyModelCatalogSql() {
        return """
            SELECT pointer.model_id,
                   pointer.revision_id,
                   model.name AS model_name,
                   revision.version_label,
                   revision.original_name,
                   projection.row_count AS component_count,
                   artifact.artifact_set_digest,
                   artifact.ready_at
            """ + READY_MODEL_FROM;
    }

    // The file browser must use the same complete, fixed READY target as the Viewer catalog.
    public static String readyFilePageSql() {
        return """
            SELECT selected.asset_uuid, selected.revision_id, workspace.namespace_key,
                   workspace.storage_mode, selected.file_kind, selected.name, selected.mime_type
            FROM (
                SELECT pointer.project_id, file.asset_uuid, pointer.revision_id, file.file_kind,
                       COALESCE(NULLIF(revision.original_name,''),file.original_name) AS name,
                       COALESCE(NULLIF(revision.mime_type,''),file.mime_type) AS mime_type
            """ + READY_MODEL_FROM + """
                AND file.asset_uuid IN (:assetUuids)
                AND file.process_status='PROCESSED'
                AND model.delete_token=0 AND source_version.delete_token=0
                AND revision.size_bytes>0 AND revision.size_bytes=source_version.size_bytes
                AND LOWER(revision.checksum) REGEXP '^[0-9a-f]{64}$'
                AND LOWER(revision.checksum)=LOWER(source_version.checksum)
                AND EXISTS (
                    SELECT 1 FROM data_storage_objects src WHERE src.id=source_version.storage_object_id
                      AND src.deleted=0 AND src.delete_token=0 AND src.provider='MINIO'
                      AND src.storage_state='OBJECT_STORED' AND src.size_bytes=revision.size_bytes
                      AND LOWER(src.checksum)=LOWER(revision.checksum)
                )
                AND NOT EXISTS (
                    SELECT 1 FROM data_model_integrations other WHERE other.project_id=file.project_id
                      AND other.model_file_id=file.id AND other.published_revision_id=revision.id
                      AND other.deleted=0 AND other.delete_token=0 AND other.archived_at IS NULL AND other.id<>model.id
                )
                AND NOT EXISTS (
                    SELECT 1 FROM data_file_revision_objects other WHERE other.project_id=file.project_id
                      AND other.file_id=file.id AND other.revision_id=revision.id
                      AND other.current_read=1 AND other.retired_at IS NULL AND other.id<>binding.id
                )
            ) selected
            JOIN data_project_storage_workspaces workspace ON workspace.project_id=selected.project_id
                AND workspace.deleted=0 AND workspace.delete_token=0
            GROUP BY selected.asset_uuid, selected.revision_id, workspace.namespace_key, workspace.storage_mode,
                     selected.file_kind, selected.name, selected.mime_type
            HAVING COUNT(*)=1
            """;
    }

    private static final String READY_MODEL_FROM = """
            FROM visualization_bim_lw_ready_pointers pointer
            JOIN visualization_bim_lw_artifact_sets artifact
              ON artifact.id = pointer.current_artifact_set_id
             AND artifact.project_id = pointer.project_id
             AND artifact.model_id = pointer.model_id
             AND artifact.file_id = pointer.file_id
             AND artifact.revision_id = pointer.revision_id
             AND artifact.source_object_version_id = pointer.source_object_version_id
             AND artifact.desired_profile = pointer.desired_profile
             AND artifact.status = 'READY'
             AND artifact.ready_at IS NOT NULL
            JOIN visualization_bim_lw_jobs job
              ON job.id = artifact.job_id
             AND job.project_id = pointer.project_id
             AND job.model_id = pointer.model_id
             AND job.file_id = pointer.file_id
             AND job.revision_id = pointer.revision_id
             AND job.source_object_version_id = pointer.source_object_version_id
             AND job.desired_profile = pointer.desired_profile
             AND job.target_generation = pointer.current_target_generation
             AND job.status = 'READY'
            JOIN data_model_integrations model
              ON model.project_id = pointer.project_id
             AND model.id = pointer.model_id
             AND model.model_file_id = pointer.file_id
             AND model.published_revision_id = pointer.revision_id
             AND model.deleted = 0
             AND model.archived_at IS NULL
            JOIN data_file_resources file
              ON file.project_id = pointer.project_id
             AND file.id = pointer.file_id
             AND file.current_revision_id = pointer.revision_id
             AND file.deleted = 0
             AND file.delete_token = 0
             AND file.logical_quarantine_record_id IS NULL
             AND UPPER(COALESCE(file.process_status, 'ACTIVE')) NOT IN (
                 'ARCHIVED', 'QUARANTINED', 'DELETED',
                 'DELETE_REQUESTED', 'PENDING_DELETE'
             )
             AND file.source_state = 'SOURCE_ACTIVE'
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
             AND binding.current_read = 1
             AND binding.retired_at IS NULL
            JOIN data_file_object_versions source_version
              ON source_version.file_id = pointer.file_id
             AND source_version.id = pointer.source_object_version_id
             AND source_version.active = 1
             AND source_version.deleted = 0
             AND source_version.storage_state = 'OBJECT_STORED'
             AND source_version.checksum = job.source_checksum
             AND source_version.size_bytes = job.source_size_bytes
            JOIN data_storage_objects manifest_object
              ON manifest_object.id = artifact.manifest_storage_object_id
             AND manifest_object.deleted = 0
             AND manifest_object.storage_state = 'OBJECT_STORED'
             AND manifest_object.checksum = artifact.manifest_checksum
             AND manifest_object.size_bytes = artifact.manifest_size_bytes
            JOIN visualization_bim_lw_component_projection_headers projection
              ON projection.artifact_set_id = artifact.id
             AND projection.status = 'COMPLETE'
             AND projection.completed_at IS NOT NULL
             AND projection.artifact_set_digest = artifact.artifact_set_digest
             AND projection.row_count = (
                 SELECT COUNT(*)
                 FROM visualization_bim_lw_component_projection_rows row_item
                 WHERE row_item.artifact_set_id = artifact.id
             )
            WHERE pointer.project_id = :projectId
              AND pointer.desired_profile = 'BIM_VIEW'
              AND pointer.readiness_level = 'VISUAL'
              AND (
                  SELECT COUNT(*)
                  FROM visualization_bim_lw_artifact_slots slot
                  JOIN data_storage_objects slot_object
                    ON slot_object.id = slot.storage_object_id
                   AND slot_object.deleted = 0
                   AND slot_object.storage_state = 'OBJECT_STORED'
                   AND slot_object.checksum = slot.checksum
                   AND slot_object.size_bytes = slot.size_bytes
                  WHERE slot.artifact_set_id = artifact.id
                    AND slot.verification_status = 'VERIFIED'
                    AND slot.verified_at IS NOT NULL
              ) = 8
              AND projection.component_index_digest = (
                  SELECT slot.checksum
                  FROM visualization_bim_lw_artifact_slots slot
                  WHERE slot.artifact_set_id = artifact.id
                    AND slot.slot_code = 'COMPONENT_INDEX'
                    AND slot.verification_status = 'VERIFIED'
              )
              AND projection.properties_digest = (
                  SELECT slot.checksum
                  FROM visualization_bim_lw_artifact_slots slot
                  WHERE slot.artifact_set_id = artifact.id
                    AND slot.slot_code = 'PROPERTIES'
                    AND slot.verification_status = 'VERIFIED'
              )
              AND projection.relations_digest = (
                  SELECT slot.checksum
                  FROM visualization_bim_lw_artifact_slots slot
                  WHERE slot.artifact_set_id = artifact.id
                    AND slot.slot_code = 'RELATIONS'
                    AND slot.verification_status = 'VERIFIED'
              )
            """;

    @Override
    public List<ArtifactRecord> listArtifacts(long artifactSetId) {
        return jdbc.query("""
            SELECT slot.storage_object_id,
                   object.object_version AS storage_object_version_id,
                   slot.slot_code AS artifact_code,
                   slot.content_type,
                   slot.size_bytes,
                   slot.checksum
            FROM visualization_bim_lw_artifact_slots slot
            JOIN data_storage_objects object
              ON object.id = slot.storage_object_id
             AND object.deleted = 0
             AND object.storage_state = 'OBJECT_STORED'
             AND object.size_bytes = slot.size_bytes
             AND object.checksum = slot.checksum
            WHERE slot.artifact_set_id = :artifactSetId
              AND slot.verification_status = 'VERIFIED'
              AND slot.verified_at IS NOT NULL
            UNION ALL
            SELECT artifact.manifest_storage_object_id,
                   object.object_version AS storage_object_version_id,
                   'MANIFEST' AS artifact_code,
                   artifact.manifest_content_type,
                   artifact.manifest_size_bytes,
                   artifact.manifest_checksum
            FROM visualization_bim_lw_artifact_sets artifact
            JOIN data_storage_objects object
              ON object.id = artifact.manifest_storage_object_id
             AND object.deleted = 0
             AND object.storage_state = 'OBJECT_STORED'
             AND object.size_bytes = artifact.manifest_size_bytes
             AND object.checksum = artifact.manifest_checksum
            WHERE artifact.id = :artifactSetId
              AND artifact.status = 'READY'
              AND artifact.ready_at IS NOT NULL
            """, Map.of("artifactSetId", artifactSetId), (rs, rowNum) ->
            new ArtifactRecord(
                rs.getLong("storage_object_id"),
                rs.getString("storage_object_version_id"),
                ViewerArtifactCode.valueOf(rs.getString("artifact_code")),
                rs.getString("content_type"),
                rs.getLong("size_bytes"),
                rs.getString("checksum")
            )
        );
    }

    @Override
    public ComponentProjectionPage listComponents(
        long artifactSetId,
        long afterRowId,
        int pageSize,
        String normalizedSearch
    ) {
        String projectionVersion = jdbc.queryForObject("""
            SELECT projection_version
            FROM visualization_bim_lw_component_projection_headers
            WHERE artifact_set_id = :artifactSetId
              AND status = 'COMPLETE'
              AND completed_at IS NOT NULL
            """, Map.of("artifactSetId", artifactSetId), String.class);
        String searchLike = "%" + normalizedSearch
            .replace("!", "!!")
            .replace("%", "!%")
            .replace("_", "!_") + "%";
        Map<String, Object> parameters = Map.of(
            "artifactSetId", artifactSetId,
            "afterRowId", afterRowId,
            "limit", pageSize + 1,
            "search", normalizedSearch,
            "searchLike", searchLike
        );
        List<ComponentProjectionRow> fetched = jdbc.query("""
            SELECT projection.id,
                   projection.component_local_id,
                   projection.source_stable_id,
                   projection.component_name,
                   projection.component_category,
                   projection.component_type,
                   projection.floor_name,
                   projection.mapping_status,
                   identity.component_uuid,
                   identity.component_local_code
            FROM visualization_bim_lw_component_projection_rows projection
            LEFT JOIN visualization_bim_lw_component_identities identity
              ON identity.id = projection.component_identity_id
             AND identity.project_id = projection.project_id
             AND identity.model_id = projection.model_id
             AND identity.file_id = projection.file_id
             AND identity.status = 'ACTIVE'
            WHERE projection.artifact_set_id = :artifactSetId
              AND projection.id > :afterRowId
              AND (
                    :search = ''
                    OR LOWER(COALESCE(projection.component_name, '')) LIKE :searchLike ESCAPE '!'
                    OR LOWER(COALESCE(projection.component_category, '')) LIKE :searchLike ESCAPE '!'
                    OR LOWER(COALESCE(projection.component_type, '')) LIKE :searchLike ESCAPE '!'
                    OR LOWER(COALESCE(projection.floor_name, '')) LIKE :searchLike ESCAPE '!'
                    OR LOWER(projection.component_local_id) LIKE :searchLike ESCAPE '!'
                    OR LOWER(COALESCE(projection.source_stable_id, '')) LIKE :searchLike ESCAPE '!'
                  )
            ORDER BY projection.id
            LIMIT :limit
            """, parameters, (rs, rowNum) -> new ComponentProjectionRow(
                rs.getLong("id"),
                rs.getString("component_local_id"),
                rs.getString("source_stable_id"),
                rs.getString("component_name"),
                rs.getString("component_category"),
                rs.getString("component_type"),
                rs.getString("floor_name"),
                rs.getString("mapping_status"),
                rs.getString("component_uuid"),
                rs.getString("component_local_code")
            ));
        long total = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM visualization_bim_lw_component_projection_rows projection
            WHERE projection.artifact_set_id = :artifactSetId
              AND (
                    :search = ''
                    OR LOWER(COALESCE(projection.component_name, '')) LIKE :searchLike ESCAPE '!'
                    OR LOWER(COALESCE(projection.component_category, '')) LIKE :searchLike ESCAPE '!'
                    OR LOWER(COALESCE(projection.component_type, '')) LIKE :searchLike ESCAPE '!'
                    OR LOWER(COALESCE(projection.floor_name, '')) LIKE :searchLike ESCAPE '!'
                    OR LOWER(projection.component_local_id) LIKE :searchLike ESCAPE '!'
                    OR LOWER(COALESCE(projection.source_stable_id, '')) LIKE :searchLike ESCAPE '!'
                  )
            """, parameters, Long.class);
        boolean hasMore = fetched.size() > pageSize;
        List<ComponentProjectionRow> rows = new ArrayList<>(
            fetched.subList(0, Math.min(pageSize, fetched.size()))
        );
        return new ComponentProjectionPage(
            projectionVersion,
            List.copyOf(rows),
            hasMore,
            total
        );
    }

    @Override
    public void createLaunch(LaunchRecord launch) {
        jdbc.update("""
            INSERT INTO visualization_bim_lw_viewer_launches (
                launch_code_hash, user_id, account_auth_version, surface,
                project_id, model_id, file_id, revision_id,
                source_object_version_id, artifact_set_id,
                artifact_set_digest, pointer_epoch, expires_at
            ) VALUES (
                :launchCodeHash, :userId, :accountAuthVersion, :surface,
                :projectId, :modelId, :fileId, :revisionId,
                :sourceObjectVersionId, :artifactSetId,
                :artifactSetDigest, :pointerEpoch, :expiresAt
            )
            """, launchParameters(launch));
    }

    @Override
    public SessionRecord consumeLaunch(
        String launchCodeHash,
        long userId,
        long projectId,
        BimLwV2ViewerSurface surface,
        Instant now,
        String sessionHandleHash,
        Instant sessionExpiresAt
    ) {
        return transactions.execute(status -> {
            LockedLaunch launch = lockLaunch(launchCodeHash);
            if (launch.userId() != userId
                || launch.projectId() != projectId
                || launch.surface() != surface
                || !"ACTIVE".equals(launch.status())
                || !launch.expiresAt().isAfter(now)) {
                throw invalidLaunch();
            }
            int consumed = jdbc.update("""
                UPDATE visualization_bim_lw_viewer_launches
                SET status = 'CONSUMED',
                    consumed_at = :now,
                    row_version = row_version + 1
                WHERE id = :id
                  AND status = 'ACTIVE'
                  AND row_version = :rowVersion
                """, Map.of(
                    "now", Timestamp.from(now),
                    "id", launch.id(),
                    "rowVersion", launch.rowVersion()
                ));
            if (consumed != 1) {
                throw invalidLaunch();
            }
            GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
            MapSqlParameterSource parameters = new MapSqlParameterSource()
                .addValue("launchId", launch.id())
                .addValue("sessionHandleHash", sessionHandleHash)
                .addValue("userId", launch.userId())
                .addValue("accountAuthVersion", launch.accountAuthVersion())
                .addValue("surface", launch.surface().name())
                .addValue("projectId", launch.projectId())
                .addValue("modelId", launch.modelId())
                .addValue("fileId", launch.fileId())
                .addValue("revisionId", launch.revisionId())
                .addValue("sourceObjectVersionId", launch.sourceObjectVersionId())
                .addValue("artifactSetId", launch.artifactSetId())
                .addValue("artifactSetDigest", launch.artifactSetDigest())
                .addValue("pointerEpoch", launch.pointerEpoch())
                .addValue("expiresAt", Timestamp.from(sessionExpiresAt));
            jdbc.update("""
                INSERT INTO visualization_bim_lw_viewer_sessions (
                    launch_id, session_handle_hash,
                    user_id, account_auth_version, surface,
                    project_id, model_id, file_id, revision_id,
                    source_object_version_id, artifact_set_id,
                    artifact_set_digest, pointer_epoch, expires_at
                ) VALUES (
                    :launchId, :sessionHandleHash,
                    :userId, :accountAuthVersion, :surface,
                    :projectId, :modelId, :fileId, :revisionId,
                    :sourceObjectVersionId, :artifactSetId,
                    :artifactSetDigest, :pointerEpoch, :expiresAt
                )
                """, parameters, keyHolder, new String[] { "id" });
            Number id = keyHolder.getKey();
            if (id == null) {
                throw new IllegalStateException("viewer session id was not generated");
            }
            return launch.toSession(id.longValue(), sessionExpiresAt);
        });
    }

    @Override
    public SessionRecord requireSession(
        String sessionHandleHash,
        long userId,
        long projectId,
        BimLwV2ViewerSurface surface,
        Instant now
    ) {
        try {
            return jdbc.queryForObject("""
                SELECT id, user_id, account_auth_version, surface,
                       project_id, model_id, file_id, revision_id,
                       source_object_version_id, artifact_set_id,
                       artifact_set_digest, pointer_epoch, expires_at
                FROM visualization_bim_lw_viewer_sessions
                WHERE session_handle_hash = :sessionHandleHash
                  AND user_id = :userId
                  AND project_id = :projectId
                  AND surface = :surface
                  AND status = 'ACTIVE'
                  AND expires_at > :now
                """, Map.of(
                    "sessionHandleHash", sessionHandleHash,
                    "userId", userId,
                    "projectId", projectId,
                    "surface", surface.name(),
                    "now", Timestamp.from(now)
                ), (rs, rowNum) -> sessionRecord(rs)
            );
        } catch (EmptyResultDataAccessException exception) {
            throw invalidSession();
        }
    }

    @Override
    public SessionRecord requireSessionByHandle(
        String sessionHandleHash,
        long projectId,
        BimLwV2ViewerSurface surface,
        Instant now
    ) {
        try {
            return jdbc.queryForObject("""
                SELECT id, user_id, account_auth_version, surface,
                       project_id, model_id, file_id, revision_id,
                       source_object_version_id, artifact_set_id,
                       artifact_set_digest, pointer_epoch, expires_at
                FROM visualization_bim_lw_viewer_sessions
                WHERE session_handle_hash = :sessionHandleHash
                  AND project_id = :projectId
                  AND surface = :surface
                  AND status = 'ACTIVE'
                  AND expires_at > :now
                """, Map.of(
                    "sessionHandleHash", sessionHandleHash,
                    "projectId", projectId,
                    "surface", surface.name(),
                    "now", Timestamp.from(now)
                ), (rs, rowNum) -> sessionRecord(rs)
            );
        } catch (EmptyResultDataAccessException exception) {
            throw invalidSession();
        }
    }

    private LockedLaunch lockLaunch(String launchCodeHash) {
        try {
            return jdbc.queryForObject("""
                SELECT id, user_id, account_auth_version, surface,
                       project_id, model_id, file_id, revision_id,
                       source_object_version_id, artifact_set_id,
                       artifact_set_digest, pointer_epoch,
                       status, row_version, expires_at
                FROM visualization_bim_lw_viewer_launches
                WHERE launch_code_hash = :launchCodeHash
                FOR UPDATE
                """, Map.of("launchCodeHash", launchCodeHash), (rs, rowNum) ->
                new LockedLaunch(
                    rs.getLong("id"),
                    rs.getLong("user_id"),
                    rs.getLong("account_auth_version"),
                    BimLwV2ViewerSurface.valueOf(rs.getString("surface")),
                    rs.getLong("project_id"),
                    rs.getLong("model_id"),
                    rs.getLong("file_id"),
                    rs.getLong("revision_id"),
                    rs.getLong("source_object_version_id"),
                    rs.getLong("artifact_set_id"),
                    rs.getString("artifact_set_digest"),
                    rs.getLong("pointer_epoch"),
                    rs.getString("status"),
                    rs.getLong("row_version"),
                    rs.getTimestamp("expires_at").toInstant()
                ));
        } catch (EmptyResultDataAccessException exception) {
            throw invalidLaunch();
        }
    }

    private static MapSqlParameterSource launchParameters(LaunchRecord launch) {
        return new MapSqlParameterSource()
            .addValue("launchCodeHash", launch.launchCodeHash())
            .addValue("userId", launch.userId())
            .addValue("accountAuthVersion", launch.accountAuthVersion())
            .addValue("surface", launch.surface().name())
            .addValue("projectId", launch.projectId())
            .addValue("modelId", launch.modelId())
            .addValue("fileId", launch.fileId())
            .addValue("revisionId", launch.revisionId())
            .addValue("sourceObjectVersionId", launch.sourceObjectVersionId())
            .addValue("artifactSetId", launch.artifactSetId())
            .addValue("artifactSetDigest", launch.artifactSetDigest())
            .addValue("pointerEpoch", launch.pointerEpoch())
            .addValue("expiresAt", Timestamp.from(launch.expiresAt()));
    }

    private static SessionRecord sessionRecord(java.sql.ResultSet rs)
        throws java.sql.SQLException {
        return new SessionRecord(
            rs.getLong("id"),
            rs.getLong("user_id"),
            rs.getLong("account_auth_version"),
            BimLwV2ViewerSurface.valueOf(rs.getString("surface")),
            rs.getLong("project_id"),
            rs.getLong("model_id"),
            rs.getLong("file_id"),
            rs.getLong("revision_id"),
            rs.getLong("source_object_version_id"),
            rs.getLong("artifact_set_id"),
            rs.getString("artifact_set_digest"),
            rs.getLong("pointer_epoch"),
            rs.getTimestamp("expires_at").toInstant()
        );
    }

    private static BusinessException invalidLaunch() {
        return new BusinessException(
            "BIM_LW_VIEWER_LAUNCH_INVALID",
            "轻量化查看入口已失效，请重新进入",
            HttpStatus.UNAUTHORIZED
        );
    }

    private static BusinessException invalidSession() {
        return new BusinessException(
            "BIM_LW_VIEWER_SESSION_INVALID",
            "轻量化查看会话已失效，请重新进入",
            HttpStatus.UNAUTHORIZED
        );
    }

    private record LockedLaunch(
        long id,
        long userId,
        long accountAuthVersion,
        BimLwV2ViewerSurface surface,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceObjectVersionId,
        long artifactSetId,
        String artifactSetDigest,
        long pointerEpoch,
        String status,
        long rowVersion,
        Instant expiresAt
    ) {
        private SessionRecord toSession(long sessionId, Instant expiresAt) {
            return new SessionRecord(
                sessionId,
                userId,
                accountAuthVersion,
                surface,
                projectId,
                modelId,
                fileId,
                revisionId,
                sourceObjectVersionId,
                artifactSetId,
                artifactSetDigest,
                pointerEpoch,
                expiresAt
            );
        }
    }
}
