package com.zhuoyu.delivery.visualization.bimlw.automation;

import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Read model and idempotency ledger for policy-scoped BIM-LW discovery. */
@Repository
public class BimLwV2AutoDiscoveryRepository {

    private static final String ELIGIBLE = """
        JOIN core_projects project
          ON project.id = file.project_id
         AND project.deleted = 0
         AND UPPER(COALESCE(project.status, 'ACTIVE')) = 'ACTIVE'
         AND UPPER(COALESCE(project.asset_status, 'ACTIVE')) = 'ACTIVE'
        JOIN visualization_bim_lw_global_automation_policy global_policy
          ON global_policy.singleton_id = 1 AND global_policy.enabled = 1
        JOIN visualization_bim_lw_project_automation_policies project_policy
          ON project_policy.project_id = file.project_id
         AND project_policy.enabled = 1
        JOIN data_file_revisions revision
          ON revision.project_id = file.project_id
         AND revision.file_id = file.id
         AND revision.id = file.current_revision_id
         AND revision.status = 'READY'
        JOIN data_file_revision_objects binding
          ON binding.project_id = revision.project_id
         AND binding.file_id = revision.file_id
         AND binding.revision_id = revision.id
         AND binding.current_read = 1
         AND binding.retired_at IS NULL
        JOIN data_file_object_versions object_version
          ON object_version.file_id = file.id
         AND object_version.id = binding.object_version_id
         AND object_version.active = 1
         AND object_version.deleted = 0
         AND object_version.delete_token = 0
         AND object_version.storage_state = 'OBJECT_STORED'
         AND object_version.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
        JOIN data_storage_objects storage_object
          ON storage_object.id = object_version.storage_object_id
         AND storage_object.deleted = 0
         AND storage_object.delete_token = 0
         AND storage_object.storage_state = 'OBJECT_STORED'
         AND storage_object.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
         AND storage_object.provider = 'MINIO'
        WHERE file.deleted = 0
          AND file.delete_token = 0
          AND file.logical_quarantine_record_id IS NULL
          AND file.source_state = 'SOURCE_ACTIVE'
          AND UPPER(COALESCE(file.process_status, '')) = 'PROCESSED'
          AND UPPER(COALESCE(file.file_kind, '')) = 'MODEL'
          AND LOWER(file.original_name) LIKE '%.ifc'
          AND (
              (
                  LOWER(file.mime_type) IN (
                      'application/ifc', 'application/x-step', 'model/ifc'
                  )
                  AND LOWER(revision.mime_type) IN (
                      'application/ifc', 'application/x-step', 'model/ifc'
                  )
                  AND LOWER(object_version.content_type) IN (
                      'application/ifc', 'application/x-step', 'model/ifc'
                  )
                  AND LOWER(storage_object.content_type) IN (
                      'application/ifc', 'application/x-step', 'model/ifc'
                  )
              ) OR (
                  file.mime_type = 'application/octet-stream'
                  AND revision.mime_type = 'application/octet-stream'
                  AND object_version.content_type = 'application/octet-stream'
                  AND storage_object.content_type = 'application/octet-stream'
              )
          )
          AND LOWER(REPLACE(file.checksum, 'sha256:', '')) =
              LOWER(REPLACE(revision.checksum, 'sha256:', ''))
          AND LOWER(REPLACE(revision.checksum, 'sha256:', '')) =
              LOWER(REPLACE(object_version.checksum, 'sha256:', ''))
          AND LOWER(REPLACE(revision.checksum, 'sha256:', '')) =
              LOWER(REPLACE(storage_object.checksum, 'sha256:', ''))
          AND file.size_bytes = revision.size_bytes
          AND revision.size_bytes = object_version.size_bytes
          AND revision.size_bytes = storage_object.size_bytes
          AND revision.size_bytes > 0
          AND revision.checksum REGEXP '^(sha256:)?[0-9a-fA-F]{64}$'
          AND storage_object.exact_source_pin IS NOT NULL
          AND storage_object.exact_source_pin <> ''
          AND (
              UPPER(COALESCE(file.source_type, '')) NOT IN (
                  'MOBILE', 'MOBILE_UPLOAD', 'COLLAB_UPLOAD', 'WEB_UPLOAD'
              )
              OR EXISTS (
                  SELECT 1 FROM mobile_file_upload_requests mobile_upload
                  WHERE mobile_upload.project_id = file.project_id
                    AND mobile_upload.file_id = file.id
                    AND mobile_upload.state = 'AVAILABLE'
              )
              OR EXISTS (
                  SELECT 1 FROM data_file_upload_entries browser_upload
                  JOIN data_file_upload_sessions browser_session
                    ON browser_session.id = browser_upload.session_id
                   AND browser_session.project_id = file.project_id
                  WHERE browser_upload.target_file_id = file.id
                    AND browser_upload.target_revision_id = revision.id
                    AND browser_upload.state = 'AVAILABLE'
              )
          )
          AND NOT EXISTS (
              SELECT 1 FROM visualization_bim_lw_ready_pointers ready
              WHERE ready.project_id = file.project_id
                AND ready.file_id = file.id
                AND ready.revision_id = revision.id
                AND ready.source_object_version_id = object_version.id
                AND ready.desired_profile = 'BIM_VIEW'
          )
          AND NOT EXISTS (
              SELECT 1 FROM visualization_bim_lw_jobs job
              WHERE job.project_id = file.project_id
                AND job.file_id = file.id
                AND job.revision_id = revision.id
                AND job.source_revision_object_id = binding.id
                AND job.source_object_version_id = object_version.id
                AND job.status IN ('PENDING', 'RUNNING', 'VALIDATING', 'PUBLISHING')
          )
        """;

