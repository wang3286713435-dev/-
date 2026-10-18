package com.zhuoyu.delivery.shared.contract.project;

import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractProfile;

public interface ProjectContractQueryGateway {

    ProjectContractProfile findByProjectId(Long projectId, boolean manageable);
}
