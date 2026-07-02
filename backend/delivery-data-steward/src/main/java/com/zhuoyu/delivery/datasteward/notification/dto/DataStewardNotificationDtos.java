package com.zhuoyu.delivery.datasteward.notification.dto;

public final class DataStewardNotificationDtos {

    private DataStewardNotificationDtos() {
    }

    public record DataStewardNotificationRefreshResponse(
        int paymentRiskProjectCount,
        int paymentNotificationCount,
        int objectificationFailureProjectCount,
        int objectificationNotificationCount
    ) {
    }
}
