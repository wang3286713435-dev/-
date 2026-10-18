package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimWorkerRemoteGatewayV92MigrationContractTest {

    private static final Path MIGRATION = Path.of(
        "src/main/resources/db/migration/"
            + "V92__bim_worker_remote_gateway_ledger.sql"
    );

    @Test
    void createsRestartSafeRemoteWorkerLedgersWithoutSecretOrArtifactCopies()
        throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql).contains(
            "CREATE TABLE visualization_bim_worker_nodes",
            "CREATE TABLE visualization_bim_worker_node_certificates",
            "CREATE TABLE visualization_bim_worker_attempt_bindings",
            "CREATE TABLE visualization_bim_worker_request_replays",
            "CREATE TABLE visualization_bim_worker_node_drain_events",
            "CREATE TABLE visualization_bim_worker_attempt_cancel_acknowledgements",
            "CREATE TABLE visualization_bim_worker_terminal_cleanup_authorizations",
            "CREATE TABLE visualization_bim_worker_terminal_cleanup_acknowledgements",
            "CREATE TABLE visualization_bim_worker_source_tickets",
            "CREATE TABLE visualization_bim_worker_source_sessions",
            "CREATE TABLE visualization_bim_worker_upload_sessions",
            "CREATE TABLE visualization_bim_worker_upload_members",
            "CREATE TABLE visualization_bim_worker_upload_parts",
            "CREATE TABLE visualization_bim_worker_upload_publications",
            "CREATE TABLE visualization_bim_worker_cleanup_authorizations",
            "CREATE TABLE visualization_bim_worker_cleanup_acknowledgements"
        );
        assertThat(sql)
            .contains(
                "ADD UNIQUE KEY uk_bim_lw_job_remote_scope (id, project_id)"
            )
            .contains("credential_hash", "certificate_fingerprint_sha256")
            .contains(
                "row_version", "command_handle", "OUTCOME_UNKNOWN",
                "publisher_handle", "reservation_handle",
                "reservation_expires_at", "safe_reason_code",
                "issued_request_id", "cleanup_credential_hash",
                "cleanup_evidence_digest"
            )
            .contains(
                "request_digest", "control_outcome",
                "response_binding_id", "NODE_REGISTER",
                "NODE_HEARTBEAT", "ATTEMPT_CLAIM",
                "ATTEMPT_HEARTBEAT", "ATTEMPT_FINAL_STATUS",
                "NODE_DRAIN", "ATTEMPT_CANCEL_ACK",
                "ATTEMPT_TERMINAL_CLEANUP_AUTHORIZE",
                "ATTEMPT_TERMINAL_CLEANUP_ACK",
                "ATTEMPT_RECOVERY"
            )
            .contains(
                "CONSTRAINT fk_bim_worker_request_response_binding",
                "CONSTRAINT chk_bim_worker_request_control_shape"
            )
            .contains("REFERENCES visualization_bim_lw_attempts (job_id, id)")
            .contains("REFERENCES visualization_bim_lw_jobs (id, project_id)")
            .contains(
                "fk_bim_worker_terminal_cleanup_binding",
                "fk_bim_worker_terminal_cleanup_ack_authorization"
            )
            .doesNotContain(
                "credential_plaintext",
                "cleanup_credential VARCHAR",
                "fencing_token CHAR",
                "bucket_name",
                "object_key",
                "nas_path",
                "CREATE TABLE visualization_bim_lw_jobs",
                "CREATE TABLE visualization_bim_lw_artifact_sets",
                "CREATE TABLE visualization_bim_lw_ready_pointers"
            );

        String ledger = Files.readString(Path.of(
            "../delivery-visualization-adapter/src/main/java/com/zhuoyu/"
                + "delivery/visualization/bimlw/transfer/control/"
                + "JdbcBimWorkerRemoteControlLedger.java"
        ));
        assertThat(ledger)
            .contains(
                "visualization_bim_worker_terminal_cleanup_authorizations",
                "visualization_bim_worker_terminal_cleanup_acknowledgements",
                "NOT EXISTS (",
                "visualization_bim_worker_upload_publications"
            )
            .doesNotContain(
                "BimWorkerPublicationContracts.CleanupAuthorization",
                "BimWorkerPublicationContracts.CleanupAcknowledgementRequest"
            );
    }
}
