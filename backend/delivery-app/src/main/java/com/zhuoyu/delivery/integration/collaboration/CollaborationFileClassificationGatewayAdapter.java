package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.BatchFileClassificationRequest;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.BatchFileClassificationResult;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.ClassificationSnapshot;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.CreatePresetDisciplineDirectoriesRequest;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.CreatePresetDisciplineDirectoriesResult;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.DirectoryClassificationItem;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.DisciplineOption;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.FileClassificationItem;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.UpdateDirectoryDisciplineRequest;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.UpdateFileClassificationRequest;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationGateway;
import com.zhuoyu.delivery.datasteward.asset.application.FileDisciplineClassifier;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.DisciplineResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetDisciplineRepository;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class CollaborationFileClassificationGatewayAdapter implements CollaborationFileClassificationGateway {

    private static final Logger LOG = LoggerFactory.getLogger(CollaborationFileClassificationGatewayAdapter.class);
    private static final Set<String> LEGACY_DISCIPLINE_PLACEHOLDERS = Set.of("RESUMABLE_UPLOAD");
    private static final Map<String, String> PRESET_FOLDER_NAMES = new LinkedHashMap<>();
    static {
        PRESET_FOLDER_NAMES.put("ARCHITECTURE", "01-建筑");
        PRESET_FOLDER_NAMES.put("STRUCTURE", "02-结构");
        PRESET_FOLDER_NAMES.put("PLUMBING", "03-给排水");
        PRESET_FOLDER_NAMES.put("HVAC", "04-暖通");
        PRESET_FOLDER_NAMES.put("ELECTRICAL", "05-电气");
        PRESET_FOLDER_NAMES.put("FIRE_PROTECTION", "06-消防");
        PRESET_FOLDER_NAMES.put("INTELLIGENT", "07-智能化");
        PRESET_FOLDER_NAMES.put("GENERAL", "08-综合机电");
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final AssetDisciplineRepository disciplines;
    private final UnifiedFileOpaqueCodec codec;

    public CollaborationFileClassificationGatewayAdapter(
        NamedParameterJdbcTemplate jdbc,
        AssetDisciplineRepository disciplines,
        UnifiedFileOpaqueCodec codec
    ) {
        this.jdbc = jdbc;
        this.disciplines = disciplines;
        this.codec = codec;
    }

    @Override
    @Transactional(readOnly = true)
    public List<DisciplineOption> listDisciplines(long projectId) {
        return disciplines.listByProject(projectId).stream()
            .map(d -> new DisciplineOption(d.code(), d.name(), d.scope(), d.sortOrder()))
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ClassificationSnapshot readClassifications(
        long projectId,
        List<String> fileIds,
        List<String> directoryIds
    ) {
        Workspace workspace = requireWorkspace(projectId);
        Map<String, String> nameMap = disciplineNameMap(projectId);

        List<FileClassificationItem> fileItems = new ArrayList<>();
        if (fileIds != null && !fileIds.isEmpty()) {
            List<String> assetUuids = new ArrayList<>();
            Map<String, String> uuidToHandle = new LinkedHashMap<>();
            for (String handle : fileIds) {
                try {
                    String uuid = codec.assetUuid(handle, workspace.identityMode());
                    assetUuids.add(uuid);
                    uuidToHandle.put(uuid, handle);
                } catch (IllegalArgumentException ignored) {
                    // Ignore unrecognized handles.
                }
            }
            if (!assetUuids.isEmpty()) {
                List<Map<String, Object>> rows = jdbc.queryForList("""
                    SELECT asset_uuid, discipline, storey_label
                    FROM data_file_resources
                    WHERE project_id = :projectId
                      AND asset_uuid IN (:uuids)
                      AND deleted = 0
                      AND delete_token = 0
                    """, new MapSqlParameterSource()
                    .addValue("projectId", projectId)
                    .addValue("uuids", assetUuids));
                for (Map<String, Object> row : rows) {
                    String uuid = stringValue(row.get("asset_uuid"));
                    String code = normalizeDisciplineCode(row.get("discipline"));
                    String storey = normalizeOptional(row.get("storey_label"));
                    String handle = uuidToHandle.getOrDefault(uuid, codec.fileHandle(uuid, workspace.identityMode()));
                    fileItems.add(new FileClassificationItem(
                        handle,
                        code,
                        code == null ? null : nameMap.getOrDefault(code, code),
                        storey
                    ));
                }
            }
        }

        List<DirectoryClassificationItem> dirItems = new ArrayList<>();
        if (directoryIds != null && !directoryIds.isEmpty()) {
            for (String handle : directoryIds) {
                Optional<Long> dirId = resolveDirectoryId(workspace, handle);
                if (dirId.isEmpty()) {
                    continue;
                }
                List<Map<String, Object>> rows = jdbc.queryForList("""
                    SELECT default_discipline
                    FROM data_nas_directory_records
                    WHERE project_id = :projectId
                      AND id = :directoryId
                      AND deleted = 0
                    LIMIT 1
                    """, new MapSqlParameterSource()
                    .addValue("projectId", projectId)
                    .addValue("directoryId", dirId.get()));
                if (!rows.isEmpty()) {
                    String code = normalizeOptional(rows.getFirst().get("default_discipline"));
                    dirItems.add(new DirectoryClassificationItem(
                        handle,
                        code,
                        code == null ? null : nameMap.getOrDefault(code, code)
                    ));
                }
            }
        }
        return new ClassificationSnapshot(List.copyOf(fileItems), List.copyOf(dirItems));
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> filterFileIdsByDiscipline(long projectId, String disciplineCode) {
        Workspace workspace = requireWorkspace(projectId);
        String normalized = normalizeOptional(disciplineCode);
        if (normalized == null) {
            return List.of();
        }
        List<String> uuids;
        if ("UNASSIGNED".equalsIgnoreCase(normalized)) {
            uuids = jdbc.queryForList("""
                SELECT asset_uuid
                FROM data_file_resources
                WHERE project_id = :projectId
                  AND (discipline IS NULL OR TRIM(discipline) = '' OR UPPER(TRIM(discipline)) = 'RESUMABLE_UPLOAD')
                  AND deleted = 0
                  AND delete_token = 0
                LIMIT 500
                """, new MapSqlParameterSource("projectId", projectId), String.class);
        } else {
            uuids = jdbc.queryForList("""
                SELECT asset_uuid
                FROM data_file_resources
                WHERE project_id = :projectId
                  AND UPPER(discipline) = :code
                  AND deleted = 0
                  AND delete_token = 0
                LIMIT 500
                """, new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("code", normalized.toUpperCase(Locale.ROOT)), String.class);
        }
        return uuids.stream()
            .map(uuid -> codec.fileHandle(uuid, workspace.identityMode()))
            .toList();
    }

    @Override
    @Transactional
    public FileClassificationItem updateFileClassification(
        long userId,
        long projectId,
        String fileId,
        UpdateFileClassificationRequest request
    ) {
        Workspace workspace = requireWorkspace(projectId);
        String assetUuid;
        try {
            assetUuid = codec.assetUuid(fileId, workspace.identityMode());
        } catch (IllegalArgumentException ex) {
            throw new BusinessException("COLLAB_RESOURCE_NOT_FOUND", "文件不存在或标识无效", HttpStatus.NOT_FOUND);
        }
        String disciplineCode = validateDisciplineCode(projectId, request == null ? null : request.disciplineCode());
        String storeyLabel = normalizeStorey(request == null ? null : request.storeyLabel());
        int updated = jdbc.update("""
            UPDATE data_file_resources
            SET discipline = :discipline,
                storey_label = :storeyLabel,
                updated_by = :userId
            WHERE project_id = :projectId
              AND asset_uuid = :assetUuid
              AND deleted = 0
              AND delete_token = 0
            """, new MapSqlParameterSource()
            .addValue("discipline", disciplineCode)
            .addValue("storeyLabel", storeyLabel)
            .addValue("userId", userId)
            .addValue("projectId", projectId)
            .addValue("assetUuid", assetUuid));
        if (updated == 0) {
            throw new BusinessException("COLLAB_RESOURCE_NOT_FOUND", "文件不存在或已删除", HttpStatus.NOT_FOUND);
        }
        Map<String, String> nameMap = disciplineNameMap(projectId);
        return new FileClassificationItem(
            fileId,
            disciplineCode,
            disciplineCode == null ? null : nameMap.getOrDefault(disciplineCode, disciplineCode),
            storeyLabel
        );
    }

    @Override
    @Transactional
    public BatchFileClassificationResult batchUpdateFileClassification(
        long userId,
        long projectId,
        BatchFileClassificationRequest request
    ) {
        if (request == null || request.fileIds() == null || request.fileIds().isEmpty()) {
            throw new BusinessException("FILE_CLASSIFICATION_INVALID", "请先选择需要归类的文件", HttpStatus.BAD_REQUEST);
        }
        Workspace workspace = requireWorkspace(projectId);
        String disciplineCode = validateDisciplineCode(projectId, request.disciplineCode());
        boolean updateStorey = Boolean.TRUE.equals(request.updateStorey());
        String storeyLabel = updateStorey ? normalizeStorey(request.storeyLabel()) : null;
        Set<String> uuids = new LinkedHashSet<>();
        for (String handle : request.fileIds()) {
            try {
                uuids.add(codec.assetUuid(handle, workspace.identityMode()));
            } catch (IllegalArgumentException ignored) {
                // Skip invalid handles.
            }
        }
        if (uuids.isEmpty()) {
            throw new BusinessException("FILE_CLASSIFICATION_INVALID", "未找到有效的文件标识", HttpStatus.BAD_REQUEST);
        }
        String sql = updateStorey
            ? """
                UPDATE data_file_resources
                SET discipline = :discipline,
                    storey_label = :storeyLabel,
                    updated_by = :userId
                WHERE project_id = :projectId
                  AND asset_uuid IN (:uuids)
                  AND deleted = 0
                  AND delete_token = 0
                """
            : """
                UPDATE data_file_resources
                SET discipline = :discipline,
                    updated_by = :userId
                WHERE project_id = :projectId
                  AND asset_uuid IN (:uuids)
                  AND deleted = 0
                  AND delete_token = 0
                """;
        int updated = jdbc.update(sql, new MapSqlParameterSource()
            .addValue("discipline", disciplineCode)
            .addValue("storeyLabel", storeyLabel)
            .addValue("userId", userId)
            .addValue("projectId", projectId)
            .addValue("uuids", uuids));
        Map<String, String> nameMap = disciplineNameMap(projectId);
        return new BatchFileClassificationResult(
            updated,
            disciplineCode,
            disciplineCode == null ? null : nameMap.getOrDefault(disciplineCode, disciplineCode),
            storeyLabel
        );
    }

    @Override
    @Transactional
    public DirectoryClassificationItem updateDirectoryDefaultDiscipline(
        long userId,
        long projectId,
        String directoryId,
        UpdateDirectoryDisciplineRequest request
    ) {
        Workspace workspace = requireWorkspace(projectId);
        long numericDirId = resolveDirectoryId(workspace, directoryId)
            .orElseThrow(() -> new BusinessException("COLLAB_RESOURCE_NOT_FOUND", "目录不存在", HttpStatus.NOT_FOUND));
        String disciplineCode = validateDisciplineCode(projectId, request == null ? null : request.disciplineCode());
        jdbc.update("""
            UPDATE data_nas_directory_records
            SET default_discipline = :discipline,
                updated_by = :userId
            WHERE project_id = :projectId
              AND id = :directoryId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("discipline", disciplineCode)
            .addValue("userId", userId)
            .addValue("projectId", projectId)
            .addValue("directoryId", numericDirId));
        Map<String, String> nameMap = disciplineNameMap(projectId);
        return new DirectoryClassificationItem(
            directoryId,
            disciplineCode,
            disciplineCode == null ? null : nameMap.getOrDefault(disciplineCode, disciplineCode)
        );
    }

    @Override
    @Transactional
    public CreatePresetDisciplineDirectoriesResult createPresetDisciplineDirectories(
        long userId,
        long projectId,
        CreatePresetDisciplineDirectoriesRequest request
    ) {
        Workspace workspace = requireWorkspace(projectId);
        long parentId = workspace.rootDirectoryId();
        String parentPath = "";
        if (request != null && request.parentDirectoryId() != null && !request.parentDirectoryId().isBlank()) {
            parentId = resolveDirectoryId(workspace, request.parentDirectoryId())
                .orElseThrow(() -> new BusinessException("COLLAB_RESOURCE_NOT_FOUND", "父目录不存在", HttpStatus.NOT_FOUND));
            parentPath = jdbc.queryForObject("""
                SELECT relative_path FROM data_nas_directory_records
                WHERE project_id = :projectId AND id = :id AND deleted = 0
                """, new MapSqlParameterSource().addValue("projectId", projectId).addValue("id", parentId), String.class);
            if (parentPath == null) {
                parentPath = "";
            }
        }
        List<String> requestedCodes = (request == null || request.disciplineCodes() == null || request.disciplineCodes().isEmpty())
            ? List.of("ARCHITECTURE", "STRUCTURE", "PLUMBING", "HVAC", "ELECTRICAL", "FIRE_PROTECTION")
            : request.disciplineCodes();
        Map<String, String> nameMap = disciplineNameMap(projectId);
        List<String> created = new ArrayList<>();
        List<String> existing = new ArrayList<>();
        int sortOrder = 1;
        for (String rawCode : requestedCodes) {
            String code = validateDisciplineCode(projectId, rawCode);
            if (code == null) {
                continue;
            }
            String folderName = PRESET_FOLDER_NAMES.getOrDefault(
                code,
                nameMap.getOrDefault(code, code)
            );
            String relativePath = parentPath.isEmpty() ? folderName : parentPath + "/" + folderName;
            Integer count = jdbc.queryForObject("""
                SELECT COUNT(1) FROM data_nas_directory_records
                WHERE project_id = :projectId
                  AND relative_path_hash = SHA2(:relativePath, 256)
                  AND deleted = 0
                  AND delete_token = 0
                """, new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("relativePath", relativePath), Integer.class);
            if (count != null && count > 0) {
                existing.add(folderName);
                jdbc.update("""
                    UPDATE data_nas_directory_records
                    SET default_discipline = COALESCE(default_discipline, :code),
                        directory_mode = CASE
                            WHEN directory_mode = 'OBJECT_PRIMARY' THEN 'LOGICAL_OBJECT'
                            ELSE directory_mode
                        END
                    WHERE project_id = :projectId
                      AND relative_path_hash = SHA2(:relativePath, 256)
                      AND deleted = 0
                      AND delete_token = 0
                    """, new MapSqlParameterSource()
                    .addValue("code", code)
                    .addValue("projectId", projectId)
                    .addValue("relativePath", relativePath));
            } else {
                jdbc.update("""
                    INSERT INTO data_nas_directory_records (
                        project_id, parent_id, relative_path, display_name, default_discipline,
                        parent_relative_path, sort_order, directory_mode, root_node, status,
                        created_by, updated_by
                    ) VALUES (
                        :projectId, :parentId, :relativePath, :displayName, :defaultDiscipline,
                        :parentPath, :sortOrder, 'LOGICAL_OBJECT', 0, 'ACTIVE',
                        :userId, :userId
                    )
                    """, new MapSqlParameterSource()
                    .addValue("projectId", projectId)
                    .addValue("parentId", parentId)
                    .addValue("relativePath", relativePath)
                    .addValue("displayName", folderName)
                    .addValue("defaultDiscipline", code)
                    .addValue("parentPath", parentPath)
                    .addValue("sortOrder", sortOrder)
                    .addValue("userId", userId));
                created.add(folderName);
            }
            sortOrder += 1;
        }
        return new CreatePresetDisciplineDirectoriesResult(List.copyOf(created), List.copyOf(existing));
    }

    /**
     * Auto-assigns discipline & storey label right after an upload finishes if still empty.
     * Safe & non-throwing so uploads are never blocked by classification issues.
     */
    public void autoClassifyUploadedFile(long projectId, String sessionId, int entryOrdinal, String fileName) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT f.id AS file_id,
                       f.discipline,
                       f.storey_label,
                       d.display_name AS directory_name,
                       d.default_discipline AS directory_default_discipline
                FROM data_file_upload_entries e
                JOIN data_file_resources f
                  ON f.id = e.target_file_id
                 AND f.project_id = :projectId
                 AND f.deleted = 0
                 AND f.delete_token = 0
                LEFT JOIN data_nas_directory_records d
                  ON d.id = f.logical_directory_id
                 AND d.deleted = 0
                WHERE e.session_id = :sessionId
                  AND e.entry_ordinal = :entryOrdinal
                LIMIT 1
                """, new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("sessionId", sessionId)
                .addValue("entryOrdinal", entryOrdinal));
            if (rows.isEmpty()) {
                return;
            }
            Map<String, Object> row = rows.getFirst();
            long fileId = ((Number) row.get("file_id")).longValue();
            String rawDiscipline = normalizeOptional(row.get("discipline"));
            String existingDiscipline = normalizeDisciplineCode(rawDiscipline);
            boolean hadLegacyPlaceholder = rawDiscipline != null && existingDiscipline == null;
            String existingStorey = normalizeOptional(row.get("storey_label"));
            String dirName = stringValue(row.get("directory_name"));
            String dirDefault = normalizeDisciplineCode(row.get("directory_default_discipline"));

            String resolvedDiscipline = existingDiscipline != null
                ? existingDiscipline
                : FileDisciplineClassifier.resolve(null, dirDefault, dirName, fileName).orElse(null);
            String resolvedStorey = existingStorey != null
                ? existingStorey
                : FileDisciplineClassifier.inferStoreyLabel(fileName)
                    .or(() -> FileDisciplineClassifier.inferStoreyLabel(dirName))
                    .orElse(null);
            if (hadLegacyPlaceholder
                || (resolvedDiscipline != null && !resolvedDiscipline.equals(existingDiscipline))
                || (resolvedStorey != null && !resolvedStorey.equals(existingStorey))) {
                jdbc.update("""
                    UPDATE data_file_resources
                    SET discipline = CASE
                            WHEN discipline IS NULL
                              OR TRIM(discipline) = ''
                              OR UPPER(TRIM(discipline)) = 'RESUMABLE_UPLOAD'
                            THEN :discipline
                            ELSE discipline
                        END,
                        storey_label = COALESCE(NULLIF(TRIM(storey_label), ''), :storeyLabel)
                    WHERE id = :fileId AND project_id = :projectId
                    """, new MapSqlParameterSource()
                    .addValue("discipline", resolvedDiscipline)
                    .addValue("storeyLabel", resolvedStorey)
                    .addValue("fileId", fileId)
                    .addValue("projectId", projectId));
            }
        } catch (Exception ex) {
            LOG.debug("Auto-classification skipped for session={} entry={}: {}", sessionId, entryOrdinal, ex.getMessage());
        }
    }

    private String validateDisciplineCode(long projectId, String raw) {
        String normalized = normalizeOptional(raw);
        if (normalized == null) {
            return null;
        }
        String upper = normalized.toUpperCase(Locale.ROOT);
        boolean valid = disciplines.listByProject(projectId).stream()
            .anyMatch(d -> upper.equalsIgnoreCase(d.code()));
        if (!valid) {
            throw new BusinessException(
                "FILE_DISCIPLINE_INVALID",
                "不支持的专业编码：" + upper,
                HttpStatus.BAD_REQUEST
            );
        }
        return upper;
    }

    private Map<String, String> disciplineNameMap(long projectId) {
        Map<String, String> map = new LinkedHashMap<>();
        for (DisciplineResponse option : disciplines.listByProject(projectId)) {
            map.put(option.code().toUpperCase(Locale.ROOT), option.name());
        }
        return map;
    }

    private Optional<Long> resolveDirectoryId(Workspace workspace, String handle) {
        if (handle == null || handle.isBlank()) {
            return Optional.empty();
        }
        String digest;
        try {
            digest = codec.directoryDigest(handle, workspace.identityMode());
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
        List<Long> ids = jdbc.queryForList("""
            SELECT id
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND deleted = 0
              AND (directory_identity_digest = :digest OR legacy_alias_digest = :digest)
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", workspace.projectId())
            .addValue("digest", digest), Long.class);
        return ids.isEmpty() ? Optional.empty() : Optional.of(ids.getFirst());
    }

    private Workspace requireWorkspace(long projectId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT root_directory_id, storage_mode
            FROM data_project_storage_workspaces
            WHERE project_id = :projectId
              AND deleted = 0
              AND delete_token = 0
            LIMIT 1
            """, new MapSqlParameterSource("projectId", projectId));
        if (rows.isEmpty()) {
            throw new BusinessException("COLLAB_RESOURCE_NOT_FOUND", "项目存储空间未初始化", HttpStatus.NOT_FOUND);
        }
        Map<String, Object> row = rows.getFirst();
        long rootId = ((Number) row.get("root_directory_id")).longValue();
        String storageMode = stringValue(row.get("storage_mode"));
        FileDirectoryIdentityMode mode = "OBJECT_PRIMARY".equalsIgnoreCase(storageMode)
            ? FileDirectoryIdentityMode.CANONICAL
            : FileDirectoryIdentityMode.LEGACY_HYBRID;
        return new Workspace(projectId, rootId, mode);
    }

    private static String normalizeOptional(Object raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.toString().trim();
        return text.isEmpty() ? null : text;
    }

    static String normalizeDisciplineCode(Object raw) {
        String text = normalizeOptional(raw);
        if (text == null) {
            return null;
        }
        String upper = text.toUpperCase(Locale.ROOT);
        return LEGACY_DISCIPLINE_PLACEHOLDERS.contains(upper) ? null : upper;
    }

    private static String normalizeStorey(String raw) {
        String normalized = normalizeOptional(raw);
        if (normalized == null) {
            return null;
        }
        if (normalized.length() > 128) {
            throw new BusinessException("FILE_STOREY_INVALID", "楼层标签不能超过 128 个字符", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private static String stringValue(Object raw) {
        return raw == null ? "" : raw.toString();
    }

    private record Workspace(long projectId, long rootDirectoryId, FileDirectoryIdentityMode identityMode) {
    }
}
