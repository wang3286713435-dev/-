package com.zhuoyu.delivery.core.user.dto;

public record EmployeeProjectDenialResponse(
    Long projectId,
    String projectCode,
    String projectName,
    String reason
) {
}
