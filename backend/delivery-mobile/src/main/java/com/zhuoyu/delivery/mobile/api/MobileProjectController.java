package com.zhuoyu.delivery.mobile.api;

import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileProjectDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.ProjectEntryDto;
import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.project.MobileProjectApplicationService;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mobile/v1/projects")
public class MobileProjectController {

    private final MobileFeatureGate features;
    private final MobilePrincipalAccessor principals;
    private final MobileProjectApplicationService projects;

    public MobileProjectController(
        MobileFeatureGate features,
        MobilePrincipalAccessor principals,
        MobileProjectApplicationService projects
    ) {
        this.features = features;
        this.principals = principals;
        this.projects = projects;
    }

    @GetMapping
    public ApiResponse<List<MobileProjectDto>> projects() {
        features.requireMobile();
        var current = principals.requireCurrent();
        return ApiResponse.success(projects.list(current.principal().userId()));
    }

    @PostMapping("/{projectId}:enter")
    public ApiResponse<ProjectEntryDto> enter(@PathVariable Long projectId) {
        features.requireMobile();
        var current = principals.requireCurrent();
        return ApiResponse.success(projects.enter(
            current.session().sessionId(),
            current.principal().userId(),
            projectId
        ));
    }
}
