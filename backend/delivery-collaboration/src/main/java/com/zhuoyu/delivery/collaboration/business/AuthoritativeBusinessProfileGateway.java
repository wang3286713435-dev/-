package com.zhuoyu.delivery.collaboration.business;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileUpdateRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileView;
import com.zhuoyu.delivery.datasteward.project.application.ProjectBusinessProfileApplicationService;
import com.zhuoyu.delivery.datasteward.project.application.ProjectBusinessProfileVersionConflictException;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos.UpdateProjectBusinessProfileRequest;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class AuthoritativeBusinessProfileGateway implements BusinessProfileGateway {

    private final ProjectBusinessProfileApplicationService authoritativeService;

    public AuthoritativeBusinessProfileGateway(
        ProjectBusinessProfileApplicationService authoritativeService
    ) {
        this.authoritativeService = authoritativeService;
    }

    @Override
    public Profile getProfile(Long userId, Long projectId) {
        return requireOwnerProfile(authoritativeService.getBusinessProfile(userId, projectId));
    }

    @Override
    public Profile updateProfile(
        Long userId,
        Long projectId,
        UpdateProjectBusinessProfileRequest request
    ) {
        ProjectBusinessProfileResponse before = requireOwnerResponse(
            authoritativeService.getBusinessProfile(userId, projectId)
        );
        ProjectBusinessProfileUpdateRequest authoritativeRequest = new ProjectBusinessProfileUpdateRequest(
            request.expectedVersion(),
            request.budgetAmount(),
            request.contractAmount(),
            request.receivedAmount(),
            request.contractClientName(),
            request.projectProgressPercent(),
            before.sourcePaymentProgressPercent(),
            request.paymentStatus(),
            request.expectedPaymentDate(),
            before.plannedStartDate(),
            request.plannedDeliveryDate(),
            before.actualDeliveryDate(),
            before.currencyCode(),
            request.businessRemark(),
            before.stagePaymentSummaryJson(),
            before.feishuRecordId()
        );
        try {
            return toProfile(authoritativeService.updateBusinessProfile(
                userId,
                projectId,
                authoritativeRequest
            ));
        } catch (ProjectBusinessProfileVersionConflictException conflict) {
            throw new VersionConflict(toProfile(conflict.latestProfile()));
        }
    }

    private Profile requireOwnerProfile(ProjectBusinessProfileView view) {
        return toProfile(requireOwnerResponse(view));
    }

    private ProjectBusinessProfileResponse requireOwnerResponse(ProjectBusinessProfileView view) {
        if (view instanceof ProjectBusinessProfileResponse response
            && Boolean.TRUE.equals(response.editable())
            && Boolean.TRUE.equals(response.financialVisible())) {
            return response;
        }
        throw new BusinessException(
            "COLLAB_PROJECT_OWNER_REQUIRED",
            "只有当前项目负责人可以执行此操作",
            HttpStatus.FORBIDDEN
        );
    }

    private static Profile toProfile(ProjectBusinessProfileResponse response) {
        return new Profile(
            response.projectId(),
            response.budgetAmount(),
            response.contractAmount(),
            response.receivedAmount(),
            response.paymentProgressPercent(),
            response.paymentStatus(),
            response.expectedPaymentDate(),
            response.contractClientName(),
            response.projectProgressPercent(),
            response.plannedDeliveryDate(),
            response.businessRemark(),
            response.rowVersion() == null ? 0L : response.rowVersion()
        );
    }
}
