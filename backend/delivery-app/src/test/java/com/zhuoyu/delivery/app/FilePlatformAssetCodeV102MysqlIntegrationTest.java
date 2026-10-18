package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(
    named = "FILE_PLATFORM_ASSET_CODE_V102_FRESH_URL",
    matches = ".+"
)
class FilePlatformAssetCodeV102MysqlIntegrationTest {

    @Test
    void freshAndV100UpgradeKeepCodesUniqueProjectBoundAndUnassignedFilesNull() {
        verifyDatabase(required("FILE_PLATFORM_ASSET_CODE_V102_FRESH_URL"), false);
        verifyDatabase(required("FILE_PLATFORM_ASSET_CODE_V102_UPGRADE_URL"), true);
    }

    private static void verifyDatabase(String url, boolean upgradeFromV100) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url,
            required("FILE_PLATFORM_ASSET_CODE_V102_MYSQL_USER"),
            required("FILE_PLATFORM_ASSET_CODE_V102_MYSQL_PASSWORD")
        );
        if (upgradeFromV100) {
            migrate(dataSource, "100");
            assertThat(version(dataSource)).isEqualTo("100");
        }
        migrate(dataSource, null);
        assertThat(version(dataSource)).isEqualTo("102");

        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        assertThat(jdbc.queryForObject("SELECT VERSION()", String.class))
            .startsWith("8.4.");
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM information_schema.table_constraints
            WHERE constraint_schema = DATABASE()
              AND table_name = 'data_file_platform_asset_codes'
              AND constraint_type = 'UNIQUE'
            """, Integer.class)).isEqualTo(2);

        long firstProject = jdbc.queryForObject(
            "SELECT id FROM core_projects ORDER BY id LIMIT 1",
            Long.class
        );
        long secondProject = jdbc.queryForObject(
            "SELECT id FROM core_projects ORDER BY id LIMIT 1 OFFSET 1",
            Long.class
        );
        long firstFile = insertFile(jdbc, firstProject, "coded");
        long secondFile = insertFile(jdbc, secondProject, "other-project");
        long unassignedFile = insertFile(jdbc, firstProject, "unassigned");
        String code = "QH-IFC-" + UUID.randomUUID().toString()
            .replace("-", "")
            .substring(0, 16)
            .toUpperCase();

        jdbc.update("""
            INSERT INTO data_file_platform_asset_codes (
                project_id, file_id, platform_asset_code
            ) VALUES (?, ?, ?)
            """, firstProject, firstFile, code);

        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM data_file_resources f
            JOIN data_file_platform_asset_codes file_code
              ON file_code.project_id = f.project_id
             AND file_code.file_id = f.id
            WHERE f.project_id = ?
              AND BINARY file_code.platform_asset_code = BINARY ?
            """, Integer.class, firstProject, code)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM data_file_resources f
            JOIN data_file_platform_asset_codes file_code
              ON file_code.project_id = f.project_id
             AND file_code.file_id = f.id
            WHERE f.project_id = ?
              AND BINARY file_code.platform_asset_code = BINARY ?
            """, Integer.class, secondProject, code)).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT file_code.platform_asset_code
            FROM data_file_resources f
            LEFT JOIN data_file_platform_asset_codes file_code
              ON file_code.project_id = f.project_id
             AND file_code.file_id = f.id
            WHERE f.project_id = ? AND f.id = ?
            """, String.class, firstProject, unassignedFile)).isNull();

        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO data_file_platform_asset_codes (
                project_id, file_id, platform_asset_code
            ) VALUES (?, ?, ?)
            """, secondProject, secondFile, code))
            .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO data_file_platform_asset_codes (
                project_id, file_id, platform_asset_code
            ) VALUES (?, ?, ?)
            """, firstProject, firstFile, code + "-OTHER"))
            .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO data_file_platform_asset_codes (
                project_id, file_id, platform_asset_code
            ) VALUES (?, ?, '123456')
            """, secondProject, secondFile))
            .isInstanceOf(DataAccessException.class);
    }

    private static long insertFile(JdbcTemplate jdbc, long projectId, String label) {
        String marker = UUID.randomUUID().toString();
        String storageUri = "object://platform-code-v102/" + marker;
        jdbc.update("""
            INSERT INTO data_file_resources (
                project_id, original_name, file_kind, mime_type, size_bytes,
                storage_uri, version_no, process_status
            ) VALUES (?, ?, 'DOCUMENT', 'application/pdf', 1, ?, 'V1', 'READY')
            """, projectId, label + ".pdf", storageUri);
        return jdbc.queryForObject("""
            SELECT id FROM data_file_resources
            WHERE project_id = ? AND storage_uri = ?
            """, Long.class, projectId, storageUri);
    }

    private static void migrate(DriverManagerDataSource dataSource, String target) {
        var configuration = Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .cleanDisabled(true);
        if (target != null) {
            configuration.target(target);
        }
        Flyway flyway = configuration.load();
        flyway.migrate();
        flyway.validate();
    }

    private static String version(DriverManagerDataSource dataSource) {
        return new JdbcTemplate(dataSource).queryForObject("""
            SELECT version FROM flyway_schema_history
            WHERE success = 1 ORDER BY installed_rank DESC LIMIT 1
            """, String.class);
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
