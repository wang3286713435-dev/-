package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2LocalAttemptCleanupLedgerContractTest {

    @Test
    void migrationStoresOnlyFencedOpaqueCleanupMetadata() throws Exception {
        String sql = Files.readString(Path.of(
            "src/main/resources/db/migration/"
                + "V86__bim_lw_v2_local_attempt_cleanup_ledger.sql"
        ));

        assertThat(sql)
            .contains("visualization_bim_lw_local_attempt_cleanup")
            .contains("attempt_lease_epoch")
            .contains("cleanup_nonce_hash")
            .contains("claim_epoch")
            .contains("lease_until")
            .contains("'PENDING', 'LEASED', 'COMPLETED', 'BLOCKED'")
            .doesNotContainIgnoringCase(
                "absolute_path",
                "attempt_root",
                "fencing_token",
                "lease_owner",
                "object_key",
                "bucket_name"
            );
    }

    @Test
    void migrationScopesCleanupLeasesToOneOpaqueWorkerNode() throws Exception {
        String sql = Files.readString(Path.of(
            "src/main/resources/db/migration/"
                + "V86__bim_lw_v2_local_attempt_cleanup_ledger.sql"
        ));

        assertThat(sql)
            .contains("cleanup_node_id_hash CHAR(64)")
            .contains("cleanup_node_id_hash, state, available_at")
            .contains("chk_bim_lw_local_cleanup_node")
            .doesNotContainIgnoringCase(
                "node_identity_path",
                "node_identity_token",
                "hostname",
                "host_name"
            );
    }

    @Test
    void repositoryClaimsOnlyTerminalExpiredAttemptsAndFencesTransitions()
        throws Exception {
        String source = Files.readString(Path.of(
            "../delivery-visualization-adapter/src/main/java/"
                + "com/zhuoyu/delivery/visualization/bimlw/persistence/"
                + "BimLwV2LocalAttemptCleanupRepository.java"
        ));

        assertThat(source)
            .contains("FOR UPDATE SKIP LOCKED")
            .contains("attempt.status IN")
            .contains("attempt.lease_expires_at IS NULL")
            .contains("claim_epoch = :claimEpoch")
            .contains("cleanup_nonce_hash = :nonceHash")
            .contains("attempt_lease_epoch = :leaseEpoch");
    }

    @Test
    void repositoryScopesEveryLifecycleTransitionToTheConfiguredNode()
        throws Exception {
        String source = Files.readString(Path.of(
            "../delivery-visualization-adapter/src/main/java/"
                + "com/zhuoyu/delivery/visualization/bimlw/persistence/"
                + "BimLwV2LocalAttemptCleanupRepository.java"
        ));

        assertThat(source)
            .contains("private final String cleanupNodeIdHash")
            .contains("cleanup_node_id_hash = :cleanupNodeIdHash")
            .contains("cleanup_node_id_hash, cleanup_nonce_hash")
            .contains(".addValue(\"cleanupNodeIdHash\", cleanupNodeIdHash)")
            .contains("cleanup.state = 'LEASED'")
            .contains("cleanup.lease_until <= UTC_TIMESTAMP()")
            .contains("claim_epoch = :nextClaimEpoch")
            .contains("state IN ('PENDING', 'LEASED')");
    }

    @Test
    void workerConfigurationUsesAPreprovisionedNodeIdentityFile()
        throws Exception {
        String configuration = Files.readString(Path.of(
            "src/main/resources/application.yml"
        ));

        assertThat(configuration)
            .contains("local-cleanup-node-identity-file:")
            .contains("DELIVERY_BIM_LW_WORKER_LOCAL_CLEANUP_NODE_IDENTITY_FILE")
            .contains("/etc/zhuoyu/bim-lw/cleanup-node-id");
    }
}
