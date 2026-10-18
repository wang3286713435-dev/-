package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantIssuer;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import java.lang.reflect.Constructor;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class BimLwV2LegacyIfcContentProbeSpringContextTest {

    @Test
    void discoveryEnabledCreatesProbeWithProductionDependencies() {
        ExactSourceGrantIssuer sourceGrants = sourceGrantService();
        new ApplicationContextRunner()
            .withPropertyValues(
                "delivery.bim-lw.automation.discovery-enabled=true"
            )
            .withInitializer(context ->
                context.getBeanFactory().registerSingleton(
                    "sourceGrantService",
                    sourceGrants
                )
            )
            .withBean(
                ObjectificationReadPort.class,
                () -> mock(ObjectificationReadPort.class)
            )
            .withUserConfiguration(ProbeConfiguration.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(
                    BimLwV2LegacyIfcContentProbe.class
                );
            });
    }

    private static ExactSourceGrantIssuer sourceGrantService() {
        try {
            Class<?> implementation = Class.forName(
                "com.zhuoyu.delivery.datasteward.storage.port."
                    + "CanonicalExactSourceGrantService"
            );
            Constructor<?> constructor = implementation.getDeclaredConstructor(
                NamedParameterJdbcTemplate.class,
                PlatformTransactionManager.class,
                Duration.class
            );
            constructor.setAccessible(true);
            return (ExactSourceGrantIssuer) constructor.newInstance(
                mock(NamedParameterJdbcTemplate.class),
                mock(PlatformTransactionManager.class),
                Duration.ofMinutes(5)
            );
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import(BimLwV2LegacyIfcContentProbe.class)
    static class ProbeConfiguration {
    }
}
