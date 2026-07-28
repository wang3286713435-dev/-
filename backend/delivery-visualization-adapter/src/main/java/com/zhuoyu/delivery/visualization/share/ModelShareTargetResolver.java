package com.zhuoyu.delivery.visualization.share;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class ModelShareTargetResolver {

    private static final List<String> GLANDAR_FIRST = List.of("RVT", "IFC", "NWD", "NWC");

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ModelShareTargetResolver(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public ReadyTarget requireCurrentReady(Long projectId, Long fileId) {
        FileScope scope = requireCurrentObject(projectId, fileId);
        String extension = extension(scope.fileName());
        ReadyTarget target = GLANDAR_FIRST.contains(extension)
            ? findGlandar(scope).orElseGet(() -> findNative(scope).orElse(null))
            : findNative(scope).orElseGet(() -> findGlandar(scope).orElse(null));
        if (target == null) {
            throw new BusinessException(
                "MODEL_SHARE_READY_ARTIFACT_REQUIRED",
                "模型轻量化完成后才能分享。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        return target;
    }

    public ReadyTarget requireExactReadyTarget(ModelShareRepository.ShareRecord share) {
        ReadyTarget target = switch (share.targetType()) {
            case "NATIVE_ARTIFACT" -> findExactNative(share).orElseThrow(this::targetUnavailable);
            case "GLANDAR_JOB" -> findExactGlandar(share).orElseThrow(this::targetUnavailable);
            default -> throw targetUnavailable();
        };
        if (!Objects.equals(target.targetFingerprint(), share.targetFingerprint())
            || !Objects.equals(target.revisionId(), share.revisionId())
            || !Objects.equals(target.sourceObjectVersionId(), share.sourceObjectVersionId())
            || !Objects.equals(target.sourceChecksum(), share.sourceChecksum())
            || !Objects.equals(target.targetType(), share.targetType())
            || !Objects.equals(target.targetId(), share.targetId())) {
            throw new BusinessException(
                "MODEL_SHARE_TARGET_SUPERSEDED",
                "该分享对应的模型版本已变化，请由项目成员重新分享。",
                HttpStatus.GONE
            );
        }
        return target;
    }

    private java.util.Optional<ReadyTarget> findExactNative(
        ModelShareRepository.ShareRecord share
    ) {
        String sql = """
            SELECT f.id AS file_id, f.project_id, f.original_name, f.version_no,
                   :revisionId AS current_revision_id, ov.id AS object_version_id,
                   LOWER(COALESCE(ov.checksum, source_object.checksum)) AS source_checksum,
                   artifact.id AS target_id, artifact.storage_object_id,
                   artifact.provider, artifact.content_type,
                   COALESCE(artifact.size_bytes, output_object.size_bytes) AS content_length
            FROM data_file_resources f
            JOIN core_projects project
              ON project.id = f.project_id
             AND project.deleted = 0
             AND project.status = 'ACTIVE'
             AND COALESCE(project.asset_status, 'ACTIVE') <> 'ARCHIVED'
            JOIN data_file_object_versions ov
              ON ov.file_id = f.id
             AND ov.id = :objectVersionId
             AND ov.deleted = 0
             AND ov.storage_state = 'OBJECT_STORED'
            JOIN data_storage_objects source_object
              ON source_object.id = ov.storage_object_id
             AND source_object.deleted = 0
             AND source_object.storage_state = 'OBJECT_STORED'
            JOIN visualization_conversion_jobs job
              ON job.project_id = f.project_id
             AND job.file_id = f.id
             AND job.source_object_version_id = ov.id
             AND (job.source_revision_id <=> :revisionId)
             AND job.status = 'READY'
             AND job.selected_provider = :provider
             AND job.deleted = 0
            JOIN data_preview_artifacts artifact
              ON artifact.id = :targetId
             AND artifact.conversion_job_id = job.id
             AND artifact.file_id = f.id
             AND artifact.artifact_type = 'QUICK_3D'
             AND artifact.preview_status = 'AVAILABLE'
             AND artifact.storage_state = 'OBJECT_STORED'
             AND artifact.provider = job.selected_provider
             AND artifact.deleted = 0
            JOIN data_storage_objects output_object
              ON output_object.id = artifact.storage_object_id
             AND output_object.deleted = 0
             AND output_object.storage_state = 'OBJECT_STORED'
            LEFT JOIN data_file_revisions revision
              ON revision.project_id = f.project_id
             AND revision.file_id = f.id
             AND revision.id = :revisionId
            WHERE f.project_id = :projectId
              AND f.id = :fileId
              AND f.deleted = 0
              AND UPPER(COALESCE(f.process_status, '')) NOT IN (
                  'ARCHIVED', 'DELETE_REQUESTED', 'DELETED', 'PENDING_DELETE'
              )
              AND (:revisionId IS NULL OR revision.status = 'READY')
              AND (
                  :revisionId IS NULL
                  OR EXISTS (
                      SELECT 1
                      FROM data_file_revision_objects binding
                      WHERE binding.project_id = f.project_id
                        AND binding.file_id = f.id
                        AND binding.revision_id = :revisionId
                        AND binding.object_version_id = ov.id
                  )
              )
              AND LOWER(COALESCE(ov.checksum, source_object.checksum)) = :sourceChecksum
              AND LOWER(COALESCE(artifact.checksum, output_object.checksum))
                    REGEXP '^[0-9a-f]{64}$'
            LIMIT 1
            """;
        return jdbcTemplate.query(sql, shareParameters(share), (rs, rowNum) -> {
            FileScope scope = fileScope(rs);
            return readyTarget(
                scope, "NATIVE_ARTIFACT", rs.getLong("target_id"), rs.getString("provider"),
                rs.getLong("storage_object_id"), null, rs.getString("content_type"),
                rs.getLong("content_length")
            );
        }).stream().findFirst();
    }

    private java.util.Optional<ReadyTarget> findExactGlandar(
        ModelShareRepository.ShareRecord share
    ) {
        if (share.revisionId() == null) {
            return java.util.Optional.empty();
        }
        String sql = """
            SELECT f.id AS file_id, f.project_id, f.original_name, f.version_no,
                   revision.id AS current_revision_id, ov.id AS object_version_id,
                   LOWER(COALESCE(ov.checksum, source_object.checksum)) AS source_checksum,
                   job.id AS target_id, job.lightweight_name
            FROM data_file_resources f
            JOIN core_projects project
              ON project.id = f.project_id
             AND project.deleted = 0
             AND project.status = 'ACTIVE'
             AND COALESCE(project.asset_status, 'ACTIVE') <> 'ARCHIVED'
            JOIN data_file_revisions revision
              ON revision.project_id = f.project_id
             AND revision.file_id = f.id
             AND revision.id = :revisionId
             AND revision.status = 'READY'
            JOIN data_file_object_versions ov
              ON ov.file_id = f.id
             AND ov.id = :objectVersionId
             AND ov.deleted = 0
             AND ov.storage_state = 'OBJECT_STORED'
            JOIN data_storage_objects source_object
              ON source_object.id = ov.storage_object_id
             AND source_object.deleted = 0
             AND source_object.storage_state = 'OBJECT_STORED'
            JOIN data_file_revision_objects binding
              ON binding.project_id = f.project_id
             AND binding.file_id = f.id
             AND binding.revision_id = revision.id
             AND binding.object_version_id = ov.id
            JOIN visualization_lightweight_jobs job
              ON job.id = :targetId
             AND job.project_id = f.project_id
             AND job.file_id = f.id
             AND job.source_revision_id = revision.id
             AND job.source_object_version_id = ov.id
             AND job.status = 'READY'
             AND job.viewer_available = 1
             AND job.lightweight_name IS NOT NULL
             AND job.lightweight_name <> ''
             AND job.model_access_address IS NOT NULL
             AND job.model_access_address <> ''
             AND job.deleted = 0
            WHERE f.project_id = :projectId
              AND f.id = :fileId
              AND f.deleted = 0
              AND UPPER(COALESCE(f.process_status, '')) NOT IN (
                  'ARCHIVED', 'DELETE_REQUESTED', 'DELETED', 'PENDING_DELETE'
              )
              AND LOWER(COALESCE(ov.checksum, source_object.checksum)) = :sourceChecksum
            LIMIT 1
            """;
        return jdbcTemplate.query(sql, shareParameters(share), (rs, rowNum) -> {
            FileScope scope = fileScope(rs);
            return readyTarget(
                scope, "GLANDAR_JOB", rs.getLong("target_id"), "GLANDAR_LEGACY",
                null, rs.getString("lightweight_name"), "application/octet-stream", null
            );
        }).stream().findFirst();
    }

    private FileScope requireCurrentObject(Long projectId, Long fileId) {
        String sql = """
            SELECT f.id AS file_id, f.project_id, f.original_name, f.version_no,
                   f.current_revision_id, ov.id AS object_version_id,
                   LOWER(COALESCE(ov.checksum, so.checksum)) AS source_checksum
            FROM data_file_resources f
            JOIN data_file_object_versions ov
              ON ov.file_id = f.id
             AND ov.active = 1
             AND ov.deleted = 0
             AND ov.storage_state = 'OBJECT_STORED'
            JOIN data_storage_objects so
              ON so.id = ov.storage_object_id
             AND so.deleted = 0
             AND so.storage_state = 'OBJECT_STORED'
            WHERE f.project_id = :projectId
              AND f.id = :fileId
              AND f.deleted = 0
              AND COALESCE(ov.checksum, so.checksum) REGEXP '^[0-9A-Fa-f]{64}$'
              AND (
                  f.current_revision_id IS NULL
                  OR EXISTS (
                      SELECT 1
                      FROM data_file_revision_objects ro
                      WHERE ro.project_id = f.project_id
                        AND ro.file_id = f.id
                        AND ro.revision_id = f.current_revision_id
                        AND ro.object_version_id = ov.id
                        AND ro.current_read = 1
                  )
              )
            ORDER BY ov.id DESC
            LIMIT 1
            """;
        return jdbcTemplate.query(sql, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId), (rs, rowNum) -> fileScope(rs))
            .stream().findFirst().orElseThrow(() -> new BusinessException(
                "MODEL_SHARE_OBJECT_REQUIRED",
                "模型对象当前不可读取，不能创建公开分享。",
                HttpStatus.PRECONDITION_FAILED
            ));
    }

    private java.util.Optional<ReadyTarget> findNative(FileScope scope) {
        String sql = """
            SELECT artifact.id AS target_id, artifact.storage_object_id,
                   artifact.provider, artifact.content_type,
                   COALESCE(artifact.size_bytes, output_object.size_bytes) AS content_length
            FROM visualization_conversion_jobs job
            JOIN data_preview_artifacts artifact
              ON artifact.conversion_job_id = job.id
             AND artifact.file_id = job.file_id
             AND artifact.artifact_type = 'QUICK_3D'
             AND artifact.preview_status = 'AVAILABLE'
             AND artifact.storage_state = 'OBJECT_STORED'
             AND artifact.deleted = 0
            JOIN data_storage_objects output_object
              ON output_object.id = artifact.storage_object_id
             AND output_object.deleted = 0
             AND output_object.storage_state = 'OBJECT_STORED'
            WHERE job.project_id = :projectId
              AND job.file_id = :fileId
              AND job.source_object_version_id = :objectVersionId
              AND (job.source_revision_id <=> :revisionId)
              AND job.status = 'READY'
              AND job.selected_provider IN ('NATIVE_GLTF', 'BLENDER')
              AND artifact.provider = job.selected_provider
              AND LOWER(COALESCE(artifact.checksum, output_object.checksum))
                    REGEXP '^[0-9a-f]{64}$'
              AND job.deleted = 0
            ORDER BY job.id DESC, artifact.id DESC
            LIMIT 1
            """;
        return jdbcTemplate.query(sql, parameters(scope), (rs, rowNum) -> readyTarget(
            scope, "NATIVE_ARTIFACT", rs.getLong("target_id"), rs.getString("provider"),
            rs.getLong("storage_object_id"), null, rs.getString("content_type"),
            rs.getLong("content_length")
        )).stream().findFirst();
    }

    private java.util.Optional<ReadyTarget> findGlandar(FileScope scope) {
        if (scope.revisionId() == null) {
            return java.util.Optional.empty();
        }
        String sql = """
            SELECT job.id AS target_id, job.lightweight_name
            FROM visualization_lightweight_jobs job
            WHERE job.project_id = :projectId
              AND job.file_id = :fileId
              AND job.source_object_version_id = :objectVersionId
              AND job.source_revision_id = :revisionId
              AND job.status = 'READY'
              AND job.viewer_available = 1
              AND job.lightweight_name IS NOT NULL
              AND job.lightweight_name <> ''
              AND job.model_access_address IS NOT NULL
              AND job.model_access_address <> ''
              AND job.deleted = 0
            ORDER BY job.id DESC
            LIMIT 1
            """;
        return jdbcTemplate.query(sql, parameters(scope), (rs, rowNum) -> readyTarget(
            scope, "GLANDAR_JOB", rs.getLong("target_id"), "GLANDAR_LEGACY",
            null, rs.getString("lightweight_name"), "application/octet-stream", null
        )).stream().findFirst();
    }

    private MapSqlParameterSource parameters(FileScope scope) {
        return new MapSqlParameterSource()
            .addValue("projectId", scope.projectId())
            .addValue("fileId", scope.fileId())
            .addValue("revisionId", scope.revisionId())
            .addValue("objectVersionId", scope.objectVersionId());
    }

    private MapSqlParameterSource shareParameters(ModelShareRepository.ShareRecord share) {
        return new MapSqlParameterSource()
            .addValue("projectId", share.projectId())
            .addValue("fileId", share.fileId())
            .addValue("revisionId", share.revisionId())
            .addValue("objectVersionId", share.sourceObjectVersionId())
            .addValue("sourceChecksum", share.sourceChecksum())
            .addValue("targetId", share.targetId())
            .addValue("provider", share.provider());
    }

    private FileScope fileScope(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new FileScope(
            rs.getLong("project_id"), rs.getLong("file_id"), rs.getString("original_name"),
            rs.getString("version_no"), nullableLong(rs, "current_revision_id"),
            rs.getLong("object_version_id"), rs.getString("source_checksum")
        );
    }

    private BusinessException targetUnavailable() {
        return new BusinessException(
            "MODEL_SHARE_TARGET_SUPERSEDED",
            "该分享对应的模型版本已不可用，请由项目成员重新分享。",
            HttpStatus.GONE
        );
    }

    private ReadyTarget readyTarget(
        FileScope scope,
        String targetType,
        Long targetId,
        String provider,
        Long storageObjectId,
        String lightweightName,
        String contentType,
        Long contentLength
    ) {
        String fingerprint = sha256(String.join(":",
            String.valueOf(scope.projectId()),
            String.valueOf(scope.fileId()),
            String.valueOf(scope.revisionId()),
            String.valueOf(scope.objectVersionId()),
            scope.sourceChecksum(), targetType, String.valueOf(targetId), provider));
        return new ReadyTarget(
            scope.projectId(), scope.fileId(), scope.revisionId(), scope.objectVersionId(),
            scope.sourceChecksum(), targetType, targetId, provider, fingerprint,
            scope.fileName(), scope.versionLabel(), storageObjectId, lightweightName, contentType,
            contentLength
        );
    }

    private static String extension(String fileName) {
        if (fileName == null) {
            return "";
        }
        int index = fileName.lastIndexOf('.');
        return index < 0 ? "" : fileName.substring(index + 1).toUpperCase(Locale.ROOT);
    }

    static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private static Long nullableLong(java.sql.ResultSet resultSet, String column)
        throws java.sql.SQLException {
        long value = resultSet.getLong(column);
        return resultSet.wasNull() ? null : value;
    }

    private record FileScope(
        Long projectId,
        Long fileId,
        String fileName,
        String versionLabel,
        Long revisionId,
        Long objectVersionId,
        String sourceChecksum
    ) {
    }

    public record ReadyTarget(
        Long projectId,
        Long fileId,
        Long revisionId,
        Long sourceObjectVersionId,
        String sourceChecksum,
        String targetType,
        Long targetId,
        String provider,
        String targetFingerprint,
        String displayName,
        String versionLabel,
        Long storageObjectId,
        String lightweightName,
        String contentType,
        Long contentLength
    ) {
    }
}
