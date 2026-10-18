package com.zhuoyu.delivery.core.notification.controller;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import com.zhuoyu.delivery.core.notification.dto.NotificationDtos.NotificationListResponse;
import com.zhuoyu.delivery.core.notification.dto.NotificationDtos.NotificationUnreadCountResponse;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/core")
public class NotificationController {

    private final SecurityPrincipalAccessor securityPrincipalAccessor;
    private final NotificationApplicationService notificationApplicationService;

    public NotificationController(
        SecurityPrincipalAccessor securityPrincipalAccessor,
        NotificationApplicationService notificationApplicationService
    ) {
        this.securityPrincipalAccessor = securityPrincipalAccessor;
        this.notificationApplicationService = notificationApplicationService;
    }

    @GetMapping("/notifications")
    public ApiResponse<NotificationListResponse> list(
        @RequestParam(name = "unreadOnly", defaultValue = "false") boolean unreadOnly,
        @RequestParam(name = "limit", defaultValue = "20") int limit
    ) {
        var principal = securityPrincipalAccessor.requireCurrentPrincipal();
        return ApiResponse.success(notificationApplicationService.listMyNotifications(principal.userId(), unreadOnly, limit));
    }

    @GetMapping("/notifications/unread-count")
    public ApiResponse<NotificationUnreadCountResponse> unreadCount() {
        var principal = securityPrincipalAccessor.requireCurrentPrincipal();
        return ApiResponse.success(notificationApplicationService.unreadCount(principal.userId()));
    }

    @PatchMapping("/notifications/{notificationId}:read")
    public ApiResponse<Void> markRead(@PathVariable Long notificationId) {
        var principal = securityPrincipalAccessor.requireCurrentPrincipal();
        notificationApplicationService.markRead(principal.userId(), notificationId);
        return ApiResponse.success();
    }

    @PatchMapping("/notifications:read-all")
    public ApiResponse<Void> markAllRead() {
        var principal = securityPrincipalAccessor.requireCurrentPrincipal();
        notificationApplicationService.markAllRead(principal.userId());
        return ApiResponse.success();
    }
}
