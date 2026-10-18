package com.zhuoyu.delivery.app.bimlw;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    name = "delivery.bim-lw.automation.discovery-enabled",
    havingValue = "true"
)
public class BimLwV2AutoDiscoveryReconciliationScheduler {

    private final BimLwV2AutoDiscoveryService discovery;

    public BimLwV2AutoDiscoveryReconciliationScheduler(
        BimLwV2AutoDiscoveryService discovery
    ) {
        this.discovery = discovery;
    }

    @Scheduled(
        fixedDelayString = "${delivery.bim-lw.automation.reconcile-delay-ms:300000}"
    )
    public void reconcile() {
        discovery.reconcileAll();
    }
}
