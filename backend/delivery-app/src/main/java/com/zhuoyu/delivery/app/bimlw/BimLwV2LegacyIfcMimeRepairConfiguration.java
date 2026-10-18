package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimLwV2LegacyIfcMimeRepairRepository;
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
@EnableConfigurationProperties(BimLwV2LegacyIfcMimeRepairProperties.class)
public class BimLwV2LegacyIfcMimeRepairConfiguration {

    private static final Logger log = LoggerFactory.getLogger(
        BimLwV2LegacyIfcMimeRepairConfiguration.class
    );

    @Bean
    @ConditionalOnProperty(
        name = "delivery.bim-lw.maintenance.legacy-ifc-mime.enabled",
        havingValue = "true"
    )
    ApplicationRunner bimLwV2LegacyIfcMimeRepairRunner(
        BimLwV2LegacyIfcMimeRepairService service,
        BimLwV2LegacyIfcMimeRepairProperties properties,
        ConfigurableApplicationContext context
    ) {
        return arguments -> {
            properties.validateEnabledTarget();
            var result = service.repair(
                new BimLwV2LegacyIfcMimeRepairRepository.RepairCommand(
                    properties.getJobId(), properties.getProjectId(),
                    properties.getModelId(), properties.getFileId(),
                    properties.getRevisionId(), properties.getRevisionObjectId(),
                    properties.getObjectVersionId()
                ),
                properties.getOperatorId()
            );
            log.info(
                "BIM_LW_LEGACY_IFC_MIME_REPAIR_COMPLETE jobId={} changed={} sourceMimeType={}",
                result.jobId(), result.changed(), result.sourceMimeType()
            );
            if (properties.isExitAfterRun()) {
                SpringApplication.exit(context, () -> 0);
            }
        };
    }
}
