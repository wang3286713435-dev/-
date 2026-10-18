package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryCoordinator;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2RetryRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
    prefix = "delivery.bim-lw.activation",
    name = {"worker", "retry"},
    havingValue = "true",
    matchIfMissing = false
)
@ConditionalOnBean(BimLwV2RetryAdmissionPort.class)
@EnableConfigurationProperties(BimLwV2RetryProperties.class)
@Import(BimLwV2RetryScheduler.class)
public class BimLwV2RetryConfiguration {

    @Bean
    BimLwV2RetryRequeuePort bimLwV2RetryRequeuePort(
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager,
        BimLwV2RetryAdmissionPort admission
    ) {
        BimLwV2RetryRepository repository = new BimLwV2RetryRepository(
            jdbcTemplate,
            transactionManager,
            admission
        );
        return repository::requeueDue;
    }

    @Bean
    BimLwV2RetryCoordinator bimLwV2RetryCoordinator(
        BimLwV2RetryRequeuePort retries,
        BimLwV2RetryProperties properties
    ) {
        return new BimLwV2RetryCoordinator(
            retries,
            properties.retryRequest()
        );
    }
}
