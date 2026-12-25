package com.zhuoyu.delivery.datasteward.nas.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class LogicalDirectoryRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public LogicalDirectoryRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<WorkspaceRecord> findWorkspace(Long projectId) {
        return jdbcTemplate.query("""
            SELECT project_id, root_directory_id, storage_mode, workspace_status,
                   cutover_generation, legacy_readonly_enabled, row_version
            FROM data_project_storage_workspaces
            WHERE project_id = :projectId
              AND deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource("projectId", projectId), (rs, rowNum) -> new WorkspaceRecord(
            rs.getLong("project_id"),
            rs.getLong("root_directory_id"),
            rs.getString("storage_mode"),
            rs.getString("workspace_status"),
            rs.getLong("cutover_generation"),
            rs.getBoolean("legacy_readonly_enabled"),
            rs.getLong("row_version")
        )).stream().findFirst();
    }

    public Optional<WorkspaceRecord> lockWorkspace(Long projectId) {
        return jdbcTemplate.query("""
            SELECT project_id, root_directory_id, storage_mode, workspace_status,
                   cutover_generation, legacy_readonly_enabled, row_version
            FROM data_project_storage_workspaces
            WHERE project_id = :projectId
              AND deleted = 0
            LIMIT 1
            FOR UPDATE
            """, new MapSqlParameterSource("projectId", projectId), (rs, rowNum) -> new WorkspaceRecord(
            rs.getLong("project_id"),
            rs.getLong("root_directory_id"),
            rs.getString("storage_mode"),
            rs.getString("workspace_status"),
            rs.getLong("cutover_generation"),
            rs.getBoolean("legacy_readonly_enabled"),
            rs.getLong("row_version")
        )).stream().findFirst();
    }

    /**
     * Locks the two V82 projection source ranges before the workspace row.
     *
     * <p>V82 source triggers acquire locks in {@code source -> workspace}
     * order. Cutover must use that same global order; otherwise a concurrent
     * file or directory mutation can deadlock with the cutover transaction.
     * The ordered range scans also retain InnoDB next-key locks for this
     * project until the surrounding transaction completes.</p>
     */
    public void lockCutoverSourceRows(Long projectId) {
        MapSqlParameterSource parameters = new MapSqlParameterSource("projectId", projectId);
        jdbcTemplate.queryForList("""
            SELECT id
            FROM data_nas_directory_records
            WHERE project_id = :projectId
            ORDER BY id ASC
            FOR UPDATE
            """, parameters, Long.class);
        jdbcTemplate.queryForList("""
            SELECT id
            FROM data_file_resources
            WHERE project_id = :projectId
            ORDER BY id ASC
            FOR UPDATE
            """, parameters, Long.class);
    }

    public CutoverInventory readCutoverInventory(Long projectId) {
        FileStorageCounts counts = jdbcTemplate.queryForObject("""
            SELECT COUNT(1) AS total_count,
                   COALESCE(SUM(CASE WHEN COALESCE(objects.object_stored, 0) = 1 THEN 1 ELSE 0 END), 0)
                       AS object_stored_count,
                   COALESCE(SUM(CASE WHEN COALESCE(objects.repair_required, 0) = 1 THEN 1 ELSE 0 END), 0)
                       AS repair_required_count
            FROM data_file_resources file
            LEFT JOIN (
                SELECT version.file_id,
                       MAX(CASE
                           WHEN version.active = 1
                            AND version.storage_state = 'OBJECT_STORED'
                            AND object.storage_state = 'OBJECT_STORED'
                            AND object.deleted = 0
                           THEN 1 ELSE 0 END) AS object_stored,
                       MAX(CASE
                           WHEN version.active = 1
                            AND (version.storage_state IN ('OBJECT_REPAIR_REQUIRED', 'OBJECT_UNREADABLE')
                                 OR object.storage_state IN ('OBJECT_REPAIR_REQUIRED', 'OBJECT_UNREADABLE'))
                           THEN 1 ELSE 0 END) AS repair_required
                FROM data_file_object_versions version
                JOIN data_storage_objects object ON object.id = version.storage_object_id
                WHERE version.deleted = 0
                GROUP BY version.file_id
            ) objects ON objects.file_id = file.id
            WHERE file.project_id = :projectId
              AND file.deleted = 0
            """, new MapSqlParameterSource("projectId", projectId), (rs, rowNum) -> new FileStorageCounts(
            rs.getLong("total_count"),
            rs.getLong("object_stored_count"),
            rs.getLong("repair_required_count")
        ));
        Long conflicts = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM (
                SELECT COALESCE(NULLIF(file.logical_path, ''), file.original_name) AS logical_identity
                FROM data_file_resources file
                WHERE file.project_id = :projectId
                  AND file.deleted = 0
                GROUP BY COALESCE(NULLIF(file.logical_path, ''), file.original_name)
                HAVING COUNT(1) > 1
            ) duplicated
            """, new MapSqlParameterSource("projectId", projectId), Long.class);
        Long unmapped = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_file_resources file
            LEFT JOIN data_nas_directory_records directory
              ON directory.project_id = file.project_id
             AND directory.relative_path = CASE
                    WHEN file.logical_path IS NULL OR file.logical_path = ''
                      OR LOCATE('/', file.logical_path) = 0 THEN ''
                    ELSE LEFT(
                        file.logical_path,
                        CHAR_LENGTH(file.logical_path)
                          - CHAR_LENGTH(SUBSTRING_INDEX(file.logical_path, '/', -1)) - 1
                    )
                 END
             AND directory.status = 'ACTIVE'
             AND directory.deleted = 0
            WHERE file.project_id = :projectId
              AND file.deleted = 0
              AND directory.id IS NULL
            """, new MapSqlParameterSource("projectId", projectId), Long.class);
        long total = counts == null ? 0L : counts.totalCount();
        long stored = counts == null ? 0L : counts.objectStoredCount();
        long repair = counts == null ? 0L : counts.repairRequiredCount();
        return new CutoverInventory(
            total,
            stored,
            Math.max(0L, total - stored - repair),
            repair,
            conflicts == null ? 0L : conflicts,
            unmapped == null ? 0L : unmapped
        );
    }

    public int promoteDirectoriesToLogicalObject(Long projectId, Long operatorId) {
        return jdbcTemplate.update("""
            UPDATE data_nas_directory_records
            SET directory_mode = 'LOGICAL_OBJECT',
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND deleted = 0
              AND directory_mode <> 'LOGICAL_OBJECT'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("operatorId", operatorId));
    }

    public int bindFilesToLogicalDirectories(Long projectId, Long operatorId) {
        return jdbcTemplate.update("""
            UPDATE data_file_resources file
            JOIN data_nas_directory_records directory
              ON directory.project_id = file.project_id
             AND directory.relative_path = CASE
                    WHEN file.logical_path IS NULL OR file.logical_path = ''
                      OR LOCATE('/', file.logical_path) = 0 THEN ''
                    ELSE LEFT(
                        file.logical_path,
                        CHAR_LENGTH(file.logical_path)
                          - CHAR_LENGTH(SUBSTRING_INDEX(file.logical_path, '/', -1)) - 1
                    )
                 END
             AND directory.status = 'ACTIVE'
             AND directory.deleted = 0
            SET file.logical_directory_id = directory.id,
                file.row_version = file.row_version + 1,
                file.updated_by = :operatorId
            WHERE file.project_id = :projectId
              AND file.deleted = 0
              AND (file.logical_directory_id IS NULL OR file.logical_directory_id <> directory.id)
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("operatorId", operatorId));
    }

    public boolean promoteWorkspace(
        Long projectId,
        Long expectedGeneration,
        Long nextGeneration,
        Long operatorId
    ) {
        return jdbcTemplate.update("""
            UPDATE data_project_storage_workspaces
            SET storage_mode = 'OBJECT_PRIMARY',
                workspace_status = 'READY',
                failure_reason = NULL,
                cutover_generation = :nextGeneration,
                legacy_readonly_enabled = 1,
                cutover_at = COALESCE(cutover_at, CURRENT_TIMESTAMP),
                row_version = row_version + 1,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND cutover_generation = :expectedGeneration
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("expectedGeneration", expectedGeneration)
            .addValue("nextGeneration", nextGeneration)
            .addValue("operatorId", operatorId)) == 1;
    }

    public List<LogicalDirectoryRecord> list(Long projectId) {
        return jdbcTemplate.query("""
            SELECT id, project_id, parent_id, relative_path, display_name,
                   parent_relative_path, sort_order, directory_mode, root_node, status,
                   row_version
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND deleted = 0
            ORDER BY root_node DESC, relative_path ASC, sort_order ASC, id ASC
            """, new MapSqlParameterSource("projectId", projectId), LogicalDirectoryRepository::mapDirectory);
    }

    public Optional<LogicalDirectoryRecord> findById(Long projectId, Long directoryId) {
        return jdbcTemplate.query("""
            SELECT id, project_id, parent_id, relative_path, display_name,
                   parent_relative_path, sort_order, directory_mode, root_node, status,
                   row_version
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND id = :directoryId
              AND deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("directoryId", directoryId), LogicalDirectoryRepository::mapDirectory)
            .stream().findFirst();
    }

    public Long requireRootDirectoryId(Long projectId) {
        Long rootDirectoryId;
        try {
            rootDirectoryId = jdbcTemplate.queryForObject("""
                SELECT workspace.root_directory_id
                FROM data_project_storage_workspaces workspace
                JOIN data_nas_directory_records directory
                  ON directory.id = workspace.root_directory_id
                 AND directory.project_id = workspace.project_id
                 AND directory.status = 'ACTIVE'
                 AND directory.directory_mode IN ('LOGICAL_OBJECT', 'LEGACY_NAS')
                 AND directory.deleted = 0
                WHERE workspace.project_id = :projectId
                  AND workspace.deleted = 0
                  AND workspace.delete_token = 0
                LIMIT 1
                """, new MapSqlParameterSource("projectId", projectId), Long.class);
        } catch (EmptyResultDataAccessException exception) {
            throw uploadDirectoryInvalid();
        }
        if (rootDirectoryId == null || rootDirectoryId <= 0) {
            throw uploadDirectoryInvalid();
        }
        return rootDirectoryId;
    }

    /**
     * Resolves the directory handle emitted by the unified file browser without
     * accepting a database identifier from the client.
     */
    public Long requireUploadDirectoryId(Long projectId, String directoryHandle) {
        OpaqueDirectoryHandle handle = requireOpaqueDirectoryHandle(directoryHandle);
        List<Long> matches = jdbcTemplate.query("""
            SELECT directory.id
            FROM data_project_storage_workspaces workspace
            JOIN data_nas_directory_records directory
              ON directory.project_id = workspace.project_id
             AND directory.status = 'ACTIVE'
             AND directory.directory_mode IN ('LOGICAL_OBJECT', 'LEGACY_NAS')
             AND directory.deleted = 0
            WHERE workspace.project_id = :projectId
              AND workspace.deleted = 0
              AND workspace.delete_token = 0
              AND (
                  (workspace.storage_mode = 'OBJECT_PRIMARY'
                    AND :handlePrefix = 'cdh_')
                  OR
                  (workspace.storage_mode <> 'OBJECT_PRIMARY'
                    AND :handlePrefix = 'ldh_')
              )
              AND (
                  directory.directory_identity_digest = :digest
                  OR directory.legacy_alias_digest = :digest
                  OR SHA2(CONCAT(workspace.namespace_key, ':D:', directory.id), 256) = :digest
              )
            LIMIT 2
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("handlePrefix", handle.prefix())
            .addValue("digest", handle.digest()), (rs, rowNum) -> rs.getLong("id"));
        if (matches.size() != 1) {
            throw uploadDirectoryInvalid();
        }
        return matches.getFirst();
    }

    /**
     * Repairs legacy preset-discipline directories erroneously inserted with
     * {@code directory_mode = 'OBJECT_PRIMARY'} instead of {@code 'LOGICAL_OBJECT'}.
     */
    public int repairLegacyObjectPrimaryDirectories(Long projectId) {
        if (projectId == null || projectId <= 0) {
            return 0;
        }
        return jdbcTemplate.update("""
            UPDATE data_nas_directory_records
            SET directory_mode = 'LOGICAL_OBJECT'
            WHERE project_id = :projectId
              AND directory_mode = 'OBJECT_PRIMARY'
              AND deleted = 0
            """, new MapSqlParameterSource("projectId", projectId));
    }

    public String uploadDirectoryHandle(Long projectId, Long directoryId) {
        List<UploadDirectoryHandleRow> rows = jdbcTemplate.query("""
            SELECT workspace.namespace_key, workspace.storage_mode,
                   directory.directory_identity_digest, directory.legacy_alias_digest
            FROM data_project_storage_workspaces workspace
            JOIN data_nas_directory_records directory
              ON directory.project_id = workspace.project_id
             AND directory.id = :directoryId
             AND directory.status = 'ACTIVE'
             AND directory.directory_mode IN ('LOGICAL_OBJECT', 'LEGACY_NAS')
             AND directory.deleted = 0
            WHERE workspace.project_id = :projectId
              AND workspace.deleted = 0
              AND workspace.delete_token = 0
            LIMIT 2
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("directoryId", directoryId), (rs, rowNum) -> new UploadDirectoryHandleRow(
                rs.getString("namespace_key"), rs.getString("storage_mode"),
                rs.getString("directory_identity_digest"), rs.getString("legacy_alias_digest")
            ));
        if (rows.size() != 1) {
            throw uploadDirectoryInvalid();
        }
        UploadDirectoryHandleRow row = rows.getFirst();
        String digest = firstDigest(row.legacyAliasDigest(), row.identityDigest());
        if (digest == null) {
            digest = sha256(row.namespaceKey() + ":D:" + directoryId);
        }
        String prefix = "OBJECT_PRIMARY".equalsIgnoreCase(row.storageMode()) ? "cdh_" : "ldh_";
        return prefix + digest;
    }

    public String requireWorkspaceNamespace(Long projectId) {
        List<String> rows = jdbcTemplate.query("""
            SELECT namespace_key
            FROM data_project_storage_workspaces
            WHERE project_id = :projectId
              AND deleted = 0
              AND delete_token = 0
            LIMIT 2
            """, new MapSqlParameterSource("projectId", projectId),
            (rs, rowNum) -> rs.getString("namespace_key"));
        if (rows.size() != 1 || rows.getFirst() == null || rows.getFirst().isBlank()) {
            throw uploadDirectoryInvalid();
        }
        return rows.getFirst();
    }

    public Optional<LogicalDirectoryRecord> findActiveByPath(Long projectId, String relativePath) {
        return jdbcTemplate.query("""
            SELECT id, project_id, parent_id, relative_path, display_name,
                   parent_relative_path, sort_order, directory_mode, root_node, status,
                   row_version
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND relative_path = :relativePath
              AND status = 'ACTIVE'
              AND deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("relativePath", relativePath), LogicalDirectoryRepository::mapDirectory)
            .stream().findFirst();
    }

    /** Intake paths are byte-exact NAS inventory identities, independent of the database collation. */
    public Optional<LogicalDirectoryRecord> findActiveIntakePath(Long projectId,String relativePath) {
        return jdbcTemplate.query("""
            SELECT id,project_id,parent_id,relative_path,display_name,parent_relative_path,sort_order,directory_mode,root_node,status,row_version
            FROM data_nas_directory_records WHERE project_id=:projectId AND relative_path_hash=SHA2(:path,256)
              AND status='ACTIVE' AND deleted=0 LIMIT 1
            """,new MapSqlParameterSource("projectId",projectId).addValue("path",relativePath),LogicalDirectoryRepository::mapDirectory)
            .stream().findFirst();
    }

    public void lockDirectory(Long projectId, Long directoryId) {
        jdbcTemplate.query("""
            SELECT id
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND id = :directoryId
              AND status = 'ACTIVE'
              AND deleted = 0
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("directoryId", directoryId), (rs, rowNum) -> rs.getLong("id"));
    }

    public boolean activeSiblingNameExists(Long projectId, Long parentId, String name, Long excludedId) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND parent_id = :parentId
              AND display_name = :name
              AND status = 'ACTIVE'
              AND deleted = 0
              AND (:excludedId IS NULL OR id <> :excludedId)
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("parentId", parentId)
            .addValue("name", name)
            .addValue("excludedId", excludedId), Integer.class);
        return count != null && count > 0;
    }

    public Long insertDirectory(
        Long projectId,
        Long parentId,
        String relativePath,
        String name,
        String parentRelativePath,
        int sortOrder,
        String directoryMode,
        boolean root,
        Long operatorId
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_nas_directory_records (
                project_id, parent_id, relative_path, display_name, parent_relative_path,
                sort_order, directory_mode, root_node, status, created_by, updated_by
            ) VALUES (
                :projectId, :parentId, :relativePath, :name, :parentRelativePath,
                :sortOrder, :directoryMode, :rootNode, 'ACTIVE', :operatorId, :operatorId
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("parentId", parentId)
            .addValue("relativePath", relativePath)
            .addValue("name", name)
            .addValue("parentRelativePath", parentRelativePath == null || parentRelativePath.isBlank() ? null : parentRelativePath)
            .addValue("sortOrder", sortOrder)
            .addValue("directoryMode", directoryMode)
            .addValue("rootNode", root ? 1 : 0)
            .addValue("operatorId", operatorId), keyHolder);
        return keyHolder.getKey().longValue();
    }

    public void insertObjectPrimaryWorkspace(
        Long projectId,
        Long rootDirectoryId,
        Long markerStorageObjectId,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            INSERT INTO data_project_storage_workspaces (
                project_id, namespace_key, root_directory_id, marker_storage_object_id,
                storage_provider, storage_mode, workspace_status, created_by, updated_by
            ) VALUES (
                :projectId, :namespaceKey, :rootDirectoryId, :markerStorageObjectId,
                'MINIO', 'OBJECT_PRIMARY', 'READY', :operatorId, :operatorId
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("namespaceKey", UUID.randomUUID().toString().replace("-", ""))
            .addValue("rootDirectoryId", rootDirectoryId)
            .addValue("markerStorageObjectId", markerStorageObjectId)
            .addValue("operatorId", operatorId));
    }

    public WorkspaceRecord ensureLegacyNasWorkspace(Long projectId, String name, Long actor) {
        var workspace = lockWorkspace(projectId);
        if (workspace.isPresent()) {
            var root = findById(projectId, workspace.get().rootDirectoryId()).orElseThrow(() ->
                new BusinessException("NAS_INITIALIZATION_WORKSPACE_CONFLICT", "项目根目录状态不一致", HttpStatus.CONFLICT));
            if (!root.active() || !root.root() || root.parentId() != null || !root.relativePath().isEmpty()) {
                throw new BusinessException("NAS_INITIALIZATION_WORKSPACE_CONFLICT", "项目根目录状态不一致", HttpStatus.CONFLICT);
            }
            return workspace.get();
        }
        var root = findActiveByPath(projectId, "");
        if (root.isPresent() && (!root.get().root() || root.get().parentId() != null)) {
            throw new BusinessException("NAS_INITIALIZATION_WORKSPACE_CONFLICT", "项目根目录状态不一致", HttpStatus.CONFLICT);
        }
        Long rootId = root.map(LogicalDirectoryRecord::id).orElseGet(() ->
            insertDirectory(projectId, null, "", name, null, 0, "LEGACY_NAS", true, actor));
        jdbcTemplate.update("""
            INSERT INTO data_project_storage_workspaces(project_id,namespace_key,root_directory_id,
                storage_provider,storage_mode,workspace_status,created_by,updated_by)
            VALUES (:project,:namespace,:root,'MINIO','LEGACY_HYBRID','LEGACY_COMPATIBLE',:actor,:actor)
            """, new MapSqlParameterSource("project", projectId).addValue("namespace", UUID.randomUUID().toString().replace("-", ""))
                .addValue("root", rootId).addValue("actor", actor));
        return lockWorkspace(projectId).orElseThrow();
    }

    @Transactional
    public void updateDirectoryTree(
        Long projectId,
        Long directoryId,
        Long targetParentId,
        String sourcePath,
        String targetPath,
        String targetName,
        String targetParentPath,
        Integer sortOrder,
        Long operatorId
    ) {
        if (!sourcePath.equals(targetPath)) {
            requireMovableNasContents(projectId, directoryId, sourcePath);
        }
        jdbcTemplate.update("""
            UPDATE data_nas_directory_records
            SET relative_path = CASE
                    WHEN id = :directoryId THEN :targetPath
                    ELSE CONCAT(:targetPath, SUBSTRING(relative_path, CHAR_LENGTH(:sourcePath) + 1))
                END,
                parent_relative_path = CASE
                    WHEN id = :directoryId THEN :targetParentPath
                    WHEN parent_relative_path = :sourcePath THEN :targetPath
                    ELSE CONCAT(:targetPath, SUBSTRING(parent_relative_path, CHAR_LENGTH(:sourcePath) + 1))
                END,
                parent_id = CASE WHEN id = :directoryId THEN :targetParentId ELSE parent_id END,
                display_name = CASE WHEN id = :directoryId THEN :targetName ELSE display_name END,
                sort_order = CASE WHEN id = :directoryId THEN :sortOrder ELSE sort_order END,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND deleted = 0
              AND status = 'ACTIVE'
              AND (id = :directoryId OR relative_path LIKE :sourcePathLike ESCAPE '!')
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("directoryId", directoryId)
            .addValue("targetParentId", targetParentId)
            .addValue("sourcePath", sourcePath)
            .addValue("sourcePathLike", descendantPattern(sourcePath))
            .addValue("targetPath", targetPath)
            .addValue("targetName", targetName)
            .addValue("targetParentPath", targetParentPath == null || targetParentPath.isBlank() ? null : targetParentPath)
            .addValue("sortOrder", sortOrder == null ? 0 : sortOrder)
            .addValue("operatorId", operatorId));
        refreshFileLogicalPaths(projectId, targetPath, operatorId);
    }

    @Transactional
    public void markSubtreeTombstone(
        Long projectId,
        Long directoryId,
        String sourcePath,
        Long quarantineRecordId,
        Long operatorId
    ) {
        requireMovableNasContents(projectId, directoryId, sourcePath);
        jdbcTemplate.update("""
            UPDATE data_nas_directory_records
            SET status = 'TOMBSTONE',
                quarantine_record_id = :quarantineRecordId,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND deleted = 0
              AND status = 'ACTIVE'
              AND (id = :directoryId OR relative_path LIKE :sourcePathLike ESCAPE '!')
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("directoryId", directoryId)
            .addValue("sourcePathLike", descendantPattern(sourcePath))
            .addValue("quarantineRecordId", quarantineRecordId)
            .addValue("operatorId", operatorId));
        jdbcTemplate.update("""
            UPDATE data_file_resources file
            JOIN data_nas_directory_records directory ON directory.id = file.logical_directory_id
            SET file.process_status = 'QUARANTINED',
                file.logical_quarantine_record_id = :quarantineRecordId,
                file.delete_token = file.id,
                file.updated_by = :operatorId,
                file.row_version = file.row_version + 1,
                file.lifecycle_epoch = file.lifecycle_epoch + 1
            WHERE file.project_id = :projectId
              AND file.deleted = 0
              AND file.process_status <> 'QUARANTINED'
              AND directory.project_id = :projectId
              AND directory.quarantine_record_id = :quarantineRecordId
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("quarantineRecordId", quarantineRecordId)
            .addValue("operatorId", operatorId));
    }

    private void requireMovableNasContents(Long projectId, Long directoryId, String path) {
        var parameters = new MapSqlParameterSource("project", projectId)
            .addValue("directory", directoryId).addValue("descendants", descendantPattern(path));
        // NAS intake binds files with an UPDATE joined to their active directory.
        // Hold the same directory rows while checking files and changing the subtree.
        jdbcTemplate.queryForList("""
            SELECT id FROM data_nas_directory_records
            WHERE project_id = :project AND deleted = 0 AND status = 'ACTIVE'
              AND (id = :directory OR relative_path LIKE :descendants ESCAPE '!')
            ORDER BY id FOR UPDATE
            """, parameters, Long.class);
        var readOnlyFiles = jdbcTemplate.queryForList("""
            SELECT f.id FROM data_nas_directory_records d
            JOIN data_file_resources f ON f.project_id = d.project_id AND f.logical_directory_id = d.id
            WHERE d.project_id = :project AND d.deleted = 0 AND d.status = 'ACTIVE'
              AND (d.id = :directory OR d.relative_path LIKE :descendants ESCAPE '!')
              AND f.deleted = 0 AND (f.source_type = 'NAS' OR f.storage_provider = 'NAS' OR f.storage_uri LIKE 'nas://%')
              AND NOT EXISTS (
                SELECT 1 FROM data_file_revisions r
                JOIN data_file_revision_objects b ON b.project_id = r.project_id AND b.file_id = r.file_id
                  AND b.revision_id = r.id AND b.current_read = 1 AND b.retired_at IS NULL
                JOIN data_file_object_versions v ON v.id = b.object_version_id AND v.file_id = r.file_id
                  AND v.active = 1 AND v.deleted = 0 AND v.delete_token = 0 AND v.storage_state = 'OBJECT_STORED'
                JOIN data_storage_objects o ON o.id = v.storage_object_id AND o.deleted = 0
                  AND o.delete_token = 0 AND o.storage_state = 'OBJECT_STORED'
                WHERE r.id = f.current_revision_id AND r.file_id = f.id AND r.project_id = f.project_id
                  AND r.status = 'READY' AND r.size_bytes = v.size_bytes AND v.size_bytes = o.size_bytes
                  AND LOWER(r.checksum) = LOWER(v.checksum) AND LOWER(v.checksum) = LOWER(o.checksum)
                FOR SHARE
              )
            LIMIT 1 FOR SHARE
            """, parameters, Long.class);
        if (!readOnlyFiles.isEmpty()) {
            throw new BusinessException("FILE_NOT_OBJECTIFIED",
                "此文件夹含有尚未对象化的 NAS 文件，暂时无法移动、重命名或移入回收站。", HttpStatus.PRECONDITION_FAILED);
        }
    }

    public void restoreSubtree(Long projectId, Long quarantineRecordId, Long operatorId) {
        jdbcTemplate.update("""
            UPDATE data_nas_directory_records
            SET status = 'ACTIVE',
                quarantine_record_id = NULL,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND deleted = 0
              AND quarantine_record_id = :quarantineRecordId
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("quarantineRecordId", quarantineRecordId)
            .addValue("operatorId", operatorId));
        jdbcTemplate.update("""
            UPDATE data_file_resources file
            SET file.process_status = 'PROCESSED',
                file.logical_quarantine_record_id = NULL,
                file.delete_token = 0,
                file.updated_by = :operatorId,
                file.row_version = file.row_version + 1,
                file.lifecycle_epoch = file.lifecycle_epoch + 1
            WHERE file.project_id = :projectId
              AND file.deleted = 0
              AND file.process_status = 'QUARANTINED'
              AND file.logical_quarantine_record_id = :quarantineRecordId
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("quarantineRecordId", quarantineRecordId)
            .addValue("operatorId", operatorId));
    }

    private void refreshFileLogicalPaths(Long projectId, String directoryPath, Long operatorId) {
        jdbcTemplate.update("""
            UPDATE data_file_resources file
            JOIN data_nas_directory_records directory ON directory.id = file.logical_directory_id
            SET file.logical_path = CASE
                    WHEN directory.relative_path = '' THEN file.original_name
                    ELSE CONCAT(directory.relative_path, '/', file.original_name)
                END,
                file.updated_by = :operatorId,
                file.row_version = file.row_version + 1
            WHERE file.project_id = :projectId
              AND file.deleted = 0
              AND directory.project_id = :projectId
              AND (directory.relative_path = :directoryPath
                   OR directory.relative_path LIKE :directoryPathLike ESCAPE '!')
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("directoryPath", directoryPath)
            .addValue("directoryPathLike", descendantPattern(directoryPath))
            .addValue("operatorId", operatorId));
    }

    private static String descendantPattern(String path) {
        return path.replace("!", "!!")
            .replace("%", "!%")
            .replace("_", "!_") + "/%";
    }

    private static LogicalDirectoryRecord mapDirectory(ResultSet rs, int rowNum) throws SQLException {
        Long parentId = rs.getObject("parent_id") == null ? null : rs.getLong("parent_id");
        return new LogicalDirectoryRecord(
            rs.getLong("id"),
            rs.getLong("project_id"),
            parentId,
            rs.getString("relative_path"),
            rs.getString("display_name"),
            rs.getString("parent_relative_path"),
            rs.getInt("sort_order"),
            rs.getString("directory_mode"),
            rs.getBoolean("root_node"),
            rs.getString("status"),
            rs.getLong("row_version")
        );
    }

    private static OpaqueDirectoryHandle requireOpaqueDirectoryHandle(String value) {
        if (value == null || value.length() != 68) {
            throw uploadDirectoryInvalid();
        }
        String prefix = value.substring(0, 4);
        String digest = value.substring(4);
        if (!("ldh_".equals(prefix) || "cdh_".equals(prefix)) || !digest.matches("[0-9a-f]{64}")) {
            throw uploadDirectoryInvalid();
        }
        return new OpaqueDirectoryHandle(prefix, digest);
    }

    private static BusinessException uploadDirectoryInvalid() {
        return new BusinessException(
            "UPLOAD_TARGET_DIRECTORY_INVALID", "上传目标目录不存在或当前不可用", HttpStatus.CONFLICT
        );
    }

    private static String firstDigest(String... values) {
        for (String value : values) {
            if (value != null && value.matches("[0-9a-f]{64}")) {
                return value;
            }
        }
        return null;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", exception);
        }
    }

    public record WorkspaceRecord(
        Long projectId,
        Long rootDirectoryId,
        String storageMode,
        String workspaceStatus,
        Long cutoverGeneration,
        boolean legacyReadonlyEnabled,
        Long rowVersion
    ) {
    }

    public record CutoverInventory(
        Long totalFileCount,
        Long objectStoredCount,
        Long nasOnlyCount,
        Long repairRequiredCount,
        Long directoryConflictCount,
        Long unmappedFileCount
    ) {
    }

    private record FileStorageCounts(
        Long totalCount,
        Long objectStoredCount,
        Long repairRequiredCount
    ) {
    }

    private record OpaqueDirectoryHandle(String prefix, String digest) {
    }

    private record UploadDirectoryHandleRow(
        String namespaceKey,
        String storageMode,
        String identityDigest,
        String legacyAliasDigest
    ) {
    }

    public record LogicalDirectoryRecord(
        Long id,
        Long projectId,
        Long parentId,
        String relativePath,
        String displayName,
        String parentRelativePath,
        Integer sortOrder,
        String directoryMode,
        boolean root,
        String status,
        long rowVersion
    ) {
        public LogicalDirectoryRecord(
            Long id,
            Long projectId,
            Long parentId,
            String relativePath,
            String displayName,
            String parentRelativePath,
            Integer sortOrder,
            String directoryMode,
            boolean root,
            String status
        ) {
            this(
                id, projectId, parentId, relativePath, displayName, parentRelativePath,
                sortOrder, directoryMode, root, status, 0L
            );
        }

        public boolean active() {
            return "ACTIVE".equalsIgnoreCase(status);
        }

        public boolean logicalObjectDirectory() {
            return "LOGICAL_OBJECT".equalsIgnoreCase(directoryMode);
        }
    }
}
