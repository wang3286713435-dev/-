package com.zhuoyu.delivery.mobile.projectcontract;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.mobile.security.MobileAuthorizationErrorCodes;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractProfile;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryGateway;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class MobileProjectContractQueryService {

    private static final String VIEW = "PROJECT_CONTRACT:VIEW";
    private static final String MANAGE = "PROJECT_CONTRACT:MANAGE";

    private final ProjectAccessApplicationService projectAccess;
    private final AuthorizationGateway authorization;
    private final ProjectContractQueryGateway queries;

    public MobileProjectContractQueryService(
        ProjectAccessApplicationService projectAccess,
        AuthorizationGateway authorization,
        ProjectContractQueryGateway queries
    ) {
        this.projectAccess = projectAccess;
        this.authorization = authorization;
        this.queries = queries;
    }

    public ProjectContractProfile get(CurrentMobileSession current, Long projectId) {
        if (current == null || current.principal() == null || projectId == null) {
            throw projectAccessRevoked();
        }
        Long userId = current.principal().userId();
        try {
            projectAccess.requireAccessibleProject(userId, projectId);
        } catch (BusinessException exception) {
            throw projectAccessRevoked();
        }
        requirePermission(userId, projectId, VIEW);
        boolean manageable = authorization.isAllowed(
            userId,
            projectId,
            MANAGE,
            "PROJECT"
        );
        ProjectContractProfile profile = queries.findByProjectId(projectId, manageable);
        if (profile == null || !Objects.equals(projectId, profile.projectId())) {
            throw new BusinessException(
                "PROJECT_CONTRACT_NOT_FOUND",
                "项目合同额不存在或无权访问",
                HttpStatus.NOT_FOUND
            );
        }
        return profile;
    }

    private void requirePermission(Long userId, Long projectId, String permission) {
        try {
            authorization.requireAllowed(userId, projectId, permission, "PROJECT");
        } catch (BusinessException exception) {
            throw new BusinessException(
                "PROJECT_CONTRACT_FORBIDDEN",
                "当前账号无权访问项目合同额",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private static BusinessException projectAccessRevoked() {
        return new BusinessException(
            MobileAuthorizationErrorCodes.PROJECT_ACCESS_REVOKED,
            "当前项目授权已撤销，请重新选择项目",
            HttpStatus.FORBIDDEN
        );
    }
}
