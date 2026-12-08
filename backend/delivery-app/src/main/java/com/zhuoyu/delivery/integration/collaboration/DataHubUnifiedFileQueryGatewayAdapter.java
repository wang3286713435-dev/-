package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.datasteward.nas.initialization.CurrentNasFileEligibility;
import com.zhuoyu.delivery.datasteward.thumbnail.AuthoritativeFileThumbnailResolver;
import com.zhuoyu.delivery.datasteward.thumbnail.FileThumbnailTarget;
import com.zhuoyu.delivery.datasteward.revision.FileContentEvidenceRepository;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.contract.file.FileSearchMatchType;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional(readOnly = true)
public class DataHubUnifiedFileQueryGatewayAdapter implements UnifiedFileQueryGateway {

    // relative_path is VARCHAR(1024). Even one-character path segments cannot
    // form more than 513 persisted nodes including the root, so this guard is
    // above every schema-valid tree while still bounding corrupt/cyclic data.
    private static final int MAX_DIRECTORY_TREE_NODES = 1025;

    private static final Pattern PLATFORM_ASSET_CODE_PATTERN = Pattern.compile(
        "(?=.*[A-Z])[A-Z0-9][A-Z0-9._-]{2,127}"
    );

    private static final String FILE_PLATFORM_CODE_JOIN = """
        LEFT JOIN data_file_platform_asset_codes file_code
          ON file_code.project_id = f.project_id
         AND file_code.file_id = f.id
        """;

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
        """ + FileContentEvidenceRepository.SUMMARY_COLUMNS + ", (" + CurrentNasFileEligibility.SQL + ") AS nas_read_only, " + """
            f.id AS file_row_id,
            f.project_id,
            f.asset_uuid,
            file_code.platform_asset_code,
            f.original_name,
            f.file_kind,
            f.mime_type,
            f.size_bytes,
            f.version_no,
            f.discipline,
            f.business_tag,
            f.logical_directory_id,
            f.logical_path,
            CASE
                WHEN f.current_revision_id IS NOT NULL
                 AND EXISTS (
                    SELECT 1
                    FROM data_file_revisions fixed_revision
                    JOIN data_file_revision_objects fixed_binding
                      ON fixed_binding.project_id = fixed_revision.project_id
                     AND fixed_binding.file_id = fixed_revision.file_id
                     AND fixed_binding.revision_id = fixed_revision.id
                     AND fixed_binding.current_read = 1
                     AND fixed_binding.retired_at IS NULL
                    JOIN data_file_object_versions fixed_version
                      ON fixed_version.id = fixed_binding.object_version_id
                     AND fixed_version.file_id = fixed_revision.file_id
                     AND fixed_version.active = 1
                     AND fixed_version.deleted = 0
                     AND fixed_version.delete_token = 0
                     AND fixed_version.storage_state = 'OBJECT_STORED'
                    JOIN data_storage_objects fixed_object
                      ON fixed_object.id = fixed_version.storage_object_id
                     AND fixed_object.deleted = 0
                     AND fixed_object.delete_token = 0
                     AND fixed_object.storage_state = 'OBJECT_STORED'
                    WHERE fixed_revision.project_id = f.project_id
                      AND fixed_revision.file_id = f.id
                      AND fixed_revision.id = f.current_revision_id
                      AND fixed_revision.status = 'READY'
                      AND LOWER(fixed_revision.checksum) = LOWER(fixed_version.checksum)
                      AND LOWER(fixed_version.checksum) = LOWER(fixed_object.checksum)
                      AND fixed_revision.size_bytes = fixed_version.size_bytes
                      AND fixed_version.size_bytes = fixed_object.size_bytes
                 )
                    THEN f.current_revision_id
                ELSE NULL
            END AS current_revision_id,
            f.source_state,
            f.process_status,
            f.created_at,
            f.updated_at,
            f.row_version,
            creator.display_name AS created_by_name,
            modifier.display_name AS modified_by_name,
            revision.revision_no,
            revision.version_label,
            (
                SELECT COUNT(*)
                FROM data_file_object_versions version
                WHERE version.file_id = f.id
                  AND version.active = 1
                  AND version.deleted = 0
                  AND version.delete_token = 0
            ) AS active_count,
            (
                SELECT COUNT(*)
                FROM data_file_object_versions version
                JOIN data_storage_objects object
                  ON object.id = version.storage_object_id
                 AND object.storage_state = 'OBJECT_STORED'
                 AND object.deleted = 0
                 AND object.delete_token = 0
                WHERE version.file_id = f.id
                  AND version.active = 1
                  AND version.storage_state = 'OBJECT_STORED'
                  AND version.deleted = 0
                  AND version.delete_token = 0
            ) AS readable_count,
            (
                SELECT COUNT(*)
                FROM data_objectification_job_items queue_item
                WHERE queue_item.project_id = f.project_id
                  AND queue_item.file_id = f.id
                  AND queue_item.deleted = 0
                  AND queue_item.delete_token = 0
                  AND queue_item.item_status IN ('PENDING', 'RUNNING', 'RETRY_WAIT')
            ) AS active_queue_count,
            (
                SELECT CASE
                    WHEN MAX(CASE
                        WHEN artifact.preview_status = 'AVAILABLE'
                         AND artifact.storage_state = 'OBJECT_STORED'
                            THEN 1 ELSE 0 END) = 1
                        THEN 'AVAILABLE'
                    WHEN MAX(CASE
                        WHEN artifact.preview_status IN ('PENDING', 'PROCESSING')
                            THEN 1 ELSE 0 END) = 1
                        THEN 'PROCESSING'
                    WHEN MAX(CASE
                        WHEN artifact.preview_status = 'FAILED'
                            THEN 1 ELSE 0 END) = 1
                        THEN 'FAILED'
                    ELSE 'NOT_AVAILABLE'
                END
                FROM data_preview_artifacts artifact
                WHERE artifact.file_id = f.id
                  AND artifact.deleted = 0
                  AND artifact.delete_token = 0
            ) AS preview_state,
            (
                SELECT CASE
                    WHEN MAX(CASE
                        WHEN integration.published_revision_id IS NOT NULL
                         AND integration.archived_at IS NULL
                            THEN 1 ELSE 0 END) = 1
                        THEN 'READY'
                    WHEN MAX(CASE
                        WHEN integration.status = 'PUBLISHED'
                            THEN 1 ELSE 0 END) = 1
                        THEN 'READY'
                    WHEN MAX(CASE
                        WHEN integration.status IN ('PROCESSING', 'PENDING')
                            THEN 1 ELSE 0 END) = 1
                        THEN 'PROCESSING'
                    ELSE 'NOT_READY'
                END
                FROM data_model_integrations integration
                WHERE integration.project_id = f.project_id
                  AND integration.model_file_id = f.id
                  AND integration.deleted = 0
                  AND integration.delete_token = 0
            ) AS model_state
        FROM data_file_resources f
        LEFT JOIN data_file_platform_asset_codes file_code
          ON file_code.project_id = f.project_id
         AND file_code.file_id = f.id
        LEFT JOIN core_users creator
          ON creator.id = f.created_by
        LEFT JOIN core_users modifier
          ON modifier.id = f.updated_by
        LEFT JOIN data_file_revisions revision
          ON revision.project_id = f.project_id
         AND revision.file_id = f.id
         AND revision.id = f.current_revision_id
        """ + FileContentEvidenceRepository.CURRENT_JOIN_SQL;

    private static final String PROJECTED_FILE_SELECT = FILE_SELECT.replace(
        "    f.logical_path,",
        "    NULL AS logical_path,"
    );

    private static final String ACTIVE_FILE = """
        f.project_id = :projectId
        AND f.deleted = 0
        AND f.delete_token = 0
        AND UPPER(COALESCE(f.process_status, 'ACTIVE')) NOT IN (
            'QUARANTINED', 'DELETED', 'DELETE_REQUESTED', 'PENDING_DELETE'
        )
        AND f.logical_quarantine_record_id IS NULL
        AND (UPPER(COALESCE(f.process_status, 'ACTIVE')) <> 'CONTENT_VERIFICATION_PENDING'
             OR (""" + CurrentNasFileEligibility.SQL + "))";

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final UnifiedFileOpaqueCodec codec;
    private final AuthoritativeFileThumbnailResolver thumbnailResolver;

    public DataHubUnifiedFileQueryGatewayAdapter(
        NamedParameterJdbcTemplate jdbcTemplate,
        UnifiedFileOpaqueCodec codec
    ) {
        this(jdbcTemplate, codec, null);
    }

    @Autowired
    public DataHubUnifiedFileQueryGatewayAdapter(
        NamedParameterJdbcTemplate jdbcTemplate,
        UnifiedFileOpaqueCodec codec,
        AuthoritativeFileThumbnailResolver thumbnailResolver
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.codec = codec;
        this.thumbnailResolver = thumbnailResolver;
    }

    @Override
    public UnifiedFileDtos.BrowserPage root(Long projectId, int limit, String cursor) {
        Workspace workspace = requireWorkspace(projectId);
        if (useProjectedReads(workspace)) {
            Directory root = loadDirectoryById(workspace, workspace.rootDirectoryId());
            return browseProjected(workspace, root, limit, cursor);
        }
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
        if (useProjectedReads(workspace)) {
            Directory directory = requireProjectedDirectory(workspace, directoryId);
            return browseProjected(workspace, directory, limit, cursor);
        }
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
        FileSearchScope effectiveScope = scope == null ? FileSearchScope.PROJECT : scope;
        if (useProjectedReads(workspace)) {
            Directory directory = effectiveScope == FileSearchScope.PROJECT
                ? loadDirectoryById(workspace, workspace.rootDirectoryId())
                : requireProjectedDirectory(workspace, directoryId);
            return searchProjected(
                workspace,
                directory,
                query,
                effectiveScope,
                limit,
                cursor
            );
        }
        DirectoryIndex directories = loadDirectories(workspace);
        Directory directory = effectiveScope == FileSearchScope.PROJECT
            ? directories.root()
            : requireDirectory(workspace, directories, directoryId);
        return browse(
            workspace,
            directories,
            directory,
            query,
            effectiveScope,
            limit,
            cursor
        );
    }

    private UnifiedFileDtos.BrowserPage searchProjected(
        Workspace workspace,
        Directory directory,
        String query,
        FileSearchScope scope,
        int limit,
        String cursor
    ) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        String normalizedQuery = query == null ? "" : query.trim();
        String context = projectedContext(
            workspace,
            "search:" + scope + ":" + handle(workspace, directory) + ":"
                + normalizedQuery + ":" + safeLimit
        );
        ProjectedCursor position = decodeProjectedCursor(workspace, context, cursor);
        SearchCriterion criterion = searchCriterion(workspace, normalizedQuery);
        MapSqlParameterSource parameters = baseParameters(workspace, directory)
            .addValue("directorySearchPattern", likePattern(
                normalizedQuery
            ))
            .addValue("searchPattern", likePattern(normalizedQuery))
            .addValue("exactFileId", criterion.fileId())
            .addValue("exactAssetUuid", criterion.assetUuid())
            .addValue("exactPlatformAssetCode", criterion.platformAssetCode());
        String directoryScope = projectedDirectoryScope(directory, scope);
        String filePredicate = projectedFileSearchPredicate(directory, scope);
        long directoryCount = count(
            """
                SELECT COUNT(*)
                FROM data_nas_directory_records d
                WHERE d.project_id = :projectId
                  AND d.status = 'ACTIVE'
                  AND d.deleted = 0
                  AND d.delete_token = 0
                  AND %s
                  AND d.display_name LIKE :directorySearchPattern ESCAPE '!'
                """.formatted(directoryScope),
            parameters
        );
        long fileCount = count(
            "SELECT COUNT(*) FROM data_file_resources f\n"
                + FILE_PLATFORM_CODE_JOIN
                + "WHERE "
                + ACTIVE_FILE
                + " AND " + filePredicate,
            parameters
        );
        long total = directoryCount + fileCount;
        List<Directory> directories = List.of();
        boolean directoryHasMore = false;
        if (position.phase() == ProjectedCursorPhase.DIRECTORY) {
            directories = queryProjectedSearchDirectories(
                directoryScope,
                parameters,
                safeLimit + 1,
                position
            );
            directoryHasMore = directories.size() > safeLimit;
            if (directoryHasMore) {
                directories = directories.subList(0, safeLimit);
            }
        }
        int remaining = safeLimit - directories.size();
        ProjectedCursor filePosition = position.phase() == ProjectedCursorPhase.FILE
            ? position
            : ProjectedCursor.fileStart();
        List<FileRow> files = remaining == 0 ? List.of() : queryProjectedFileRows(
                PROJECTED_FILE_SELECT,
                filePredicate,
                parameters,
                remaining + 1,
                filePosition
            );
        boolean fileHasMore = files.size() > remaining;
        if (fileHasMore) {
            files = files.subList(0, remaining);
        }
        List<Directory> seeds = new ArrayList<>();
        seeds.add(directory);
        seeds.addAll(directories);
        seeds.addAll(loadFileDirectories(workspace, files));
        DirectoryIndex index = loadDirectoryBatchAncestors(workspace, seeds);

        List<UnifiedFileDtos.BrowserEntry> items = new ArrayList<>(safeLimit);
        directories.stream()
            .map(item -> toSearchDirectoryEntry(
                workspace,
                index,
                item,
                item.hasChildren()
            ))
            .forEach(items::add);
        files.stream()
            .map(file -> toFileEntry(workspace, index, file, criterion))
            .forEach(items::add);
        String nextCursor = null;
        if (!items.isEmpty()) {
            if (directoryHasMore) {
                nextCursor = encodeProjectedCursor(
                    workspace,
                    context,
                    ProjectedCursor.afterDirectory(directories.getLast())
                );
            } else if (directories.size() == safeLimit && fileCount > 0) {
                nextCursor = encodeProjectedCursor(
                    workspace,
                    context,
                    ProjectedCursor.fileStart()
                );
            } else if (fileHasMore) {
                nextCursor = encodeProjectedCursor(
                    workspace,
                    context,
                    ProjectedCursor.afterFile(files.getLast())
                );
            }
        }
        return new UnifiedFileDtos.BrowserPage(
            workspace.projectId().toString(),
            handle(workspace, directory),
            directoryAccess(workspace, index, directory),
            workspace.identityMode(),
            breadcrumbs(workspace, index, directory),
            List.copyOf(items),
            nextCursor,
            nextCursor != null,
            total
        );
    }

    @Override
    public UnifiedFileDtos.FileDetail detail(Long projectId, String fileId) {
        Workspace workspace = requireWorkspace(projectId);
        boolean projected = useProjectedReads(workspace);
        String assetUuid;
        try {
            assetUuid = codec.assetUuid(fileId, workspace.identityMode());
        } catch (IllegalArgumentException exception) {
            throw invalidContext();
        }
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("assetUuid", assetUuid);
        String fileSelect = projected ? PROJECTED_FILE_SELECT : FILE_SELECT;
        List<FileRow> rows = jdbcTemplate.query(
            fileSelect + "\nWHERE " + ACTIVE_FILE + "\nAND f.asset_uuid = :assetUuid\nLIMIT 2",
            parameters,
            (rs, rowNum) -> mapFile(rs)
        );
        if (rows.size() != 1) {
            return null;
        }
        if (projected) {
            FileRow file = rows.getFirst();
            if (file.logicalDirectoryId() == null) {
                throw resourceNotFound();
            }
            List<Directory> targets = loadFileDirectories(workspace, List.of(file));
            DirectoryIndex directories = loadDirectoryBatchAncestors(workspace, targets);
            return toDetail(workspace, directories, file);
        }
        DirectoryIndex directories = loadDirectories(workspace);
        return toDetail(workspace, directories, rows.getFirst());
    }

    @Override
    public Map<String, String> readyFileRevisions(Long projectId, FileDirectoryIdentityMode mode, Map<String, String> selected) {
        if (selected.isEmpty()) return Map.of();
        var uuids = selected.keySet().stream().map(id -> codec.assetUuid(id, mode)).toList();
        Map<String, String> ready = new HashMap<>();
        jdbcTemplate.query(com.zhuoyu.delivery.visualization.bimlw.viewer.JdbcBimLwV2ViewerStore.readyFilePageSql(),
            Map.of("projectId", projectId, "assetUuids", uuids), rs -> {
                var currentMode = "OBJECT_PRIMARY".equalsIgnoreCase(rs.getString("storage_mode"))
                    ? FileDirectoryIdentityMode.CANONICAL : FileDirectoryIdentityMode.LEGACY_HYBRID;
                if (currentMode != mode || !DataHubBimLwV2FilePreviewSourceResolver.supportedIfc(
                    rs.getString("file_kind"), rs.getString("name"), rs.getString("mime_type"))) return;
                var fileId = codec.fileHandle(rs.getString("asset_uuid"), mode);
                var revisionId = codec.revisionHandle(rs.getString("namespace_key"), rs.getLong("revision_id"), mode);
                if (revisionId.equals(selected.get(fileId))) ready.put(fileId, revisionId);
            });
        return ready;
    }

    public List<UnifiedFileDtos.BrowserEntry> modelFileEntries(Long projectId, List<String> fileIds) {
        if (fileIds.isEmpty()) return List.of();
        if (fileIds.size() > 100) throw invalidContext();
        Workspace workspace = requireWorkspace(projectId);
        List<String> uuids;
        try {
            uuids = fileIds.stream().map(id -> codec.assetUuid(id, workspace.identityMode())).distinct().toList();
        } catch (IllegalArgumentException invalid) { throw invalidContext(); }
        boolean projected = useProjectedReads(workspace);
        var parameters = new MapSqlParameterSource("projectId", projectId).addValue("assetUuids", uuids);
        List<FileRow> rows = jdbcTemplate.query((projected ? PROJECTED_FILE_SELECT : FILE_SELECT)
            + "\nWHERE " + ACTIVE_FILE + "\nAND f.asset_uuid IN (:assetUuids)", parameters, (rs, n) -> mapFile(rs));
        if (rows.size() != uuids.size()) throw resourceNotFound();
        DirectoryIndex index = projected
            ? loadDirectoryBatchAncestors(workspace, loadFileDirectories(workspace, rows))
            : loadDirectories(workspace);
        return rows.stream().map(file -> {
            var base = toFileEntry(workspace, index, file);
            return new UnifiedFileDtos.BrowserEntry(base.access(), base.name(), base.extension(), base.mimeType(),
                base.sizeBytes(), base.revisionNumber(), base.modifiedAt(), false, base.locationLabel(),
                file.platformAssetCode(), null, null, breadcrumbs(workspace, index, locateDirectory(index, file)));
        }).toList();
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
                + query.trim() + ":" + safeLimit
            : "entries:" + handle(workspace, directory) + ":" + safeLimit;
        int offset = decodeOffset(workspace, context, cursor);
        MapSqlParameterSource parameters = baseParameters(workspace, directory);
        SearchCriterion criterion = search
            ? searchCriterion(workspace, query)
            : SearchCriterion.none();
        String filePredicate = filePredicate(directory, scope, search);
        if (search) {
            parameters
                .addValue("searchPattern", likePattern(query))
                .addValue("exactFileId", criterion.fileId())
                .addValue("exactAssetUuid", criterion.assetUuid())
                .addValue("exactPlatformAssetCode", criterion.platformAssetCode());
        }

        List<Directory> matchingDirectories = matchingDirectories(
            directoryIndex,
            directory,
            query,
            scope
        );
        long directoryCount = matchingDirectories.size();
        long fileCount = count(
            "SELECT COUNT(*) FROM data_file_resources f\n"
                + FILE_PLATFORM_CODE_JOIN
                + "WHERE "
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
                .map(item -> toSearchDirectoryEntry(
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
                FILE_SELECT,
                filePredicate,
                parameters,
                remaining,
                fileOffset,
                criterion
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
            directoryAccess(workspace, directoryIndex, directory),
            workspace.identityMode(),
            breadcrumbs(workspace, directoryIndex, directory),
            List.copyOf(items),
            nextCursor,
            hasMore,
            total
        );
    }

    private UnifiedFileDtos.BrowserPage browseProjected(
        Workspace workspace,
        Directory directory,
        int limit,
        String cursor
    ) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        String context = projectedContext(
            workspace,
            "entries:" + handle(workspace, directory) + ":" + safeLimit
        );
        ProjectedCursor position = decodeProjectedCursor(workspace, context, cursor);
        MapSqlParameterSource parameters = baseParameters(workspace, directory)
            .addValue("parentId", directory.id());
        long directoryCount = count(
            """
                SELECT COUNT(*)
                FROM data_nas_directory_records d
                WHERE d.project_id = :projectId
                  AND d.parent_id = :parentId
                  AND d.status = 'ACTIVE'
                  AND d.deleted = 0
                  AND d.delete_token = 0
                """,
            parameters
        );
        long fileCount = count(
            "SELECT COUNT(*) FROM data_file_resources f WHERE "
                + ACTIVE_FILE
                + " AND f.logical_directory_id = :directoryId",
            parameters
        );
        long total = directoryCount + fileCount;

        DirectoryIndex baseIndex = loadDirectoryAncestors(workspace, directory);
        List<UnifiedFileDtos.BrowserEntry> items = new ArrayList<>(safeLimit);
        DirectoryIndex pageIndex = baseIndex;
        boolean directoryHasMore = false;
        if (position.phase() == ProjectedCursorPhase.DIRECTORY) {
            List<Directory> directories = queryProjectedDirectories(
                workspace,
                directory,
                safeLimit + 1,
                position
            );
            directoryHasMore = directories.size() > safeLimit;
            if (directoryHasMore) {
                directories = directories.subList(0, safeLimit);
            }
            Map<Long, Directory> pageDirectories = new LinkedHashMap<>(baseIndex.byId());
            directories.forEach(item -> pageDirectories.put(item.id(), item));
            pageIndex = new DirectoryIndex(baseIndex.root(), Map.copyOf(pageDirectories));
            DirectoryIndex finalPageIndex = pageIndex;
            directories.stream()
                .map(item -> toDirectoryEntry(
                    workspace,
                    finalPageIndex,
                    item,
                    item.hasChildren()
                ))
                .forEach(items::add);

            if (items.size() == safeLimit) {
                Directory last = directories.getLast();
                String nextCursor = directoryHasMore
                    ? encodeProjectedCursor(
                        workspace,
                        context,
                        ProjectedCursor.afterDirectory(last)
                    )
                    : fileCount > 0
                        ? encodeProjectedCursor(
                            workspace,
                            context,
                            ProjectedCursor.fileStart()
                        )
                        : null;
                return projectedPage(
                    workspace,
                    directory,
                    baseIndex,
                    items,
                    nextCursor,
                    total
                );
            }
        }
        int remaining = safeLimit - items.size();
        ProjectedCursor filePosition = position.phase() == ProjectedCursorPhase.FILE
            ? position
            : ProjectedCursor.fileStart();
        if (remaining > 0) {
            List<FileRow> files = queryProjectedFileRows(
                PROJECTED_FILE_SELECT,
                "f.logical_directory_id = :directoryId",
                parameters,
                remaining + 1,
                filePosition
            );
            boolean fileHasMore = files.size() > remaining;
            if (fileHasMore) {
                files = files.subList(0, remaining);
            }
            DirectoryIndex finalPageIndex = pageIndex;
            files.stream()
                .map(file -> toFileEntry(workspace, finalPageIndex, file))
                .forEach(items::add);
            String nextCursor = fileHasMore
                ? encodeProjectedCursor(
                    workspace,
                    context,
                    ProjectedCursor.afterFile(files.getLast())
                )
                : null;
            return projectedPage(
                workspace,
                directory,
                baseIndex,
                items,
                nextCursor,
                total
            );
        }

        return projectedPage(
            workspace,
            directory,
            baseIndex,
            items,
            null,
            total
        );
    }

    private UnifiedFileDtos.BrowserPage projectedPage(
        Workspace workspace,
        Directory directory,
        DirectoryIndex baseIndex,
        List<UnifiedFileDtos.BrowserEntry> items,
        String nextCursor,
        long total
    ) {
        return new UnifiedFileDtos.BrowserPage(
            workspace.projectId().toString(),
            handle(workspace, directory),
            directoryAccess(workspace, baseIndex, directory),
            workspace.identityMode(),
            breadcrumbs(workspace, baseIndex, directory),
            List.copyOf(items),
            nextCursor,
            nextCursor != null,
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
        String fileSelect,
        String predicate,
        MapSqlParameterSource baseParameters,
        int limit,
        long offset,
        SearchCriterion criterion
    ) {
        return queryFileRows(fileSelect, predicate, baseParameters, limit, offset).stream()
            .map(file -> toFileEntry(workspace, directories, file, criterion))
            .toList();
    }

    private List<FileRow> queryFileRows(
        String fileSelect,
        String predicate,
        MapSqlParameterSource baseParameters,
        int limit,
        long offset
    ) {
        MapSqlParameterSource parameters = copy(baseParameters)
            .addValue("limit", limit)
            .addValue("offset", offset);
        return jdbcTemplate.query(
            fileSelect
                + "\nWHERE " + ACTIVE_FILE
                + "\nAND " + predicate
                + "\nORDER BY f.original_name ASC, f.id ASC"
                + "\nLIMIT :limit OFFSET :offset",
            parameters,
            (rs, rowNum) -> mapFile(rs)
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
                workspace.workspace_status,
                workspace.directory_projection_state,
                workspace.directory_projection_generation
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
                rs.getString("directory_projection_state"),
                rs.getLong("directory_projection_generation"),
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

    private boolean useProjectedReads(Workspace workspace) {
        return "READY".equalsIgnoreCase(workspace.directoryProjectionState());
    }

    private List<Directory> queryProjectedDirectories(
        Workspace workspace,
        Directory directory,
        int limit,
        ProjectedCursor cursor
    ) {
        return jdbcTemplate.query("""
            SELECT
                d.id,
                d.parent_id,
                d.relative_path,
                d.display_name,
                d.root_node,
                d.sort_order,
                d.updated_at,
                d.row_version,
                d.legacy_identity_source,
                d.directory_identity_digest,
                d.legacy_alias_digest,
                EXISTS (
                    SELECT 1
                    FROM data_nas_directory_records child
                    WHERE child.project_id = d.project_id
                      AND child.parent_id = d.id
                      AND child.status = 'ACTIVE'
                      AND child.deleted = 0
                      AND child.delete_token = 0
                    LIMIT 1
                ) AS has_children
            FROM data_nas_directory_records d
            WHERE d.project_id = :projectId
              AND d.parent_id = :parentId
              AND d.status = 'ACTIVE'
              AND d.deleted = 0
              AND d.delete_token = 0
              AND (
                  :afterDirectoryId IS NULL
                  OR d.display_name > :afterDirectoryName
                  OR (
                      d.display_name = :afterDirectoryName
                      AND d.relative_path > :afterDirectoryPath
                  )
                  OR (
                      d.display_name = :afterDirectoryName
                      AND d.relative_path = :afterDirectoryPath
                      AND d.id > :afterDirectoryId
                  )
              )
            ORDER BY d.display_name ASC, d.relative_path ASC, d.id ASC
            LIMIT :directoryLimit
            """, new MapSqlParameterSource()
                .addValue("projectId", workspace.projectId())
                .addValue("parentId", directory.id())
                .addValue("directoryLimit", limit)
                .addValue("afterDirectoryName", cursor.firstKey())
                .addValue("afterDirectoryPath", cursor.secondKey())
                .addValue(
                    "afterDirectoryId",
                    cursor.hasPosition() ? cursor.rowId() : null
                ),
            (rs, rowNum) -> mapProjectedDirectory(rs));
    }

    private List<FileRow> queryProjectedFileRows(
        String fileSelect,
        String predicate,
        MapSqlParameterSource baseParameters,
        int limit,
        ProjectedCursor cursor
    ) {
        MapSqlParameterSource parameters = copy(baseParameters)
            .addValue("limit", limit)
            .addValue("afterFileName", cursor.firstKey())
            .addValue("afterFileId", cursor.hasPosition() ? cursor.rowId() : null);
        return jdbcTemplate.query(
            fileSelect
                + "\nWHERE " + ACTIVE_FILE
                + "\nAND " + predicate
                + "\nAND ("
                + "\n    :afterFileId IS NULL"
                + "\n    OR f.original_name > :afterFileName"
                + "\n    OR (f.original_name = :afterFileName AND f.id > :afterFileId)"
                + "\n)"
                + "\nORDER BY f.original_name ASC, f.id ASC"
                + "\nLIMIT :limit",
            parameters,
            (rs, rowNum) -> mapFile(rs)
        );
    }

    private List<Directory> queryProjectedSearchDirectories(
        String scopePredicate,
        MapSqlParameterSource baseParameters,
        int limit,
        ProjectedCursor cursor
    ) {
        MapSqlParameterSource parameters = copy(baseParameters)
            .addValue("directoryLimit", limit)
            .addValue("afterDirectoryName", cursor.firstKey())
            .addValue("afterDirectoryPath", cursor.secondKey())
            .addValue(
                "afterDirectoryId",
                cursor.hasPosition() ? cursor.rowId() : null
            );
        return jdbcTemplate.query("""
            SELECT
                d.id,
                d.parent_id,
                d.relative_path,
                d.display_name,
                d.root_node,
                d.sort_order,
                d.updated_at,
                d.row_version,
                d.legacy_identity_source,
                d.directory_identity_digest,
                d.legacy_alias_digest,
                EXISTS (
                    SELECT 1
                    FROM data_nas_directory_records child
                    WHERE child.project_id = d.project_id
                      AND child.parent_id = d.id
                      AND child.status = 'ACTIVE'
                      AND child.deleted = 0
                      AND child.delete_token = 0
                    LIMIT 1
                ) AS has_children
            FROM data_nas_directory_records d
            WHERE d.project_id = :projectId
              AND d.status = 'ACTIVE'
              AND d.deleted = 0
              AND d.delete_token = 0
              AND %s
              AND d.display_name LIKE :directorySearchPattern ESCAPE '!'
              AND (
                  :afterDirectoryId IS NULL
                  OR d.display_name > :afterDirectoryName
                  OR (
                      d.display_name = :afterDirectoryName
                      AND d.relative_path > :afterDirectoryPath
                  )
                  OR (
                      d.display_name = :afterDirectoryName
                      AND d.relative_path = :afterDirectoryPath
                      AND d.id > :afterDirectoryId
                  )
              )
            ORDER BY d.display_name ASC, d.relative_path ASC, d.id ASC
            LIMIT :directoryLimit
            """.formatted(scopePredicate), parameters,
            (rs, rowNum) -> mapProjectedDirectory(rs));
    }

    private List<Directory> loadFileDirectories(
        Workspace workspace,
        List<FileRow> files
    ) {
        List<Long> ids = files.stream()
            .map(FileRow::logicalDirectoryId)
            .distinct()
            .toList();
        if (ids.stream().anyMatch(Objects::isNull)) {
            throw resourceNotFound();
        }
        List<Directory> directories = loadDirectoriesByIds(workspace, ids);
        Set<Long> requestedIds = Set.copyOf(ids);
        Set<Long> returnedIds = directories.stream()
            .map(Directory::id)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (directories.size() != requestedIds.size()
            || !returnedIds.equals(requestedIds)) {
            throw resourceNotFound();
        }
        return directories;
    }

    private DirectoryIndex loadDirectoryBatchAncestors(
        Workspace workspace,
        List<Directory> seeds
    ) {
        List<Long> seedIds = seeds.stream()
            .map(Directory::id)
            .distinct()
            .sorted()
            .toList();
        if (seedIds.isEmpty()) {
            throw resourceNotFound();
        }
        List<Directory> ancestors = jdbcTemplate.query("""
            WITH RECURSIVE directory_ancestors AS (
                SELECT
                    d.id,
                    d.parent_id,
                    d.relative_path,
                    d.display_name,
                    d.root_node,
                    d.sort_order,
                    d.updated_at,
                    d.row_version,
                    d.legacy_identity_source,
                    d.directory_identity_digest,
                    d.legacy_alias_digest
                FROM data_nas_directory_records d
                WHERE d.project_id = :projectId
                  AND d.id IN (:directoryIds)
                  AND d.status = 'ACTIVE'
                  AND d.deleted = 0
                  AND d.delete_token = 0
                UNION ALL
                SELECT
                    parent.id,
                    parent.parent_id,
                    parent.relative_path,
                    parent.display_name,
                    parent.root_node,
                    parent.sort_order,
                    parent.updated_at,
                    parent.row_version,
                    parent.legacy_identity_source,
                    parent.directory_identity_digest,
                    parent.legacy_alias_digest
                FROM data_nas_directory_records parent
                JOIN directory_ancestors child
                  ON child.parent_id = parent.id
                WHERE parent.project_id = :projectId
                  AND parent.status = 'ACTIVE'
                  AND parent.deleted = 0
                  AND parent.delete_token = 0
            )
            SELECT DISTINCT
                d.id,
                d.parent_id,
                d.relative_path,
                d.display_name,
                d.root_node,
                d.sort_order,
                d.updated_at,
                d.row_version,
                d.legacy_identity_source,
                d.directory_identity_digest,
                d.legacy_alias_digest
            FROM directory_ancestors d
            ORDER BY d.id ASC
            """, new MapSqlParameterSource()
                .addValue("projectId", workspace.projectId())
                .addValue("directoryIds", seedIds),
            (rs, rowNum) -> mapDirectory(rs));
        Map<Long, Directory> byId = new LinkedHashMap<>();
        ancestors.forEach(directory -> byId.put(directory.id(), directory));
        if (!byId.keySet().containsAll(seedIds)) {
            throw resourceNotFound();
        }
        seeds.forEach(directory -> byId.put(directory.id(), directory));
        Directory root = byId.get(workspace.rootDirectoryId());
        if (root == null) {
            throw resourceNotFound();
        }
        seeds.forEach(seed -> requirePathToRoot(workspace, byId, seed));
        return new DirectoryIndex(root, Map.copyOf(byId));
    }

    private List<Directory> loadDirectoriesByIds(
        Workspace workspace,
        List<Long> directoryIds
    ) {
        if (directoryIds.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query("""
            SELECT
                d.id,
                d.parent_id,
                d.relative_path,
                d.display_name,
                d.root_node,
                d.sort_order,
                d.updated_at,
                d.row_version,
                d.legacy_identity_source,
                d.directory_identity_digest,
                d.legacy_alias_digest
            FROM data_nas_directory_records d
            WHERE d.project_id = :projectId
              AND d.id IN (:directoryIds)
              AND d.status = 'ACTIVE'
              AND d.deleted = 0
              AND d.delete_token = 0
            ORDER BY d.id ASC
            """, new MapSqlParameterSource()
                .addValue("projectId", workspace.projectId())
                .addValue("directoryIds", directoryIds),
            (rs, rowNum) -> mapDirectory(rs));
    }

    private static void requirePathToRoot(
        Workspace workspace,
        Map<Long, Directory> byId,
        Directory seed
    ) {
        Map<Long, Boolean> visited = new HashMap<>();
        Directory current = seed;
        while (current != null && visited.size() < MAX_DIRECTORY_TREE_NODES) {
            if (visited.put(current.id(), Boolean.TRUE) != null) {
                throw resourceNotFound();
            }
            if (Objects.equals(current.id(), workspace.rootDirectoryId())) {
                return;
            }
            current = current.parentId() == null ? null : byId.get(current.parentId());
        }
        throw resourceNotFound();
    }

    private static String projectedDirectoryScope(
        Directory directory,
        FileSearchScope scope
    ) {
        if (scope == FileSearchScope.PROJECT) {
            return "d.root_node = 0";
        }
        if (scope == FileSearchScope.CURRENT_DIRECTORY) {
            return "d.parent_id = :directoryId";
        }
        return directory.root()
            ? "d.root_node = 0"
            : "BINARY d.relative_path LIKE BINARY :directoryPathDescendants ESCAPE '!'";
    }

    private static String projectedFileSearchPredicate(
        Directory directory,
        FileSearchScope scope
    ) {
        String keyword = searchPredicate();
        if (scope == FileSearchScope.PROJECT) {
            return keyword;
        }
        if (scope == FileSearchScope.CURRENT_DIRECTORY) {
            return "f.logical_directory_id = :directoryId AND " + keyword;
        }
        if (directory.root()) {
            return keyword;
        }
        return """
            EXISTS (
                SELECT 1
                FROM data_nas_directory_records scoped
                WHERE scoped.project_id = f.project_id
                  AND scoped.id = f.logical_directory_id
                  AND scoped.status = 'ACTIVE'
                  AND scoped.deleted = 0
                  AND scoped.delete_token = 0
                  AND (
                      BINARY scoped.relative_path = BINARY :directoryPath
                      OR BINARY scoped.relative_path
                          LIKE BINARY :directoryPathDescendants ESCAPE '!'
                  )
            )
            AND %s
            """.formatted(keyword);
    }

    private SearchCriterion searchCriterion(Workspace workspace, String query) {
        String normalized = query == null ? "" : query.trim();
        Long fileId = null;
        if (normalized.matches("[1-9][0-9]{0,18}")) {
            try {
                fileId = Long.valueOf(normalized);
            } catch (NumberFormatException ignored) {
                fileId = null;
            }
        }
        String assetUuid = null;
        FileSearchMatchType assetMatchType = null;
        try {
            assetUuid = UUID.fromString(normalized).toString();
            assetMatchType = FileSearchMatchType.ASSET_UUID;
        } catch (IllegalArgumentException ignored) {
            try {
                assetUuid = codec.assetUuid(normalized, workspace.identityMode());
                assetMatchType = FileSearchMatchType.OPAQUE_FILE_ID;
            } catch (IllegalArgumentException invalidOpaqueHandle) {
                assetUuid = null;
            }
        }
        String platformAssetCode = PLATFORM_ASSET_CODE_PATTERN.matcher(normalized).matches()
            ? normalized
            : null;
        return new SearchCriterion(
            normalized,
            fileId,
            assetUuid,
            assetMatchType,
            platformAssetCode
        );
    }

    private static String searchPredicate() {
        return """
            (
                f.original_name LIKE :searchPattern ESCAPE '!'
                OR (:exactFileId IS NOT NULL AND f.id = :exactFileId)
                OR (:exactAssetUuid IS NOT NULL AND f.asset_uuid = :exactAssetUuid)
                OR (
                    :exactPlatformAssetCode IS NOT NULL
                    AND BINARY file_code.platform_asset_code = BINARY :exactPlatformAssetCode
                )
            )
            """;
    }

    private Directory loadDirectoryById(Workspace workspace, Long directoryId) {
        List<Directory> rows = jdbcTemplate.query("""
            SELECT
                d.id,
                d.parent_id,
                d.relative_path,
                d.display_name,
                d.root_node,
                d.sort_order,
                d.updated_at,
                d.row_version,
                d.legacy_identity_source,
                d.directory_identity_digest,
                d.legacy_alias_digest
            FROM data_nas_directory_records d
            WHERE d.project_id = :projectId
              AND d.id = :directoryId
              AND d.status = 'ACTIVE'
              AND d.deleted = 0
              AND d.delete_token = 0
            LIMIT 2
            """, new MapSqlParameterSource()
                .addValue("projectId", workspace.projectId())
                .addValue("directoryId", directoryId),
            (rs, rowNum) -> mapDirectory(rs));
        if (rows.size() != 1) {
            throw resourceNotFound();
        }
        return rows.getFirst();
    }

    private Directory requireProjectedDirectory(Workspace workspace, String handle) {
        String digest;
        try {
            digest = codec.directoryDigest(handle, workspace.identityMode());
        } catch (IllegalArgumentException exception) {
            throw invalidContext();
        }
        List<Directory> rows = jdbcTemplate.query("""
            SELECT
                d.id,
                d.parent_id,
                d.relative_path,
                d.display_name,
                d.root_node,
                d.sort_order,
                d.updated_at,
                d.row_version,
                d.legacy_identity_source,
                d.directory_identity_digest,
                d.legacy_alias_digest
            FROM data_nas_directory_records d
            LEFT JOIN data_legacy_directory_identity_tombstones tombstone
              ON tombstone.project_id = d.project_id
             AND tombstone.alias_digest = :directoryDigest
            WHERE d.project_id = :projectId
              AND (
                  d.directory_identity_digest = :directoryDigest
                  OR (
                      d.legacy_alias_digest = :directoryDigest
                      AND tombstone.id IS NULL
                  )
              )
              AND d.status = 'ACTIVE'
              AND d.deleted = 0
              AND d.delete_token = 0
            LIMIT 2
            """, new MapSqlParameterSource()
                .addValue("projectId", workspace.projectId())
                .addValue("directoryDigest", digest),
            (rs, rowNum) -> mapDirectory(rs));
        if (rows.size() != 1) {
            throw resourceNotFound();
        }
        return rows.getFirst();
    }

    private DirectoryIndex loadDirectoryAncestors(
        Workspace workspace,
        Directory directory
    ) {
        return loadDirectoryBatchAncestors(workspace, List.of(directory));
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
                d.updated_at,
                d.row_version,
                d.legacy_identity_source,
                d.directory_identity_digest,
                d.legacy_alias_digest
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
        Set<String> tombstonedAliases = Set.copyOf(jdbcTemplate.queryForList(
            """
                SELECT tombstone.alias_digest
                FROM data_legacy_directory_identity_tombstones tombstone
                WHERE tombstone.project_id = :projectId
                """,
            new MapSqlParameterSource("projectId", workspace.projectId()),
            String.class
        ));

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
            String projectedAlias = codec.directoryDigest(
                codec.legacyPathDirectoryHandle(
                    workspace.namespace(),
                    projected.relativePath()
                ),
                workspace.identityMode()
            );
            if (tombstonedAliases.contains(projectedAlias)) {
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
                0L,
                true,
                "LEGACY_PATH",
                null,
                null,
                false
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
        while (current != null && path.size() < MAX_DIRECTORY_TREE_NODES) {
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
                FileAvailabilityReason.AVAILABLE,
                Set.of(FileAction.VIEW),
                directory.rowVersion()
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

    private UnifiedFileDtos.BrowserEntry toSearchDirectoryEntry(
        Workspace workspace,
        DirectoryIndex index,
        Directory directory,
        boolean hasChildren
    ) {
        UnifiedFileDtos.BrowserEntry base = toDirectoryEntry(
            workspace,
            index,
            directory,
            hasChildren
        );
        return new UnifiedFileDtos.BrowserEntry(
            base.access(),
            base.name(),
            base.extension(),
            base.mimeType(),
            base.sizeBytes(),
            base.revisionNumber(),
            base.modifiedAt(),
            base.hasChildren(),
            base.locationLabel(),
            null,
            FileSearchMatchType.NAME,
            directory.displayName(),
            breadcrumbs(workspace, index, directory)
        );
    }

    private UnifiedFileDtos.ResourceAccess directoryAccess(
        Workspace workspace,
        DirectoryIndex index,
        Directory directory
    ) {
        String parentHandle = directory.parentId() == null
            ? null
            : handle(workspace, index.byId().get(directory.parentId()));
        return new UnifiedFileDtos.ResourceAccess(
            workspace.projectId().toString(),
            new UnifiedFileDtos.ResourceIdentity(
                handle(workspace, directory),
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
            FileAvailabilityReason.AVAILABLE,
            Set.of(FileAction.VIEW),
            directory.rowVersion()
        );
    }

    private UnifiedFileDtos.BrowserEntry toFileEntry(
        Workspace workspace,
        DirectoryIndex index,
        FileRow file
    ) {
        Directory directory = locateDirectory(index, file);
        String storageState = storageState(file);
        FileAvailabilityReason availabilityReason = availabilityReason(file, storageState);
        return new UnifiedFileDtos.BrowserEntry(
            new UnifiedFileDtos.ResourceAccess(
                workspace.projectId().toString(),
                fileIdentity(workspace, index, directory, file),
                "FILE",
                "ACTIVE",
                storageState,
                availabilityReason,
                UnifiedFileDeliveryAvailabilityPolicy.allowedActions(
                    storageState,
                    availabilityReason,
                    file.revisionId() != null
                ),
                file.rowVersion(), file.contentSafety()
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

    private UnifiedFileDtos.BrowserEntry toFileEntry(
        Workspace workspace,
        DirectoryIndex index,
        FileRow file,
        SearchCriterion criterion
    ) {
        UnifiedFileDtos.BrowserEntry base = toFileEntry(workspace, index, file);
        Directory directory = locateDirectory(index, file);
        SearchMatch match = criterion.match(file);
        return new UnifiedFileDtos.BrowserEntry(
            base.access(),
            base.name(),
            base.extension(),
            base.mimeType(),
            base.sizeBytes(),
            base.revisionNumber(),
            base.modifiedAt(),
            base.hasChildren(),
            base.locationLabel(),
            file.platformAssetCode(),
            match.type(),
            match.value(),
            breadcrumbs(workspace, index, directory)
        );
    }

    private UnifiedFileDtos.FileDetail toDetail(
        Workspace workspace,
        DirectoryIndex index,
        FileRow file
    ) {
        Directory directory = locateDirectory(index, file);
        String storageState = storageState(file);
        FileAvailabilityReason availabilityReason = availabilityReason(file, storageState);
        return new UnifiedFileDtos.FileDetail(
            new UnifiedFileDtos.ResourceAccess(
                workspace.projectId().toString(),
                fileIdentity(workspace, index, directory, file),
                "FILE",
                "ACTIVE",
                storageState,
                availabilityReason,
                UnifiedFileDeliveryAvailabilityPolicy.allowedActions(
                    storageState,
                    availabilityReason,
                    file.revisionId() != null
                ),
                file.rowVersion(), file.contentSafety()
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
            file.modelState() == null ? "NOT_APPLICABLE" : file.modelState(),
            thumbnailSummary(workspace, file)
        );
    }

    private UnifiedFileDtos.ThumbnailSummary thumbnailSummary(
        Workspace workspace,
        FileRow file
    ) {
        if (thumbnailResolver == null || file.revisionId() == null) {
            return null;
        }
        FileThumbnailTarget target = thumbnailResolver.findCurrent(
            workspace.projectId(), file.id(), file.revisionId()
        ).orElse(null);
        if (target == null
            || !Objects.equals(target.projectId(), workspace.projectId())
            || !Objects.equals(target.fileId(), file.id())
            || !Objects.equals(target.revisionId(), file.revisionId())) {
            return null;
        }
        return new UnifiedFileDtos.ThumbnailSummary(
            target.source(),
            codec.revisionHandle(
                workspace.namespace(), file.revisionId(), workspace.identityMode()
            ),
            target.contentType(),
            target.width(),
            target.height(),
            target.updatedAt() == null ? null : target.updatedAt().toString()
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
            ? " AND " + searchPredicate()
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
                          OR scoped.relative_path LIKE :directoryPathDescendants ESCAPE '!'
                      )
                )
                OR (
                    f.logical_directory_id IS NULL
                    AND (
                        %s = :directoryPath
                        OR %s LIKE :directoryPathDescendants ESCAPE '!'
                        OR %s LIKE :directoryPathSuffix ESCAPE '!'
                        OR %s LIKE :directoryPathAnywhereDescendants ESCAPE '!'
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
                    OR %s LIKE :directoryPathSuffix ESCAPE '!'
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
            .addValue("directoryPath", directory.relativePath())
            .addValue(
                "directoryPathDescendants",
                escapeLikeLiteral(directory.relativePath()) + "/%"
            )
            .addValue(
                "directoryPathSuffix",
                "%/" + escapeLikeLiteral(directory.relativePath())
            )
            .addValue(
                "directoryPathAnywhereDescendants",
                "%/" + escapeLikeLiteral(directory.relativePath()) + "/%"
            );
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

    private ProjectedCursor decodeProjectedCursor(
        Workspace workspace,
        String context,
        String cursor
    ) {
        if (cursor == null || cursor.isBlank()) {
            return ProjectedCursor.directoryStart();
        }
        try {
            String state = codec.keysetState(workspace.namespace(), context, cursor);
            String[] parts = state.split("\\|", -1);
            if (parts.length == 3 && "K2".equals(parts[0])) {
                long rowId = Long.parseLong(parts[2]);
                if ("D".equals(parts[1])) {
                    if (rowId <= 0) {
                        throw new IllegalArgumentException();
                    }
                    return loadProjectedDirectoryCursor(workspace, rowId);
                }
                if ("F".equals(parts[1])) {
                    if (rowId == 0) {
                        return ProjectedCursor.fileStart();
                    }
                    if (rowId < 0) {
                        throw new IllegalArgumentException();
                    }
                    return loadProjectedFileCursor(workspace, rowId);
                }
                throw new IllegalArgumentException();
            }
            if (parts.length < 4 || !"K1".equals(parts[0])) {
                throw new IllegalArgumentException();
            }
            if ("D".equals(parts[1]) && parts.length == 5) {
                decodeCursorText(parts[2]);
                decodeCursorText(parts[3]);
                return loadProjectedDirectoryCursor(
                    workspace,
                    requirePositiveCursorId(parts[4])
                );
            }
            if ("F".equals(parts[1]) && parts.length == 4) {
                long id = Long.parseLong(parts[3]);
                String name = parts[2].isEmpty() ? null : decodeCursorText(parts[2]);
                if ((id == 0 && name != null) || (id < 0) || (id > 0 && name == null)) {
                    throw new IllegalArgumentException();
                }
                return id == 0
                    ? ProjectedCursor.fileStart()
                    : loadProjectedFileCursor(workspace, id);
            }
            throw new IllegalArgumentException();
        } catch (IllegalArgumentException exception) {
            throw invalidContext();
        }
    }

    private String encodeProjectedCursor(
        Workspace workspace,
        String context,
        ProjectedCursor cursor
    ) {
        String state = "K2|"
            + (cursor.phase() == ProjectedCursorPhase.DIRECTORY ? "D" : "F")
            + "|" + cursor.rowId();
        return codec.keysetCursor(workspace.namespace(), context, state);
    }

    private ProjectedCursor loadProjectedDirectoryCursor(
        Workspace workspace,
        long rowId
    ) {
        List<ProjectedCursor> rows = jdbcTemplate.query("""
            SELECT d.display_name, d.relative_path
            FROM data_nas_directory_records d
            WHERE d.id = :rowId
              AND d.project_id = :projectId
              AND d.status = 'ACTIVE'
              AND d.deleted = 0
              AND d.delete_token = 0
            LIMIT 2
            """, new MapSqlParameterSource()
                .addValue("rowId", rowId)
                .addValue("projectId", workspace.projectId()),
            (rs, rowNum) -> new ProjectedCursor(
                ProjectedCursorPhase.DIRECTORY,
                rs.getString("display_name"),
                rs.getString("relative_path"),
                rowId
            ));
        if (rows.size() != 1) {
            throw new IllegalArgumentException();
        }
        return rows.getFirst();
    }

    private ProjectedCursor loadProjectedFileCursor(
        Workspace workspace,
        long rowId
    ) {
        List<ProjectedCursor> rows = jdbcTemplate.query("""
            SELECT f.original_name
            FROM data_file_resources f
            WHERE f.id = :rowId
              AND %s
            LIMIT 2
            """.formatted(ACTIVE_FILE), new MapSqlParameterSource()
                .addValue("rowId", rowId)
                .addValue("projectId", workspace.projectId()),
            (rs, rowNum) -> new ProjectedCursor(
                ProjectedCursorPhase.FILE,
                rs.getString("original_name"),
                null,
                rowId
            ));
        if (rows.size() != 1) {
            throw new IllegalArgumentException();
        }
        return rows.getFirst();
    }

    private static String decodeCursorText(String value) {
        if (value.isEmpty()) {
            throw new IllegalArgumentException();
        }
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    }

    private static long requirePositiveCursorId(String value) {
        long id = Long.parseLong(value);
        if (id <= 0) {
            throw new IllegalArgumentException();
        }
        return id;
    }

    private static String projectedContext(Workspace workspace, String context) {
        return "projection:" + workspace.directoryProjectionGeneration() + ":" + context;
    }

    private String handle(Workspace workspace, Directory directory) {
        if (directory == null) {
            throw resourceNotFound();
        }
        try {
            if (!directory.virtual()
                && directory.legacyAliasDigest() != null
                && !directory.legacyAliasDigest().isBlank()) {
                return codec.directoryHandleFromDigest(
                    directory.legacyAliasDigest(),
                    workspace.identityMode()
                );
            }
            if (!directory.virtual()
                && directory.identityDigest() != null
                && !directory.identityDigest().isBlank()) {
                return codec.directoryHandleFromDigest(
                    directory.identityDigest(),
                    workspace.identityMode()
                );
            }
            if (directory.virtual()
                || (workspace.identityMode() == FileDirectoryIdentityMode.LEGACY_HYBRID
                    && "LEGACY_PATH".equalsIgnoreCase(directory.legacyIdentitySource()))) {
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
        } catch (IllegalArgumentException exception) {
            throw resourceNotFound();
        }
    }

    private static String storageState(FileRow file) {
        if (file.nasReadOnly() && file.revisionId() == null) {
            return "NAS_READ_ONLY";
        }
        if (file.activeObjectCount() == 0) {
            return "NAS_ONLY";
        }
        if (file.activeObjectCount() == 1 && file.readableObjectCount() == 1) {
            return "OBJECT_STORED";
        }
        return "OBJECT_REPAIR_REQUIRED";
    }

    private static FileAvailabilityReason availabilityReason(FileRow file, String storageState) {
        if ("NAS_READ_ONLY".equals(storageState)) {
            return UnifiedFileDeliveryAvailabilityPolicy.nasPreviewSupported(file.name())
                ? FileAvailabilityReason.AVAILABLE : FileAvailabilityReason.UNSUPPORTED_PREVIEW;
        }
        return UnifiedFileAvailabilityPolicy.resolve(
            "FILE",
            file.sourceState(),
            file.processStatus(),
            storageState,
            file.activeQueueCount(),
            file.name(),
            file.mimeType()
        );
    }

    private static String locationLabel(DirectoryIndex index, Directory directory) {
        List<String> names = new ArrayList<>();
        Map<Long, Boolean> visited = new HashMap<>();
        Directory current = directory;
        boolean reachedRoot = false;
        while (current != null && names.size() < MAX_DIRECTORY_TREE_NODES) {
            if (visited.put(current.id(), Boolean.TRUE) != null) {
                throw resourceNotFound();
            }
            names.add(current.displayName());
            if (Objects.equals(current.id(), index.root().id())) {
                reachedRoot = true;
                break;
            }
            current = current.parentId() == null ? null : index.byId().get(current.parentId());
        }
        if (!reachedRoot) {
            throw resourceNotFound();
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
        String escaped = escapeLikeLiteral(value.trim());
        return "%" + escaped + "%";
    }

    private static String escapeLikeLiteral(String value) {
        return value
            .replace("!", "!!")
            .replace("%", "!%")
            .replace("_", "!_");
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
            rs.getLong("row_version"),
            false,
            rs.getString("legacy_identity_source"),
            rs.getString("directory_identity_digest"),
            rs.getString("legacy_alias_digest"),
            false
        );
    }

    private static Directory mapProjectedDirectory(ResultSet rs) throws SQLException {
        Directory directory = mapDirectory(rs);
        return new Directory(
            directory.id(),
            directory.parentId(),
            directory.relativePath(),
            directory.displayName(),
            directory.root(),
            directory.sortOrder(),
            directory.updatedAt(),
            directory.rowVersion(),
            directory.virtual(),
            directory.legacyIdentitySource(),
            directory.identityDigest(),
            directory.legacyAliasDigest(),
            rs.getBoolean("has_children")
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
            rs.getLong("file_row_id"),
            rs.getLong("project_id"),
            rs.getString("asset_uuid"),
            rs.getString("platform_asset_code"),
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
            rs.getString("source_state"),
            rs.getString("process_status"),
            rs.getTimestamp("created_at"),
            rs.getTimestamp("updated_at"),
            rs.getLong("row_version"),
            rs.getString("created_by_name"),
            rs.getString("modified_by_name"),
            rs.getBoolean("nas_read_only"),
            nullableInt(rs, "active_count"),
            nullableInt(rs, "readable_count"),
            nullableInt(rs, "active_queue_count"),
            rs.getString("preview_state"),
            rs.getString("model_state"), FileContentEvidenceRepository.readSummary(rs)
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
        String directoryProjectionState,
        long directoryProjectionGeneration,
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
        long rowVersion,
        boolean virtual,
        String legacyIdentitySource,
        String identityDigest,
        String legacyAliasDigest,
        boolean hasChildren
    ) {
    }

    private record DirectoryIndex(
        Directory root,
        Map<Long, Directory> byId
    ) {
    }

    private enum ProjectedCursorPhase {
        DIRECTORY,
        FILE
    }

    private record ProjectedCursor(
        ProjectedCursorPhase phase,
        String firstKey,
        String secondKey,
        long rowId
    ) {
        private static ProjectedCursor directoryStart() {
            return new ProjectedCursor(ProjectedCursorPhase.DIRECTORY, null, null, 0L);
        }

        private static ProjectedCursor fileStart() {
            return new ProjectedCursor(ProjectedCursorPhase.FILE, null, null, 0L);
        }

        private static ProjectedCursor afterDirectory(Directory directory) {
            return new ProjectedCursor(
                ProjectedCursorPhase.DIRECTORY,
                directory.displayName(),
                directory.relativePath(),
                directory.id()
            );
        }

        private static ProjectedCursor afterFile(FileRow file) {
            return new ProjectedCursor(
                ProjectedCursorPhase.FILE,
                file.name(),
                null,
                file.id()
            );
        }

        private boolean hasPosition() {
            return rowId > 0;
        }
    }

    private record SearchCriterion(
        String query,
        Long fileId,
        String assetUuid,
        FileSearchMatchType assetMatchType,
        String platformAssetCode
    ) {
        private static SearchCriterion none() {
            return new SearchCriterion("", null, null, null, null);
        }

        private SearchMatch match(FileRow file) {
            if (fileId != null && fileId.equals(file.id())) {
                return new SearchMatch(
                    FileSearchMatchType.FILE_ID,
                    Long.toString(file.id())
                );
            }
            if (assetUuid != null && assetUuid.equals(file.assetUuid())) {
                return new SearchMatch(assetMatchType, query);
            }
            if (
                platformAssetCode != null
                    && platformAssetCode.equals(file.platformAssetCode())
            ) {
                return new SearchMatch(FileSearchMatchType.PLATFORM_ASSET_CODE, query);
            }
            return new SearchMatch(FileSearchMatchType.NAME, file.name());
        }
    }

    private record SearchMatch(FileSearchMatchType type, String value) {
    }

    private record FileRow(
        Long id,
        Long projectId,
        String assetUuid,
        String platformAssetCode,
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
        String sourceState,
        String processStatus,
        Timestamp createdAt,
        Timestamp updatedAt,
        long rowVersion,
        String createdByName,
        String modifiedByName,
        boolean nasReadOnly,
        int activeObjectCount,
        int readableObjectCount,
        int activeQueueCount,
        String previewState,
        String modelState,
        UnifiedFileDtos.ContentSafety contentSafety
    ) {
    }
}
