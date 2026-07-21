package com.zhuoyu.delivery.collaboration.business;

import com.zhuoyu.delivery.collaboration.membership.application.ProjectOwnerActionGuard;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos.ProjectBusinessProfile;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos.UpdateProjectBusinessProfileRequest;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class CollaborationBusinessProfileService {

    private static final ProjectPermission BUSINESS_VIEW =
        new ProjectPermission("BUSINESS", "VIEW", DataScope.PROJECT);
    private static final ProjectPermission BUSINESS_EDIT =
        new ProjectPermission("BUSINESS", "EDIT", DataScope.PROJECT);

    private final WorkspaceAccessService workspaceAccess;
    private final ProjectOwnerActionGuard ownerGuard;
    private final BusinessProfileGateway gateway;

    public CollaborationBusinessProfileService(
        WorkspaceAccessService workspaceAccess,
        ProjectOwnerActionGuard ownerGuard,
        BusinessProfileGateway gateway
    ) {
        this.workspaceAccess = workspaceAccess;
        this.ownerGuard = ownerGuard;
        this.gateway = gateway;
    }

    public ProjectBusinessProfile getProfile(Long projectId, String workspaceToken) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, workspaceToken, BUSINESS_VIEW);
        ownerGuard.requireOwner(context);
        return verifiedResponse(context, gateway.getProfile(context.userId(), projectId));
    }

    public ProjectBusinessProfile updateProfile(
        Long projectId,
        String workspaceToken,
        UpdateProjectBusinessProfileRequest request
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, workspaceToken, BUSINESS_EDIT);
        ownerGuard.requireOwner(context);
        if (request == null) {
            throw new BusinessException(
                "COLLAB_BUSINESS_REQUEST_REQUIRED",
                "经营信息不能为空",
                HttpStatus.BAD_REQUEST
            );
        }
        try {
            return verifiedResponse(context, gateway.updateProfile(context.userId(), projectId, request));
        } catch (BusinessProfileGateway.VersionConflict conflict) {
            throw new CollaborationBusinessVersionConflictException(
                verifiedResponse(context, conflict.latestProfile())
            );
        }
    }

    private ProjectBusinessProfile verifiedResponse(
        WorkspaceAccessContext context,
        BusinessProfileGateway.Profile profile
    ) {
        workspaceAccess.requireResourceProject(
            context,
            profile == null ? null : profile.resourceProjectId()
        );
        return new ProjectBusinessProfile(
            profile.resourceProjectId(),
            profile.budgetAmount(),
            profile.contractAmount(),
            profile.receivedAmount(),
            outstandingAmount(profile.contractAmount(), profile.receivedAmount()),
            profile.paymentProgressPercent(),
            profile.paymentStatus(),
            profile.expectedPaymentDate(),
            profile.contractClientName(),
            profile.projectProgressPercent(),
            profile.plannedDeliveryDate(),
            profile.businessRemark(),
            profile.rowVersion()
        );
    }

    private static BigDecimal outstandingAmount(BigDecimal contractAmount, BigDecimal receivedAmount) {
        BigDecimal contract = contractAmount == null ? BigDecimal.ZERO : contractAmount;
        BigDecimal received = receivedAmount == null ? BigDecimal.ZERO : receivedAmount;
        return contract.subtract(received).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
    }
}
