package com.zhuoyu.delivery.datasteward.notification;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.datasteward.notification.dto.DataStewardNotificationDtos.DataStewardNotificationRefreshResponse;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/data-steward/notifications")
public class DataStewardNotificationController {

    private final SecurityPrincipalAccessor securityPrincipalAccessor;
    private final DataStewardNotificationApplicationService notificationApplicationService;

    public DataStewardNotificationController(
        SecurityPrincipalAccessor securityPrincipalAccessor,
        DataStewardNotificationApplicationService notificationApplicationService
    ) {
        this.securityPrincipalAccessor = securityPrincipalAccessor;
        this.notificationApplicationService = notificationApplicationService;
    }

    @PostMapping("/system:refresh")
    public ApiResponse<DataStewardNotificationRefreshResponse> refreshSystemNotifications() {
        var principal = securityPrincipalAccessor.requireCurrentPrincipal();
        return ApiResponse.success(notificationApplicationService.refreshManually(principal.userId()));
    }
}
