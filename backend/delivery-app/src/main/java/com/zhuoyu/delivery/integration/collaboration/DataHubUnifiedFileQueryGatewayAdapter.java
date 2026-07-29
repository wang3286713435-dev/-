package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class DataHubUnifiedFileQueryGatewayAdapter implements UnifiedFileQueryGateway {

    private static final String FILE_PARENT_PATH = """
        CASE
            WHEN f.logical_path IS NULL OR TRIM(f.logical_path) = '' THEN ''
            WHEN LOCATE('/', REVERSE(REPLACE(f.logical_path, CHAR(92), '/'))) > 0
                THEN LEFT(
                    REPLACE(f.logical_path, CHAR(92), '/'),
                    CHAR_LENGTH(REPLACE(f.logical_path, CHAR(92), '/'))
                        - LOCATE('/', REVERSE(REPLACE(f.logical_path, CHAR(92), '/')))
                )
            ELSE ''
        END
        """;

    private static final String FILE_SELECT = """
        SELECT
            f.project_id,
            f.asset_uuid,
            f.original_name,
            f.file_kind,
            f.mime_type,
            f.size_bytes,
            f.version_no,
            f.discipline,
            f.business_tag,
            f.logical_directory_id,
            f.logical_path,
            f.current_revision_id,
            f.created_at,
            f.updated_at,
            creator.display_name AS created_by_name,
            modifier.display_name AS modified_by_name,
            revision.revision_no,
            revision.version_label,
            object_state.active_count,
            object_state.readable_count,
            preview.preview_state,
            model.model_state
        FROM data_file_resources f
        LEFT JOIN core_users creator
          ON creator.id = f.created_by
        LEFT JOIN core_users modifier
          ON modifier.id = f.updated_by
        LEFT JOIN data_file_revisions revision
          ON revision.project_id = f.project_id
         AND revision.file_id = f.id
         AND revision.id = f.current_revision_id
        LEFT JOIN (
            SELECT
                version.file_id,
                COUNT(*) AS active_count,
                SUM(
                    CASE
                        WHEN version.storage_state = 'OBJECT_STORED'
                         AND object.storage_state = 'OBJECT_STORED'
                         AND object.deleted = 0
                         AND object.delete_token = 0
                            THEN 1
                        ELSE 0
                    END
                ) AS readable_count
            FROM data_file_object_versions version
            LEFT JOIN data_storage_objects object
              ON object.id = version.storage_object_id
            WHERE version.active = 1
              AND version.deleted = 0
              AND version.delete_token = 0
            GROUP BY version.file_id
        ) object_state
          ON object_state.file_id = f.id
        LEFT JOIN (
            SELECT
                file_id,
                CASE
                    WHEN MAX(preview_status = 'AVAILABLE' AND storage_state = 'OBJECT_STORED') = 1
                        THEN 'AVAILABLE'
                    WHEN MAX(preview_status IN ('PENDING', 'PROCESSING')) = 1
                        THEN 'PROCESSING'
                    WHEN MAX(preview_status = 'FAILED') = 1
                        THEN 'FAILED'
                    ELSE 'NOT_AVAILABLE'
                END AS preview_state
            FROM data_preview_artifacts
            WHERE deleted = 0
              AND delete_token = 0
            GROUP BY file_id
        ) preview
          ON preview.file_id = f.id
        LEFT JOIN (
            SELECT
                model_file_id,
                CASE
                    WHEN MAX(published_revision_id IS NOT NULL AND archived_at IS NULL) = 1
                        THEN 'READY'
                    WHEN MAX(status = 'PUBLISHED') = 1
                        THEN 'READY'
                    WHEN MAX(status IN ('PROCESSING', 'PENDING')) = 1
                        THEN 'PROCESSING'
                    ELSE 'NOT_READY'
                END AS model_state
            FROM data_model_integrations
            WHERE deleted = 0
              AND delete_token = 0
            GROUP BY model_file_id
        ) model
          ON model.model_file_id = f.id
        """;

    private static final String ACTIVE_FILE = """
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

    public DataHubUnifiedFileQueryGatewayAdapter(
        NamedParameterJdbcTemplate jdbcTemplate,
        UnifiedFileOpaqueCodec codec
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.codec = codec;
    }

    @Override
    public UnifiedFileDtos.BrowserPage root(Long projectId, int limit, String cursor) {
        Workspace workspace = requireWorkspace(projectId);
        DirectoryIndex directories = loadDirectories(workspace);
        return browse(
            workspace,
            directories,
            directories.root(),
            null,
            null,
            limit,
            cursor
        );
    }

    @Override
    public UnifiedFileDtos.BrowserPage entries(
        Long projectId,
        String directoryId,
        int limit,
        String cursor
    ) {
        Workspace workspace = requireWorkspace(projectId);
        DirectoryIndex directories = loadDirectories(workspace);
        Directory directory = requireDirectory(workspace, directories, directoryId);
        return browse(
            workspace,
            directories,
            directory,
            null,
            null,
            limit,
            cursor
        );
    }

    @Override
    public UnifiedFileDtos.BrowserPage search(
        Long projectId,
        String query,
        FileSearchScope scope,
        String directoryId,
        int limit,
        String cursor
    ) {
        Workspace workspace = requireWorkspace(projectId);
        DirectoryIndex directories = loadDirectories(workspace);
        Directory directory = scope == FileSearchScope.PROJECT
            ? directories.root()
            : requireDirectory(workspace, directories, directoryId);
        return browse(
            workspace,
            directories,
            directory,
            query,
            scope == null ? FileSearchScope.PROJECT : scope,
            limit,
            cursor
        );
    }

    @Override
    public UnifiedFileDtos.FileDetail detail(Long projectId, String fileId) {
        Workspace workspace = requireWorkspace(projectId);
        String assetUuid;
        try {
            assetUuid = codec.assetUuid(fileId, workspace.identityMode());
        } catch (IllegalArgumentException exception) {
            throw invalidContext();
        }
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("assetUuid", assetUuid);
        List<FileRow> rows = jdbcTemplate.query(
            FILE_SELECT + "\nWHERE " + ACTIVE_FILE + "\nAND f.asset_uuid = :assetUuid\nLIMIT 2",
            parameters,
            (rs, rowNum) -> mapFile(rs)
        );
        if (rows.size() != 1) {
            return null;
        }
        DirectoryIndex directories = loadDirectories(workspace);
        return toDetail(workspace, directories, rows.getFirst());
    }

    private UnifiedFileDtos.BrowserPage browse(
        Workspace workspace,
        DirectoryIndex directoryIndex,
        Directory directory,
        String query,
        FileSearchScope scope,
        int limit,
        String cursor
    ) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        boolean search = query != null;
        String context = search
            ? "search:" + scope + ":" + handle(workspace, directory) + ":"
                + query.trim().toLowerCase(Locale.ROOT) + ":" + safeLimit
            : "entries:" + handle(workspace, directory) + ":" + safeLimit;
        int offset = decodeOffset(workspace, context, cursor);
        MapSqlParameterSource parameters = baseParameters(workspace, directory);
        String filePredicate = filePredicate(directory, scope, search);
        if (search) {
            parameters.addValue("searchPattern", likePattern(query));
        }

        List<Directory> matchingDirectories = matchingDirectories(
            directoryIndex,
            directory,
            query,
            scope
        );
        long directoryCount = matchingDirectories.size();
        long fileCount = count(
            "SELECT COUNT(*) FROM data_file_resources f WHERE "
                + ACTIVE_FILE
                + " AND " + filePredicate,
            parameters
        );
        long total = directoryCount + fileCount;
        if (offset > total) {
            throw invalidContext();
        }

        List<UnifiedFileDtos.BrowserEntry> items = new ArrayList<>(safeLimit);
        if (offset < directoryCount) {
            int directoryLimit = (int) Math.min(safeLimit, directoryCount - offset);
            matchingDirectories.stream()
                .skip(offset)
                .limit(directoryLimit)
                .map(item -> toDirectoryEntry(
                    workspace,
                    directoryIndex,
                    item,
                    hasChildDirectory(directoryIndex, item)
                ))
                .forEach(items::add);
        }
        int remaining = safeLimit - items.size();
        if (remaining > 0) {
            long fileOffset = Math.max(0, offset - directoryCount);
            items.addAll(queryFiles(
                workspace,
                directoryIndex,
                filePredicate,
                parameters,
                remaining,
                fileOffset
            ));
        }

        long consumed = offset + items.size();
        boolean hasMore = consumed < total;
        String nextCursor = hasMore
            ? codec.cursor(workspace.namespace(), context, Math.toIntExact(consumed))
            : null;
        return new UnifiedFileDtos.BrowserPage(
            workspace.projectId().toString(),
            handle(workspace, directory),
            workspace.identityMode(),
            breadcrumbs(workspace, directoryIndex, directory),
            List.copyOf(items),
            nextCursor,
            hasMore,
            total
        );
    }

    private static List<Directory> matchingDirectories(
        DirectoryIndex index,
        Directory current,
        String query,
        FileSearchScope scope
    ) {
        String keyword = query == null ? null : query.trim().toLowerCase(Locale.ROOT);
        return index.byId().values().stream()
            .filter(item -> !item.root())
            .filter(item -> matchesDirectoryScope(item, current, scope, query != null))
            .filter(item -> keyword == null
                || item.displayName().toLowerCase(Locale.ROOT).contains(keyword))
            .sorted(Comparator
                .comparing(Directory::displayName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(Directory::relativePath)
                .thenComparing(Directory::id))
            .toList();
    }

    private static boolean matchesDirectoryScope(
        Directory item,
        Directory current,
        FileSearchScope scope,
        boolean search
    ) {
        if (!search || scope == FileSearchScope.CURRENT_DIRECTORY) {
            return Objects.equals(item.parentId(), current.id());
        }
        if (scope == FileSearchScope.PROJECT || current.root()) {
            return true;
        }
        return item.relativePath().startsWith(current.relativePath() + "/");
    }

    private static boolean hasChildDirectory(DirectoryIndex index, Directory directory) {
        return index.byId().values().stream()
            .anyMatch(item -> Objects.equals(item.parentId(), directory.id()));
    }

    private List<UnifiedFileDtos.BrowserEntry> queryFiles(
        Workspace workspace,
        DirectoryIndex directories,
        String predicate,
        MapSqlParameterSource baseParameters,
        int limit,
        long offset
    ) {
        MapSqlParameterSource parameters = copy(baseParameters)
            .addValue("limit", limit)
            .addValue("offset", offset);
        return jdbcTemplate.query(
            FILE_SELECT
                + "\nWHERE " + ACTIVE_FILE
                + "\nAND " + predicate
                + "\nORDER BY f.original_name ASC, f.id ASC"
                + "\nLIMIT :limit OFFSET :offset",
            parameters,
            (rs, rowNum) -> toFileEntry(workspace, directories, mapFile(rs))
        );
    }

    private Workspace requireWorkspace(Long projectId) {
        if (projectId == null || projectId <= 0) {
            throw resourceNotFound();
        }
        List<Workspace> rows = jdbcTemplate.query("""
            SELECT
                workspace.project_id,
                workspace.namespace_key,
                workspace.root_directory_id,
                workspace.storage_mode,
                workspace.workspace_status
            FROM data_project_storage_workspaces workspace
            JOIN core_projects project
              ON project.id = workspace.project_id
             AND project.deleted = 0
            WHERE workspace.project_id = :projectId
              AND workspace.deleted = 0
              AND workspace.delete_token = 0
            LIMIT 2
            """, new MapSqlParameterSource("projectId", projectId), (rs, rowNum) -> {
            String mode = rs.getString("storage_mode");
            return new Workspace(
                rs.getLong("project_id"),
                rs.getString("namespace_key"),
                rs.getLong("root_directory_id"),
                mode,
                "OBJECT_PRIMARY".equalsIgnoreCase(mode)
                    ? FileDirectoryIdentityMode.CANONICAL
                    : FileDirectoryIdentityMode.LEGACY_HYBRID
            );
        });
        if (rows.size() != 1) {
            throw resourceNotFound();
        }
        return rows.getFirst();
    }

    private Directory requireDirectory(
        Workspace workspace,
        DirectoryIndex directories,
        String handle
    ) {
        try {
            codec.directoryDigest(handle, workspace.identityMode());
        } catch (IllegalArgumentException exception) {
            throw invalidContext();
        }
        return directories.byId().values().stream()
            .filter(directory -> handle(workspace, directory).equals(handle))
            .findFirst()
            .orElseThrow(DataHubUnifiedFileQueryGatewayAdapter::resourceNotFound);
    }

    private DirectoryIndex loadDirectories(Workspace workspace) {
        List<Directory> rows = jdbcTemplate.query("""
            SELECT
                d.id,
                d.parent_id,
                d.relative_path,
                d.display_name,
                d.root_node,
                d.sort_order,
                d.updated_at
            FROM data_nas_directory_records d
            WHERE d.project_id = :projectId
              AND d.status = 'ACTIVE'
              AND d.deleted = 0
              AND d.delete_token = 0
            ORDER BY d.root_node DESC, d.relative_path ASC, d.id ASC
            """, new MapSqlParameterSource("projectId", workspace.projectId()),
            (rs, rowNum) -> mapDirectory(rs));
        Map<Long, Directory> byId = new LinkedHashMap<>();
        rows.forEach(row -> byId.put(row.id(), row));
        Directory root = byId.get(workspace.rootDirectoryId());
        if (root == null) {
            throw resourceNotFound();
        }
        if (workspace.identityMode() == FileDirectoryIdentityMode.LEGACY_HYBRID) {
            mergeLegacyDirectories(workspace, root, byId);
        }
        return new DirectoryIndex(root, Map.copyOf(byId));
    }

    private void mergeLegacyDirectories(
        Workspace workspace,
        Directory root,
        Map<Long, Directory> byId
    ) {
        List<String> projectRoots = jdbcTemplate.queryForList(
            """
                SELECT mapping.nas_path
                FROM data_asset_project_path_mappings mapping
                WHERE mapping.project_id = :projectId
                  AND mapping.enabled = 1
                  AND mapping.deleted = 0
                ORDER BY CHAR_LENGTH(mapping.nas_path) DESC, mapping.id ASC
                """,
            new MapSqlParameterSource("projectId", workspace.projectId()),
            String.class
        );
        if (projectRoots.isEmpty()) {
            return;
        }
        List<String> logicalPaths = jdbcTemplate.queryForList(
            """
                SELECT DISTINCT f.logical_path
                FROM data_file_resources f
                WHERE %s
                  AND f.logical_directory_id IS NULL
                  AND f.logical_path IS NOT NULL
                  AND TRIM(f.logical_path) <> ''
                """.formatted(ACTIVE_FILE),
            new MapSqlParameterSource("projectId", workspace.projectId()),
            String.class
        );
        if (logicalPaths.isEmpty()) {
            return;
        }

        Map<String, Directory> byPath = new LinkedHashMap<>();
        byPath.put("", root);
        byId.values().stream()
            .filter(directory -> !directory.root())
            .forEach(directory -> byPath.put(directory.relativePath(), directory));
        long nextVirtualId = -1L;
        for (LegacyDirectoryProjection.DirectoryPath projected
            : LegacyDirectoryProjection.project(projectRoots, logicalPaths)) {
            if (byPath.containsKey(projected.relativePath())) {
                continue;
            }
            Directory parent = byPath.get(projected.parentRelativePath());
            if (parent == null) {
                continue;
            }
            while (byId.containsKey(nextVirtualId)) {
                nextVirtualId -= 1;
            }
            Directory virtual = new Directory(
                nextVirtualId,
                parent.id(),
                projected.relativePath(),
                projected.displayName(),
                false,
                0,
                null,
                true
            );
            byId.put(nextVirtualId, virtual);
            byPath.put(projected.relativePath(), virtual);
            nextVirtualId -= 1;
        }
    }

    private List<UnifiedFileDtos.Breadcrumb> breadcrumbs(
        Workspace workspace,
        DirectoryIndex index,
        Directory directory
    ) {
        List<Directory> path = new ArrayList<>();
        Map<Long, Boolean> visited = new HashMap<>();
        Directory current = directory;
        while (current != null && path.size() < 256) {
            if (visited.put(current.id(), Boolean.TRUE) != null) {
                throw resourceNotFound();
            }
            path.add(current);
            current = current.parentId() == null ? null : index.byId().get(current.parentId());
        }
        if (path.isEmpty() || !Objects.equals(
            path.getLast().id(),
            workspace.rootDirectoryId()
        )) {
            throw resourceNotFound();
        }
        List<UnifiedFileDtos.Breadcrumb> result = new ArrayList<>(path.size());
        for (int indexValue = path.size() - 1; indexValue >= 0; indexValue--) {
            Directory item = path.get(indexValue);
            result.add(new UnifiedFileDtos.Breadcrumb(
                handle(workspace, item),
                item.displayName()
            ));
        }
        return List.copyOf(result);
    }

    private UnifiedFileDtos.BrowserEntry toDirectoryEntry(
        Workspace workspace,
        DirectoryIndex index,
        Directory directory,
        boolean hasChildren
    ) {
        String directoryHandle = handle(workspace, directory);
        String parentHandle = directory.parentId() == null
            ? null
            : handle(workspace, index.byId().get(directory.parentId()));
        return new UnifiedFileDtos.BrowserEntry(
            new UnifiedFileDtos.ResourceAccess(
                workspace.projectId().toString(),
                new UnifiedFileDtos.ResourceIdentity(
                    directoryHandle,
                    parentHandle,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null
                ),
                "DIRECTORY",
                "ACTIVE",
                "NOT_APPLICABLE",
                Set.of(FileAction.VIEW)
            ),
            directory.displayName(),
            null,
            null,
            null,
            null,
            timestamp(directory.updatedAt()),
            hasChildren,
            locationLabel(index, directory)
        );
    }

    private UnifiedFileDtos.BrowserEntry toFileEntry(
        Workspace workspace,
        DirectoryIndex index,
        FileRow file
    ) {
        Directory directory = locateDirectory(index, file);
        String storageState = storageState(file);
        return new UnifiedFileDtos.BrowserEntry(
            new UnifiedFileDtos.ResourceAccess(
                workspace.projectId().toString(),
                fileIdentity(workspace, index, directory, file),
                "FILE",
                "ACTIVE",
                storageState,
                allowedActions(storageState)
            ),
            file.name(),
            extension(file.name()),
            file.mimeType(),
            file.sizeBytes(),
            file.revisionNumber(),
            timestamp(file.updatedAt()),
            false,
            locationLabel(index, directory)
        );
    }

    private UnifiedFileDtos.FileDetail toDetail(
        Workspace workspace,
        DirectoryIndex index,
        FileRow file
    ) {
        Directory directory = locateDirectory(index, file);
        String storageState = storageState(file);
        return new UnifiedFileDtos.FileDetail(
            new UnifiedFileDtos.ResourceAccess(
                workspace.projectId().toString(),
                fileIdentity(workspace, index, directory, file),
                "FILE",
                "ACTIVE",
                storageState,
                allowedActions(storageState)
            ),
            file.name(),
            extension(file.name()),
            file.mimeType(),
            file.fileKind(),
            file.sizeBytes(),
            file.revisionNumber(),
            file.versionLabel(),
            file.discipline(),
            file.businessCategory(),
            timestamp(file.createdAt()),
            timestamp(file.updatedAt()),
            file.createdByName(),
            file.modifiedByName(),
            locationLabel(index, directory),
            file.previewState() == null ? "NOT_AVAILABLE" : file.previewState(),
            file.modelState() == null ? "NOT_APPLICABLE" : file.modelState()
        );
    }

    private UnifiedFileDtos.ResourceIdentity fileIdentity(
        Workspace workspace,
        DirectoryIndex index,
        Directory directory,
        FileRow file
    ) {
        String parentHandle = directory.parentId() == null
            ? null
            : handle(workspace, index.byId().get(directory.parentId()));
        String revisionHandle = file.revisionId() == null
            ? null
            : codec.revisionHandle(
                workspace.namespace(),
                file.revisionId(),
                workspace.identityMode()
            );
        return new UnifiedFileDtos.ResourceIdentity(
            handle(workspace, directory),
            parentHandle,
            codec.fileHandle(file.assetUuid(), workspace.identityMode()),
            revisionHandle,
            null,
            null,
            null,
            null
        );
    }

    private Directory locateDirectory(DirectoryIndex index, FileRow file) {
        if (file.logicalDirectoryId() != null) {
            Directory exact = index.byId().get(file.logicalDirectoryId());
            if (exact != null) {
                return exact;
            }
        }
        String parentPath = parentPath(file.logicalPath());
        return index.byId().values().stream()
            .filter(directory -> !directory.root())
            .filter(directory -> pathMatches(parentPath, directory.relativePath()))
            .max(Comparator.comparingInt(directory -> directory.relativePath().length()))
            .orElse(index.root());
    }

    private static String filePredicate(
        Directory directory,
        FileSearchScope scope,
        boolean search
    ) {
        String keyword = search
            ? " AND f.original_name LIKE :searchPattern ESCAPE '!'"
            : "";
        if (search && scope == FileSearchScope.PROJECT) {
            return "1 = 1" + keyword;
        }
        if (!search || scope == FileSearchScope.CURRENT_DIRECTORY) {
            return directFilePredicate(directory) + keyword;
        }
        if (directory.root()) {
            return "1 = 1" + keyword;
        }
        return """
            (
                EXISTS (
                    SELECT 1
                    FROM data_nas_directory_records scoped
                    WHERE scoped.project_id = f.project_id
                      AND scoped.id = f.logical_directory_id
                      AND scoped.status = 'ACTIVE'
                      AND scoped.deleted = 0
                      AND scoped.delete_token = 0
                      AND (
                          scoped.relative_path = :directoryPath
                          OR scoped.relative_path LIKE CONCAT(:directoryPath, '/%')
                      )
                )
                OR (
                    f.logical_directory_id IS NULL
                    AND (
                        %s = :directoryPath
                        OR %s LIKE CONCAT(:directoryPath, '/%%')
                        OR %s LIKE CONCAT('%%/', :directoryPath)
                        OR %s LIKE CONCAT('%%/', :directoryPath, '/%%')
                    )
                )
            )
            """.formatted(
            FILE_PARENT_PATH,
            FILE_PARENT_PATH,
            FILE_PARENT_PATH,
            FILE_PARENT_PATH
        ) + keyword;
    }

    private static String directFilePredicate(Directory directory) {
        String legacyMatch;
        if (directory.root()) {
            legacyMatch = """
                (
                    %s = ''
                    OR EXISTS (
                        SELECT 1
                        FROM data_asset_project_path_mappings mapping
                        WHERE mapping.project_id = f.project_id
                          AND mapping.enabled = 1
                          AND mapping.deleted = 0
                          AND TRIM(TRAILING '/' FROM REPLACE(mapping.nas_path, CHAR(92), '/'))
                              = TRIM(TRAILING '/' FROM %s)
                    )
                )
                """.formatted(FILE_PARENT_PATH, FILE_PARENT_PATH);
        } else {
            legacyMatch = """
                (
                    %s = :directoryPath
                    OR %s LIKE CONCAT('%%/', :directoryPath)
                )
                """.formatted(FILE_PARENT_PATH, FILE_PARENT_PATH);
        }
        return "(f.logical_directory_id = :directoryId"
            + " OR (f.logical_directory_id IS NULL AND " + legacyMatch + "))";
    }

    private static MapSqlParameterSource baseParameters(
        Workspace workspace,
        Directory directory
    ) {
        return new MapSqlParameterSource()
            .addValue("projectId", workspace.projectId())
            .addValue("directoryId", directory.id())
            .addValue("directoryPath", directory.relativePath());
    }

    private long count(String sql, MapSqlParameterSource parameters) {
        Long value = jdbcTemplate.queryForObject(sql, parameters, Long.class);
        return value == null ? 0 : value;
    }

    private int decodeOffset(Workspace workspace, String context, String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return 0;
        }
        try {
            return codec.cursorOffset(workspace.namespace(), context, cursor);
        } catch (IllegalArgumentException exception) {
            throw invalidContext();
        }
    }

    private String handle(Workspace workspace, Directory directory) {
        if (directory == null) {
            throw resourceNotFound();
        }
        if (directory.virtual()) {
            return codec.legacyPathDirectoryHandle(
                workspace.namespace(),
                directory.relativePath()
            );
        }
        return codec.directoryHandle(
            workspace.namespace(),
            directory.id(),
            workspace.identityMode()
        );
    }

    private static String storageState(FileRow file) {
        if (file.activeObjectCount() == 0) {
            return "NAS_ONLY";
        }
        if (file.activeObjectCount() == 1 && file.readableObjectCount() == 1) {
            return "OBJECT_STORED";
        }
        return "OBJECT_REPAIR_REQUIRED";
    }

    private static Set<FileAction> allowedActions(String storageState) {
        EnumSet<FileAction> actions = EnumSet.of(FileAction.VIEW);
        if ("OBJECT_STORED".equals(storageState)) {
            actions.add(FileAction.PREVIEW);
            actions.add(FileAction.DOWNLOAD);
        }
        return Set.copyOf(actions);
    }

    private static String locationLabel(DirectoryIndex index, Directory directory) {
        List<String> names = new ArrayList<>();
        Map<Long, Boolean> visited = new HashMap<>();
        Directory current = directory;
        while (current != null && names.size() < 256) {
            if (visited.put(current.id(), Boolean.TRUE) != null) {
                break;
            }
            names.add(current.displayName());
            current = current.parentId() == null ? null : index.byId().get(current.parentId());
        }
        java.util.Collections.reverse(names);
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

    private static String extension(String name) {
        if (name == null) {
            return null;
        }
        int separator = name.lastIndexOf('.');
        if (separator <= 0 || separator == name.length() - 1) {
            return null;
        }
        return name.substring(separator + 1).toLowerCase(Locale.ROOT);
    }

    private static String likePattern(String value) {
        String escaped = value.trim()
            .replace("!", "!!")
            .replace("%", "!%")
            .replace("_", "!_");
        return "%" + escaped + "%";
    }

    private static String timestamp(Timestamp value) {
        return value == null ? null : value.toInstant().toString();
    }

    private static MapSqlParameterSource copy(MapSqlParameterSource source) {
        MapSqlParameterSource copy = new MapSqlParameterSource();
        source.getValues().forEach(copy::addValue);
        return copy;
    }

    private static Directory mapDirectory(ResultSet rs) throws SQLException {
        return new Directory(
            rs.getLong("id"),
            nullableLong(rs, "parent_id"),
            nullToEmpty(rs.getString("relative_path")),
            rs.getString("display_name"),
            rs.getBoolean("root_node"),
            rs.getInt("sort_order"),
            rs.getTimestamp("updated_at"),
            false
        );
    }

    private static Directory mapDirectory(ResultSet rs, int rowNum) throws SQLException {
        return mapDirectory(rs);
    }

    private static FileRow mapFile(ResultSet rs, int rowNum) throws SQLException {
        return mapFile(rs);
    }

    private static FileRow mapFile(ResultSet rs) throws SQLException {
        return new FileRow(
            rs.getLong("project_id"),
            rs.getString("asset_uuid"),
            rs.getString("original_name"),
            rs.getString("file_kind"),
            rs.getString("mime_type"),
            nullableLong(rs, "size_bytes"),
            nullableInteger(rs, "revision_no"),
            coalesce(rs.getString("version_label"), rs.getString("version_no")),
            rs.getString("discipline"),
            rs.getString("business_tag"),
            nullableLong(rs, "logical_directory_id"),
            rs.getString("logical_path"),
            nullableLong(rs, "current_revision_id"),
            rs.getTimestamp("created_at"),
            rs.getTimestamp("updated_at"),
            rs.getString("created_by_name"),
            rs.getString("modified_by_name"),
            nullableInt(rs, "active_count"),
            nullableInt(rs, "readable_count"),
            rs.getString("preview_state"),
            rs.getString("model_state")
        );
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Integer nullableInteger(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static int nullableInt(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? 0 : value;
    }

    private static String coalesce(String first, String second) {
        return first == null || first.isBlank() ? second : first;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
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
            "文件浏览上下文无效，请刷新后重试",
            HttpStatus.BAD_REQUEST
        );
    }

    private record Workspace(
        Long projectId,
        String namespace,
        Long rootDirectoryId,
        String storageMode,
        FileDirectoryIdentityMode identityMode
    ) {
    }

    private record Directory(
        Long id,
        Long parentId,
        String relativePath,
        String displayName,
        boolean root,
        int sortOrder,
        Timestamp updatedAt,
        boolean virtual
    ) {
    }

    private record DirectoryIndex(
        Directory root,
        Map<Long, Directory> byId
    ) {
    }

    private record FileRow(
        Long projectId,
        String assetUuid,
        String name,
        String fileKind,
        String mimeType,
        Long sizeBytes,
        Integer revisionNumber,
        String versionLabel,
        String discipline,
        String businessCategory,
        Long logicalDirectoryId,
        String logicalPath,
        Long revisionId,
        Timestamp createdAt,
        Timestamp updatedAt,
        String createdByName,
        String modifiedByName,
        int activeObjectCount,
        int readableObjectCount,
        String previewState,
        String modelState
    ) {
    }
}