    private final NamedParameterJdbcTemplate jdbc;

    public BimLwV2AutoDiscoveryRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Long> enabledProjects() {
        return jdbc.query("""
            SELECT project_policy.project_id
            FROM visualization_bim_lw_global_automation_policy global_policy
            JOIN visualization_bim_lw_project_automation_policies project_policy
              ON project_policy.enabled = 1
            JOIN core_projects project
              ON project.id = project_policy.project_id
             AND project.deleted = 0
             AND UPPER(COALESCE(project.status, 'ACTIVE')) = 'ACTIVE'
            WHERE global_policy.singleton_id = 1
              AND global_policy.enabled = 1
            ORDER BY project_policy.project_id
            """, Map.of(), (row, ignored) -> row.getLong("project_id"));
    }

    public List<DiscoveryCandidate> candidates(
        long projectId,
        long afterFileId,
        int pageSize
    ) {
        return jdbc.query("""
            SELECT file.project_id, file.id AS file_id,
                   revision.id AS revision_id,
                   binding.id AS revision_object_id,
                   object_version.id AS object_version_id,
                   LOWER(REPLACE(revision.checksum, 'sha256:', '')) AS checksum,
                   revision.size_bytes,
                   CASE WHEN file.mime_type = 'application/octet-stream'
                          AND revision.mime_type = 'application/octet-stream'
                          AND object_version.content_type = 'application/octet-stream'
                          AND storage_object.content_type = 'application/octet-stream'
                        THEN 1 ELSE 0 END AS legacy_mime
            FROM data_file_resources file
            """ + ELIGIBLE + """
              AND file.project_id = :projectId
              AND file.id > :afterFileId
            ORDER BY file.id
            LIMIT :pageSize
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("afterFileId", afterFileId)
            .addValue("pageSize", pageSize),
            (row, ignored) -> new DiscoveryCandidate(
                row.getLong("project_id"), row.getLong("file_id"),
                row.getLong("revision_id"), row.getLong("revision_object_id"),
                row.getLong("object_version_id"),
                row.getString("checksum"), row.getLong("size_bytes"),
                row.getBoolean("legacy_mime")
            ));
    }

    public DiscoveryCandidate candidate(long projectId, long fileId) {
        List<DiscoveryCandidate> rows = jdbc.query("""
            SELECT file.project_id, file.id AS file_id,
                   revision.id AS revision_id,
                   binding.id AS revision_object_id,
                   object_version.id AS object_version_id,
                   LOWER(REPLACE(revision.checksum, 'sha256:', '')) AS checksum,
                   revision.size_bytes,
                   CASE WHEN file.mime_type = 'application/octet-stream'
                          AND revision.mime_type = 'application/octet-stream'
                          AND object_version.content_type = 'application/octet-stream'
                          AND storage_object.content_type = 'application/octet-stream'
                        THEN 1 ELSE 0 END AS legacy_mime
            FROM data_file_resources file
            """ + ELIGIBLE + """
              AND file.project_id = :projectId
              AND file.id = :fileId
            LIMIT 2
            """, Map.of("projectId", projectId, "fileId", fileId),
            (row, ignored) -> new DiscoveryCandidate(
                row.getLong("project_id"), row.getLong("file_id"),
                row.getLong("revision_id"), row.getLong("revision_object_id"),
                row.getLong("object_version_id"),
                row.getString("checksum"), row.getLong("size_bytes"),
                row.getBoolean("legacy_mime")
            ));
        return rows.size() == 1 ? rows.getFirst() : null;
    }

    public boolean begin(String eventKey, DiscoveryCandidate candidate) {
        int changed = jdbc.update("""
                INSERT INTO visualization_bim_lw_auto_discovery_events (
                    event_key, project_id, file_id, revision_id,
                    source_revision_object_id, source_object_version_id, state
                ) VALUES (
                    :eventKey, :projectId, :fileId, :revisionId,
                    :revisionObjectId, :objectVersionId, 'RECEIVED'
            )
            ON DUPLICATE KEY UPDATE
                reason_code = IF(state = 'FAILED', NULL, reason_code),
                job_id = IF(state = 'FAILED', NULL, job_id),
                state = IF(state = 'FAILED', 'RECEIVED', state)
            """, parameters(eventKey, candidate));
        if (changed > 0) {
            return true;
        }
        return event(eventKey).state().equals("RECEIVED");
    }

    public long eventId(String eventKey) {
        List<Long> ids = jdbc.query("""
            SELECT id
            FROM visualization_bim_lw_auto_discovery_events
            WHERE event_key = :eventKey AND state = 'RECEIVED'
            """, Map.of("eventKey", eventKey),
            (row, ignored) -> row.getLong("id"));
        if (ids.size() != 1) {
            throw new IllegalStateException(
                "BIM-LW discovery event is not available for source probing"
            );
        }
        return ids.getFirst();
    }

    public void complete(String eventKey, long jobId) {
        int changed = jdbc.update("""
            UPDATE visualization_bim_lw_auto_discovery_events
            SET state = 'SUBMITTED', job_id = :jobId, reason_code = NULL
            WHERE event_key = :eventKey AND state = 'RECEIVED'
            """, Map.of("eventKey", eventKey, "jobId", jobId));
        if (changed != 1) {
            DiscoveryEvent current = event(eventKey);
            if (!"SUBMITTED".equals(current.state())
                || current.jobId() == null
                || current.jobId() != jobId) {
                throw new IllegalStateException(
                    "BIM-LW discovery event lost its state"
                );
            }
        }
    }

    public void fail(String eventKey, String reasonCode) {
        jdbc.update("""
            UPDATE visualization_bim_lw_auto_discovery_events
            SET state = 'FAILED', reason_code = :reasonCode
            WHERE event_key = :eventKey AND state = 'RECEIVED'
            """, Map.of("eventKey", eventKey, "reasonCode", reasonCode));
    }

    public long cursor(long projectId) {
        List<Long> values = jdbc.query("""
            SELECT cursor_file_id
            FROM visualization_bim_lw_auto_discovery_cursors
            WHERE project_id = :projectId
            """, Map.of("projectId", projectId),
            (row, ignored) -> row.getLong("cursor_file_id"));
        return values.isEmpty() ? 0L : values.getFirst();
    }

    public void saveCursor(long projectId, long fileId) {
        jdbc.update("""
            INSERT INTO visualization_bim_lw_auto_discovery_cursors (
                project_id, cursor_file_id, row_version
            ) VALUES (:projectId, :fileId, 0)
            ON DUPLICATE KEY UPDATE
                cursor_file_id = GREATEST(cursor_file_id, VALUES(cursor_file_id)),
                row_version = row_version + 1
            """, Map.of("projectId", projectId, "fileId", fileId));
    }

    public void restartCursor(long projectId) {
        jdbc.update("""
            INSERT INTO visualization_bim_lw_auto_discovery_cursors (
                project_id, cursor_file_id, row_version
            ) VALUES (:projectId, 0, 0)
            ON DUPLICATE KEY UPDATE cursor_file_id = 0, row_version = row_version + 1
            """, Map.of("projectId", projectId));
    }

    public boolean activeServiceUser(long userId) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(*) FROM core_users
            WHERE id = :userId AND deleted = 0 AND status = 'ACTIVE'
            """, Map.of("userId", userId), Integer.class);
        return count != null && count == 1;
    }

