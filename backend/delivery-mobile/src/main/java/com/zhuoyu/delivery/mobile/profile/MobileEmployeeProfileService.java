package com.zhuoyu.delivery.mobile.profile;

import com.zhuoyu.delivery.core.user.application.CurrentUserApplicationService;
import com.zhuoyu.delivery.mobile.api.MobileDtos.EmployeeProfileDto;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class MobileEmployeeProfileService {

    private final CurrentUserApplicationService currentUsers;
    private final MobileEmployeeProfileStore profiles;

    public MobileEmployeeProfileService(
        CurrentUserApplicationService currentUsers,
        MobileEmployeeProfileStore profiles
    ) {
        this.currentUsers = currentUsers;
        this.profiles = profiles;
    }

    public EmployeeProfileDto get(Long userId, Long currentProjectId) {
        var current = currentUsers.getCurrentUser(userId, currentProjectId);
        var profile = profiles.findActiveCompanyUser(userId)
            .orElseThrow(() -> new BusinessException(
                "MOBILE_AUTH_ACCOUNT_DISABLED",
                "当前员工账号不可用",
                HttpStatus.FORBIDDEN
            ));
        return new EmployeeProfileDto(
            current.userId(),
            current.username(),
            current.displayName(),
            current.displayName(),
            profile.nickname(),
            profile.avatarUrl(),
            current.phoneNumber(),
            profile.phoneVerifiedAt() != null,
            profile.organizationUnitId(),
            current.departmentName(),
            profile.positionId(),
            profile.positionName(),
            current.lastLoginAt(),
            current.currentProject(),
            current.projects(),
            current.permissions(),
            current.menus(),
            current.systemRoleCodes()
        );
    }
}
