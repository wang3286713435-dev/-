package com.zhuoyu.delivery.datasteward.storage.port;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** The only production composition root allowed to create the grant authority. */
@Configuration(proxyBeanMethods = false)
@Conditional(ExactSourceGrantWorkerConfiguration.GrantAuthorityEnabled.class)
public class ExactSourceGrantWorkerConfiguration {

    static final String SOURCE_AUDIENCE = ExactSourceGrantPurpose.BIM_LW.audience();

    static final class GrantAuthorityEnabled extends AnyNestedCondition {

        GrantAuthorityEnabled() {
            super(ConfigurationPhase.PARSE_CONFIGURATION);
        }

        @ConditionalOnProperty(
            prefix = "delivery.bim-lw.activation",
            name = "worker",
            havingValue = "true",
            matchIfMissing = false
        )
        static final class LocalWorkerEnabled {
        }

        @ConditionalOnProperty(prefix = "delivery.bim-lw.mac-worker", name = "enabled", havingValue = "true")
        static final class MacWorkerEnabled {
        }

        @ConditionalOnProperty(
            prefix = "delivery.bim-lw.remote-gateway",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = false
        )
        static final class RemoteGatewayEnabled {
        }

        @ConditionalOnProperty(
            prefix = "delivery.file-delivery",
            name = "worker-enabled",
            havingValue = "true",
            matchIfMissing = false
        )
        static final class FileDeliveryWorkerEnabled {
        }

        @ConditionalOnProperty(
            prefix = "delivery.bim-lw.automation",
            name = "discovery-enabled",
            havingValue = "true",
            matchIfMissing = false
        )
        static final class AutoDiscoveryEnabled {
        }
    }

    @Bean
    CanonicalExactSourceGrantService canonicalExactSourceGrantService(
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager,
        @Value("${delivery.file-delivery.source-grant-ttl:${delivery.bim-lw.worker.source-grant-ttl:PT30M}}")
        String timeToLive
    ) {
        return new CanonicalExactSourceGrantService(
            jdbcTemplate,
            transactionManager,
            Duration.parse(timeToLive)
        );
    }
}
