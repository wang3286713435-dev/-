package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
@Profile("!main-directory-v82-candidate")
class StorageRelocationAsyncConfiguration {

    @Bean(name = "storageRelocationTaskExecutor", destroyMethod = "shutdown")
    ThreadPoolTaskExecutor storageRelocationTaskExecutor(
        com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate gate) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor() {
            @Override public void execute(Runnable task) {
                gate.execute(command -> super.execute(command),
                    com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate.Kind.ASYNC, task);
            }
        };
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(32);
        executor.setThreadNamePrefix("storage-relocation-");
        executor.setWaitForTasksToCompleteOnShutdown(false);
        return executor;
    }
}
