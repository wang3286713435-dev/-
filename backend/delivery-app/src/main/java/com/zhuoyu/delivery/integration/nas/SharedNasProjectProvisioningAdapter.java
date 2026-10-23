package com.zhuoyu.delivery.integration.nas;

import com.zhuoyu.delivery.collaboration.project.application.ProjectSpaceInitializationService;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.nas.initialization.NasProjectProvisioningPort;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional(isolation = Isolation.READ_COMMITTED, timeout = 15)
public class SharedNasProjectProvisioningAdapter implements NasProjectProvisioningPort {
    private final AssetApplicationService assets;
    private final ProjectSpaceInitializationService spaces;

    public SharedNasProjectProvisioningAdapter(AssetApplicationService assets, ProjectSpaceInitializationService spaces) {
        this.assets = assets;
        this.spaces = spaces;
    }

    @Override
    public PreparedProject create(long actor, String trustedName, String privateSourcePath, Long ownerUserId) {
        var project = assets.createPreparedNasProject(actor, trustedName, privateSourcePath, ownerUserId);
        ensureInfrastructure(actor, project.projectId());
        return project;
    }

    @Override
    public void ensureInfrastructure(long actor, long projectId) {
        assets.ensurePreparedNasInfrastructure(actor, projectId);
        var result = spaces.initialize(projectId, actor);
        if (result == null || result.projectSpace() == null || result.projectSpace().status() != ProjectSpace.Status.ACTIVE
            || !Long.valueOf(projectId).equals(result.projectSpace().projectId())) {
            throw new BusinessException("NAS_PROJECT_SPACE_UNAVAILABLE", "项目协同空间尚未就绪，请联系管理员", HttpStatus.CONFLICT);
        }
    }
}
