package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwAutomationPolicyRepository;
import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwAutomationPolicyRepository.UpdateCommand;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

@EnabledIfEnvironmentVariable(
    named = "BIM_LW_AUTOMATION_V104_FRESH_URL",
    matches = ".+"
)
class BimLwAutomationV104MysqlIntegrationTest {

    @Test
    void freshAndV102UpgradeCreateAnEmptyDisabledControlPlane() throws Exception {
        verify(required("BIM_LW_AUTOMATION_V104_FRESH_URL"), false);
        verify(required("BIM_LW_AUTOMATION_V104_UPGRADE_URL"), true);
    }

    private static void verify(String url, boolean upgradeFromV102) throws Exception {
        var dataSource = new DriverManagerDataSource(
            url,
            required("BIM_LW_AUTOMATION_V104_MYSQL_USER"),
            required("BIM_LW_AUTOMATION_V104_MYSQL_PASSWORD")
        );
        if (upgradeFromV102) {
            migrate(dataSource, "102");
            assertThat(version(dataSource)).isEqualTo("102");
        }
        migrate(dataSource, null);
        assertThat(version(dataSource)).isEqualTo("104");

        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        assertThat(jdbc.queryForObject("SELECT VERSION()", String.class))
            .startsWith("8.4.");
        assertThat(jdbc.queryForObject("""
            SELECT enabled
            FROM visualization_bim_lw_global_automation_policy
            WHERE singleton_id = 1
            """, Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM visualization_bim_lw_project_automation_policies
            """, Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM visualization_bim_lw_auto_discovery_events
            """, Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM visualization_bim_lw_priority_decisions
            """, Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM visualization_bim_lw_jobs
            WHERE priority_class <> 'LEGACY'
               OR request_origin <> 'LEGACY'
            """, Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM information_schema.statistics
            WHERE table_schema = DATABASE()
              AND table_name = 'visualization_bim_lw_jobs'
              AND index_name = 'idx_bim_lw_job_stable_claim'
            """, Integer.class)).isEqualTo(4);

        verifyConcurrentIdempotentPolicyUpdate(dataSource, jdbc);
    }

    private static void verifyConcurrentIdempotentPolicyUpdate(
        DriverManagerDataSource dataSource,
        JdbcTemplate jdbc
    ) throws Exception {
        var policies = new BimLwAutomationPolicyRepository(
            new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(
                dataSource
            ),
            new DataSourceTransactionManager(dataSource)
        );
        var command = new UpdateCommand(
            1L,
            0L,
            true,
            0L,
            "a".repeat(64),
            "isolated concurrent idempotency proof"
        );
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                barrier.await();
                return policies.updateGlobal(command);
            });
            var second = executor.submit(() -> {
                barrier.await();
                return policies.updateGlobal(command);
            });

            assertThat(first.get().globalEnabled()).isTrue();
            assertThat(second.get().globalEnabled()).isTrue();
        }
        assertThat(jdbc.queryForObject("""
            SELECT row_version
            FROM visualization_bim_lw_global_automation_policy
            WHERE singleton_id = 1
            """, Long.class)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM visualization_bim_lw_automation_policy_decisions
            """, Integer.class)).isOne();

        jdbc.update("DELETE FROM visualization_bim_lw_automation_policy_decisions");
        jdbc.update("""
            UPDATE visualization_bim_lw_global_automation_policy
            SET enabled = 0, row_version = 0, updated_by_user_id = NULL
            WHERE singleton_id = 1
            """);
    }

    private static void migrate(
        DriverManagerDataSource dataSource,
        String target
    ) {
        var configuration = Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .cleanDisabled(true);
        if (target != null) configuration.target(target);
        Flyway flyway = configuration.load();
        flyway.migrate();
        flyway.validate();
    }

    private static String version(DriverManagerDataSource dataSource) {
        return new JdbcTemplate(dataSource).queryForObject("""
            SELECT version
            FROM flyway_schema_history
            WHERE success = 1
            ORDER BY installed_rank DESC
            LIMIT 1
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
