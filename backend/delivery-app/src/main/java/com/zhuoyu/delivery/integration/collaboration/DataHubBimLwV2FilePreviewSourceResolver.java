package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.app.bimlw.BimLwV2FileSubmissionService.ExpectedSubmissionSource;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2FilePreviewJobReader.ExactSource;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class DataHubBimLwV2FilePreviewSourceResolver {

    private static final Set<String> IFC_MIME_TYPES = Set.of(
        "application/ifc",
        "application/x-step",
        "model/ifc",
        "application/octet-stream"
    );

    private final NamedParameterJdbcTemplate jdbc;
    private final UnifiedFileOpaqueCodec codec;

    public DataHubBimLwV2FilePreviewSourceResolver(
        NamedParameterJdbcTemplate jdbc,
        UnifiedFileOpaqueCodec codec
    ) {
        this.jdbc = jdbc;
        this.codec = codec;
    }

    @Transactional(readOnly = true)
    public ResolvedSource resolve(Long projectId, String fileId) {
        return resolve(projectId, fileId, false);
    }

    @Transactional(readOnly = true)
    public ResolvedSource resolve(Long projectId, String fileId, boolean allowLegacyMacSelection) {
        Workspace workspace = requireWorkspace(projectId);
        String assetUuid;
        try {
            assetUuid = codec.assetUuid(fileId, workspace.identityMode());
        } catch (IllegalArgumentException invalidHandle) {
            throw notFound();
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT file.id AS file_id,
                   file.original_name,
                   file.file_kind,
                   file.mime_type AS file_mime_type,
                   file.process_status,
                   file.source_state,
                   revision.id AS revision_id,
                   revision.original_name AS revision_original_name,
                   revision.mime_type AS revision_mime_type,
                   revision.status AS revision_status,
                   revision.checksum AS revision_checksum,
                   revision.size_bytes AS revision_size_bytes,
                   binding.id AS revision_object_id,
                   version.id AS object_version_id,
                   version.checksum AS object_version_checksum,
                   version.size_bytes AS object_version_size_bytes,
                   version.content_type AS object_version_mime,
                   version.storage_state,
                   version.active AS object_version_active,
                   object.id AS storage_object_id,
                   object.provider AS object_provider,
                   object.checksum AS object_checksum,
                   object.size_bytes AS object_size_bytes,
                   object.content_type AS object_mime,
                   object.storage_state AS object_storage_state,
                   model.id AS model_id
            FROM data_file_resources file
            LEFT JOIN data_file_revisions revision
              ON revision.project_id = file.project_id
             AND revision.file_id = file.id
             AND revision.id = file.current_revision_id
            LEFT JOIN data_file_revision_objects binding
              ON binding.project_id = revision.project_id
             AND binding.file_id = revision.file_id
             AND binding.revision_id = revision.id
             AND binding.current_read = 1
             AND binding.retired_at IS NULL
            LEFT JOIN data_file_object_versions version
              ON version.file_id = file.id
             AND version.id = binding.object_version_id
             AND version.deleted = 0
             AND version.delete_token = 0
            LEFT JOIN data_storage_objects object
              ON object.id = version.storage_object_id
             AND object.deleted = 0
             AND object.delete_token = 0
            LEFT JOIN data_model_integrations model
              ON model.project_id = file.project_id
             AND model.model_file_id = file.id
             AND model.published_revision_id = revision.id
             AND model.deleted = 0
             AND model.delete_token = 0
             AND model.archived_at IS NULL
            WHERE file.project_id = :projectId
              AND file.asset_uuid = :assetUuid
              AND file.deleted = 0
              AND file.delete_token = 0
              AND file.logical_quarantine_record_id IS NULL
              AND UPPER(COALESCE(file.process_status, 'ACTIVE')) NOT IN (
                  'ARCHIVED', 'QUARANTINED', 'DELETED',
                  'DELETE_REQUESTED', 'PENDING_DELETE'
              )
            ORDER BY model.id
            LIMIT 3
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("assetUuid", assetUuid));
        if (rows.isEmpty()) {
            throw notFound();
        }

        Map<String, Object> row = rows.getFirst();
        long internalFileId = requiredPositive(row, "file_id");
        Long internalRevisionId = positiveValue(row.get("revision_id"));
        String sourceRevisionId = internalRevisionId == null
            ? null
            : codec.revisionHandle(
                workspace.namespace(), internalRevisionId, workspace.identityMode()
            );
        boolean legacyMac = allowLegacyMacSelection && legacyMacTextIfc(row);
        String originalName = firstText(text(row, "revision_original_name"), text(row, "original_name"));
        boolean documentMac = allowLegacyMacSelection && canonicalIfcDocument(text(row, "file_kind"), originalName,
            text(row, "file_mime_type"), text(row, "revision_mime_type"), text(row, "object_version_mime"), text(row, "object_mime"));
        if (!supportedIfc(row) && !legacyMac && !documentMac) {
            return unavailable(
                SourceKind.UNSUPPORTED,
                projectId,
                fileId,
                sourceRevisionId,
                internalFileId,
                internalRevisionId,
                "BIM_LW_SOURCE_UNSUPPORTED",
                "当前文件不是受支持的 IFC 模型"
            );
        }
        if (!exactObjectifiedSource(row)) {
            return unavailable(
                SourceKind.SOURCE_NOT_READY,
                projectId,
                fileId,
                sourceRevisionId,
                internalFileId,
                internalRevisionId,
                "BIM_LW_SOURCE_NOT_READY",
                "当前 IFC 版本尚未形成完整、可复核的对象化来源"
            );
        }
        if (rows.size() > 1) {
            return unavailable(
                SourceKind.SOURCE_NOT_READY,
                projectId,
                fileId,
                sourceRevisionId,
                internalFileId,
                internalRevisionId,
                "BIM_LW_MODEL_BINDING_AMBIGUOUS",
                "当前 IFC 版本存在多个模型身份绑定，请先治理"
            );
        }

        long revisionId = requiredPositive(row, "revision_id");
        long revisionObjectId = requiredPositive(row, "revision_object_id");
        long objectVersionId = requiredPositive(row, "object_version_id");
        long storageObjectId = requiredPositive(row, "storage_object_id");
        String checksum = normalizeChecksum(text(row, "revision_checksum"));
        long sizeBytes = requiredPositive(row, "revision_size_bytes");
        Long internalModelId = positiveValue(row.get("model_id"));
        String modelId = internalModelId == null
            ? null
            : codec.modelHandle(
                projectId, internalModelId, internalFileId, revisionId
            );
        String modelRevisionId = internalModelId == null
            ? null
            : codec.modelRevisionHandle(projectId, internalModelId, revisionId);
        return new ResolvedSource(
            SourceKind.ELIGIBLE,
            projectId,
            fileId,
            sourceRevisionId,
            internalFileId,
            revisionId,
            revisionObjectId,
            objectVersionId,
            storageObjectId,
            checksum,
            sizeBytes,
            legacyMac ? "text/plain" : "application/ifc",
            internalModelId,
            modelId,
            modelRevisionId,
            null,
            null,
            legacyMac || documentMac
        );
    }

    private static boolean legacyMacTextIfc(Map<String, Object> row) {
        String name = firstText(text(row, "revision_original_name"),text(row, "original_name"));
        String kind = text(row, "file_kind");
        return ("MODEL".equals(kind) || "DOCUMENT".equals(kind)) && name != null && name.toLowerCase(Locale.ROOT).endsWith(".ifc")
            && "text/plain".equals(text(row, "file_mime_type")) && "text/plain".equals(text(row, "revision_mime_type"))
            && "text/plain".equals(text(row, "object_version_mime")) && "text/plain".equals(text(row, "object_mime"));
    }

    static boolean canonicalIfcDocument(String kind, String name, String fileMime, String revisionMime,
        String versionMime, String objectMime) {
        return "DOCUMENT".equals(kind) && name != null && name.toLowerCase(Locale.ROOT).endsWith(".ifc")
            && "application/ifc".equals(fileMime) && "application/ifc".equals(revisionMime)
            && "application/ifc".equals(versionMime) && "application/ifc".equals(objectMime);
    }

    private Workspace requireWorkspace(Long projectId) {
        if (projectId == null || projectId <= 0L) {
            throw notFound();
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT workspace.namespace_key, workspace.storage_mode
            FROM data_project_storage_workspaces workspace
            JOIN core_projects project
              ON project.id = workspace.project_id
             AND project.deleted = 0
             AND UPPER(COALESCE(project.status, 'ACTIVE')) = 'ACTIVE'
            WHERE workspace.project_id = :projectId
              AND workspace.deleted = 0
              AND workspace.delete_token = 0
            LIMIT 2
            """, new MapSqlParameterSource("projectId", projectId));
        if (rows.size() != 1) {
            throw notFound();
        }
        String namespace = text(rows.getFirst(), "namespace_key");
        String mode = text(rows.getFirst(), "storage_mode");
        if (namespace == null || mode == null) {
            throw notFound();
        }
        return new Workspace(
            namespace,
            "OBJECT_PRIMARY".equalsIgnoreCase(mode)
                ? FileDirectoryIdentityMode.CANONICAL
                : FileDirectoryIdentityMode.LEGACY_HYBRID
        );
    }

    private static boolean supportedIfc(Map<String, Object> row) {
        String fileKind = text(row, "file_kind");
        String originalName = firstText(
            text(row, "revision_original_name"),
            text(row, "original_name")
        );
        String mimeType = firstText(
            text(row, "revision_mime_type"),
            text(row, "file_mime_type")
        );
        return supportedIfc(fileKind, originalName, mimeType);
    }

    static boolean supportedIfc(String fileKind, String originalName, String mimeType) {
        return "MODEL".equalsIgnoreCase(fileKind)
            && originalName != null
            && originalName.toLowerCase(Locale.ROOT).endsWith(".ifc")
            && mimeType != null
            && IFC_MIME_TYPES.contains(mimeType.toLowerCase(Locale.ROOT));
    }

    private static boolean exactObjectifiedSource(Map<String, Object> row) {
        Long revisionId = positiveValue(row.get("revision_id"));
        Long revisionObjectId = positiveValue(row.get("revision_object_id"));
        Long objectVersionId = positiveValue(row.get("object_version_id"));
        Long storageObjectId = positiveValue(row.get("storage_object_id"));
        String revisionChecksum = normalizeChecksum(text(row, "revision_checksum"));
        String versionChecksum = normalizeChecksum(text(row, "object_version_checksum"));
        String objectChecksum = normalizeChecksum(text(row, "object_checksum"));
        Long revisionSize = positiveValue(row.get("revision_size_bytes"));
        Long versionSize = positiveValue(row.get("object_version_size_bytes"));
        Long objectSize = positiveValue(row.get("object_size_bytes"));
        return revisionId != null
            && revisionObjectId != null
            && objectVersionId != null
            && storageObjectId != null
            && "READY".equalsIgnoreCase(text(row, "revision_status"))
            && "PROCESSED".equalsIgnoreCase(text(row, "process_status"))
            && "SOURCE_ACTIVE".equalsIgnoreCase(text(row, "source_state"))
            && "OBJECT_STORED".equalsIgnoreCase(text(row, "storage_state"))
            && "OBJECT_STORED".equalsIgnoreCase(text(row, "object_storage_state"))
            && "MINIO".equalsIgnoreCase(text(row, "object_provider"))
            && integer(row.get("object_version_active")) == 1
            && revisionChecksum != null
            && revisionChecksum.matches("[0-9a-f]{64}")
            && revisionChecksum.equals(versionChecksum)
            && revisionChecksum.equals(objectChecksum)
            && revisionSize != null
            && revisionSize.equals(versionSize)
            && revisionSize.equals(objectSize);
    }

    private static ResolvedSource unavailable(
        SourceKind kind,
        Long projectId,
        String fileId,
        String sourceRevisionId,
        long internalFileId,
        Long internalRevisionId,
        String code,
        String summary
    ) {
        return new ResolvedSource(
            kind,
            projectId,
            fileId,
            sourceRevisionId,
            internalFileId,
            internalRevisionId,
            null,
            null,
            null,
            null,
            0L,
            null,
            null,
            null,
            null,
            code,
            summary
        );
    }

    private static long requiredPositive(Map<String, Object> row, String key) {
        Long value = positiveValue(row.get(key));
        if (value == null) {
            throw new IllegalStateException("BIM-LW exact source lost " + key);
        }
        return value;
    }

    private static Long positiveValue(Object value) {
        if (value instanceof Number number) {
            long result = number.longValue();
            return result > 0L ? result : null;
        }
        return null;
    }

    private static int integer(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private static String text(Map<String, Object> row, String key) {
        Object value = row.get(key);
        if (value == null) return null;
        String normalized = value.toString().trim();
        return normalized.isEmpty() ? null : normalized;
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (value != null) return value;
        }
        return null;
    }

    private static String normalizeChecksum(String value) {
        if (value == null) return null;
        String normalized = value.toLowerCase(Locale.ROOT);
        return normalized.startsWith("sha256:")
            ? normalized.substring("sha256:".length())
            : normalized;
    }

    private static BusinessException notFound() {
        return new BusinessException(
            "BIM_LW_SOURCE_NOT_FOUND",
            "模型文件不存在或无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    public enum SourceKind {
        ELIGIBLE,
        SOURCE_NOT_READY,
        UNSUPPORTED
    }

    public record ResolvedSource(
        SourceKind kind,
        long projectId,
        String fileId,
        String sourceRevisionId,
        long internalFileId,
        Long internalRevisionId,
        Long internalRevisionObjectId,
        Long internalObjectVersionId,
        Long internalStorageObjectId,
        String checksum,
        long sizeBytes,
        String sourceMimeType,
        Long internalModelId,
        String modelId,
        String revisionId,
        String failureCode,
        String failureSummary,
        boolean requiresIfcNormalization
    ) {
        public ResolvedSource(SourceKind kind, long projectId, String fileId, String sourceRevisionId,
            long internalFileId, Long internalRevisionId, Long internalRevisionObjectId, Long internalObjectVersionId,
            Long internalStorageObjectId, String checksum, long sizeBytes, String sourceMimeType, Long internalModelId,
            String modelId, String revisionId, String failureCode, String failureSummary) {
            this(kind, projectId, fileId, sourceRevisionId, internalFileId, internalRevisionId, internalRevisionObjectId,
                internalObjectVersionId, internalStorageObjectId, checksum, sizeBytes, sourceMimeType, internalModelId,
                modelId, revisionId, failureCode, failureSummary, "text/plain".equals(sourceMimeType));
        }

        public ExactSource exactSource() {
            if (kind != SourceKind.ELIGIBLE || internalModelId == null) {
                throw new IllegalStateException("BIM-LW source has no exact model identity");
            }
            return new ExactSource(
                projectId,
                internalModelId,
                internalFileId,
                internalRevisionId,
                internalRevisionObjectId,
                internalObjectVersionId,
                internalStorageObjectId,
                checksum,
                sizeBytes
            );
        }

        public ExpectedSubmissionSource expectedSubmissionSource() {
            if (kind != SourceKind.ELIGIBLE) {
                throw new IllegalStateException("BIM-LW source is not eligible for submission");
            }
            return new ExpectedSubmissionSource(
                projectId,
                internalFileId,
                internalRevisionId,
                internalRevisionObjectId,
                internalObjectVersionId,
                checksum,
                sizeBytes
            );
        }
    }

    private record Workspace(
        String namespace,
        FileDirectoryIdentityMode identityMode
    ) {
    }
}
