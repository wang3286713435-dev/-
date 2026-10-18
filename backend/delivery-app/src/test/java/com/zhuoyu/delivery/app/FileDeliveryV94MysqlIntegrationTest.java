package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class FileDeliveryV94MysqlIntegrationTest {

    private static final int FORMAL_V93_CHECKSUM = -1485969781;

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V94_MIGRATION_URL", matches = ".+")
    void migratesFreshAndAcceptedV93DatabasesToTheSameTrustedReservationSchema() {
        var dataSource = new DriverManagerDataSource(
            required("FILE_DELIVERY_V94_MIGRATION_URL"),
            required("FILE_DELIVERY_V94_MIGRATION_USERNAME"),
            required("FILE_DELIVERY_V94_MIGRATION_PASSWORD")
        );
        JdbcTemplate sql = new JdbcTemplate(dataSource);
        Flyway flyway = Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .cleanDisabled(false)
            .load();

        flyway.clean();
        flyway.migrate();
        assertTrustedReservationSchema(sql);

        flyway.clean();
        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .target("93")
            .cleanDisabled(true)
            .load()
            .migrate();
        assertThat(sql.queryForObject("""
            SELECT checksum
              FROM flyway_schema_history
             WHERE version = '93' AND success = 1
            """, Integer.class)).isEqualTo(FORMAL_V93_CHECKSUM);

        flyway.migrate();
        assertTrustedReservationSchema(sql);
    }

    private static void assertTrustedReservationSchema(JdbcTemplate sql) {
        assertThat(sql.queryForObject("""
            SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':',
                          SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END))
              FROM flyway_schema_history
             WHERE version IS NOT NULL
            """, String.class)).isEqualTo("94:0");
        assertThat(sql.queryForObject("""
            SELECT COUNT(*)
              FROM information_schema.columns
             WHERE table_schema = DATABASE()
               AND table_name = 'data_file_share_download_sessions'
               AND column_name IN ('signed_url_envelope', 'issuance_mode')
            """, Integer.class)).isEqualTo(2);
        assertThat(sql.queryForObject("""
            SELECT COUNT(*)
              FROM information_schema.tables
             WHERE table_schema = DATABASE()
               AND table_name = 'data_file_delivery_internal_download_sessions'
            """, Integer.class)).isEqualTo(1);
        assertThat(sql.queryForObject("""
            SELECT COUNT(*)
              FROM information_schema.referential_constraints
             WHERE constraint_schema = DATABASE()
               AND table_name = 'data_file_delivery_internal_download_sessions'
            """, Integer.class)).isEqualTo(4);
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
