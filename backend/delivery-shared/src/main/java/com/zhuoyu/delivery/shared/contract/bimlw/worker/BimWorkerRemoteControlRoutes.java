package com.zhuoyu.delivery.shared.contract.bimlw.worker;

/** Frozen mTLS-only routes for the remote worker control plane. */
public final class BimWorkerRemoteControlRoutes {

    public static final String NODE_REGISTRATION =
        BimWorkerRemoteGatewayRoutes.BASE + "/nodes:register";
    public static final String NODE_HEARTBEAT =
        BimWorkerRemoteGatewayRoutes.BASE + "/nodes:heartbeat";
    public static final String NODE_DRAIN =
        BimWorkerRemoteGatewayRoutes.BASE + "/nodes:drain";
    public static final String ATTEMPT_CLAIM =
        BimWorkerRemoteGatewayRoutes.BASE + "/attempts:claim";
    public static final String ATTEMPT_LEASE_RENEW =
        BimWorkerRemoteGatewayRoutes.BASE
            + "/attempts/{attemptHandle}:heartbeat";
    public static final String ATTEMPT_FINAL_STATUS =
        BimWorkerRemoteGatewayRoutes.BASE
            + "/attempts/{attemptHandle}:final-status";
    public static final String ATTEMPT_CANCEL_ACKNOWLEDGEMENT =
        BimWorkerRemoteGatewayRoutes.BASE
            + "/attempts/{attemptHandle}/cancel-acknowledgements";
    public static final String ATTEMPT_TERMINAL_CLEANUP_AUTHORIZATION =
        BimWorkerRemoteGatewayRoutes.BASE
            + "/attempts/{attemptHandle}/terminal-cleanup-authorization";
    public static final String ATTEMPT_TERMINAL_CLEANUP_ACKNOWLEDGEMENT =
        BimWorkerRemoteGatewayRoutes.BASE
            + "/attempts/{attemptHandle}/terminal-cleanup-acknowledgements";
    public static final String ATTEMPT_RECOVERY =
        BimWorkerRemoteGatewayRoutes.BASE + "/attempts:recover";

    private BimWorkerRemoteControlRoutes() {
    }
}
