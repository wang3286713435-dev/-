package com.zhuoyu.delivery.mobile.registration;

import com.zhuoyu.delivery.mobile.api.MobileDtos.ProjectRoleAssignmentRequest;
import com.zhuoyu.delivery.mobile.api.MobileDtos.RegistrationOptionDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.RegistrationProjectOptionDto;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface MobileRegistrationAdminStore {

    Optional<OperatorRecord> findOperator(Long operatorId);

    Optional<ApprovalRecord> findForUpdate(Long registrationId);

    ApprovalSelection validateApprovalSelections(
        Long organizationUnitId,
        Long positionId,
        List<ProjectRoleAssignmentRequest> assignments
    );

    void lockApprovalAuthorization(List<ProjectRoleAssignmentRequest> assignments);

    Long insertEmployee(NewEmployee command);

    void insertProjectAssignments(Long employeeId, List<ProjectRoleAssignmentRequest> assignments, Long operatorId);

    void bindWechatIdentity(
        String tenantKey,
        String subjectHash,
        Long employeeId,
        Long operatorId,
        Instant now
    );

    void markApproved(
        Long registrationId,
        Long employeeId,
        Long organizationUnitId,
        Long positionId,
        Long operatorId,
        Instant now
    );

    void markRejected(Long registrationId, String reason, Long operatorId, Instant now);

    List<ApprovalRecord> list(String state, Long afterId, int limit);

    List<RegistrationOptionDto> organizationOptions();

    List<RegistrationOptionDto> positionOptions();

    List<RegistrationProjectOptionDto> projectOptions();

    record OperatorRecord(Long id, String username) {
    }

    record ApprovalRecord(
        Long id,
        String provider,
        String tenantKey,
        String subjectHash,
        String phoneNumber,
        String realName,
        String nickname,
        String departmentApplication,
        String passwordHash,
        String state,
        Instant submittedAt
    ) {
    }

    record ApprovalSelection(String organizationName, String positionName) {
    }

    record NewEmployee(
        String username,
        String phoneNumber,
        String passwordHash,
        String realName,
        String nickname,
        Long organizationUnitId,
        String organizationName,
        Long positionId,
        String positionName,
        Long operatorId,
        Instant now
    ) {
    }
}
