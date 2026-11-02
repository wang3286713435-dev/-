package com.zhuoyu.delivery.datasteward.storage;

/** Shared by scheduling counts and executable selection; never rewrites migration history. */
final class StorageAutopilotMigrationScope {

    private StorageAutopilotMigrationScope() { }

    static String unblockedSql() {
        return com.zhuoyu.delivery.datasteward.nas.initialization.NasLegacyExecutionFence.legacyAllowedSql("f.project_id") + " AND " + """
            NOT EXISTS (
                SELECT 1 FROM data_object_migration_tasks migration
                WHERE migration.file_id = f.id AND migration.deleted = 0
                  AND (
                      migration.migration_status IN ('PENDING', 'RUNNING')
                      OR (migration.migration_status = 'FAILED' AND NOT EXISTS (
                          SELECT 1
                          FROM data_object_migration_tasks verified_success
                          JOIN data_file_revisions published_revision
                            ON published_revision.id = f.current_revision_id
                           AND published_revision.file_id = f.id
                           AND published_revision.project_id = f.project_id
                           AND published_revision.status = 'READY'
                          JOIN data_file_revision_objects published_binding
                            ON published_binding.revision_id = published_revision.id
                           AND published_binding.file_id = f.id
                           AND published_binding.project_id = f.project_id
                           AND published_binding.current_read = 1
                           AND published_binding.retired_at IS NULL
                          JOIN data_file_object_versions published_version
                            ON published_version.id = published_binding.object_version_id
                           AND published_version.file_id = f.id
                           AND published_version.active = 1
                           AND published_version.deleted = 0
                           AND published_version.storage_state = 'OBJECT_STORED'
                           AND published_version.migration_status = 'COMPLETED'
                           AND published_version.last_verified_at IS NOT NULL
                          JOIN data_storage_objects published_object
                            ON published_object.id = published_version.storage_object_id
                           AND published_object.deleted = 0
                           AND published_object.storage_state = 'OBJECT_STORED'
                           AND published_object.last_verified_at IS NOT NULL
                          WHERE verified_success.file_id = f.id
                            AND verified_success.project_id = f.project_id
                            AND migration.project_id = f.project_id
                            AND verified_success.deleted = 0
                            AND verified_success.migration_status = 'COMPLETED'
                            AND verified_success.source_provider = binding.source_provider
                            AND migration.source_provider = verified_success.source_provider
                            AND migration.target_provider = verified_success.target_provider
                            AND published_object.provider = verified_success.target_provider
                            AND verified_success.target_object_id = published_object.id
                            AND migration.completed_at IS NOT NULL
                            AND verified_success.started_at > migration.completed_at
                            AND verified_success.completed_at >= verified_success.started_at
                            AND verified_success.last_verified_at >= verified_success.completed_at
                            AND verified_success.last_verified_at <= CURRENT_TIMESTAMP
                            AND verified_success.source_path_digest = binding.source_path_digest
                            AND (migration.source_path_digest IS NULL
                                 OR migration.source_path_digest = verified_success.source_path_digest)
                            AND (migration.source_uri_digest IS NULL
                                 OR migration.source_uri_digest = verified_success.source_uri_digest)
                            AND binding.content_state = 'CONTENT_CHANGE_READY'
                            AND binding.objectified_size_bytes = published_revision.size_bytes
                            AND binding.objectified_source_mtime_millis IS NOT NULL
                            AND published_revision.checksum REGEXP '^[0-9a-fA-F]{64}$'
                            AND LOWER(binding.objectified_checksum) = LOWER(published_revision.checksum)
                            AND published_version.size_bytes = published_revision.size_bytes
                            AND LOWER(published_version.checksum) = LOWER(published_revision.checksum)
                            AND published_object.size_bytes = published_revision.size_bytes
                            AND LOWER(published_object.checksum) = LOWER(published_revision.checksum)
                            AND (
                                binding.size_bytes <> binding.objectified_size_bytes
                                OR binding.source_mtime_millis <> binding.objectified_source_mtime_millis
                                OR (binding.checksum REGEXP '^[0-9a-fA-F]{64}$'
                                    AND LOWER(binding.checksum) <> LOWER(binding.objectified_checksum))
                            )
                            AND (SELECT COUNT(*) FROM data_file_revision_objects current_binding
                                 WHERE current_binding.project_id = f.project_id
                                   AND current_binding.file_id = f.id
                                   AND current_binding.revision_id = f.current_revision_id
                                   AND current_binding.current_read = 1
                                   AND current_binding.retired_at IS NULL) = 1
                            AND (SELECT COUNT(*) FROM data_file_object_versions current_version
                                 WHERE current_version.file_id = f.id
                                   AND current_version.active = 1 AND current_version.deleted = 0) = 1
                      ))
                  )
            )
            """;
    }
}
