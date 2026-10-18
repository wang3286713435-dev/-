package com.zhuoyu.delivery.shared.contract.project;

public final class ProjectContractQueryRoutes {

    public static final String DATA_HUB =
        "/api/data-steward/projects/{projectId}/contract-profile";
    public static final String COLLABORATION =
        "/api/collaboration/projects/{projectId}/contract-profile";
    public static final String MOBILE =
        "/api/mobile/v1/projects/{projectId}/contract-profile";

    private ProjectContractQueryRoutes() {
    }
}
