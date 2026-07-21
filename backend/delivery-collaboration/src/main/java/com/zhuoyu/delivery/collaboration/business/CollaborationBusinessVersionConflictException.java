package com.zhuoyu.delivery.collaboration.business;

import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos.ProjectBusinessProfile;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

public final class CollaborationBusinessVersionConflictException extends BusinessException {

    private final ProjectBusinessProfile latestProfile;

    public CollaborationBusinessVersionConflictException(ProjectBusinessProfile latestProfile) {
        super(
            "COLLAB_BUSINESS_VERSION_CONFLICT",
            "经营数据已被其他负责人修改，请根据最新数据重试",
            HttpStatus.CONFLICT
        );
        this.latestProfile = latestProfile;
    }

    public ProjectBusinessProfile latestProfile() {
        return latestProfile;
    }
}
