package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2RetryRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Exposes the authenticated, exact-source retry command independently from the
 * in-process conversion scheduler.
 *
 * <p>The returned bean only implements the user-initiated retry port. It does
 * not expose the scheduled retry port and therefore cannot start the local
 * Podman worker or perform background retries.</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBean(BimLwV2RetryAdmissionPort.class)
public class BimLwV2ExplicitRetryConfiguration {

    @Bean
    BimLwV2ExplicitRetryPort bimLwV2ExplicitRetryPort(
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager,
        BimLwV2RetryAdmissionPort admission
    ) {
        BimLwV2RetryRepository repository = new BimLwV2RetryRepository(
            jdbcTemplate,
            transactionManager,
            admission
        );
        return command -> {
            Integer temporary = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM core_projects WHERE id=:projectId AND asset_source='TEMPORARY'
                """, java.util.Map.of("projectId", command.projectId()), Integer.class);
            if (temporary != null && temporary > 0) return BimLwV2ExplicitRetryPort.ExplicitRetryResult.NOT_ADMITTED;
            return repository.requeue(command);
        };
    }
}
