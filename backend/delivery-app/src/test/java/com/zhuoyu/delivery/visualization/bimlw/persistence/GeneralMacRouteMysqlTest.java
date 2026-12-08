package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

class GeneralMacRouteMysqlTest {
    private static final String KEY = "2".repeat(64);

    @Test void generalCohortRecordsNewProjectsOnlyInCommittedAdmissionAndNeverRevivesRemoval() throws Exception {
        String url = System.getenv("MAC_GENERAL_MYSQL");
        assumeTrue(url != null, "explicit private fixture required");
        assertThat(url).matches("jdbc:mysql://127\\.0\\.0\\.1:[1-9][0-9]*/mac_general_ifc");
        var ds = new DriverManagerDataSource(url, "fixture", "local-only-fixture-031");
        var sql = new JdbcTemplate(ds);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()",
            Integer.class)).isZero();
        sql.execute("""
            CREATE TABLE core_projects(id BIGINT PRIMARY KEY, asset_source VARCHAR(32), deleted BOOLEAN,
                status VARCHAR(16), asset_status VARCHAR(16))
            """);
        sql.execute("""
            CREATE TABLE visualization_bim_lw_jobs(id BIGINT PRIMARY KEY, project_id BIGINT, model_id BIGINT, file_id BIGINT,
                revision_id BIGINT, source_revision_object_id BIGINT, source_object_version_id BIGINT,
                desired_profile VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin,
                package_schema_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
                desired_worker_build_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin,
                desired_converter_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin,
                desired_config_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin, target_generation BIGINT UNSIGNED)
            """);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V83__bim_lw_v2_rollout_admission.sql")).execute(ds);
        sql.update("""
            INSERT INTO core_projects VALUES
                (971,'NAS_INITIALIZATION',0,'ACTIVE','ACTIVE'),(972,'TEMPORARY',0,'ACTIVE','ACTIVE'),
                (973,'NAS_INITIALIZATION',0,'PENDING','ACTIVE'),(974,'NAS_INITIALIZATION',0,'ACTIVE','ACTIVE')
            """);
        sql.update("""
            INSERT INTO visualization_bim_lw_rollout_cohorts
                (id,cohort_key,stage,cohort_version,approved_by,approval_reason)
            VALUES (77,?,'GENERAL',661,'fixture-operator','Private generalized fixture')
            """, KEY);
        sql.update("""
            INSERT INTO visualization_bim_lw_rollout_decisions
                (event_id,idempotency_key,cohort_id,scope_type,decision_type,resulting_status,resulting_row_version,actor_principal,reason)
            VALUES (UUID(),SHA2('general-test',256),77,'COHORT','COHORT_APPROVED','APPROVED',0,'fixture-operator','Private fixture')
            """);
        var ledger = new JdbcBimLwMacRouteLedger(new NamedParameterJdbcTemplate(ds),
            new BimLwMacRouteSettings(KEY,661,"sha256:"+"a".repeat(64),"ifc","b".repeat(64),"fixture",
                "c".repeat(64),true,true,true), new BimLwV2TemporaryPreviewProperties());
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        assertThat(ledger.assignedTo(971)).isTrue();
        assertThat(ledger.assignedTo(972)).isTrue();
        assertThat(ledger.audited(971,false)).isPresent();
        assertThat(ledger.audited(972,false)).isPresent();
        assertThat(ledger.audited(973,false)).isEmpty();
        assertThat(count(sql,"visualization_bim_lw_rollout_cohort_projects")).isZero();
        tx.executeWithoutResult(status -> {
            assertThat(ledger.audited(974,true)).isPresent();
            assertThat(ledger.recordProjectForAdmission(974,77,"user:11")).isTrue();
            status.setRollbackOnly();
        });
        assertThat(count(sql,"visualization_bim_lw_rollout_cohort_projects")).isZero();
        assertThat(count(sql,"visualization_bim_lw_rollout_decisions")).isEqualTo(1);
        for (long project : new long[] {971,972,971}) {
            tx.executeWithoutResult(status -> {
                assertThat(ledger.audited(project,true)).isPresent();
                assertThat(ledger.recordProjectForAdmission(project,77,"user:11")).isTrue();
            });
        }
        assertThat(count(sql,"visualization_bim_lw_rollout_cohort_projects")).isEqualTo(2);
        assertThat(count(sql,"visualization_bim_lw_rollout_decisions")).isEqualTo(3);
        var bothReading = new CountDownLatch(2);
        var repository = new BimLwV2PublicationRepository(new NamedParameterJdbcTemplate(ds), tx.getTransactionManager());
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = List.of(971L,972L).stream().map(project -> pool.submit(() -> tx.execute(status -> {
                assertThat(ledger.audited(project,true)).isPresent();
                bothReading.countDown();
                try {
                    assertThat(bothReading.await(5, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                List<?> matching = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    repository,"lockApprovedRollouts",project,KEY,661L);
                return matching == null ? 0 : matching.size();
            }))).toList();
            for (var result : results) assertThat(result.get(8, TimeUnit.SECONDS)).isEqualTo(1);
        }
        sql.update("UPDATE visualization_bim_lw_rollout_cohort_projects SET status='REMOVED',row_version=1 WHERE project_id=971");
        assertThat(ledger.assignedTo(971)).isTrue();
        assertThat(ledger.audited(971,false)).isEmpty();
        tx.executeWithoutResult(status -> assertThat(ledger.recordProjectForAdmission(971,77,"user:11")).isFalse());
        assertThat(ledger.audited(972,false)).isPresent();
        sql.update("UPDATE visualization_bim_lw_rollout_cohorts SET status='PAUSED',row_version=1");
        assertThat(ledger.audited(972,false)).isEmpty();
        assertThat(ledger.audited(974,false)).isEmpty();
        assertThat(count(sql,"visualization_bim_lw_rollout_decisions")).isEqualTo(3);
    }

    private static int count(JdbcTemplate sql, String table) {
        return sql.queryForObject("SELECT COUNT(*) FROM "+table,Integer.class);
    }
}
