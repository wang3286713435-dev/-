package com.zhuoyu.delivery.app.bimlw;

import static com.zhuoyu.delivery.visualization.bimlw.runtime.MacIfcTerminalEvidence.State.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public class MacIfcJdbcTerminalStatusTest {
    private static final String TOKEN = "a".repeat(64);
    private static final BimLwV2AttemptClaim CLAIM = new BimLwV2AttemptClaim(5, 3, 7, TOKEN);
    private SingleConnectionDataSource db;
    private JdbcTemplate sql;
    private MacIfcJdbcTerminalStatus reader;

    @BeforeEach void createMemoryDatabase() {
        db = new SingleConnectionDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL", true);
        sql = new JdbcTemplate(db);
        sql.execute("CREATE ALIAS IF NOT EXISTS SHA2 FOR '" + getClass().getName() + ".mysqlSha2'");
        sql.execute("""
            CREATE TABLE visualization_bim_lw_jobs (
              id BIGINT PRIMARY KEY, status VARCHAR, desired_profile VARCHAR, package_schema_version VARCHAR, source_mime_type VARCHAR
            )
            """);
        sql.execute("""
            CREATE TABLE visualization_bim_lw_attempts (
              id BIGINT PRIMARY KEY, job_id BIGINT NOT NULL, attempt_no INT NOT NULL, provider_id VARCHAR,
              status VARCHAR, lease_epoch BIGINT, fencing_token VARCHAR, finished_at TIMESTAMP,
              lease_owner VARCHAR, lease_expires_at TIMESTAMP, active_job_id BIGINT
            )
            """);
        sql.execute("CREATE TABLE visualization_bim_worker_attempt_bindings (attempt_id BIGINT NOT NULL)");
        sql.update("INSERT INTO visualization_bim_lw_jobs VALUES (3,'READY','BIM_VIEW',?,'application/ifc')",
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION);
        sql.update("""
            INSERT INTO visualization_bim_lw_attempts VALUES
            (5,3,1,'IFC_OPEN_SOURCE','SUCCEEDED',7,?,CURRENT_TIMESTAMP,NULL,NULL,NULL)
            """, TOKEN);
        reader = new MacIfcJdbcTerminalStatus(new NamedParameterJdbcTemplate(sql));
    }

    /** H2 compatibility function for MySQL's SHA2; the production statement runs as written. */
    public static String mysqlSha2(String value, int bits) throws Exception {
        if (bits != 256) throw new IllegalArgumentException("Unexpected bit count");
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    @AfterEach void closeMemoryDatabase() { db.destroy(); }

    private void status(String job, String attempt) {
        sql.update("UPDATE visualization_bim_lw_jobs SET status=? WHERE id=3", job);
        sql.update("UPDATE visualization_bim_lw_attempts SET status=? WHERE id=5", attempt);
    }

    @Test void exactClaimRequiresMatchingJobAttemptEpochAndFence() {
        assertEquals(SUCCEEDED, reader.read(CLAIM));
        for (var stale : List.of(new BimLwV2AttemptClaim(6,3,7,TOKEN), new BimLwV2AttemptClaim(5,4,7,TOKEN),
            new BimLwV2AttemptClaim(5,3,8,TOKEN), new BimLwV2AttemptClaim(5,3,7,"b".repeat(64)))) {
            assertEquals(NON_TERMINAL, reader.read(stale));
        }
        assertEquals(NON_TERMINAL, reader.read(null));
        assertEquals(NON_TERMINAL, reader.read(new BimLwV2AttemptClaim(5,3,7,null)));
        sql.update("UPDATE visualization_bim_lw_attempts SET fencing_token=? WHERE id=5", "c".repeat(64));
        assertEquals(NON_TERMINAL, reader.read(CLAIM));
    }

    @Test void preservesAttemptOutcomeWhenTheJobIsSuperseded() {
        status("SUPERSEDED", "SUCCEEDED");
        assertEquals(SUCCEEDED, reader.read(CLAIM));
        for (String terminal : List.of("CANCELED","SUPERSEDED","FINAL_FAILED","RETRYABLE_FAILED")) {
            status(terminal, terminal);
            assertEquals(TERMINAL_FAILURE, reader.read(CLAIM));
            status("SUPERSEDED", terminal);
            assertEquals(TERMINAL_FAILURE, reader.read(CLAIM));
        }
        for (String active : List.of("RUNNING","PUBLISHING","QUEUED","OUTCOME_UNKNOWN")) {
            status("SUPERSEDED", active);
            assertEquals(NON_TERMINAL, reader.read(CLAIM));
        }
        status("PENDING","SUCCEEDED");
        assertEquals(NON_TERMINAL, reader.read(CLAIM));
        status("READY","CANCELED");
        assertEquals(NON_TERMINAL, reader.read(CLAIM));
    }

    @Test void aTerminatedAttemptNeedsAReleasedLeaseAndFinishTime() {
        sql.update("UPDATE visualization_bim_lw_attempts SET lease_expires_at=CURRENT_TIMESTAMP WHERE id=5");
        assertEquals(NON_TERMINAL, reader.read(CLAIM));
        sql.update("UPDATE visualization_bim_lw_attempts SET lease_expires_at=NULL,lease_owner='worker' WHERE id=5");
        assertEquals(NON_TERMINAL, reader.read(CLAIM));
        sql.update("UPDATE visualization_bim_lw_attempts SET lease_owner=NULL,finished_at=NULL WHERE id=5");
        assertEquals(NON_TERMINAL, reader.read(CLAIM));
    }

    @Test void refusesAnActiveAttemptOrAnyLaterAttemptInThisJob() {
        sql.update("UPDATE visualization_bim_lw_attempts SET active_job_id=3 WHERE id=5");
        assertEquals(NON_TERMINAL, reader.read(CLAIM));
        sql.update("UPDATE visualization_bim_lw_attempts SET active_job_id=NULL WHERE id=5");
        sql.update("INSERT INTO visualization_bim_lw_attempts (id,job_id,attempt_no,status) VALUES (6,4,2,'SUCCEEDED')");
        assertEquals(SUCCEEDED, reader.read(CLAIM));
        sql.update("UPDATE visualization_bim_lw_attempts SET job_id=3 WHERE id=6");
        assertEquals(NON_TERMINAL, reader.read(CLAIM));
    }

    @Test void rejectsOtherProvidersRemoteNodesOrAChangedSourceRole() {
        sql.update("UPDATE visualization_bim_lw_attempts SET provider_id='OTHER' WHERE id=5");
        assertEquals(NON_TERMINAL, reader.read(CLAIM));
        sql.update("UPDATE visualization_bim_lw_attempts SET provider_id='IFC_OPEN_SOURCE' WHERE id=5");
        sql.update("INSERT INTO visualization_bim_worker_attempt_bindings VALUES (5)");
        assertEquals(NON_TERMINAL, reader.read(CLAIM));
        sql.update("DELETE FROM visualization_bim_worker_attempt_bindings WHERE attempt_id=5");
        sql.update("UPDATE visualization_bim_lw_jobs SET source_mime_type='application/pdf' WHERE id=3");
        assertEquals(NON_TERMINAL, reader.read(CLAIM));
        sql.update("UPDATE visualization_bim_lw_jobs SET source_mime_type='application/ifc',desired_profile='OTHER' WHERE id=3");
        assertEquals(NON_TERMINAL, reader.read(CLAIM));
        sql.update("UPDATE visualization_bim_lw_jobs SET desired_profile='BIM_VIEW',package_schema_version='other' WHERE id=3");
        assertEquals(NON_TERMINAL, reader.read(CLAIM));
    }

    @Test void missingTablesAndAmbientTransactionsCannotConfirmTerminalState() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try { assertEquals(NON_TERMINAL, reader.read(CLAIM)); }
        finally { TransactionSynchronizationManager.setActualTransactionActive(false); }
        assertEquals(SUCCEEDED, reader.read(CLAIM));
        sql.execute("DROP TABLE visualization_bim_lw_jobs");
        assertEquals(NON_TERMINAL, reader.read(CLAIM));
    }
}
