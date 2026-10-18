package com.zhuoyu.delivery.app.migration;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.stereotype.Component;

@Component
public class M3y5a2V60MigrationPreflight implements FlywayMigrationStrategy {

    public static final String BLOCK_CODE = "M3Y5A2_V60_PREFLIGHT_BLOCKED";
    public static final String COMBINED_V86_BLOCK_CODE =
        "BIM_LW_COMBINED_V86_HISTORY_BLOCKED";

    @Override
    public void migrate(Flyway flyway) {
        validate(flyway.getConfiguration().getDataSource());
        flyway.migrate();
    }

    public void validate(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection()) {
            if (!requiresV60Preflight(connection)) {
                return;
            }
            long multipleActiveVersions = queryLong(connection, """
                SELECT COUNT(1)
                FROM (
                    SELECT version.file_id
                    FROM data_file_object_versions version
                    JOIN data_storage_objects object
                      ON object.id = version.storage_object_id
                     AND object.deleted = 0
                    JOIN data_file_resources file
                      ON file.id = version.file_id
                     AND file.deleted = 0
                    WHERE version.active = 1
                      AND version.deleted = 0
                      AND version.storage_state = 'OBJECT_STORED'
                      AND (
                          UPPER(COALESCE(file.storage_provider, 'NAS')) = 'NAS'
                          OR LOWER(file.storage_uri) LIKE 'nas://%'
                          OR file.storage_uri LIKE '/%'
                      )
                    GROUP BY version.file_id
                    HAVING COUNT(1) > 1
                ) conflict
                """);
            long invalidChecksums = queryLong(connection, """
                SELECT COUNT(DISTINCT file.id)
                FROM data_file_resources file
                LEFT JOIN data_file_object_versions version
                  ON version.file_id = file.id
                 AND version.active = 1
                 AND version.deleted = 0
                 AND version.storage_state = 'OBJECT_STORED'
                LEFT JOIN data_storage_objects object
                  ON object.id = version.storage_object_id
                 AND object.deleted = 0
                WHERE file.deleted = 0
                  AND (
                      UPPER(COALESCE(file.storage_provider, 'NAS')) = 'NAS'
                      OR LOWER(file.storage_uri) LIKE 'nas://%'
                      OR file.storage_uri LIKE '/%'
                  )
                  AND COALESCE(version.checksum, object.checksum, file.checksum) IS NOT NULL
                  AND LOWER(COALESCE(version.checksum, object.checksum, file.checksum))
                      NOT REGEXP '^[0-9a-f]{64}$'
                """);
            if (multipleActiveVersions > 0 || invalidChecksums > 0) {
                throw new FlywayException(
                    BLOCK_CODE
                        + ": V60 backfill requires one active object version per file and a full SHA-256; "
                        + "multipleActiveVersionFiles=" + multipleActiveVersions
                        + ", invalidChecksumFiles=" + invalidChecksums);
            }
        } catch (SQLException exception) {
            throw new FlywayException(
                "M3Y5A2_V60_PREFLIGHT_FAILED: unable to verify the V59 ledger safely",
                exception);
        }
    }

    private boolean requiresV60Preflight(Connection connection) throws SQLException {
        if (queryLong(connection, """
            SELECT COUNT(1)
            FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name = 'flyway_schema_history'
            """) == 0) {
            return false;
        }
        long failedMigrations = queryLong(connection, """
            SELECT COUNT(1)
            FROM flyway_schema_history
            WHERE success = 0
            """);
        if (failedMigrations > 0) {
            throw new FlywayException(
                "M3Y5A2_V60_PREFLIGHT_FAILED: Flyway history contains an unsuccessful migration");
        }
        long latest = queryLong(connection, """
            SELECT COALESCE(MAX(CAST(version AS UNSIGNED)), 0)
            FROM flyway_schema_history
            WHERE version IS NOT NULL
            """);
        validateCombinedV86History(connection, latest);
        return latest == 59L;
    }

    private void validateCombinedV86History(
        Connection connection,
        long latest
    ) throws SQLException {
        if (latest < 81L) {
            return;
        }
        long upper = Math.min(latest, 86L);
        for (long version = 81L; version <= upper; version++) {
            long count = queryLong(connection, """
                SELECT CASE
                    WHEN COUNT(1) = 1
                     AND SUM(CASE
                         WHEN BINARY type = BINARY 'SQL'
                          AND BINARY script = BINARY '%s'
                          AND success = 1
                         THEN 1 ELSE 0 END) = 1
                    THEN 1 ELSE 0
                END
                FROM flyway_schema_history
                WHERE version = '%d'
                """.formatted(expectedCombinedMigrationScript(version), version));
            if (count != 1L) {
                throw new FlywayException(
                    COMBINED_V86_BLOCK_CODE
                        + ": V81 -> V86 must contain exactly one successful SQL row "
                        + "with the expected script; "
                        + "latest=" + latest
                        + ", invalidHistoryVersion=" + version
                );
            }
        }
    }

    private String expectedCombinedMigrationScript(long version) {
        return switch ((int) version) {
            case 81 -> "V81__project_role_template_concurrency.sql";
            case 82 -> "V82__legacy_directory_projection.sql";
            case 83 -> "V83__bim_lw_v2_rollout_admission.sql";
            case 84 -> "V84__bim_lw_v2_exact_physical_source_binding.sql";
            case 85 -> "V85__project_contract_receivables.sql";
            case 86 -> "V86__bim_lw_v2_local_attempt_cleanup_ledger.sql";
            default -> throw new IllegalArgumentException(
                "Unsupported combined migration version: " + version
            );
        };
    }

    private long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            if (!resultSet.next()) {
                return 0L;
            }
            return resultSet.getLong(1);
        }
    }
}