    private DiscoveryEvent event(String eventKey) {
        List<DiscoveryEvent> rows = jdbc.query("""
            SELECT state, job_id
            FROM visualization_bim_lw_auto_discovery_events
            WHERE event_key = :eventKey
            """, Map.of("eventKey", eventKey), (row, ignored) ->
            new DiscoveryEvent(
                row.getString("state"),
                row.getObject("job_id") == null
                    ? null
                    : row.getLong("job_id")
            ));
        if (rows.size() != 1) {
            throw new IllegalStateException(
                "BIM-LW discovery event identity is not unique"
            );
        }
        return rows.getFirst();
    }

    private static MapSqlParameterSource parameters(
        String eventKey,
        DiscoveryCandidate candidate
    ) {
        return new MapSqlParameterSource()
            .addValue("eventKey", eventKey)
            .addValue("projectId", candidate.projectId())
            .addValue("fileId", candidate.fileId())
            .addValue("revisionId", candidate.revisionId())
            .addValue("revisionObjectId", candidate.revisionObjectId())
            .addValue("objectVersionId", candidate.objectVersionId());
    }

    public record DiscoveryCandidate(
        long projectId,
        long fileId,
        long revisionId,
        long revisionObjectId,
        long objectVersionId,
        String checksum,
        long sizeBytes,
        boolean legacyMime
    ) {
        public DiscoveryCandidate {
            checksum = java.util.Objects.requireNonNull(checksum, "checksum")
                .trim().toLowerCase(java.util.Locale.ROOT);
            if (projectId <= 0L || fileId <= 0L || revisionId <= 0L
                || revisionObjectId <= 0L || objectVersionId <= 0L
                || sizeBytes <= 0L || !checksum.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException(
                    "BIM-LW discovery candidate identity is invalid"
                );
            }
        }
    }

    private record DiscoveryEvent(String state, Long jobId) { }
}
