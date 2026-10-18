package com.zhuoyu.delivery.datasteward.notification;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("!main-directory-v82-candidate")
public class DataStewardNotificationScheduler {

    private final DataStewardNotificationApplicationService applicationService;

    public DataStewardNotificationScheduler(
        DataStewardNotificationApplicationService applicationService
    ) {
        this.applicationService = applicationService;
    }

    @Scheduled(
        initialDelayString = "${delivery.notification.data-steward.initial-delay-ms:180000}",
        fixedDelayString = "${delivery.notification.data-steward.interval-ms:3600000}"
    )
    public void scheduledRefresh() {
        applicationService.scheduledRefresh();
    }
}
