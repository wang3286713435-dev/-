package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimWorkerNodeActivationMaintenanceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(BimWorkerNodeActivationMaintenanceProperties.class)
public class BimWorkerNodeActivationMaintenanceConfiguration {

    private static final Logger log = LoggerFactory.getLogger(
        BimWorkerNodeActivationMaintenanceConfiguration.class
    );

    @Bean
    @ConditionalOnProperty(
        name = "delivery.bim-lw.maintenance.node-activation.enabled",
        havingValue = "true"
    )
    ApplicationRunner bimWorkerNodeActivationMaintenanceRunner(
        BimWorkerNodeActivationMaintenanceService service,
        BimWorkerNodeActivationMaintenanceProperties properties,
        ConfigurableApplicationContext context
    ) {
        return arguments -> {
            properties.validateEnabledTarget();
            var result = service.activate(
                new BimWorkerNodeActivationMaintenanceRepository.ActivationCommand(
                    properties.getNodeId(), properties.getNodeHandle(),
                    properties.getRowVersion(),
                    properties.getExpectedMaxConcurrency(),
                    properties.getIdempotencyKey()
                ),
                properties.getOperatorId()
            );
            log.info(
                "BIM_LW_NODE_ACTIVATION_MAINTENANCE_COMPLETE nodeId={} changed={} status={} rowVersion={}",
                result.nodeId(), result.changed(), result.status(),
                result.rowVersion()
            );
            if (properties.isExitAfterRun()) {
                SpringApplication.exit(context, () -> 0);
            }
        };
    }
}
