package com.zhuoyu.delivery.datasteward.project.application;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

public final class ProjectBusinessProfileVersionConflictException extends BusinessException {

    private final ProjectBusinessProfileResponse latestProfile;

    public ProjectBusinessProfileVersionConflictException(ProjectBusinessProfileResponse latestProfile) {
        super(
            "COLLAB_BUSINESS_VERSION_CONFLICT",
            "经营数据已被其他负责人修改，请根据最新数据重试",
            HttpStatus.CONFLICT
        );
        this.latestProfile = latestProfile;
    }

    public ProjectBusinessProfileResponse latestProfile() {
        return latestProfile;
    }
}
