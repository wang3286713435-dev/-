package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class NasInitializationSecurityStateTest {
    private static final String RUN = "nsr_security_fixture";
    private JdbcTemplate jdbc;
    private NasInitializationRepository runs;
    private NasIntakeInventoryRepository inventory;
    private final NasInitializationRepository.Root root = new NasInitializationRepository.Root(
        7, "nsp_security_fixture", 11, "a".repeat(64), "b".repeat(64), "rules", 1, 0, 0);

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:security-" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE data_nas_initialization_roots(project_id BIGINT,latest_generation BIGINT)");
        jdbc.execute("INSERT INTO data_nas_initialization_roots VALUES(7,1)");
        jdbc.execute("""
            CREATE TABLE data_nas_initialization_runs(
              run_handle VARCHAR(80) PRIMARY KEY,project_id BIGINT,generation BIGINT,row_version BIGINT DEFAULT 0,
              mode VARCHAR(24) DEFAULT 'INITIALIZE',status VARCHAR(24) DEFAULT 'FAILED',phase VARCHAR(24) DEFAULT 'OBJECTIFY',
              observed_count BIGINT DEFAULT 4,eligible_count BIGINT DEFAULT 4,objectified_count BIGINT DEFAULT 0,
              verified_count BIGINT DEFAULT 0,excluded_count BIGINT DEFAULT 0,waiting_count BIGINT DEFAULT 0,
              problem_count BIGINT DEFAULT 0,observed_bytes BIGINT DEFAULT 26,verified_bytes BIGINT DEFAULT 0,
              inventory_complete BOOLEAN DEFAULT TRUE,total_file_count BIGINT DEFAULT 4,total_size_bytes BIGINT DEFAULT 26,
              transferred_bytes BIGINT,updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,root_identity_digest VARCHAR(64),
              rule_version VARCHAR(40),lease_epoch BIGINT DEFAULT 0,lease_token_digest VARCHAR(64),lease_expires_at TIMESTAMP,
              worker_handle VARCHAR(80),active_project_id BIGINT,next_poll_at TIMESTAMP)
            """);
        jdbc.update("INSERT INTO data_nas_initialization_runs(run_handle,project_id,generation,root_identity_digest,rule_version) VALUES(?,7,1,?,'rules')",
            RUN, root.identity());
        jdbc.execute("CREATE TABLE data_nas_intake_inventory(run_handle VARCHAR(80) PRIMARY KEY,scan_epoch BIGINT,inventory_pass VARCHAR(24))");
        jdbc.update("INSERT INTO data_nas_intake_inventory VALUES(?,2,'COMPLETE')", RUN);
        jdbc.execute("""
            CREATE TABLE data_nas_intake_entries(run_handle VARCHAR(80),scan_epoch BIGINT,entry_kind VARCHAR(24),
              publication_state VARCHAR(24),exclusion_reason VARCHAR(80),size_bytes BIGINT,
              failure_code VARCHAR(80),retry_after TIMESTAMP(6))
            """);
        jdbc.execute("CREATE TABLE data_nas_initialization_events(run_handle VARCHAR(80),run_row_version BIGINT,event_type VARCHAR(40),actor_id BIGINT,details_json VARCHAR(4000))");
        var named = new NamedParameterJdbcTemplate(jdbc);
        runs = new NasInitializationRepository(named);
        inventory = new NasIntakeInventoryRepository(named, runs);
    }

    private void entry(long epoch, String kind, String state, String excluded, long size) {
        jdbc.update("INSERT INTO data_nas_intake_entries(run_handle,scan_epoch,entry_kind,publication_state,exclusion_reason,size_bytes) VALUES(?,?,?,?,?,?)", RUN, epoch, kind, state, excluded, size);
    }

    @Test
    void allReadSurfacesExposeDeferredWorkWithoutChangingTheV110WaitingCounter() {
        entry(2,"FILE","WAITING",null,40000000000L);
        jdbc.update("UPDATE data_nas_intake_entries SET failure_code='STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED'");
        for(var run:List.of(runs.runView(root,RUN),runs.currentRun(root),
            runs.currentRuns(List.of(root)).get(7L),runs.history(root,null,10).items().getFirst())) {
            assertThat(run.progress().waiting()).isZero();
            assertThat(run.deferred().available()).isTrue();
            assertThat(run.deferred().deferredFiles()).isEqualTo(1);
            assertThat(run.deferred().reasons()).extracting(reason -> reason.reasonCode()).containsExactly("CAPACITY_LIMIT");
        }
        assertThat(jdbc.queryForObject("SELECT waiting_count FROM data_nas_initialization_runs",Long.class)).isZero();
    }

    @Test
    void progressCountsSecurityBlocksAlongsideFailuresOnlyInCurrentInventory() {
        entry(2, "FILE", "VERIFIED", null, 3);
        entry(2, "FILE", "FAILED", null, 5);
        entry(2, "FILE", "SECURITY_BLOCKED", null, 7);
        entry(2, "FILE", "WAITING", null, 11);
        entry(2, "FILE", "EXCLUDED", "SYSTEM_FILE", 13);
        entry(2, "DIRECTORY", "VERIFIED", null, 0);
        entry(1, "FILE", "SECURITY_BLOCKED", null, 17);
        var progress = inventory.progress(RUN);
        assertThat(progress.observed()).isEqualTo(6);
        assertThat(progress.eligible()).isEqualTo(4);
        assertThat(progress.problem()).isEqualTo(2);
        assertThat(progress.verified()).isEqualTo(1);
        assertThat(progress.excluded()).isEqualTo(1);
        assertThat(progress.totalBytes()).isEqualTo(26);
    }

    @Test
    void everyReadSurfaceShowsRealSecurityProblemsWithoutRewritingOldRunCounters() {
        entry(2, "FILE", "SECURITY_BLOCKED", null, 7);
        entry(2, "FILE", "VERIFIED", null, 3);
        entry(2, "FILE", "EXCLUDED", "SYSTEM_FILE", 13);
        for (var run : List.of(runs.run(root, RUN), runs.currentRun(root),
            runs.currentRuns(List.of(root)).get(7L), runs.history(root, null, 10).items().getFirst())) {
            assertThat(run.progress().problem()).isEqualTo(1);
            assertThat(run.canResume()).isFalse();
            assertThat(run.canRetry()).isFalse();
        }
        assertThat(jdbc.queryForObject("SELECT problem_count FROM data_nas_initialization_runs", Long.class)).isZero();
    }

    @Test
    void pureSecurityBlockCannotBeQueuedByARecoveryCommand() {
        entry(2, "FILE", "SECURITY_BLOCKED", null, 7);
        assertThatThrownBy(() -> runs.transition(root, RUN, 0, true, 1))
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SECURITY_BLOCKED");
        assertThat(jdbc.queryForObject("SELECT status FROM data_nas_initialization_runs", String.class)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT row_version FROM data_nas_initialization_runs", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_events", Long.class)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "REGISTERED", "WAITING", "FAILED"})
    void mixedWorkKeepsExistingRecoveryCapabilities(String otherState) {
        entry(2, "FILE", "SECURITY_BLOCKED", null, 7);
        entry(2, "FILE", otherState, null, 5);
        var run = runs.run(root, RUN);
        assertThat(run.canResume()).isTrue();
        assertThat(run.canRetry()).isTrue();
    }

    @Test
    void oldEpochSecurityDoesNotBlockCurrentWorkOrInferASafeResult() {
        entry(1, "FILE", "SECURITY_BLOCKED", null, 7);
        entry(2, "FILE", "REGISTERED", null, 5);
        var run = runs.run(root, RUN);
        assertThat(run.progress().problem()).isZero();
        assertThat(run.canResume()).isTrue();
        assertThat(run.canRetry()).isTrue();
        assertThat(run.status().name()).isEqualTo("FAILED");
    }

    @Test
    void preInventoryFailureKeepsPersistedProblemsAndExistingRecovery() {
        jdbc.update("DELETE FROM data_nas_intake_inventory");
        jdbc.update("UPDATE data_nas_initialization_runs SET phase='INVENTORY',inventory_complete=FALSE,problem_count=2");
        var run = runs.run(root, RUN);
        assertThat(run.progress().problem()).isEqualTo(2);
        assertThat(run.canResume()).isTrue();
        assertThat(run.canRetry()).isTrue();
    }
}
