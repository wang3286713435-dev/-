package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BimWorkerRemoteControlRoutesTest {

    @Test
    void freezesTheCertificateOnlyControlPlaneRoutes() {
        assertThat(BimWorkerRemoteControlRoutes.NODE_REGISTRATION)
            .isEqualTo("/api/internal/bim-worker/v1/nodes:register");
        assertThat(BimWorkerRemoteControlRoutes.NODE_HEARTBEAT)
            .isEqualTo("/api/internal/bim-worker/v1/nodes:heartbeat");
        assertThat(BimWorkerRemoteControlRoutes.NODE_DRAIN)
            .isEqualTo("/api/internal/bim-worker/v1/nodes:drain");
        assertThat(BimWorkerRemoteControlRoutes.ATTEMPT_CLAIM)
            .isEqualTo("/api/internal/bim-worker/v1/attempts:claim");
        assertThat(BimWorkerRemoteControlRoutes.ATTEMPT_LEASE_RENEW)
            .isEqualTo(
                "/api/internal/bim-worker/v1/attempts/{attemptHandle}:heartbeat"
            );
        assertThat(BimWorkerRemoteControlRoutes.ATTEMPT_FINAL_STATUS)
            .isEqualTo(
                "/api/internal/bim-worker/v1/attempts/{attemptHandle}:final-status"
            );
        assertThat(BimWorkerRemoteControlRoutes.ATTEMPT_CANCEL_ACKNOWLEDGEMENT)
            .isEqualTo(
                "/api/internal/bim-worker/v1/attempts/{attemptHandle}"
                    + "/cancel-acknowledgements"
            );
        assertThat(BimWorkerRemoteControlRoutes
            .ATTEMPT_TERMINAL_CLEANUP_AUTHORIZATION).isEqualTo(
                "/api/internal/bim-worker/v1/attempts/{attemptHandle}"
                    + "/terminal-cleanup-authorization"
            );
        assertThat(BimWorkerRemoteControlRoutes
            .ATTEMPT_TERMINAL_CLEANUP_ACKNOWLEDGEMENT).isEqualTo(
                "/api/internal/bim-worker/v1/attempts/{attemptHandle}"
                    + "/terminal-cleanup-acknowledgements"
            );
        assertThat(BimWorkerRemoteControlRoutes.ATTEMPT_RECOVERY)
            .isEqualTo("/api/internal/bim-worker/v1/attempts:recover");
    }
}
