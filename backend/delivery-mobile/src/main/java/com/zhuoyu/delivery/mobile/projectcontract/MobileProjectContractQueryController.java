package com.zhuoyu.delivery.mobile.projectcontract;

import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractProfile;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryRoutes;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MobileProjectContractQueryController {

    private final MobileFeatureGate features;
    private final MobilePrincipalAccessor principals;
    private final MobileProjectContractQueryService service;

    public MobileProjectContractQueryController(
        MobileFeatureGate features,
        MobilePrincipalAccessor principals,
        MobileProjectContractQueryService service
    ) {
        this.features = features;
        this.principals = principals;
        this.service = service;
    }

    @GetMapping(ProjectContractQueryRoutes.MOBILE)
    public ResponseEntity<ApiResponse<ProjectContractProfile>> get(
        @PathVariable Long projectId
    ) {
        features.requireMobile();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore().cachePrivate())
            .body(ApiResponse.success(service.get(principals.requireCurrent(), projectId)));
    }
}
