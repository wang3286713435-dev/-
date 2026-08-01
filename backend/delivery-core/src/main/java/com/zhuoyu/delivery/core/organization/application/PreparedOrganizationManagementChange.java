package com.zhuoyu.delivery.core.organization.application;

import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary;
import java.util.List;

public record PreparedOrganizationManagementChange(
    Long organizationUnitId,
    long targetVersion,
    boolean managementEnabled,
    List<Long> affectedUserIds,
    String requestDigest,
    AuthorizationChangeSummary summary
) {
    public PreparedOrganizationManagementChange {
        affectedUserIds = affectedUserIds == null
            ? List.of()
            : affectedUserIds.stream().distinct().sorted().toList();
    }
}
