package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantWorkerConfiguration;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationPreparationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContextRepository;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.control.BimWorkerRemoteControlService;
import com.zhuoyu.delivery.visualization.bimlw.transfer.http.BimWorkerRemoteGatewayFacade;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.PortableDockerBimWorkerPublicationFragmentsProbeFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Base64;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class BimWorkerRemoteGatewayObjectGraphTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void assemblesTheRemoteGatewayWithoutStartingTheLocalWorker()
        throws Exception {
        runner("repo/fragments@sha256:" + "f".repeat(64)).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(
                BimWorkerRemoteGatewayFacade.class
            );
            assertThat(context).hasSingleBean(
                BimWorkerRemoteControlService.class
            );
            assertThat(context).hasSingleBean(
                PortableDockerBimWorkerPublicationFragmentsProbeFactory.class
            );
            assertThat(context).doesNotHaveBean(BimLwV2WorkerScheduler.class);
        });
    }

    @Test
    void refusesToAssembleWithAnUnpinnedFragmentsProbeImage()
        throws Exception {
        runner("repo/fragments:latest").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                .hasMessageContaining(
                    "fragments-probe-image must be pinned by sha256 digest"
                );
        });
    }

    private ApplicationContextRunner runner(String fragmentsImage)
        throws Exception {
        Path staging = privateDirectory("staging");
        Path publication = privateDirectory("publication");
        Path docker = executableFile("docker");
        byte[] key = new byte[32];
        for (int index = 0; index < key.length; index++) {
            key[index] = (byte) (index + 1);
        }
        ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(
                ExactSourceGrantWorkerConfiguration.class,
                BimWorkerRemoteGatewayConfiguration.class
            )
            .withPropertyValues(
                "delivery.bim-lw.remote-gateway.enabled=true",
                "delivery.bim-lw.activation.worker=false",
                "delivery.bim-lw.remote-gateway.token-hmac-key-base64="
                    + Base64.getEncoder().encodeToString(key),
                "delivery.bim-lw.remote-gateway.staging-root=" + staging,
                "delivery.bim-lw.remote-gateway.publication-root="
                    + publication,
                "delivery.bim-lw.remote-gateway.publisher-instance-id=test-01",
                "delivery.bim-lw.remote-gateway.expected-agent-build-digest="
                    + "a".repeat(64),
                "delivery.bim-lw.remote-gateway.worker-build-id=sha256:"
                    + "b".repeat(64),
                "delivery.bim-lw.remote-gateway.converter-version=3.4.7",
                "delivery.bim-lw.remote-gateway.provider-version=sha256:"
                    + "e".repeat(64),
                "delivery.bim-lw.remote-gateway.config-digest="
                    + "c".repeat(64),
                "delivery.bim-lw.remote-gateway.fragments-probe-docker-executable="
                    + docker,
                "delivery.bim-lw.remote-gateway.fragments-probe-image="
                    + fragmentsImage
            )
            .withBean(
                NamedParameterJdbcTemplate.class,
                () -> new NamedParameterJdbcTemplate(mock(DataSource.class))
            )
            .withBean(
                com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.class,
                () -> mock(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.class)
            )
            .withBean(
                PlatformTransactionManager.class,
                () -> mock(PlatformTransactionManager.class)
            )
            .withBean(
                ObjectificationReadPort.class,
                () -> mock(ObjectificationReadPort.class)
            )
            .withBean(
                BimLwV2AttemptClaimPort.class,
                () -> mock(BimLwV2AttemptClaimPort.class)
            )
            .withBean(
                BimLwV2AttemptLifecycleRepository.class,
                () -> mock(BimLwV2AttemptLifecycleRepository.class)
            )
            .withBean(
                BimLwV2AttemptContextRepository.class,
                () -> mock(BimLwV2AttemptContextRepository.class)
            )
            .withBean(
                ArtifactStorePort.class,
                () -> mock(ArtifactStorePort.class)
            )
            .withBean(
                BimLwV2PublicationPreparationRepository.class,
                () -> mock(BimLwV2PublicationPreparationRepository.class)
            )
            .withBean(
                BimLwV2PublicationRepository.class,
                () -> mock(BimLwV2PublicationRepository.class)
            );
        return runner;
    }

    private Path privateDirectory(String name) throws Exception {
        Path directory = Files.createDirectory(
            temporaryDirectory.resolve(name)
        );
        Files.setPosixFilePermissions(
            directory,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE
            )
        );
        return directory;
    }

    private Path executableFile(String name) throws Exception {
        Path executable = Files.createFile(temporaryDirectory.resolve(name));
        Files.setPosixFilePermissions(
            executable,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE
            )
        );
        return executable;
    }
}
