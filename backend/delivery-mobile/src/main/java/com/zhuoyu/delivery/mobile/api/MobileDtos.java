package com.zhuoyu.delivery.mobile.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;

public final class MobileDtos {

    private MobileDtos() {
    }

    public record MobileDeviceDto(
        @NotBlank(message = "deviceId 不能为空")
        @Size(max = 128, message = "deviceId 过长")
        @Pattern(regexp = "^[A-Za-z0-9._:-]+$", message = "deviceId 格式无效")
        String deviceId,
        @Size(max = 128, message = "deviceName 过长") String deviceName,
        @jakarta.validation.constraints.NotNull(message = "platform 不能为空") DevicePlatform platform,
        @Size(max = 255, message = "system 过长") String system
    ) {
    }

    public record WechatExchangeRequest(
        @NotBlank(message = "code 不能为空") String code,
        String phoneCode,
        @NotNull(message = "device 不能为空") @jakarta.validation.Valid MobileDeviceDto device
    ) {
    }

    public record PasswordLoginRequest(
        @NotBlank(message = "loginName 不能为空")
        @Size(max = 128, message = "loginName 过长") String loginName,
        @NotBlank(message = "password 不能为空")
        @Size(max = 256, message = "password 过长") String password,
        @NotNull(message = "device 不能为空") @jakarta.validation.Valid MobileDeviceDto device
    ) {
    }

    public record WechatExchangeResponse(
        AuthState authState,
        MobileSessionDto session,
        String registrationToken,
        RegistrationDto registration,
        String rejectionReason
    ) {
    }

    public record MobileSessionDto(
        String tokenType,
        String accessToken,
        Instant accessTokenExpiresAt,
        String refreshToken,
        Instant refreshTokenExpiresAt,
        String deviceId,
        Long employeeId,
        Long currentProjectId
    ) {
    }

    public record CreateRegistrationRequest(
        @NotBlank(message = "registrationToken 不能为空") String registrationToken,
        @NotBlank(message = "请输入真实姓名")
        @Size(max = 128, message = "真实姓名不能超过 128 个字符") String realName,
        @Size(max = 128, message = "昵称不能超过 128 个字符") String nickname,
        @Size(max = 255, message = "部门申请不能超过 255 个字符") String departmentApplication,
        @NotBlank(message = "请输入平台密码")
        @Size(min = 8, max = 64, message = "密码长度应为 8-64 位") String password
    ) {
    }

    public record RegistrationDto(
        Long registrationId,
        RegistrationState state,
        String realName,
        String nickname,
        String phoneMasked,
        String departmentApplication,
        Instant submittedAt,
        String rejectionReason,
        Instant decidedAt,
        String statusToken
    ) {
    }

    public record RefreshMobileSessionRequest(
        @NotBlank(message = "refreshToken 不能为空") String refreshToken,
        @NotBlank(message = "deviceId 不能为空") String deviceId
    ) {
    }

    public record LogoutMobileSessionRequest(String refreshToken, String deviceId) {
    }

    public record EmployeeProfileDto(
        Long userId,
        String username,
        String displayName,
        String realName,
        String nickname,
        String avatarUrl,
        String phoneNumber,
        boolean phoneVerified,
        Long organizationUnitId,
        String departmentName,
        Long positionId,
        String positionName,
        Instant lastLoginAt,
        com.zhuoyu.delivery.core.project.dto.ProjectSummaryResponse currentProject,
        List<com.zhuoyu.delivery.core.project.dto.ProjectSummaryResponse> projects,
        List<String> permissions,
        List<com.zhuoyu.delivery.core.user.dto.MenuItemResponse> menus,
        List<String> systemRoleCodes
    ) {
    }

    public record DeviceSessionDto(
        String deviceId,
        String deviceName,
        DevicePlatform platform,
        String system,
        boolean current,
        Instant createdAt,
        Instant lastSeenAt
    ) {
    }

    public record DeviceSessionListResponse(List<DeviceSessionDto> items) {
    }

    public record MobileProjectDto(
        Long projectId,
        String projectCode,
        String projectName,
        List<String> roleCodes,
        List<String> permissions
    ) {
    }

    public record ProjectEntryDto(
        Long projectId,
        String projectCode,
        String projectName,
        List<String> roleCodes,
        List<String> permissions,
        Instant enteredAt
    ) {
    }

    public record EmployeeRegistrationSummaryDto(
        Long registrationId,
        RegistrationState state,
        String realName,
        String nickname,
        String phoneMasked,
        String departmentApplication,
        Instant submittedAt
    ) {
    }

    public record CursorPage<T>(List<T> items, String nextCursor, boolean hasMore) {
    }

    public record ProjectRoleAssignmentRequest(
        @NotNull(message = "项目不能为空") Long projectId,
        @NotNull(message = "项目角色不能为空") Long roleId
    ) {
    }

    public record ApproveEmployeeRegistrationRequest(
        @Size(max = 32, message = "用户名不能超过 32 个字符") String username,
        @NotNull(message = "请选择组织单元") Long organizationUnitId,
        @NotNull(message = "请选择岗位") Long positionId,
        List<@jakarta.validation.Valid ProjectRoleAssignmentRequest> projectAssignments
    ) {
    }

    public record RejectEmployeeRegistrationRequest(
        @NotBlank(message = "请填写驳回原因")
        @Size(max = 500, message = "驳回原因不能超过 500 个字符") String reason
    ) {
    }

    public record EmployeeRegistrationDecisionDto(
        Long registrationId,
        RegistrationState state,
        Long employeeId,
        String rejectionReason,
        Instant decidedAt
    ) {
    }

    public record RegistrationOptionDto(Long id, String code, String name) {
    }

    public record RegistrationProjectOptionDto(
        Long id,
        String code,
        String name,
        List<RegistrationOptionDto> roleOptions
    ) {
    }

    public record EmployeeRegistrationApprovalOptionsDto(
        List<RegistrationOptionDto> organizationUnits,
        List<RegistrationOptionDto> positions,
        List<RegistrationProjectOptionDto> projects
    ) {
    }
}
