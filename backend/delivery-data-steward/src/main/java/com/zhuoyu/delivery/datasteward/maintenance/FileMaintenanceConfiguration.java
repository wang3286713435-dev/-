package com.zhuoyu.delivery.datasteward.maintenance;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.context.annotation.Role;
import org.springframework.core.env.Environment;
import org.springframework.transaction.annotation.EnableTransactionManagement;

@Configuration(proxyBeanMethods = false)
public class FileMaintenanceConfiguration {
    @Bean
    FileWorkGate fileWorkGate(ObjectProvider<FileMaintenanceRuntime> runtime) {
        var controlled = runtime.getIfAvailable();
        return controlled == null ? new FileWorkGate(FileWorkGate.Mode.OPEN) : controlled.gate();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    @Profile("!bim-worker-gateway")
    @ConditionalOnProperty(name = "delivery.file-maintenance.enabled", havingValue = "true")
    static class Controlled {
        @Bean(destroyMethod = "shutdown")
        FileMaintenanceRuntime fileMaintenanceRuntime(Environment environment, ObjectMapper mapper) {
            return FileMaintenanceRuntime.open(
                Path.of(environment.getRequiredProperty("delivery.file-maintenance.state-directory")), mapper,
                environment.getRequiredProperty("delivery.file-maintenance.build-sha256"));
        }

        @Bean
        @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
        FileWorkAdvisor fileWorkAdvisor(FileWorkGate gate) { return new FileWorkAdvisor(gate); }
    }
}
