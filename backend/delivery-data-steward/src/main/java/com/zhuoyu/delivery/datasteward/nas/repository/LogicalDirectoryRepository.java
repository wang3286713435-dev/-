package com.zhuoyu.delivery.datasteward.nas.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class LogicalDirectoryRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public LogicalDirectoryRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<WorkspaceRecord> findWorkspace(Long projectId) {
        return jdbcTemplate.query("""
            SELECT project_id, root_directory_id, storage_mode, workspace_status
            FROM data_project_storage_workspaces
            WHERE project_id = :projectId
              AND deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource("projectId", projectId), (rs, rowNum) -> new WorkspaceRecord(
            rs.getLong("project_id"),
            rs.getLong("root_directory_id"),
            rs.getString("storage_mode"),
            rs.getString("workspace_status")
        )).stream().findFirst();
    }

    public List<LogicalDirectoryRecord> list(Long projectId) {
        return jdbcTemplate.query("""
            SELECT id, project_id, parent_id, relative_path, display_name,
                   parent_relative_path, sort_order, directory_mode, root_node, status
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND deleted = 0
            ORDER BY root_node DESC, relative_path ASC, sort_order ASC, id ASC
            """, new MapSqlParameterSource("projectId", projectId), LogicalDirectoryRepository::mapDirectory);
    }

    public Optional<LogicalDirectoryRecord> findById(Long projectId, Long directoryId) {
        return jdbcTemplate.query("""
            SELECT id, project_id, parent_id, relative_path, display_name,
                   parent_relative_path, sort_order, directory_mode, root_node, status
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

    public Optional<LogicalDirectoryRecord> findActiveByPath(Long projectId, String relativePath) {
        return jdbcTemplate.query("""
            SELECT id, project_id, parent_id, relative_path, display_name,
                   parent_relative_path, sort_order, directory_mode, root_node, status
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

    public void markSubtreeTombstone(
        Long projectId,
        Long directoryId,
        String sourcePath,
        Long quarantineRecordId,
        Long operatorId
    ) {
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
                file.updated_by = :operatorId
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
                file.updated_by = :operatorId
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
                file.updated_by = :operatorId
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
            rs.getString("status")
        );
    }

    public record WorkspaceRecord(
        Long projectId,
        Long rootDirectoryId,
        String storageMode,
        String workspaceStatus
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
        String status
    ) {
        public boolean active() {
            return "ACTIVE".equalsIgnoreCase(status);
        }

        public boolean logicalObjectDirectory() {
            return "LOGICAL_OBJECT".equalsIgnoreCase(directoryMode);
        }
    }
}
