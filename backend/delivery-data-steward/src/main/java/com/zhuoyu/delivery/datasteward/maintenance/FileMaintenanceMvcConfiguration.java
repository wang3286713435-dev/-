package com.zhuoyu.delivery.datasteward.maintenance;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
@Profile("!bim-worker-gateway")
@ConditionalOnProperty(name = "delivery.file-maintenance.enabled", havingValue = "true")
class FileMaintenanceMvcConfiguration implements WebMvcConfigurer {
    private final ExecutorService executor;

    FileMaintenanceMvcConfiguration(FileWorkGate gate) {
        this.executor = gate.trackedExecutor(Executors.newVirtualThreadPerTaskExecutor(), FileWorkGate.Kind.HTTP_CONTENT);
    }

    @Bean(destroyMethod = "shutdown")
    ExecutorService fileMaintenanceHttpExecutor() { return executor; }

    @Override public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        configurer.setTaskExecutor(new TaskExecutorAdapter(executor));
    }
}
