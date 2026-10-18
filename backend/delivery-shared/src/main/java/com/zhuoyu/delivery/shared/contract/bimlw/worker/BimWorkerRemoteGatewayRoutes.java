package com.zhuoyu.delivery.shared.contract.bimlw.worker;

/** Frozen, browser-independent routes for the internal remote-worker gateway. */
public final class BimWorkerRemoteGatewayRoutes {

    public static final String BASE = "/api/internal/bim-worker/v1";
    public static final String SOURCE_TICKETS =
        BASE + "/source/export-tickets";
    public static final String SOURCE_SESSIONS =
        BASE + "/source/transfer-sessions";
    public static final String SOURCE_RANGES = BASE + "/source/ranges";
    public static final String ARTIFACT_UPLOADS = BASE + "/artifact-uploads";
    public static final String ARTIFACT_PARTS =
        ARTIFACT_UPLOADS + "/{sessionHandle}/parts";
    public static final String ARTIFACT_FINALIZE =
        ARTIFACT_UPLOADS + "/{sessionHandle}:finalize";
    public static final String PUBLICATION_STATUS =
        BASE + "/publications/{commandHandle}";
    public static final String CLEANUP_AUTHORIZATION =
        BASE + "/attempts/{attemptHandle}/cleanup-authorization";
    public static final String CLEANUP_ACKNOWLEDGEMENTS =
        BASE + "/attempts/{attemptHandle}/cleanup-acknowledgements";

    private BimWorkerRemoteGatewayRoutes() {
    }
}
