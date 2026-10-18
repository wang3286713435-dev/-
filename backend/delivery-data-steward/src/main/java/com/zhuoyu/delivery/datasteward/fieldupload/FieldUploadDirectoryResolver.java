package com.zhuoyu.delivery.datasteward.fieldupload;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class FieldUploadDirectoryResolver {

    private static final String SYSTEM_KEY = "FIELD_UPLOAD_INBOX";
    private static final String LEGACY_DISPLAY_NAME = "现场上传";
    private static final String DISPLAY_NAME = "移动端上传";

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public FieldUploadDirectoryResolver(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public Directory requireOrCreateFieldUploadInbox(Long projectId, Long operatorId) {
        lockActiveProject(projectId);
        List<Directory> systemDirectories = findActiveSystemDirectories(projectId);
        if (systemDirectories.size() == 1) {
            return normalizeSystemDirectory(
                projectId,
                operatorId,
                systemDirectories.getFirst()
            );
        }
        if (systemDirectories.size() > 1) {
            throw conflict(
                "FIELD_UPLOAD_DIRECTORY_CONFLICT",
                "项目存在多条移动端上传系统目录"
            );
        }
        List<Directory> unkeyedDirectories = findUnkeyedFieldUploadDirectories(projectId);
        if (unkeyedDirectories.size() > 1) {
            throw conflict(
                "FIELD_UPLOAD_DIRECTORY_CONFLICT",
                "项目存在多条未标记的移动端上传目录"
            );
        }
        if (unkeyedDirectories.size() == 1) {
            if (operatorId == null) {
                throw new BusinessException(
                    "FIELD_UPLOAD_OPERATOR_REQUIRED",
                    "创建或绑定移动端上传目录需要操作人",
                    HttpStatus.PRECONDITION_FAILED
                );
            }
            Directory candidate = unkeyedDirectories.getFirst();
            int updated = jdbcTemplate.update("""
                UPDATE data_nas_directory_records
                SET system_key = :systemKey,
                    updated_by = :operatorId
                WHERE id = :directoryId
                  AND project_id = :projectId
                  AND system_key IS NULL
                  AND status = 'ACTIVE'
                  AND deleted = 0
                """, new MapSqlParameterSource()
                .addValue("systemKey", SYSTEM_KEY)
                .addValue("operatorId", operatorId)
                .addValue("directoryId", candidate.id())
                .addValue("projectId", projectId));
            if (updated != 1) {
                throw conflict(
                    "FIELD_UPLOAD_DIRECTORY_CONFLICT",
                    "移动端上传目录绑定状态已发生变化"
                );
            }
            List<Directory> bound = findActiveSystemDirectories(projectId);
            if (bound.size() != 1 || !bound.getFirst().id().equals(candidate.id())) {
                throw conflict(
                    "FIELD_UPLOAD_DIRECTORY_CONFLICT",
                    "移动端上传目录绑定后无法唯一读取"
                );
            }
            return bound.getFirst();
        }
        if (!findActiveDirectoriesByPath(projectId).isEmpty()) {
            throw conflict(
                "FIELD_UPLOAD_DIRECTORY_CONFLICT",
                "移动端上传路径已被其他系统目录占用"
            );
        }
        if (operatorId == null) {
            throw new BusinessException(
                "FIELD_UPLOAD_OPERATOR_REQUIRED",
                "创建或绑定移动端上传目录需要操作人",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        List<Directory> roots = findActiveRoots(projectId);
        if (roots.isEmpty()) {
            throw new BusinessException(
                "FIELD_UPLOAD_ROOT_NOT_FOUND",
                "项目缺少可用根目录，无法创建移动端上传目录",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        if (roots.size() > 1) {
            throw conflict(
                "FIELD_UPLOAD_ROOT_CONFLICT",
                "项目存在多个活动根目录，无法安全创建移动端上传目录"
            );
        }
        Directory root = roots.getFirst();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_nas_directory_records (
                project_id, parent_id, relative_path, display_name, system_key,
                parent_relative_path, sort_order, directory_mode, root_node,
                status, created_by, updated_by
            ) VALUES (
                :projectId, :parentId, :relativePath, :displayName, :systemKey,
                :parentRelativePath, 0, 'OBJECT_PRIMARY', 0,
                'ACTIVE', :operatorId, :operatorId
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("parentId", root.id())
            .addValue("relativePath", DISPLAY_NAME)
            .addValue("displayName", DISPLAY_NAME)
            .addValue("systemKey", SYSTEM_KEY)
            .addValue(
                "parentRelativePath",
                root.relativePath() == null || root.relativePath().isBlank()
                    ? null
                    : root.relativePath()
            )
            .addValue("operatorId", operatorId), keyHolder, new String[]{"id"});
        Long createdId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        List<Directory> created = findActiveSystemDirectories(projectId);
        if (created.size() != 1 || !created.getFirst().id().equals(createdId)) {
            throw conflict(
                "FIELD_UPLOAD_DIRECTORY_CONFLICT",
                "移动端上传目录创建后无法唯一读取"
            );
        }
        return created.getFirst();
    }

    private Directory normalizeSystemDirectory(
        Long projectId,
        Long operatorId,
        Directory directory
    ) {
        if (DISPLAY_NAME.equals(directory.relativePath())
            && DISPLAY_NAME.equals(directory.displayName())) {
            return directory;
        }
        if (!LEGACY_DISPLAY_NAME.equals(directory.relativePath())
            || !LEGACY_DISPLAY_NAME.equals(directory.displayName())) {
            throw conflict(
                "FIELD_UPLOAD_DIRECTORY_CONFLICT",
                "移动端上传系统目录名称不符合安全迁移规则"
            );
        }
        if (operatorId == null) {
            throw new BusinessException(
                "FIELD_UPLOAD_OPERATOR_REQUIRED",
                "重命名移动端上传目录需要操作人",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        if (!findActiveDirectoriesByPath(projectId).isEmpty()) {
            throw conflict(
                "FIELD_UPLOAD_DIRECTORY_CONFLICT",
                "项目已存在移动端上传目录，不能自动合并"
            );
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_nas_directory_records
            SET relative_path = :displayName,
                display_name = :displayName,
                updated_by = :operatorId
            WHERE id = :directoryId
              AND project_id = :projectId
              AND system_key = :systemKey
              AND relative_path = :legacyName
              AND display_name = :legacyName
              AND status = 'ACTIVE'
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("displayName", DISPLAY_NAME)
            .addValue("operatorId", operatorId)
            .addValue("directoryId", directory.id())
            .addValue("projectId", projectId)
            .addValue("systemKey", SYSTEM_KEY)
            .addValue("legacyName", LEGACY_DISPLAY_NAME));
        if (updated != 1) {
            throw conflict(
                "FIELD_UPLOAD_DIRECTORY_CONFLICT",
                "移动端上传目录状态已发生变化"
            );
        }
        List<Directory> renamed = findActiveSystemDirectories(projectId);
        if (renamed.size() != 1
            || !renamed.getFirst().id().equals(directory.id())
            || !DISPLAY_NAME.equals(renamed.getFirst().relativePath())
            || !DISPLAY_NAME.equals(renamed.getFirst().displayName())) {
            throw conflict(
                "FIELD_UPLOAD_DIRECTORY_CONFLICT",
                "移动端上传目录改名后无法唯一读取"
            );
        }
        return renamed.getFirst();
    }

    private void lockActiveProject(Long projectId) {
        if (projectId == null) {
            throw projectNotFound();
        }
        List<Long> projects = jdbcTemplate.query("""
            SELECT id
            FROM core_projects
            WHERE id = :projectId
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
              AND deleted = 0
            FOR UPDATE
            """, new MapSqlParameterSource("projectId", projectId),
            (rs, rowNum) -> rs.getLong("id"));
        if (projects.size() != 1) {
            throw projectNotFound();
        }
    }

    private List<Directory> findActiveSystemDirectories(Long projectId) {
        return jdbcTemplate.query("""
            SELECT id, relative_path, display_name
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND system_key = :systemKey
              AND status = 'ACTIVE'
              AND deleted = 0
            ORDER BY id
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("systemKey", SYSTEM_KEY), (rs, rowNum) -> new Directory(
                rs.getLong("id"),
                rs.getString("relative_path"),
                rs.getString("display_name")
            ));
    }

    private List<Directory> findUnkeyedFieldUploadDirectories(Long projectId) {
        return jdbcTemplate.query("""
            SELECT id, relative_path, display_name
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND relative_path = :relativePath
              AND display_name = :displayName
              AND system_key IS NULL
              AND status = 'ACTIVE'
              AND deleted = 0
            ORDER BY id
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("relativePath", DISPLAY_NAME)
            .addValue("displayName", DISPLAY_NAME), (rs, rowNum) -> new Directory(
                rs.getLong("id"),
                rs.getString("relative_path"),
                rs.getString("display_name")
            ));
    }

    private List<Directory> findActiveDirectoriesByPath(Long projectId) {
        return jdbcTemplate.query("""
            SELECT id, relative_path, display_name
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND relative_path = :relativePath
              AND status = 'ACTIVE'
              AND deleted = 0
            ORDER BY id
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("relativePath", DISPLAY_NAME), (rs, rowNum) -> new Directory(
                rs.getLong("id"),
                rs.getString("relative_path"),
                rs.getString("display_name")
            ));
    }

    private List<Directory> findActiveRoots(Long projectId) {
        return jdbcTemplate.query("""
            SELECT id, relative_path, display_name
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND root_node = 1
              AND status = 'ACTIVE'
              AND deleted = 0
            ORDER BY id
            """, new MapSqlParameterSource("projectId", projectId),
            (rs, rowNum) -> new Directory(
                rs.getLong("id"),
                rs.getString("relative_path"),
                rs.getString("display_name")
            ));
    }

    private static BusinessException projectNotFound() {
        return new BusinessException(
            "FIELD_UPLOAD_PROJECT_NOT_AVAILABLE",
            "项目不存在、已停用或已归档",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException conflict(String code, String message) {
        return new BusinessException(code, message, HttpStatus.CONFLICT);
    }

    public record Directory(Long id, String relativePath, String displayName) {
    }
}
