package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

class BimWorkerGatewayCandidateProfileContractTest {

    @Test
    void dedicatedProfileKeepsEveryUnrelatedWorkerDisabled()
        throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        List<PropertySource<?>> sources = new YamlPropertySourceLoader().load(
            "bim-worker-gateway",
            new ClassPathResource("application-bim-worker-gateway.yml")
        );
        sources.forEach(
            source -> environment.getPropertySources().addFirst(source)
        );
        PropertySourcesPropertyResolver properties =
            new PropertySourcesPropertyResolver(
                environment.getPropertySources()
            );

        assertThat(properties.getProperty("server.port"))
            .isEqualTo("18443");
        assertThat(properties.getProperty("server.ssl.enabled"))
            .isEqualTo("true");
        assertThat(properties.getProperty("server.ssl.client-auth"))
            .isEqualTo("need");
        assertFalse(properties, "spring.flyway.enabled");
        assertFalse(properties, "springdoc.api-docs.enabled");
        assertFalse(properties, "springdoc.swagger-ui.enabled");
        assertFalse(properties, "delivery.asset.job-worker.enabled");
        assertFalse(
            properties,
            "delivery.storage.objectification.queue-worker.enabled"
        );
        assertFalse(properties, "delivery.bim-lw.activation.worker");
        assertFalse(properties, "delivery.bim-lw.activation.retry");
        assertFalse(properties, "delivery.mobile.enabled");
    }

    private static void assertFalse(
        PropertySourcesPropertyResolver properties,
        String name
    ) {
        assertThat(properties.getProperty(name)).as(name).isEqualTo("false");
    }
}
