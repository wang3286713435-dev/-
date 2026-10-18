package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.datasteward.asset.application.NasScanCompletedEvent;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    name = "delivery.bim-lw.automation.discovery-enabled",
    havingValue = "true"
)
public class BimLwV2AutoDiscoveryEventConsumer {

    private final BimLwV2AutoDiscoveryService discovery;

    public BimLwV2AutoDiscoveryEventConsumer(BimLwV2AutoDiscoveryService discovery) {
        this.discovery = discovery;
    }

    @EventListener
    public void onNasScanCompleted(NasScanCompletedEvent event) {
        if (event.successful()) {
            event.projectIds().forEach(discovery::reconcileProject);
        }
    }
}
