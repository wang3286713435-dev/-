package com.zhuoyu.delivery.core.organization.dto;

public record OrganizationUnitAuthorizationResponse(
    Long organizationUnitId,
    String code,
    String name,
    String status,
    int activeMemberCount,
    boolean managementDepartment,
    long rowVersion
) {
}
