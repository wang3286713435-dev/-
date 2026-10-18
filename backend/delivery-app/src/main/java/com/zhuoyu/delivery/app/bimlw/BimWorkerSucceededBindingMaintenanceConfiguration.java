package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimWorkerSucceededBindingMaintenanceRepository;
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
@EnableConfigurationProperties(BimWorkerSucceededBindingMaintenanceProperties.class)
public class BimWorkerSucceededBindingMaintenanceConfiguration {

    private static final Logger log = LoggerFactory.getLogger(
        BimWorkerSucceededBindingMaintenanceConfiguration.class
    );

    @Bean
    @ConditionalOnProperty(
        name = "delivery.bim-lw.maintenance.succeeded-binding.enabled",
        havingValue = "true"
    )
    ApplicationRunner bimWorkerSucceededBindingMaintenanceRunner(
        BimWorkerSucceededBindingMaintenanceService service,
        BimWorkerSucceededBindingMaintenanceProperties properties,
        ConfigurableApplicationContext context
    ) {
        return arguments -> {
            properties.validateEnabledTarget();
            var result = service.repair(
                new BimWorkerSucceededBindingMaintenanceRepository.RepairCommand(
                    properties.getBindingId(), properties.getProjectId(),
                    properties.getJobId(), properties.getAttemptId(),
                    properties.getRowVersion(), properties.getIdempotencyKey()
                ),
                properties.getOperatorId()
            );
            log.info(
                "BIM_LW_SUCCEEDED_BINDING_MAINTENANCE_COMPLETE bindingId={} changed={} state={}",
                result.bindingId(), result.changed(), result.state()
            );
            if (properties.isExitAfterRun()) {
                SpringApplication.exit(context, () -> 0);
            }
        };
    }
}
