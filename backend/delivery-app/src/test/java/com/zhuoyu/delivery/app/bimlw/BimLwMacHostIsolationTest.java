package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationPreparationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContextRepository;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class BimLwMacHostIsolationTest {
    @TempDir Path temp;

    @Test void unverifiableInstallationLeavesTheApplicationContextOnlineWithoutAWorkerOrRetry() {
        new ApplicationContextRunner()
            .withUserConfiguration(BimLwMacWorkerConfiguration.class)
            .withPropertyValues("delivery.bim-lw.mac-worker.enabled=true",
                "delivery.bim-lw.mac-worker.site-properties="+temp.resolve("missing.properties"),
                "delivery.bim-lw.mac-worker.site-sha256="+"a".repeat(64))
            .withBean(NamedParameterJdbcTemplate.class,() -> mock(NamedParameterJdbcTemplate.class))
            .withBean(PlatformTransactionManager.class,() -> mock(PlatformTransactionManager.class))
            .withBean(BimLwMacManualRoute.class,() -> mock(BimLwMacManualRoute.class))
            .withBean(BimLwV2TemporaryPreviewPolicy.class,() -> mock(BimLwV2TemporaryPreviewPolicy.class))
            .withBean(BimLwV2RetryAdmissionPort.class,() -> mock(BimLwV2RetryAdmissionPort.class))
            .withBean(BimLwV2PublicationRepository.class,() -> mock(BimLwV2PublicationRepository.class))
            .withBean(BimLwV2AttemptLifecycleRepository.class,() -> mock(BimLwV2AttemptLifecycleRepository.class))
            .withBean(BimLwV2AttemptContextRepository.class,() -> mock(BimLwV2AttemptContextRepository.class))
            .withBean(BimLwV2PublicationPreparationRepository.class,() -> mock(BimLwV2PublicationPreparationRepository.class))
            .withBean(ObjectificationReadPort.class,() -> mock(ObjectificationReadPort.class))
            .withBean(ArtifactStorePort.class,() -> mock(ArtifactStorePort.class))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(BimLwMacWorkerConfiguration.LocalSite.class).installed()).isNull();
                assertThat(context.getBeanProvider(BimLwMacWorkerScheduler.class).getIfAvailable()).isNull();
                assertThat(context.getBeanProvider(BimLwMacExplicitRetry.class).getIfAvailable()).isNull();
            });
    }
}
