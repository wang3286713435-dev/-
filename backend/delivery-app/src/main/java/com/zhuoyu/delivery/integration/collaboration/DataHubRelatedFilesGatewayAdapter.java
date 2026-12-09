package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.file.RelatedFilesGateway;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class DataHubRelatedFilesGatewayAdapter implements RelatedFilesGateway {

    private static final String CURSOR_CONTEXT = "collab-related-files-v1";
    private static final int MAX_DIRECTORY_TREE_NODES = 1025;
    private static final String ACTIVE_FILE_COLUMNS = """
        f.id AS file_id,
        f.asset_uuid,
        f.original_name,
        f.logical_directory_id,
        f.logical_path
        """;
    private static final String ACTIVE_FILE_PREDICATE = """
        f.project_id = :projectId
        AND f.deleted = 0
        AND f.delete_token = 0
        AND UPPER(COALESCE(f.process_status, 'ACTIVE')) NOT IN (
            'QUARANTINED', 'DELETED', 'DELETE_REQUESTED', 'PENDING_DELETE'
        )
        AND f.logical_quarantine_record_id IS NULL
        """;

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final UnifiedFileOpaqueCodec codec;

    public DataHubRelatedFilesGatewayAdapter(
        NamedParameterJdbcTemplate jdbcTemplate,
        UnifiedFileOpaqueCodec codec
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.codec = codec;
    }

    @Override
    @Transactional(readOnly = true)
    public RelatedFilesPage list(
        Long projectId,
        String fileId,
        boolean editable,
        int limit,
        String cursor
    ) {
        Workspace workspace = requireWorkspace(projectId);
        ActiveFile target = requireActiveFile(projectId, workspace, fileId);
        long afterId = decodeCursor(workspace, cursor);
        int boundedLimit = Math.max(1, Math.min(limit, 50));

        List<RelatedRow> rows = jdbcTemplate.query("""
            SELECT peer.id AS peer_id,
                   peer.asset_uuid,
                   peer.original_name,
                   peer.logical_directory_id,
                   peer.logical_path
            FROM (
                SELECT r1.second_file_id AS peer_file_id
                FROM collab_related_files r1
                WHERE r1.project_id = :projectId
                  AND r1.first_file_id = :targetId
                UNION ALL
                SELECT r2.first_file_id AS peer_file_id
                FROM collab_related_files r2
                WHERE r2.project_id = :projectId
                  AND r2.second_file_id = :targetId
            ) rel
            JOIN data_file_resources peer
              ON peer.project_id = :projectId
             AND peer.id = rel.peer_file_id
             AND peer.deleted = 0
             AND peer.delete_token = 0
             AND UPPER(COALESCE(peer.process_status, 'ACTIVE')) NOT IN (
                 'QUARANTINED', 'DELETED', 'DELETE_REQUESTED', 'PENDING_DELETE'
             )
             AND peer.logical_quarantine_record_id IS NULL
            WHERE peer.id > :afterId
            ORDER BY peer.id ASC
            LIMIT :limitPlusOne
            """, new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("targetId", target.id())
                .addValue("afterId", afterId)
                .addValue("limitPlusOne", boundedLimit + 1),
            (rs, rowNum) -> new RelatedRow(
                rs.getLong("peer_id"),
                rs.getString("asset_uuid"),
                rs.getString("original_name"),
                rs.getObject("logical_directory_id", Long.class),
                rs.getString("logical_path")
            ));

        boolean hasMore = rows.size() > boundedLimit;
        List<RelatedRow> pageRows = hasMore ? rows.subList(0, boundedLimit) : rows;
        DirectoryIndex directoryIndex = pageRows.isEmpty() ? null : loadDirectories(projectId);
        List<RelatedFileLink> links = pageRows.stream()
            .map(row -> new RelatedFileLink(
                codec.fileHandle(row.assetUuid(), workspace.identityMode()),
                row.name(),
                resolveLocationLabel(directoryIndex, row.logicalDirectoryId(), row.logicalPath())
            ))
            .toList();
        String nextCursor = hasMore
            ? codec.keysetCursor(
                workspace.namespace(),
                CURSOR_CONTEXT,
                "R|" + pageRows.getLast().id()
            )
            : null;
        return new RelatedFilesPage(editable, links, nextCursor);
    }

    @Override
    @Transactional
    public void add(Long projectId, String fileId, String relatedFileId) {
        Workspace workspace = requireWorkspace(projectId);
        ActiveFile first = requireActiveFile(projectId, workspace, fileId);
        ActiveFile second = requireActiveFile(projectId, workspace, relatedFileId);
        if (Objects.equals(first.id(), second.id())) {
            throw invalidContext();
        }
        long minId = Math.min(first.id(), second.id());
        long maxId = Math.max(first.id(), second.id());
        jdbcTemplate.update("""
            INSERT INTO collab_related_files (project_id, first_file_id, second_file_id)
            VALUES (:projectId, :firstId, :secondId)
            ON DUPLICATE KEY UPDATE first_file_id = first_file_id
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("firstId", minId)
            .addValue("secondId", maxId));
    }

    @Override
    @Transactional
    public void remove(Long projectId, String fileId, String relatedFileId) {
        Workspace workspace = requireWorkspace(projectId);
        ActiveFile first = requireActiveFile(projectId, workspace, fileId);
        ActiveFile second = requireActiveFile(projectId, workspace, relatedFileId);
        if (Objects.equals(first.id(), second.id())) {
            throw invalidContext();
        }
        long minId = Math.min(first.id(), second.id());
        long maxId = Math.max(first.id(), second.id());
        jdbcTemplate.update("""
            DELETE FROM collab_related_files
            WHERE project_id = :projectId
              AND first_file_id = :firstId
              AND second_file_id = :secondId
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("firstId", minId)
            .addValue("secondId", maxId));
    }

    private ActiveFile requireActiveFile(Long projectId, Workspace workspace, String fileId) {
        String assetUuid;
        try {
            assetUuid = codec.assetUuid(fileId, workspace.identityMode());
        } catch (IllegalArgumentException exception) {
            throw invalidContext();
        }
        List<ActiveFile> rows = jdbcTemplate.query("""
            SELECT %s
            FROM data_file_resources f
            WHERE %s
              AND f.asset_uuid = :assetUuid
            LIMIT 2
            """.formatted(ACTIVE_FILE_COLUMNS, ACTIVE_FILE_PREDICATE),
            new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("assetUuid", assetUuid),
            (rs, rowNum) -> new ActiveFile(
                rs.getLong("file_id"),
                rs.getString("asset_uuid")
            ));
        if (rows.size() != 1 || rows.getFirst().id() <= 0L) {
            throw resourceNotFound();
        }
        return rows.getFirst();
    }

    private long decodeCursor(Workspace workspace, String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return 0L;
        }
        try {
            String state = codec.keysetState(workspace.namespace(), CURSOR_CONTEXT, cursor);
            if (!state.startsWith("R|")) {
                throw invalidContext();
            }
            long id = Long.parseLong(state.substring(2));
            if (id <= 0L) {
                throw invalidContext();
            }
            return id;
        } catch (IllegalArgumentException exception) {
            throw invalidContext();
        }
    }

    private DirectoryIndex loadDirectories(Long projectId) {
        List<Directory> directories = jdbcTemplate.query("""
            SELECT id, parent_id, relative_path, display_name, root_node
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND status = 'ACTIVE'
              AND deleted = 0
              AND delete_token = 0
            """, new MapSqlParameterSource("projectId", projectId),
            (rs, rowNum) -> new Directory(
                rs.getLong("id"),
                rs.getObject("parent_id", Long.class),
                textValue(rs.getString("relative_path")),
                textValue(rs.getString("display_name")),
                rs.getBoolean("root_node")
            ));
        if (directories.isEmpty()) {
            return null;
        }
        Map<Long, Directory> byId = new HashMap<>();
        Directory root = null;
        for (Directory directory : directories) {
            byId.put(directory.id(), directory);
            if (directory.root()) {
                root = directory;
            }
        }
        if (root == null) {
            return null;
        }
        return new DirectoryIndex(root, byId);
    }

    private static String resolveLocationLabel(
        DirectoryIndex index,
        Long logicalDirectoryId,
        String logicalPath
    ) {
        if (index == null) {
            return null;
        }
        Directory directory = logicalDirectoryId == null ? null : index.byId().get(logicalDirectoryId);
        if (directory == null) {
            String parentPath = parentPath(logicalPath);
            directory = index.byId().values().stream()
                .filter(candidate -> !candidate.root())
                .filter(candidate -> candidate.relativePath() != null && pathMatches(parentPath, candidate.relativePath()))
                .max(Comparator.comparingInt(candidate -> candidate.relativePath().length()))
                .orElse(index.root());
        }
        List<String> names = new ArrayList<>();
        Map<Long, Boolean> visited = new HashMap<>();
        Directory current = directory;
        boolean reachedRoot = false;
        while (current != null && names.size() < MAX_DIRECTORY_TREE_NODES) {
            if (visited.put(current.id(), Boolean.TRUE) != null) {
                return null;
            }
            if (current.displayName() != null) {
                names.add(current.displayName());
            }
            if (Objects.equals(current.id(), index.root().id())) {
                reachedRoot = true;
                break;
            }
            current = current.parentId() == null ? null : index.byId().get(current.parentId());
        }
        if (!reachedRoot || names.isEmpty()) {
            return null;
        }
        Collections.reverse(names);
        return String.join(" / ", names);
    }

    private static String parentPath(String logicalPath) {
        if (logicalPath == null || logicalPath.isBlank()) {
            return "";
        }
        String normalized = logicalPath.replace('\\', '/').replaceAll("/+", "/");
        int separator = normalized.lastIndexOf('/');
        return separator < 0 ? "" : normalized.substring(0, separator);
    }

    private static boolean pathMatches(String parentPath, String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return parentPath == null || parentPath.isBlank();
        }
        return Objects.equals(parentPath, relativePath)
            || (parentPath != null && parentPath.endsWith("/" + relativePath));
    }

    private Workspace requireWorkspace(Long projectId) {
        if (projectId == null || projectId <= 0L) {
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

    private static String textValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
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
            "文件关联上下文无效，请刷新后重试",
            HttpStatus.BAD_REQUEST
        );
    }

    private record Workspace(String namespace, FileDirectoryIdentityMode identityMode) {}
    private record ActiveFile(long id, String assetUuid) {}
    private record RelatedRow(long id, String assetUuid, String name, Long logicalDirectoryId, String logicalPath) {}
    private record Directory(long id, Long parentId, String relativePath, String displayName, boolean root) {}
    private record DirectoryIndex(Directory root, Map<Long, Directory> byId) {}
}
