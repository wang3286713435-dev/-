package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessTargetGateway;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.datasteward.nas.initialization.CurrentNasFileEligibility;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class DataHubUnifiedFileAccessTargetGatewayAdapter
    implements UnifiedFileAccessTargetGateway {

    private static final String ACTIVE_FILE = """
        f.project_id = :projectId
        AND f.asset_uuid = :assetUuid
        AND f.deleted = 0
        AND f.delete_token = 0
        AND UPPER(COALESCE(f.process_status, 'ACTIVE')) NOT IN (
            'QUARANTINED', 'DELETED', 'DELETE_REQUESTED', 'PENDING_DELETE'
        )
        AND f.logical_quarantine_record_id IS NULL
        """;

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final UnifiedFileOpaqueCodec codec;

    public DataHubUnifiedFileAccessTargetGatewayAdapter(
        NamedParameterJdbcTemplate jdbcTemplate,
        UnifiedFileOpaqueCodec codec
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.codec = codec;
    }

    @Override
    public ResolvedTarget resolveCurrent(Long projectId, String fileId) {
        Workspace workspace = requireWorkspace(projectId);
        String assetUuid = requireAssetUuid(fileId, workspace);
        return resolveCurrent(projectId, fileId, assetUuid, workspace);
    }

    public long resolveRegisteredNasFile(Long projectId, String fileId) {
        Workspace workspace = requireWorkspace(projectId);
        String assetUuid = requireAssetUuid(fileId, workspace);
        List<Long> rows = jdbcTemplate.queryForList(
            "SELECT f.id FROM data_file_resources f WHERE " + ACTIVE_FILE
                + " AND (" + CurrentNasFileEligibility.SQL + ") LIMIT 2",
            new MapSqlParameterSource("projectId", projectId).addValue("assetUuid", assetUuid),
            Long.class
        );
        if (rows.size() != 1 || !positive(rows.getFirst())) {
            throw resourceNotFound();
        }
        return rows.getFirst();
    }

    @Override
    public ResolvedTarget resolveCurrentInternal(Long projectId, Long internalFileId) {
        if (!positive(internalFileId)) {
            throw resourceNotFound();
        }
        Workspace workspace = requireWorkspace(projectId);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
            SELECT f.asset_uuid
            FROM data_file_resources f
            WHERE f.project_id = :projectId
              AND f.id = :fileId
              AND f.deleted = 0
              AND f.delete_token = 0
              AND UPPER(COALESCE(f.process_status, 'ACTIVE')) NOT IN (
                  'QUARANTINED', 'DELETED', 'DELETE_REQUESTED', 'PENDING_DELETE'
              )
              AND f.logical_quarantine_record_id IS NULL
            LIMIT 2
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", internalFileId));
        if (rows.size() != 1) {
            throw resourceNotFound();
        }
        String assetUuid = textValue(rows.getFirst().get("asset_uuid"));
        if (assetUuid == null) {
            throw resourceNotFound();
        }
        String fileId = codec.fileHandle(assetUuid, workspace.identityMode());
        return resolveCurrent(projectId, fileId, assetUuid, workspace);
    }

    private ResolvedTarget resolveCurrent(
        Long projectId,
        String fileId,
        String assetUuid,
        Workspace workspace
    ) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
            SELECT f.id AS file_id, revision.id AS current_revision_id
            FROM data_file_resources f
            JOIN data_file_revisions revision
              ON revision.project_id = f.project_id
             AND revision.file_id = f.id
             AND revision.id = f.current_revision_id
             AND revision.status = 'READY'
            JOIN data_file_revision_objects binding
              ON binding.project_id = revision.project_id
             AND binding.file_id = revision.file_id
             AND binding.revision_id = revision.id
             AND binding.current_read = 1
             AND binding.retired_at IS NULL
            JOIN data_file_object_versions version
              ON version.id = binding.object_version_id
             AND version.file_id = revision.file_id
             AND version.active = 1
             AND version.deleted = 0
             AND version.delete_token = 0
             AND version.storage_state = 'OBJECT_STORED'
            JOIN data_storage_objects object
              ON object.id = version.storage_object_id
             AND object.deleted = 0
             AND object.delete_token = 0
             AND object.storage_state = 'OBJECT_STORED'
            WHERE %s
              AND LOWER(revision.checksum) = LOWER(version.checksum)
              AND LOWER(version.checksum) = LOWER(object.checksum)
              AND revision.size_bytes = version.size_bytes
              AND version.size_bytes = object.size_bytes
            LIMIT 2
            """.formatted(ACTIVE_FILE), new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("assetUuid", assetUuid));
        if (rows.size() != 1) {
            throw resourceNotFound();
        }
        Long internalFileId = longValue(rows.getFirst().get("file_id"));
        Long internalRevisionId = longValue(rows.getFirst().get("current_revision_id"));
        if (!positive(internalFileId)) {
            throw resourceNotFound();
        }
        String revisionId = internalRevisionId == null
            ? null
            : codec.revisionHandle(
                workspace.namespace(),
                internalRevisionId,
                workspace.identityMode()
            );
        return new ResolvedTarget(
            projectId,
            fileId,
            revisionId,
            internalFileId,
            internalRevisionId
        );
    }

    @Override
    public ResolvedTarget resolveRevision(
        Long projectId,
        String fileId,
        String revisionId
    ) {
        Workspace workspace = requireWorkspace(projectId);
        String assetUuid = requireAssetUuid(fileId, workspace);
        String revisionDigest;
        try {
            revisionDigest = codec.revisionDigest(revisionId, workspace.identityMode());
        } catch (IllegalArgumentException exception) {
            throw invalidContext();
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
            SELECT f.id AS file_id, r.id AS revision_id
            FROM data_file_resources f
            JOIN data_file_revisions r
              ON r.project_id = f.project_id
             AND r.file_id = f.id
             AND r.status = 'READY'
            JOIN data_file_revision_objects binding
              ON binding.project_id = r.project_id
             AND binding.file_id = r.file_id
             AND binding.revision_id = r.id
             AND binding.current_read = 1
             AND binding.retired_at IS NULL
            JOIN data_file_object_versions version
              ON version.id = binding.object_version_id
             AND version.file_id = r.file_id
             AND version.deleted = 0
             AND version.delete_token = 0
             AND version.storage_state = 'OBJECT_STORED'
            JOIN data_storage_objects object
              ON object.id = version.storage_object_id
             AND object.deleted = 0
             AND object.delete_token = 0
             AND object.storage_state = 'OBJECT_STORED'
            WHERE %s
              AND SHA2(CONCAT(:namespaceKey, ':R:', r.id), 256) = :revisionDigest
              AND LOWER(r.checksum) = LOWER(version.checksum)
              AND LOWER(version.checksum) = LOWER(object.checksum)
              AND r.size_bytes = version.size_bytes
              AND version.size_bytes = object.size_bytes
            LIMIT 2
            """.formatted(ACTIVE_FILE), new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("assetUuid", assetUuid)
            .addValue("namespaceKey", workspace.namespace())
            .addValue("revisionDigest", revisionDigest));
        if (rows.size() != 1) {
            throw resourceNotFound();
        }
        Long internalFileId = longValue(rows.getFirst().get("file_id"));
        Long internalRevisionId = longValue(rows.getFirst().get("revision_id"));
        if (!positive(internalFileId) || !positive(internalRevisionId)) {
            throw resourceNotFound();
        }
        return new ResolvedTarget(
            projectId,
            fileId,
            revisionId,
            internalFileId,
            internalRevisionId
        );
    }

    @Override
    public ResolvedTarget resolveInternal(
        Long projectId,
        Long internalFileId,
        Long internalRevisionId
    ) {
        if (!positive(internalFileId) || !positive(internalRevisionId)) {
            throw resourceNotFound();
        }
        Workspace workspace = requireWorkspace(projectId);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
            SELECT f.asset_uuid, r.id AS revision_id
            FROM data_file_resources f
            JOIN data_file_revisions r
              ON r.project_id = f.project_id
             AND r.file_id = f.id
             AND r.id = :revisionId
             AND r.status = 'READY'
            JOIN data_file_revision_objects binding
              ON binding.project_id = r.project_id
             AND binding.file_id = r.file_id
             AND binding.revision_id = r.id
             AND binding.current_read = 1
             AND binding.retired_at IS NULL
            JOIN data_file_object_versions version
              ON version.id = binding.object_version_id
             AND version.file_id = r.file_id
             AND version.deleted = 0
             AND version.delete_token = 0
             AND version.storage_state = 'OBJECT_STORED'
            JOIN data_storage_objects object
              ON object.id = version.storage_object_id
             AND object.deleted = 0
             AND object.delete_token = 0
             AND object.storage_state = 'OBJECT_STORED'
            WHERE f.project_id = :projectId
              AND f.id = :fileId
              AND f.deleted = 0
              AND f.delete_token = 0
              AND UPPER(COALESCE(f.process_status, 'ACTIVE')) NOT IN (
                  'QUARANTINED', 'DELETED', 'DELETE_REQUESTED', 'PENDING_DELETE'
              )
              AND f.logical_quarantine_record_id IS NULL
              AND LOWER(r.checksum) = LOWER(version.checksum)
              AND LOWER(version.checksum) = LOWER(object.checksum)
              AND r.size_bytes = version.size_bytes
              AND version.size_bytes = object.size_bytes
            LIMIT 2
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", internalFileId)
            .addValue("revisionId", internalRevisionId));
        if (rows.size() != 1) {
            throw resourceNotFound();
        }
        String assetUuid = textValue(rows.getFirst().get("asset_uuid"));
        if (assetUuid == null) {
            throw resourceNotFound();
        }
        return new ResolvedTarget(
            projectId,
            codec.fileHandle(assetUuid, workspace.identityMode()),
            codec.revisionHandle(
                workspace.namespace(),
                internalRevisionId,
                workspace.identityMode()
            ),
            internalFileId,
            internalRevisionId
        );
    }

    private Workspace requireWorkspace(Long projectId) {
        if (!positive(projectId)) {
            throw resourceNotFound();
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
            SELECT workspace.namespace_key, workspace.storage_mode
            FROM data_project_storage_workspaces workspace
            JOIN core_projects project
              ON project.id = workspace.project_id
             AND project.deleted = 0
            WHERE workspace.project_id = :projectId
              AND workspace.deleted = 0
              AND workspace.delete_token = 0
            LIMIT 2
            """, new MapSqlParameterSource("projectId", projectId));
        if (rows.size() != 1) {
            throw resourceNotFound();
        }
        String namespace = textValue(rows.getFirst().get("namespace_key"));
        String storageMode = textValue(rows.getFirst().get("storage_mode"));
        if (namespace == null || storageMode == null) {
            throw resourceNotFound();
        }
        return new Workspace(
            namespace,
            "OBJECT_PRIMARY".equalsIgnoreCase(storageMode)
                ? FileDirectoryIdentityMode.CANONICAL
                : FileDirectoryIdentityMode.LEGACY_HYBRID
        );
    }

    private String requireAssetUuid(String fileId, Workspace workspace) {
        try {
            return codec.assetUuid(fileId, workspace.identityMode());
        } catch (IllegalArgumentException exception) {
            throw invalidContext();
        }
    }

    private static Long longValue(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private static String textValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }

    private static boolean positive(Long value) {
        return value != null && value > 0;
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException invalidContext() {
        return new BusinessException(
            "FILE_ACCESS_CONTEXT_INVALID",
            "文件访问上下文无效，请刷新后重试",
            HttpStatus.BAD_REQUEST
        );
    }

    private record Workspace(
        String namespace,
        FileDirectoryIdentityMode identityMode
    ) {
    }
}
