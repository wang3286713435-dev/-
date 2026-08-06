package com.zhuoyu.delivery.datasteward.project.contract.application;

import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractProfile;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class ProjectContractVersionConflictException extends BusinessException {

    private final ProjectContractProfile latestContract;

    public ProjectContractVersionConflictException(ProjectContractProfile latestContract) {
        super(
            "PROJECT_CONTRACT_VERSION_CONFLICT",
            "合同数据已被其他用户更新，请刷新后重试",
            HttpStatus.CONFLICT
        );
        this.latestContract = latestContract;
    }

    public ProjectContractProfile latestContract() {
        return latestContract;
    }
}
