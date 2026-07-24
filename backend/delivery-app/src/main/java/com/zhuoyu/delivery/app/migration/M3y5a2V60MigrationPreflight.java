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
        return queryLong(connection, """
            SELECT COALESCE(MAX(CAST(version AS UNSIGNED)), 0)
            FROM flyway_schema_history
            WHERE version IS NOT NULL
            """) == 59L;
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
