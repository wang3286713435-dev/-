package com.zhuoyu.delivery.datasteward.directory;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class LegacyDirectoryProjectionRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public LegacyDirectoryProjectionRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public int bootstrapMissingJobs(Long operatorId) {
        return jdbcTemplate.update("""
            INSERT INTO data_legacy_directory_projection_jobs (
                project_id, projection_generation, projection_status,
                cursor_file_id, scan_upper_file_id,
                eligible_file_count, bound_file_count, uncovered_file_count,
                created_by, updated_by
            )
            SELECT workspace.project_id,
                   workspace.directory_projection_generation,
                   workspace.directory_projection_state,
                   0, 0, 0, 0, 0, :operatorId, :operatorId
            FROM data_project_storage_workspaces workspace
            LEFT JOIN data_legacy_directory_projection_jobs missing_job
              ON missing_job.project_id = workspace.project_id
            WHERE workspace.storage_mode = 'LEGACY_HYBRID'
              AND workspace.deleted = 0
              AND missing_job.project_id IS NULL
            ON DUPLICATE KEY UPDATE project_id = VALUES(project_id)
            """, new MapSqlParameterSource()
            .addValue("operatorId", operatorId));
    }

    @Transactional
    public Optional<ProjectionLease> claimProject(
        Long projectId,
        String workerId,
        Duration leaseDuration,
        Long operatorId
    ) {
        List<WorkspaceClaimSnapshot> workspaceRows = jdbcTemplate.query("""
            SELECT project_id, directory_projection_generation,
                   directory_projection_state, row_version
            FROM data_project_storage_workspaces
            WHERE project_id = :projectId
              AND storage_mode = 'LEGACY_HYBRID'
              AND deleted = 0
              AND delete_token = 0
            LIMIT 2
            """, new MapSqlParameterSource("projectId", projectId),
            (rs, rowNum) -> new WorkspaceClaimSnapshot(
                rs.getLong("project_id"),
                rs.getLong("directory_projection_generation"),
                rs.getString("directory_projection_state"),
                rs.getLong("row_version")
            ));
        if (workspaceRows.size() != 1) {
            return Optional.empty();
        }
        WorkspaceClaimSnapshot workspace = workspaceRows.getFirst();
        Long scanUpperFileId = jdbcTemplate.queryForObject(
            "SELECT COALESCE(MAX(file.id), 0) FROM data_file_resources file WHERE "
                + eligibleFilePredicate("file"),
            new MapSqlParameterSource("projectId", projectId),
            Long.class
        );
        jdbcTemplate.update("""
            INSERT INTO data_legacy_directory_projection_jobs (
                project_id, projection_generation, projection_status,
                cursor_file_id, scan_upper_file_id,
                eligible_file_count, bound_file_count, uncovered_file_count,
                created_by, updated_by
            )
            VALUES (
                :projectId, :workspaceGeneration, :workspaceProjectionState,
                0, 0, 0, 0, 0, :operatorId, :operatorId
            )
            ON DUPLICATE KEY UPDATE project_id = VALUES(project_id)
            """, new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("workspaceGeneration", workspace.generation())
                .addValue("workspaceProjectionState", workspace.projectionState())
                .addValue("operatorId", operatorId));

        Instant leaseUntil = Instant.now().plus(leaseDuration);
        int claimed = jdbcTemplate.update("""
            UPDATE data_legacy_directory_projection_jobs job
            SET job.cursor_file_id = CASE
                    WHEN job.projection_status IN ('FALLBACK', 'STALE', 'READY')
                      OR :workspaceProjectionState = 'STALE' THEN 0
                    ELSE job.cursor_file_id
                END,
                job.scan_upper_file_id = CASE
                    WHEN job.projection_status IN ('FALLBACK', 'STALE', 'READY')
                      OR :workspaceProjectionState = 'STALE' THEN :scanUpperFileId
                    ELSE job.scan_upper_file_id
                END,
                job.projection_generation = CASE
                    WHEN job.projection_status IN ('FALLBACK', 'STALE', 'READY')
                      OR :workspaceProjectionState = 'STALE'
                    THEN job.projection_generation + 1
                    ELSE job.projection_generation
                END,
                job.mapping_roots_digest = CASE
                    WHEN job.projection_status IN ('FALLBACK', 'STALE', 'READY')
                      OR :workspaceProjectionState = 'STALE' THEN NULL
                    ELSE job.mapping_roots_digest
                END,
                job.started_at = CASE
                    WHEN job.projection_status IN ('FALLBACK', 'STALE', 'READY')
                      OR :workspaceProjectionState = 'STALE'
                    THEN CURRENT_TIMESTAMP
                    ELSE COALESCE(job.started_at, CURRENT_TIMESTAMP)
                END,
                job.projection_status = 'RUNNING',
                job.lease_owner = :workerId,
                job.lease_until = :leaseUntil,
                job.next_retry_at = NULL,
                job.last_error_code = NULL,
                job.last_error_message = NULL,
                job.completed_at = NULL,
                job.row_version = job.row_version + 1,
                job.updated_by = :operatorId
            WHERE job.project_id = :projectId
              AND (
                  job.lease_until IS NULL
                  OR job.lease_until < CURRENT_TIMESTAMP
                  OR job.lease_owner = :workerId
              )
              AND (job.next_retry_at IS NULL OR job.next_retry_at <= CURRENT_TIMESTAMP)
              AND (
                  job.projection_status <> 'READY'
                  OR (
                      job.projection_status = 'READY'
                      AND :workspaceProjectionState = 'STALE'
                  )
              )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("workerId", workerId)
            .addValue("leaseUntil", Timestamp.from(leaseUntil))
            .addValue("workspaceProjectionState", workspace.projectionState())
            .addValue("scanUpperFileId", scanUpperFileId == null ? 0L : scanUpperFileId)
            .addValue("operatorId", operatorId));
        if (claimed != 1) {
            return Optional.empty();
        }
        ProjectionLease lease = jdbcTemplate.query("""
            SELECT id, project_id, projection_generation, cursor_file_id,
                   scan_upper_file_id, lease_owner, lease_until
            FROM data_legacy_directory_projection_jobs
            WHERE project_id = :projectId
              AND projection_status = 'RUNNING'
              AND lease_owner = :workerId
              AND lease_until > CURRENT_TIMESTAMP
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("workerId", workerId), (rs, rowNum) -> new ProjectionLease(
                rs.getLong("id"),
                rs.getLong("project_id"),
                rs.getLong("projection_generation"),
                rs.getLong("cursor_file_id"),
                rs.getLong("scan_upper_file_id"),
                rs.getString("lease_owner"),
                rs.getTimestamp("lease_until").toInstant()
            )).stream().findFirst().orElseThrow(() ->
                new IllegalStateException("claimed directory projection lease was not readable"));
        int workspaceSynchronized = jdbcTemplate.update("""
            UPDATE data_project_storage_workspaces
            SET directory_projection_generation = :generation,
                directory_projection_state = 'RUNNING',
                directory_projection_completed_at = NULL,
                row_version = row_version + 1,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND directory_projection_generation = :workspaceGeneration
              AND directory_projection_state = :workspaceProjectionState
              AND row_version = :workspaceRowVersion
              AND storage_mode = 'LEGACY_HYBRID'
              AND deleted = 0
              AND delete_token = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("generation", lease.generation())
            .addValue("workspaceGeneration", workspace.generation())
            .addValue("workspaceProjectionState", workspace.projectionState())
            .addValue("workspaceRowVersion", workspace.rowVersion())
            .addValue("operatorId", operatorId));
        if (workspaceSynchronized != 1) {
            throw new IllegalStateException(
                "claimed directory projection generation was not synchronized to its workspace");
        }
        return Optional.of(lease);
    }

    public List<Long> findClaimableProjectIds(int limit) {
        return jdbcTemplate.queryForList("""
            SELECT job.project_id
            FROM data_legacy_directory_projection_jobs job
            JOIN data_project_storage_workspaces workspace
              ON workspace.project_id = job.project_id
             AND workspace.storage_mode = 'LEGACY_HYBRID'
             AND workspace.deleted = 0
            WHERE job.projection_status IN (
                    'FALLBACK', 'RUNNING', 'READY', 'STALE', 'RETRYABLE_FAILED'
                  )
              AND (job.lease_until IS NULL OR job.lease_until < CURRENT_TIMESTAMP)
              AND (job.next_retry_at IS NULL OR job.next_retry_at <= CURRENT_TIMESTAMP)
              AND (
                  job.projection_status <> 'READY'
                  OR (
                      job.projection_status = 'READY'
                      AND workspace.directory_projection_state = 'STALE'
                  )
              )
            ORDER BY CASE job.projection_status
                    WHEN 'RUNNING' THEN 0
                    WHEN 'RETRYABLE_FAILED' THEN 1
                    WHEN 'STALE' THEN 2
                    WHEN 'FALLBACK' THEN 3
                    ELSE 4
                END,
                job.project_id
            LIMIT :limit
            """,
            new MapSqlParameterSource()
                .addValue("limit", Math.max(1, Math.min(limit, 100))),
            Long.class);
    }

    @Transactional
    public Long upsertLegacyDirectory(
        ProjectionLease lease,
        String namespaceKey,
        Long parentId,
        String relativePath,
        String displayName,
        String parentRelativePath,
        Long operatorId
    ) {
        requireActiveLeaseForWrite(lease);
        MapSqlParameterSource parameters = leaseParameters(lease)
            .addValue("namespaceKey", namespaceKey)
            .addValue("parentId", parentId)
            .addValue("relativePath", relativePath)
            .addValue("displayName", displayName)
            .addValue("parentRelativePath", parentRelativePath == null || parentRelativePath.isBlank()
                ? null : parentRelativePath)
            .addValue("operatorId", operatorId);
        jdbcTemplate.update("""
            INSERT INTO data_nas_directory_records (
                project_id, parent_id, relative_path, display_name,
                parent_relative_path, sort_order, directory_mode,
                legacy_identity_source, directory_identity_digest,
                legacy_alias_digest,
                root_node, status, created_by, updated_by
            )
            VALUES (
                :projectId, :parentId, :relativePath, :displayName,
                :parentRelativePath, 0, 'LEGACY_NAS',
                'LEGACY_PATH', NULL,
                CASE WHEN EXISTS (
                    SELECT 1
                    FROM data_legacy_directory_identity_tombstones tombstone
                    WHERE tombstone.project_id = :projectId
                      AND tombstone.alias_digest =
                          SHA2(CONCAT(:namespaceKey, ':P:', :relativePath), 256)
                ) THEN NULL ELSE
                    SHA2(CONCAT(:namespaceKey, ':P:', :relativePath), 256)
                END,
                0, 'ACTIVE', :operatorId, :operatorId
            )
            ON DUPLICATE KEY UPDATE
                id = LAST_INSERT_ID(id),
                parent_id = CASE
                    WHEN status = 'ACTIVE' AND deleted = 0 AND delete_token = 0
                    THEN VALUES(parent_id) ELSE parent_id END,
                parent_relative_path = CASE
                    WHEN status = 'ACTIVE' AND deleted = 0 AND delete_token = 0
                    THEN VALUES(parent_relative_path) ELSE parent_relative_path END,
                display_name = CASE
                    WHEN status = 'ACTIVE' AND deleted = 0 AND delete_token = 0
                    THEN VALUES(display_name) ELSE display_name END,
                root_node = CASE
                    WHEN status = 'ACTIVE' AND deleted = 0 AND delete_token = 0
                    THEN 0 ELSE root_node END,
                updated_by = CASE
                    WHEN status = 'ACTIVE' AND deleted = 0 AND delete_token = 0
                    THEN :operatorId ELSE updated_by END
            """, parameters);
        Long directoryId = Objects.requireNonNull(jdbcTemplate.queryForObject("""
            SELECT id
            FROM data_nas_directory_records
            WHERE project_id = :projectId
              AND relative_path_hash = SHA2(:relativePath, 256)
              AND BINARY relative_path = BINARY :relativePath
              AND status = 'ACTIVE'
              AND deleted = 0
              AND delete_token = 0
            LIMIT 1
            """, parameters, Long.class));
        parameters.addValue("directoryId", directoryId);
        jdbcTemplate.update("""
            UPDATE data_nas_directory_records
            SET directory_identity_digest =
                    SHA2(CONCAT(:namespaceKey, ':D:', id), 256),
                updated_by = :operatorId
            WHERE id = :directoryId
              AND project_id = :projectId
              AND directory_identity_digest IS NULL
            """, parameters);
        return Objects.requireNonNull(jdbcTemplate.queryForObject("""
            SELECT id
            FROM data_nas_directory_records
            WHERE id = :directoryId
              AND project_id = :projectId
              AND parent_id <=> :parentId
              AND BINARY parent_relative_path <=> BINARY :parentRelativePath
              AND BINARY display_name = BINARY :displayName
              AND status = 'ACTIVE'
              AND deleted = 0
              AND delete_token = 0
              AND directory_identity_digest =
                    SHA2(CONCAT(:namespaceKey, ':D:', id), 256)
            LIMIT 1
            """, parameters, Long.class));
    }

    public List<String> listEnabledMappingRoots(Long projectId) {
        return jdbcTemplate.queryForList("""
            SELECT mapping.nas_path
            FROM data_asset_project_path_mappings mapping
            WHERE mapping.project_id = :projectId
              AND mapping.enabled = 1
              AND mapping.deleted = 0
            ORDER BY CHAR_LENGTH(mapping.nas_path) DESC, mapping.id ASC
            """, new MapSqlParameterSource("projectId", projectId), String.class);
    }

    public Long requireRootDirectoryId(Long projectId) {
        return Objects.requireNonNull(jdbcTemplate.queryForObject("""
            SELECT workspace.root_directory_id
            FROM data_project_storage_workspaces workspace
            JOIN data_nas_directory_records root
              ON root.id = workspace.root_directory_id
             AND root.project_id = workspace.project_id
             AND root.root_node = 1
             AND root.status = 'ACTIVE'
             AND root.deleted = 0
             AND root.delete_token = 0
            WHERE workspace.project_id = :projectId
              AND workspace.deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource("projectId", projectId), Long.class));
    }

    public String requireWorkspaceNamespaceKey(Long projectId) {
        return Objects.requireNonNull(jdbcTemplate.queryForObject("""
            SELECT workspace.namespace_key
            FROM data_project_storage_workspaces workspace
            WHERE workspace.project_id = :projectId
              AND workspace.storage_mode = 'LEGACY_HYBRID'
              AND workspace.deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource("projectId", projectId), String.class));
    }

    public List<LegacyFile> loadEligibleBatch(
        Long projectId,
        Long cursorFileId,
        Long scanUpperFileId,
        int batchSize
    ) {
        return jdbcTemplate.query("""
            SELECT file.id, file.project_id, file.logical_path,
                   file.original_name, file.row_version
            FROM data_file_resources file
            WHERE %s
              AND file.id > :cursorFileId
              AND file.id <= :scanUpperFileId
            ORDER BY file.id ASC
            LIMIT :batchSize
            """.formatted(eligibleFilePredicate("file")), new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("cursorFileId", cursorFileId)
            .addValue("scanUpperFileId", scanUpperFileId)
            .addValue("batchSize", Math.max(1, Math.min(batchSize, 1000))),
            (rs, rowNum) -> new LegacyFile(
                rs.getLong("id"),
                rs.getLong("project_id"),
                rs.getString("logical_path"),
                rs.getString("original_name"),
                rs.getLong("row_version")
            ));
    }

    public List<CoverageFile> loadCoverageValidationBatch(
        Long projectId,
        Long cursorFileId,
        int batchSize
    ) {
        return jdbcTemplate.query("""
            SELECT file.id, file.logical_path, file.original_name,
                   valid_directory.id AS bound_directory_id,
                   valid_directory.relative_path AS bound_relative_path
            FROM data_file_resources file
            LEFT JOIN data_nas_directory_records valid_directory
              ON valid_directory.id = file.logical_directory_id
             AND valid_directory.project_id = file.project_id
             AND valid_directory.status = 'ACTIVE'
             AND valid_directory.deleted = 0
             AND valid_directory.delete_token = 0
            WHERE %s
              AND file.id > :cursorFileId
            ORDER BY file.id ASC
            LIMIT :batchSize
            """.formatted(eligibleFilePredicate("file")), new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("cursorFileId", cursorFileId)
            .addValue("batchSize", Math.max(1, Math.min(batchSize, 1000))),
            (rs, rowNum) -> new CoverageFile(
                rs.getLong("id"),
                rs.getString("logical_path"),
                rs.getString("original_name"),
                rs.getObject("bound_directory_id") == null
                    ? null : rs.getLong("bound_directory_id"),
                rs.getString("bound_relative_path")
            ));
    }

    @Transactional
    public boolean bindFileIfUnchanged(
        ProjectionLease lease,
        Long fileId,
        String logicalPath,
        Long expectedRowVersion,
        Long directoryId,
        Long operatorId
    ) {
        requireActiveLeaseForWrite(lease);
        MapSqlParameterSource parameters = leaseParameters(lease)
            .addValue("fileId", fileId)
            .addValue("logicalPath", logicalPath)
            .addValue("expectedRowVersion", expectedRowVersion)
            .addValue("directoryId", directoryId)
            .addValue("operatorId", operatorId);
        int updated = jdbcTemplate.update("""
            UPDATE data_file_resources file
            JOIN data_nas_directory_records directory
              ON directory.id = :directoryId
             AND directory.project_id = file.project_id
             AND directory.status = 'ACTIVE'
             AND directory.deleted = 0
             AND directory.delete_token = 0
            SET file.logical_directory_id = directory.id,
                file.row_version = file.row_version + 1,
                file.updated_by = :operatorId
            WHERE %s
              AND file.id = :fileId
              AND BINARY file.logical_path <=> BINARY :logicalPath
              AND file.row_version = :expectedRowVersion
              AND (file.logical_directory_id IS NULL OR file.logical_directory_id <> directory.id)
            """.formatted(eligibleFilePredicate("file")), parameters);
        if (updated == 1) {
            return true;
        }
        Integer unchanged = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_file_resources file
            JOIN data_nas_directory_records directory
              ON directory.id = file.logical_directory_id
             AND directory.id = :directoryId
             AND directory.project_id = file.project_id
             AND directory.status = 'ACTIVE'
             AND directory.deleted = 0
             AND directory.delete_token = 0
            WHERE %s
              AND file.id = :fileId
              AND BINARY file.logical_path <=> BINARY :logicalPath
              AND file.row_version = :expectedRowVersion
              AND file.logical_directory_id = :directoryId
            """.formatted(eligibleFilePredicate("file")), parameters, Integer.class);
        return unchanged != null && unchanged == 1;
    }

    public boolean checkpointAndRelease(
        ProjectionLease lease,
        Long cursorFileId,
        String mappingRootsDigest,
        Long operatorId
    ) {
        return jdbcTemplate.update("""
            UPDATE data_legacy_directory_projection_jobs
            SET cursor_file_id = :cursorFileId,
                lease_owner = NULL,
                lease_until = NULL,
                retry_count = 0,
                last_checkpoint_at = CURRENT_TIMESTAMP,
                row_version = row_version + 1,
                updated_by = :operatorId
            WHERE id = :jobId
              AND project_id = :projectId
              AND projection_generation = :generation
              AND projection_status = 'RUNNING'
              AND BINARY mapping_roots_digest = BINARY :mappingRootsDigest
              AND lease_owner = :workerId
              AND lease_until > CURRENT_TIMESTAMP
              AND cursor_file_id <= :cursorFileId
              AND scan_upper_file_id >= :cursorFileId
            """, leaseParameters(lease)
            .addValue("cursorFileId", cursorFileId)
            .addValue("mappingRootsDigest", mappingRootsDigest)
            .addValue("operatorId", operatorId)) == 1;
    }

    public boolean pinOrVerifyMappingRootsDigest(
        ProjectionLease lease,
        String mappingRootsDigest,
        Long operatorId
    ) {
        return jdbcTemplate.update("""
            UPDATE data_legacy_directory_projection_jobs
            SET mapping_roots_digest = COALESCE(mapping_roots_digest, :mappingRootsDigest),
                row_version = row_version + 1,
                updated_by = :operatorId
            WHERE id = :jobId
              AND project_id = :projectId
              AND projection_generation = :generation
              AND projection_status = 'RUNNING'
              AND lease_owner = :workerId
              AND lease_until > CURRENT_TIMESTAMP
              AND (
                  mapping_roots_digest IS NULL
                  OR BINARY mapping_roots_digest = BINARY :mappingRootsDigest
              )
            """, leaseParameters(lease)
            .addValue("mappingRootsDigest", mappingRootsDigest)
            .addValue("operatorId", operatorId)) == 1;
    }

    @Transactional
    public PublishGuardResult guardPublishMappingRootsDigest(
        ProjectionLease lease,
        String mappingRootsDigest,
        Long operatorId
    ) {
        MapSqlParameterSource parameters = leaseParameters(lease)
            .addValue("mappingRootsDigest", mappingRootsDigest)
            .addValue("operatorId", operatorId);
        int stale = jdbcTemplate.update("""
            UPDATE data_legacy_directory_projection_jobs job
            SET job.projection_status = 'STALE',
                job.cursor_file_id = 0,
                job.scan_upper_file_id = 0,
                job.lease_owner = NULL,
                job.lease_until = NULL,
                job.completed_at = NULL,
                job.last_error_code = 'SOURCE_CHANGED_BEFORE_PUBLISH',
                job.last_error_message = 'mapping roots changed before publish',
                job.row_version = job.row_version + 1,
                job.updated_by = :operatorId
            WHERE job.id = :jobId
              AND job.project_id = :projectId
              AND job.projection_generation = :generation
              AND job.projection_status = 'RUNNING'
              AND job.lease_owner = :workerId
              AND job.lease_until > CURRENT_TIMESTAMP
              AND (
                  job.mapping_roots_digest IS NULL
                  OR BINARY job.mapping_roots_digest <> BINARY :mappingRootsDigest
              )
            """, parameters);
        if (stale == 1) {
            int workspaceStale = jdbcTemplate.update("""
                UPDATE data_project_storage_workspaces
                SET directory_projection_state = 'STALE',
                    directory_projection_completed_at = NULL,
                    row_version = row_version + 1,
                    updated_by = :operatorId
                WHERE project_id = :projectId
                  AND directory_projection_generation = :generation
                  AND storage_mode = 'LEGACY_HYBRID'
                  AND deleted = 0
                """, parameters);
            if (workspaceStale != 1) {
                throw new IllegalStateException(
                    "mapping-root drift was not synchronized to its workspace");
            }
            return PublishGuardResult.STALE;
        }

        Integer validLease = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM data_legacy_directory_projection_jobs job
            WHERE job.id = :jobId
              AND job.project_id = :projectId
              AND job.projection_generation = :generation
              AND job.projection_status = 'RUNNING'
              AND BINARY job.mapping_roots_digest = BINARY :mappingRootsDigest
              AND job.lease_owner = :workerId
              AND job.lease_until > CURRENT_TIMESTAMP
            FOR UPDATE
            """, parameters, Integer.class);
        return validLease != null && validLease == 1
            ? PublishGuardResult.MATCH
            : PublishGuardResult.LEASE_REJECTED;
    }

    public boolean heartbeat(ProjectionLease lease, Duration leaseDuration) {
        if (leaseDuration == null || leaseDuration.isZero() || leaseDuration.isNegative()) {
            throw new IllegalArgumentException("lease duration must be positive");
        }
        return jdbcTemplate.update("""
            UPDATE data_legacy_directory_projection_jobs
            SET lease_until = :leaseUntil,
                row_version = row_version + 1
            WHERE id = :jobId
              AND project_id = :projectId
              AND projection_generation = :generation
              AND projection_status = 'RUNNING'
              AND lease_owner = :workerId
              AND lease_until > CURRENT_TIMESTAMP
            """, leaseParameters(lease)
            .addValue("leaseUntil", Timestamp.from(Instant.now().plus(leaseDuration)))) == 1;
    }

    @Transactional
    public void markRetry(
        ProjectionLease lease,
        String errorCode,
        String errorMessage,
        Duration retryDelay,
        Long operatorId
    ) {
        if (retryDelay == null || retryDelay.isNegative()) {
            throw new IllegalArgumentException("retry delay must not be negative");
        }
        int marked = jdbcTemplate.update("""
            UPDATE data_legacy_directory_projection_jobs
            SET projection_status = 'RETRYABLE_FAILED',
                retry_count = retry_count + 1,
                next_retry_at = :nextRetryAt,
                last_error_code = :errorCode,
                last_error_message = :errorMessage,
                lease_owner = NULL,
                lease_until = NULL,
                row_version = row_version + 1,
                updated_by = :operatorId
            WHERE id = :jobId
              AND project_id = :projectId
              AND projection_generation = :generation
              AND projection_status = 'RUNNING'
              AND lease_owner = :workerId
              AND lease_until > CURRENT_TIMESTAMP
            """, leaseParameters(lease)
            .addValue("nextRetryAt", Timestamp.from(Instant.now().plus(retryDelay)))
            .addValue("errorCode", truncate(errorCode, 64))
            .addValue("errorMessage", truncate(errorMessage, 512))
            .addValue("operatorId", operatorId));
        if (marked == 0) {
            return;
        }
        int workspaceSynchronized = jdbcTemplate.update("""
            UPDATE data_project_storage_workspaces
            SET directory_projection_state = 'STALE',
                directory_projection_completed_at = NULL,
                row_version = row_version + 1,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND directory_projection_generation = :generation
              AND storage_mode = 'LEGACY_HYBRID'
              AND deleted = 0
            """, leaseParameters(lease)
            .addValue("operatorId", operatorId));
        if (workspaceSynchronized != 1) {
            throw new IllegalStateException(
                "retryable directory projection was not synchronized to its workspace");
        }
    }

    public WorkspaceSnapshot loadPublishWorkspaceSnapshot(ProjectionLease lease) {
        return jdbcTemplate.query("""
            SELECT workspace.project_id, workspace.namespace_key,
                   workspace.root_directory_id,
                   workspace.directory_projection_generation,
                   workspace.directory_projection_state,
                   workspace.row_version
            FROM data_project_storage_workspaces workspace
            WHERE workspace.project_id = :projectId
              AND workspace.storage_mode = 'LEGACY_HYBRID'
              AND workspace.deleted = 0
              AND workspace.delete_token = 0
            LIMIT 1
            """, leaseParameters(lease), (rs, rowNum) -> new WorkspaceSnapshot(
                rs.getLong("project_id"),
                rs.getString("namespace_key"),
                rs.getLong("root_directory_id"),
                rs.getLong("directory_projection_generation"),
                rs.getString("directory_projection_state"),
                rs.getLong("row_version")
            )).stream().findFirst().orElseThrow(() ->
                new IllegalStateException("directory projection workspace was not readable"));
    }

    @Transactional
    public int repairMissingDirectoryDigests(
        ProjectionLease lease,
        WorkspaceSnapshot snapshot,
        Long operatorId
    ) {
        requireMatchingSnapshot(lease, snapshot);
        requireActiveLeaseForWrite(lease);
        return jdbcTemplate.update("""
            UPDATE data_nas_directory_records directory
            SET directory.directory_identity_digest =
                    SHA2(CONCAT(:namespaceKey, ':D:', directory.id), 256),
                directory.updated_by = :operatorId
            WHERE directory.project_id = :projectId
              AND directory.status = 'ACTIVE'
              AND directory.deleted = 0
              AND directory.delete_token = 0
              AND directory.directory_identity_digest IS NULL
            """, leaseParameters(lease)
            .addValue("namespaceKey", snapshot.namespaceKey())
            .addValue("operatorId", operatorId));
    }

    @Transactional
    public PublishResult repairDigestsAndPublishReady(
        ProjectionLease lease,
        String mappingRootsDigest,
        WorkspaceSnapshot snapshot,
        Coverage coverage,
        int repairedDirectories,
        Long operatorId
    ) {
        if (mappingRootsDigest == null || !mappingRootsDigest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("mapping roots digest must be lowercase SHA-256");
        }
        requireMatchingSnapshot(lease, snapshot);
        MapSqlParameterSource parameters = leaseParameters(lease)
            .addValue("mappingRootsDigest", mappingRootsDigest)
            .addValue("namespaceKey", snapshot.namespaceKey())
            .addValue("rootDirectoryId", snapshot.rootDirectoryId())
            .addValue("workspaceRowVersion", snapshot.rowVersion())
            .addValue("eligibleFileCount", coverage.eligibleFileCount())
            .addValue("boundFileCount", coverage.boundFileCount())
            .addValue("operatorId", operatorId);
        int guarded = jdbcTemplate.update("""
            UPDATE data_legacy_directory_projection_jobs
            SET row_version = row_version + 1,
                updated_by = :operatorId
            WHERE id = :jobId
              AND project_id = :projectId
              AND projection_generation = :generation
              AND projection_status = 'RUNNING'
              AND BINARY mapping_roots_digest = BINARY :mappingRootsDigest
              AND lease_owner = :workerId
              AND lease_until > CURRENT_TIMESTAMP
              AND cursor_file_id >= scan_upper_file_id
            """, parameters);
        if (guarded != 1) {
            return new PublishResult("LEASE_REJECTED", 0, 0, 0, repairedDirectories);
        }

        Integer invalidIdentityCount = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM data_nas_directory_records directory
            WHERE directory.project_id = :projectId
              AND directory.status = 'ACTIVE'
              AND directory.deleted = 0
              AND directory.delete_token = 0
              AND (
                  directory.directory_identity_digest IS NULL
                  OR directory.directory_identity_digest <>
                     SHA2(CONCAT(:namespaceKey, ':D:', directory.id), 256)
              )
            """, parameters, Integer.class);
        Integer invalidTreeCount = jdbcTemplate.queryForObject("""
            SELECT
                (
                    SELECT COUNT(*)
                    FROM data_nas_directory_records child
                    LEFT JOIN data_nas_directory_records parent
                      ON parent.id = child.parent_id
                     AND parent.project_id = child.project_id
                     AND parent.status = 'ACTIVE'
                     AND parent.deleted = 0
                     AND parent.delete_token = 0
                    WHERE child.project_id = :projectId
                      AND child.status = 'ACTIVE'
                      AND child.deleted = 0
                      AND child.delete_token = 0
                      AND (
                          (
                              child.id = :rootDirectoryId
                              AND (
                                  child.parent_id IS NOT NULL
                                  OR child.parent_relative_path IS NOT NULL
                                  OR BINARY child.relative_path <> BINARY ''
                                  OR child.root_node <> 1
                              )
                          )
                          OR (
                              child.id <> :rootDirectoryId
                              AND (
                                  child.parent_id IS NULL
                                  OR parent.id IS NULL
                                  OR child.root_node <> 0
                                  OR TRIM(child.display_name) = ''
                                  OR NOT (
                                      BINARY COALESCE(child.parent_relative_path, '')
                                      <=> BINARY parent.relative_path
                                  )
                                  OR BINARY child.relative_path <> BINARY CASE
                                      WHEN BINARY parent.relative_path = BINARY ''
                                      THEN child.display_name
                                      ELSE CONCAT(parent.relative_path, '/', child.display_name)
                                  END
                              )
                          )
                      )
                )
                + CASE WHEN EXISTS (
                    SELECT 1
                    FROM data_nas_directory_records root
                    WHERE root.id = :rootDirectoryId
                      AND root.project_id = :projectId
                      AND root.parent_id IS NULL
                      AND root.parent_relative_path IS NULL
                      AND BINARY root.relative_path = BINARY ''
                      AND root.root_node = 1
                      AND root.status = 'ACTIVE'
                      AND root.deleted = 0
                      AND root.delete_token = 0
                ) THEN 0 ELSE 1 END
            """, parameters, Integer.class);
        if (coverage.uncoveredFileCount() != 0
            || invalidIdentityCount == null
            || invalidIdentityCount != 0
            || invalidTreeCount == null
            || invalidTreeCount != 0) {
            return markStaleAfterCoverage(
                lease, mappingRootsDigest, coverage, repairedDirectories, operatorId);
        }

        Integer stillValidLease = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM data_legacy_directory_projection_jobs
            WHERE id = :jobId
              AND project_id = :projectId
              AND projection_generation = :generation
              AND projection_status = 'RUNNING'
              AND BINARY mapping_roots_digest = BINARY :mappingRootsDigest
              AND lease_owner = :workerId
              AND lease_until > CURRENT_TIMESTAMP
              AND cursor_file_id >= scan_upper_file_id
            FOR UPDATE
            """, parameters, Integer.class);
        if (stillValidLease == null || stillValidLease != 1) {
            return new PublishResult(
                "LEASE_REJECTED",
                coverage.eligibleFileCount(), coverage.boundFileCount(),
                coverage.uncoveredFileCount(), repairedDirectories);
        }

        int workspaceReady = jdbcTemplate.update("""
            UPDATE data_project_storage_workspaces
            SET directory_projection_state = 'READY',
                directory_projection_completed_at = CURRENT_TIMESTAMP,
                row_version = row_version + 1,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND BINARY namespace_key = BINARY :namespaceKey
              AND root_directory_id = :rootDirectoryId
              AND directory_projection_generation = :generation
              AND directory_projection_state = 'RUNNING'
              AND row_version = :workspaceRowVersion
              AND storage_mode = 'LEGACY_HYBRID'
              AND deleted = 0
              AND delete_token = 0
            """, parameters);
        if (workspaceReady != 1) {
            return markStaleAfterCoverage(
                lease, mappingRootsDigest, coverage, repairedDirectories, operatorId);
        }

        int ready = jdbcTemplate.update("""
            UPDATE data_legacy_directory_projection_jobs job
            SET job.projection_status = 'READY',
                job.eligible_file_count = :eligibleFileCount,
                job.bound_file_count = :boundFileCount,
                job.uncovered_file_count = 0,
                job.retry_count = 0,
                job.next_retry_at = NULL,
                job.last_error_code = NULL,
                job.last_error_message = NULL,
                job.lease_owner = NULL,
                job.lease_until = NULL,
                job.completed_at = CURRENT_TIMESTAMP,
                job.last_checkpoint_at = CURRENT_TIMESTAMP,
                job.row_version = job.row_version + 1,
                job.updated_by = :operatorId
            WHERE job.id = :jobId
              AND job.project_id = :projectId
              AND job.projection_generation = :generation
              AND job.projection_status = 'RUNNING'
              AND BINARY job.mapping_roots_digest = BINARY :mappingRootsDigest
              AND job.lease_owner = :workerId
              AND job.cursor_file_id >= job.scan_upper_file_id
            """, parameters);
        if (ready != 1) {
            throw new IllegalStateException(
                "ready directory projection job was not finalized after workspace CAS");
        }
        return new PublishResult(
            "READY",
            coverage.eligibleFileCount(),
            coverage.boundFileCount(),
            coverage.uncoveredFileCount(),
            repairedDirectories
        );
    }

    private PublishResult markStaleAfterCoverage(
        ProjectionLease lease,
        String mappingRootsDigest,
        Coverage coverage,
        int repairedDirectories,
        Long operatorId
    ) {
        MapSqlParameterSource parameters = leaseParameters(lease)
            .addValue("mappingRootsDigest", mappingRootsDigest)
            .addValue("eligibleFileCount", coverage.eligibleFileCount())
            .addValue("boundFileCount", coverage.boundFileCount())
            .addValue("uncoveredFileCount", coverage.uncoveredFileCount())
            .addValue("operatorId", operatorId);
        int stale = jdbcTemplate.update("""
            UPDATE data_legacy_directory_projection_jobs
            SET projection_status = 'STALE',
                cursor_file_id = 0,
                scan_upper_file_id = 0,
                eligible_file_count = :eligibleFileCount,
                bound_file_count = :boundFileCount,
                uncovered_file_count = :uncoveredFileCount,
                lease_owner = NULL,
                lease_until = NULL,
                completed_at = NULL,
                row_version = row_version + 1,
                updated_by = :operatorId
            WHERE id = :jobId
              AND project_id = :projectId
              AND projection_generation = :generation
              AND projection_status = 'RUNNING'
              AND BINARY mapping_roots_digest = BINARY :mappingRootsDigest
              AND lease_owner = :workerId
              AND lease_until > CURRENT_TIMESTAMP
            """, parameters);
        if (stale != 1) {
            return new PublishResult(
                "LEASE_REJECTED",
                coverage.eligibleFileCount(),
                coverage.boundFileCount(),
                coverage.uncoveredFileCount(),
                repairedDirectories
            );
        }
        int workspaceStale = jdbcTemplate.update("""
            UPDATE data_project_storage_workspaces
            SET directory_projection_state = 'STALE',
                directory_projection_completed_at = NULL,
                row_version = row_version + 1,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND directory_projection_generation = :generation
              AND storage_mode = 'LEGACY_HYBRID'
              AND deleted = 0
            """, parameters);
        if (workspaceStale != 1) {
            throw new IllegalStateException(
                "stale directory projection was not synchronized to its workspace");
        }
        return new PublishResult(
            "STALE",
            coverage.eligibleFileCount(),
            coverage.boundFileCount(),
            coverage.uncoveredFileCount(),
            repairedDirectories
        );
    }

    @Transactional
    public PublishResult markStaleForBindingMismatch(
        ProjectionLease lease,
        String mappingRootsDigest,
        Coverage coverage,
        Long operatorId
    ) {
        return markStaleAfterCoverage(lease, mappingRootsDigest, coverage, 0, operatorId);
    }

    private static String eligibleFilePredicate(String alias) {
        return """
            %1$s.project_id = :projectId
            AND %1$s.deleted = 0
            AND %1$s.delete_token = 0
            AND UPPER(COALESCE(%1$s.process_status, 'ACTIVE')) NOT IN (
                'QUARANTINED', 'DELETED', 'DELETE_REQUESTED', 'PENDING_DELETE'
            )
            AND %1$s.logical_quarantine_record_id IS NULL
            """.formatted(alias);
    }

    private static MapSqlParameterSource leaseParameters(ProjectionLease lease) {
        return new MapSqlParameterSource()
            .addValue("jobId", lease.jobId())
            .addValue("projectId", lease.projectId())
            .addValue("generation", lease.generation())
            .addValue("workerId", lease.workerId());
    }

    private void requireActiveLeaseForWrite(ProjectionLease lease) {
        Integer active = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM data_legacy_directory_projection_jobs
            WHERE id = :jobId
              AND project_id = :projectId
              AND projection_generation = :generation
              AND projection_status = 'RUNNING'
              AND lease_owner = :workerId
              AND lease_until > CURRENT_TIMESTAMP
            FOR UPDATE
            """, leaseParameters(lease), Integer.class);
        if (active == null || active != 1) {
            throw new IllegalStateException(
                "directory projection lease expired before a source write");
        }
    }

    private static void requireMatchingSnapshot(
        ProjectionLease lease,
        WorkspaceSnapshot snapshot
    ) {
        if (snapshot == null
            || !Objects.equals(snapshot.projectId(), lease.projectId())
            || !Objects.equals(snapshot.generation(), lease.generation())) {
            throw new IllegalArgumentException(
                "workspace snapshot does not match the claimed projection generation");
        }
    }

    private static String truncate(String value, int maximumLength) {
        if (value == null || value.length() <= maximumLength) {
            return value;
        }
        return value.substring(0, maximumLength);
    }

    public record ProjectionLease(
        Long jobId,
        Long projectId,
        Long generation,
        Long cursorFileId,
        Long scanUpperFileId,
        String workerId,
        Instant leaseUntil
    ) {
    }

    record WorkspaceClaimSnapshot(
        Long projectId,
        long generation,
        String projectionState,
        long rowVersion
    ) {
    }

    public enum PublishGuardResult {
        MATCH,
        STALE,
        LEASE_REJECTED
    }

    public record WorkspaceSnapshot(
        Long projectId,
        String namespaceKey,
        Long rootDirectoryId,
        Long generation,
        String state,
        Long rowVersion
    ) {
    }

    public record LegacyFile(
        Long fileId,
        Long projectId,
        String logicalPath,
        String originalName,
        Long rowVersion
    ) {
    }

    public record CoverageFile(
        Long fileId,
        String logicalPath,
        String originalName,
        Long boundDirectoryId,
        String boundRelativePath
    ) {
    }

    public record Coverage(
        long eligibleFileCount,
        long boundFileCount,
        long uncoveredFileCount
    ) {
    }

    public record PublishResult(
        String status,
        long eligibleFileCount,
        long boundFileCount,
        long uncoveredFileCount,
        int repairedDirectoryCount
    ) {
    }
}
