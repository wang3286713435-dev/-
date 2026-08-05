package com.zhuoyu.delivery.datasteward.project.contract.application;

import com.zhuoyu.delivery.datasteward.project.contract.dto.ProjectContractDtos.ProjectContractProfileResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class ProjectContractVersionConflictException extends BusinessException {

    private final ProjectContractProfileResponse latestContract;

    public ProjectContractVersionConflictException(ProjectContractProfileResponse latestContract) {
        super(
            "PROJECT_CONTRACT_VERSION_CONFLICT",
            "合同数据已被其他用户更新，请刷新后重试",
            HttpStatus.CONFLICT
        );
        this.latestContract = latestContract;
    }

    public ProjectContractProfileResponse latestContract() {
        return latestContract;
    }
}
