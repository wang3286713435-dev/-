package com.zhuoyu.delivery.visualization.bimlw.persistence;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/**
 * One authoritative, transaction-local fence for an exact BIM-LW source.
 *
 * <p>Callers must invoke this method from the same transaction that mutates a
 * job or attempt. The query locks the complete DataHub lifecycle chain and the
 * verifier then compares the frozen logical and physical MinIO identity from
 * the job. A stale revision, retired binding, changed object version, or
 * metadata drift therefore fails closed before any state transition.</p>
 */
final class BimLwV2CanonicalSourceFence {

    private static final Set<String> INACTIVE_FILE_STATES = Set.of(
        "ARCHIVED",
        "QUARANTINED",
        "DELETED",
        "DELETE_REQUESTED",
        "PENDING_DELETE"
    );

    private final NamedParameterJdbcTemplate jdbc;

    BimLwV2CanonicalSourceFence(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    void lockAndVerify(Target target) {
        Target expected = Objects.requireNonNull(target, "target");
        Snapshot snapshot;
        try {
            snapshot = jdbc.queryForObject("""
                SELECT project.status AS project_status,
                       project.asset_status AS project_asset_status,
                       project.deleted AS project_deleted,
                       model.status AS model_status,
                       model.deleted AS model_deleted,
                       model.delete_token AS model_delete_token,
                       CASE WHEN model.archived_at IS NULL THEN 0 ELSE 1 END
                         AS model_archived,
                       model.published_revision_id AS model_published_revision_id,
                       file.deleted AS file_deleted,
                       file.delete_token AS file_delete_token,
                       CASE WHEN file.logical_quarantine_record_id IS NULL
                         THEN 0 ELSE 1 END AS file_quarantined,
                       file.process_status AS file_process_status,
                       file.source_state AS file_source_state,
                       file.current_revision_id AS file_current_revision_id,
                       revision.status AS revision_status,
                       revision.checksum AS revision_checksum,
                       revision.size_bytes AS revision_size_bytes,
                       revision.mime_type AS revision_mime_type,
                       source_binding.current_read AS source_binding_current_read,
                       CASE WHEN source_binding.retired_at IS NULL THEN 0 ELSE 1 END
                         AS source_binding_retired,
                       source_version.active AS source_version_active,
                       source_version.deleted AS source_version_deleted,
                       source_version.delete_token AS source_version_delete_token,
                       source_version.storage_state AS source_version_storage_state,
                       source_version.migration_status AS source_version_migration_status,
                       source_version.checksum AS source_version_checksum,
                       source_version.size_bytes AS source_version_size_bytes,
                       source_version.content_type AS source_version_mime_type,
                       source_object.id AS source_storage_object_id,
                       source_object.provider AS source_object_provider,
                       source_object.exact_source_pin AS source_object_version,
                       source_object.deleted AS source_object_deleted,
                       source_object.delete_token AS source_object_delete_token,
                       source_object.storage_state AS source_object_storage_state,
                       source_object.migration_status AS source_object_migration_status,
                       source_object.checksum AS source_object_checksum,
                       source_object.size_bytes AS source_object_size_bytes,
                       source_object.content_type AS source_object_mime_type
                FROM core_projects project
                JOIN data_model_integrations model
                  ON model.project_id = project.id
                JOIN data_file_resources file
                  ON file.project_id = model.project_id
                 AND file.id = model.model_file_id
                JOIN data_file_revisions revision
                  ON revision.project_id = file.project_id
                 AND revision.file_id = file.id
                JOIN data_file_revision_objects source_binding
                  ON source_binding.project_id = file.project_id
                 AND source_binding.file_id = file.id
                 AND source_binding.revision_id = revision.id
                JOIN data_file_object_versions source_version
                  ON source_version.file_id = file.id
                 AND source_version.id = source_binding.object_version_id
                JOIN data_storage_objects source_object
                  ON source_object.id = source_version.storage_object_id
                WHERE project.id = :projectId
                  AND model.id = :modelId
                  AND model.model_file_id = :fileId
                  AND file.id = :fileId
                  AND revision.id = :revisionId
                  AND source_binding.revision_id = :revisionId
                  AND source_binding.object_version_id = :sourceObjectVersionId
                  AND source_binding.id = :sourceRevisionObjectId
                  AND source_version.id = :sourceObjectVersionId
                FOR UPDATE
                """, Map.of(
                    "projectId", expected.projectId(),
                    "modelId", expected.modelId(),
                    "fileId", expected.fileId(),
                    "revisionId", expected.revisionId(),
                    "sourceRevisionObjectId", expected.sourceRevisionObjectId(),
                    "sourceObjectVersionId", expected.sourceObjectVersionId()
                ), (row, rowNumber) -> new Snapshot(
                    row.getString("project_status"),
                    row.getString("project_asset_status"),
                    row.getInt("project_deleted"),
                    row.getString("model_status"),
                    row.getInt("model_deleted"),
                    row.getLong("model_delete_token"),
                    row.getInt("model_archived"),
                    nullableLong(row.getObject("model_published_revision_id")),
                    row.getInt("file_deleted"),
                    row.getLong("file_delete_token"),
                    row.getInt("file_quarantined"),
                    row.getString("file_process_status"),
                    row.getString("file_source_state"),
                    nullableLong(row.getObject("file_current_revision_id")),
                    row.getString("revision_status"),
                    row.getString("revision_checksum"),
                    nullableLong(row.getObject("revision_size_bytes")),
                    row.getString("revision_mime_type"),
                    row.getInt("source_binding_current_read"),
                    row.getInt("source_binding_retired"),
                    row.getInt("source_version_active"),
                    row.getInt("source_version_deleted"),
                    row.getLong("source_version_delete_token"),
                    row.getString("source_version_storage_state"),
                    row.getString("source_version_migration_status"),
                    row.getString("source_version_checksum"),
                    nullableLong(row.getObject("source_version_size_bytes")),
                    row.getString("source_version_mime_type"),
                    row.getLong("source_storage_object_id"),
                    row.getString("source_object_provider"),
                    row.getString("source_object_version"),
                    row.getInt("source_object_deleted"),
                    row.getLong("source_object_delete_token"),
                    row.getString("source_object_storage_state"),
                    row.getString("source_object_migration_status"),
                    row.getString("source_object_checksum"),
                    nullableLong(row.getObject("source_object_size_bytes")),
                    row.getString("source_object_mime_type")
                ));
        } catch (EmptyResultDataAccessException error) {
            throw new IllegalStateException(
                "BIM-LW canonical exact source does not exist",
                error
            );
        }
        verify(expected, snapshot);
    }

    static void verify(Target expected, Snapshot actual) {
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(actual, "actual");
        if (!"ACTIVE".equals(actual.projectStatus())
            || !"ACTIVE".equals(actual.projectAssetStatus())
            || actual.projectDeleted() != 0) {
            throw rejected("project lifecycle changed");
        }
        if (!"PUBLISHED".equals(actual.modelStatus())
            || actual.modelDeleted() != 0
            || actual.modelDeleteToken() != 0L
            || actual.modelArchived() != 0
            || actual.modelPublishedRevisionId() == null
            || actual.modelPublishedRevisionId() != expected.revisionId()) {
            throw rejected("model lifecycle or published revision changed");
        }
        if (actual.fileDeleted() != 0
            || actual.fileDeleteToken() != 0L
            || actual.fileQuarantined() != 0
            || !"SOURCE_ACTIVE".equals(actual.fileSourceState())
            || INACTIVE_FILE_STATES.contains(normalizeStatus(actual.fileProcessStatus()))
            || actual.fileCurrentRevisionId() == null
            || actual.fileCurrentRevisionId() != expected.revisionId()) {
            throw rejected("file lifecycle or current revision changed");
        }
        if (!"READY".equals(actual.revisionStatus())) {
            throw rejected("revision is no longer READY");
        }
        if (actual.sourceBindingCurrentRead() != 1
            || actual.sourceBindingRetired() != 0) {
            throw rejected("source binding is no longer current");
        }
        if (actual.sourceVersionActive() != 1
            || actual.sourceVersionDeleted() != 0
            || actual.sourceVersionDeleteToken() != 0L
            || !"OBJECT_STORED".equals(actual.sourceVersionStorageState())
            || !isMigrationReady(actual.sourceVersionMigrationStatus())) {
            throw rejected("object version is no longer active and ready");
        }
        if (!"MINIO".equals(actual.sourceObjectProvider())
            || actual.sourceObjectDeleted() != 0
            || actual.sourceObjectDeleteToken() != 0L
            || !"OBJECT_STORED".equals(actual.sourceObjectStorageState())
            || !isMigrationReady(actual.sourceObjectMigrationStatus())) {
            throw rejected("physical source is no longer a ready MinIO object");
        }
        if (actual.sourceStorageObjectId() != expected.sourceStorageObjectId()
            || !Objects.equals(
                actual.sourceObjectVersion(),
                expected.physicalObjectVersionId()
            )) {
            throw rejected("physical MinIO source binding changed");
        }
        String checksum = normalizeChecksum(expected.sourceChecksum());
        String mimeType = normalizeMimeType(expected.sourceMimeType());
        boolean metadataExact = checksum != null
            && mimeType != null
            && checksum.equals(normalizeChecksum(actual.revisionChecksum()))
            && checksum.equals(normalizeChecksum(actual.sourceVersionChecksum()))
            && checksum.equals(normalizeChecksum(actual.sourceObjectChecksum()))
            && actual.revisionSizeBytes() != null
            && actual.sourceVersionSizeBytes() != null
            && actual.sourceObjectSizeBytes() != null
            && actual.revisionSizeBytes() == expected.sourceSizeBytes()
            && actual.sourceVersionSizeBytes() == expected.sourceSizeBytes()
            && actual.sourceObjectSizeBytes() == expected.sourceSizeBytes()
            && mimeType.equals(normalizeMimeType(actual.revisionMimeType()))
            && mimeType.equals(normalizeMimeType(actual.sourceVersionMimeType()))
            && mimeType.equals(normalizeMimeType(actual.sourceObjectMimeType()));
        if (!metadataExact) {
            throw rejected("source checksum, size, or MIME type changed");
        }
    }

    private static IllegalStateException rejected(String reason) {
        return new IllegalStateException("BIM-LW canonical source rejected: " + reason);
    }

    private static boolean isMigrationReady(String status) {
        return "COMPLETED".equals(status) || "NOT_REQUIRED".equals(status);
    }

    private static String normalizeStatus(String status) {
        return status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
    }

    private static String normalizeChecksum(String checksum) {
        return checksum == null || checksum.isBlank()
            ? null
            : checksum.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizeMimeType(String contentType) {
        if (contentType == null || contentType.isBlank()) return null;
        String normalized = contentType.trim().toLowerCase(Locale.ROOT);
        int parameter = normalized.indexOf(';');
        String mediaType = parameter < 0
            ? normalized
            : normalized.substring(0, parameter).trim();
        return mediaType.isBlank() ? null : mediaType;
    }

    private static Long nullableLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    record Target(
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        long sourceStorageObjectId,
        String physicalObjectVersionId,
        String sourceChecksum,
        long sourceSizeBytes,
        String sourceMimeType
    ) {
        Target {
            if (projectId <= 0L || modelId <= 0L || fileId <= 0L
                || revisionId <= 0L || sourceRevisionObjectId <= 0L
                || sourceObjectVersionId <= 0L || sourceStorageObjectId <= 0L
                || physicalObjectVersionId == null
                || physicalObjectVersionId.isBlank()
                || normalizeChecksum(sourceChecksum) == null
                || sourceSizeBytes < 0L
                || normalizeMimeType(sourceMimeType) == null) {
                throw new IllegalStateException(
                    "BIM-LW canonical source target is incomplete"
                );
            }
        }
    }

    record Snapshot(
        String projectStatus,
        String projectAssetStatus,
        int projectDeleted,
        String modelStatus,
        int modelDeleted,
        long modelDeleteToken,
        int modelArchived,
        Long modelPublishedRevisionId,
        int fileDeleted,
        long fileDeleteToken,
        int fileQuarantined,
        String fileProcessStatus,
        String fileSourceState,
        Long fileCurrentRevisionId,
        String revisionStatus,
        String revisionChecksum,
        Long revisionSizeBytes,
        String revisionMimeType,
        int sourceBindingCurrentRead,
        int sourceBindingRetired,
        int sourceVersionActive,
        int sourceVersionDeleted,
        long sourceVersionDeleteToken,
        String sourceVersionStorageState,
        String sourceVersionMigrationStatus,
        String sourceVersionChecksum,
        Long sourceVersionSizeBytes,
        String sourceVersionMimeType,
        long sourceStorageObjectId,
        String sourceObjectProvider,
        String sourceObjectVersion,
        int sourceObjectDeleted,
        long sourceObjectDeleteToken,
        String sourceObjectStorageState,
        String sourceObjectMigrationStatus,
        String sourceObjectChecksum,
        Long sourceObjectSizeBytes,
        String sourceObjectMimeType
    ) {
    }
}
