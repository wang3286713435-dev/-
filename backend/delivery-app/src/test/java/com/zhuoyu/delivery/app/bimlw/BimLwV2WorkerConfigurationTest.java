package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantIssuer;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantValidator;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantWorkerConfiguration;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LeaseHeartbeat;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2WorkerLoop;
import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2CompletedPublicationRecoveryService;
import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2LocalAttemptCleanupService;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2LocalAttemptCleanupRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationPreparationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRecoveryRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContextRepository;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeHostRuntimeIdentity;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimLwContainerRuntimeKind;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimLwRestrictedOrphanContainerRecovery;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;

class BimLwV2WorkerConfigurationTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void missingEnabledPropertyCreatesNoCandidateWorkerBeans() {
        new ApplicationContextRunner()
            .withUserConfiguration(
                BimLwV2WorkerConfiguration.class,
                ExactSourceGrantWorkerConfiguration.class
            )
            .run(context -> {
                assertThat(context.getBeansOfType(BimLwV2WorkerProperties.class))
                    .isEmpty();
                assertThat(context.getBeansOfType(BimLwV2WorkerScheduler.class))
                    .isEmpty();
                assertThat(context.getBeansOfType(
                    BimLwV2LocalAttemptCleanupScheduler.class
                )).isEmpty();
                assertThat(context.getBeansOfType(BimLwV2WorkerLoop.class))
                    .isEmpty();
                assertThat(context.getBeansOfType(ThreadPoolTaskScheduler.class))
                    .isEmpty();
                assertThat(context.getBeansOfType(ExactSourceGrantIssuer.class))
                    .isEmpty();
                assertThat(
                    context.getBeansOfType(
                        BimLwV2WorkerConfiguration.RootlessRuntimePreflight.class
                    )
                ).isEmpty();
                assertThat(context.getBeansOfType(
                    BimFragmentsProbeHostRuntimeIdentity.class
                )).isEmpty();
                assertThat(context.getBeansOfType(
                    BimLwRestrictedOrphanContainerRecovery.class
                )).isEmpty();
            });
    }

    @Test
    void explicitFalseCreatesNoCandidateWorkerBeans() {
        new ApplicationContextRunner()
            .withUserConfiguration(
                BimLwV2WorkerConfiguration.class,
                ExactSourceGrantWorkerConfiguration.class
            )
            .withPropertyValues("delivery.bim-lw.activation.worker=false")
            .run(context -> {
                assertThat(context.getBeansOfType(BimLwV2WorkerProperties.class))
                    .isEmpty();
                assertThat(context.getBeansOfType(BimLwV2WorkerScheduler.class))
                    .isEmpty();
                assertThat(context.getBeansOfType(
                    BimLwV2LocalAttemptCleanupScheduler.class
                )).isEmpty();
                assertThat(context.getBeansOfType(BimLwV2WorkerLoop.class))
                    .isEmpty();
                assertThat(context.getBeansOfType(ThreadPoolTaskScheduler.class))
                    .isEmpty();
                assertThat(context.getBeansOfType(ExactSourceGrantIssuer.class))
                    .isEmpty();
                assertThat(
                    context.getBeansOfType(
                        BimLwV2WorkerConfiguration.RootlessRuntimePreflight.class
                    )
                ).isEmpty();
                assertThat(context.getBeansOfType(
                    BimFragmentsProbeHostRuntimeIdentity.class
                )).isEmpty();
                assertThat(context.getBeansOfType(
                    BimLwRestrictedOrphanContainerRecovery.class
                )).isEmpty();
            });
    }

    @Test
    void legacyRelaxedBindingEnvironmentCannotActivateAnyWorkerOrRecoveryBean() {
        withSystemEnvironment(
            new ApplicationContextRunner()
                .withUserConfiguration(
                    BimLwV2WorkerConfiguration.class,
                    BimLwV2ArtifactWriteRecoveryScheduler.class
                ),
            Map.of("DELIVERY_BIM_LW_WORKER_ENABLED", "true")
        ).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBeansOfType(BimLwV2WorkerProperties.class))
                .isEmpty();
            assertThat(context.getBeansOfType(BimLwV2WorkerLoop.class))
                .isEmpty();
            assertThat(context.getBeansOfType(BimLwV2WorkerScheduler.class))
                .isEmpty();
            assertThat(
                context.getBeansOfType(
                    BimLwV2CompletedPublicationRecoveryScheduler.class
                )
            ).isEmpty();
            assertThat(
                context.getBeansOfType(
                    BimLwV2ArtifactWriteRecoveryScheduler.class
                )
            ).isEmpty();
        });
    }

    @Test
    void enabledValidPropertiesCreateTheCompleteWorkerLoopAndScheduler()
        throws Exception {
        RuntimeFixture fixture = runtimeFixture("valid");

        enabledRunner(fixture, properties -> {})
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBeansOfType(BimLwV2WorkerProperties.class))
                    .hasSize(1);
                assertThat(context.getBeansOfType(BimLwV2WorkerLoop.class))
                    .hasSize(1);
                assertThat(context.getBeansOfType(BimLwV2WorkerScheduler.class))
                    .hasSize(1);
                assertThat(
                    context.getBeansOfType(
                        BimLwV2CompletedPublicationRecoveryService.class
                    )
                ).hasSize(1);
                assertThat(
                    context.getBeansOfType(
                        BimLwV2CompletedPublicationRecoveryLoop.class
                    )
                ).hasSize(1);
                assertThat(
                    context.getBeansOfType(
                        BimLwV2CompletedPublicationRecoveryScheduler.class
                    )
                ).hasSize(1);
                assertThat(context.getBeansOfType(ExactSourceGrantValidator.class))
                    .hasSize(1);
                assertThat(context.getBeansOfType(ExactSourceGrantIssuer.class))
                    .hasSize(1);
                assertThat(context.getBeansOfType(
                    BimLwV2LocalAttemptCleanupService.class
                )).hasSize(1);
                assertThat(context.getBeansOfType(
                    BimFragmentsProbeHostRuntimeIdentity.class
                )).hasSize(1);
                assertThat(context.getBeansOfType(
                    BimLwRestrictedOrphanContainerRecovery.class
                )).hasSize(1);
                BimLwRestrictedOrphanContainerRecovery recovery =
                    context.getBean(
                        BimLwRestrictedOrphanContainerRecovery.class
                    );
                BimLwV2WorkerProperties properties = context.getBean(
                    BimLwV2WorkerProperties.class
                );
                BimFragmentsProbeHostRuntimeIdentity hostIdentity =
                    context.getBean(
                        BimFragmentsProbeHostRuntimeIdentity.class
                    );
                assertThat(hostIdentity.effectiveUserId())
                    .isEqualTo(properties.getHostUid());
                assertThat(hostIdentity.effectiveGroupId())
                    .isEqualTo(properties.getHostGid());
                assertThat(recovery)
                    .extracting("runtimeExecutable", "runtimeKind")
                    .containsExactly(
                        properties.getRuntimeExecutable(),
                        BimLwContainerRuntimeKind.PODMAN_ROOTLESS
                    );
                assertThat(context.getBean(
                    BimLwV2LocalAttemptCleanupService.class
                )).extracting("containerRecovery").isSameAs(recovery);
                assertThat(context.getBeansOfType(
                    BimLwV2LocalAttemptCleanupScheduler.class
                )).hasSize(1);
            });
    }

    @Test
    void enabledHeartbeatExecutorCannotBecomeTheSpringScheduledTaskExecutor()
        throws Exception {
        RuntimeFixture fixture = runtimeFixture("isolated-heartbeat");

        enabledRunner(fixture, properties -> {})
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBeansOfType(ScheduledExecutorService.class))
                    .isEmpty();
                assertThat(context.getBeansOfType(TaskScheduler.class))
                    .isEmpty();
                assertThat(
                    context.getBeansOfType(
                        BimLwV2WorkerConfiguration.IsolatedHeartbeatScheduler.class
                    )
                ).containsOnlyKeys("bimLwV2HeartbeatScheduler");
            });
    }

    @Test
    void blockedSpringScheduledTaskCannotStarveLeaseHeartbeat()
        throws Exception {
        RuntimeFixture fixture = runtimeFixture("heartbeat-isolation");

        enabledRunner(fixture, properties -> {})
            .withUserConfiguration(SchedulingProbeConfiguration.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                BlockingScheduledTask blocker = context.getBean(
                    BlockingScheduledTask.class
                );
                assertThat(blocker.entered.await(5, TimeUnit.SECONDS)).isTrue();
                CountDownLatch heartbeat = new CountDownLatch(1);
                BimLwV2LeaseHeartbeat.ScheduledTask handle =
                    context.getBean(
                        BimLwV2LeaseHeartbeat.FixedDelayScheduler.class
                    ).scheduleWithFixedDelay(
                        heartbeat::countDown,
                        Duration.ZERO,
                        Duration.ofSeconds(1)
                    );
                try {
                    assertThat(heartbeat.await(1, TimeUnit.SECONDS)).isTrue();
                } finally {
                    handle.cancel();
                    blocker.release.countDown();
                }
            });
    }

    @Test
    void enabledWorkerFailsClosedWhenRootlessPreflightRejectsTheRuntime()
        throws Exception {
        RuntimeFixture fixture = runtimeFixture("rejected");

        enabledRunner(
            fixture,
            properties -> {
                throw new IllegalStateException(
                    "BIM_LW_ROOTLESS_RUNTIME_PREFLIGHT_FAILED"
                );
            }
        ).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                .hasRootCauseMessage(
                    "BIM_LW_ROOTLESS_RUNTIME_PREFLIGHT_FAILED"
                );
        });
    }

    @Test
    void productionPreflightRejectsNonRootlessPodmanWithoutEchoingOutput()
        throws Exception {
        RuntimeFixture fixture = runtimeFixture("rootful-runtime");
        Files.writeString(
            fixture.executable(),
            "#!/bin/sh\nprintf 'false\\nSENSITIVE_RUNTIME_OUTPUT\\n'\n"
        );
        BimLwV2WorkerProperties properties = preflightProperties(fixture);

        assertThatIllegalStateException()
            .isThrownBy(
                () -> BimLwV2WorkerConfiguration.verifyRootlessRuntime(
                    properties
                )
            )
            .withMessage("BIM_LW_ROOTLESS_RUNTIME_PREFLIGHT_FAILED")
            .withMessageNotContaining("SENSITIVE_RUNTIME_OUTPUT");
    }

    @Test
    void productionPreflightAcceptsOnlyTheRootlessPodmanIdentity()
        throws Exception {
        RuntimeFixture fixture = runtimeFixture("rootless-runtime");
        Files.writeString(
            fixture.executable(),
            "#!/bin/sh\n"
                + "if [ \"$1\" = \"info\" ]"
                + " && [ \"$2\" = '--format={{.Host.Security.Rootless}}' ]"
                + " && [ -n \"$HOME\" ]"
                + " && [ -n \"$XDG_RUNTIME_DIR\" ]; then\n"
                + "  printf 'true\\n'\n"
                + "else\n"
                + "  printf 'false\\n'\n"
                + "fi\n"
        );
        BimLwV2WorkerProperties properties = preflightProperties(fixture);

        BimLwV2WorkerConfiguration.verifyRootlessRuntime(properties);
    }

    @Test
    void cleanupRepositoryCreationUsesTheValidatedInjectedNodeIdentity()
        throws Exception {
        RuntimeFixture fixture = runtimeFixture("cleanup-node-identity");
        BimLwV2WorkerProperties properties = preflightProperties(fixture);
        Path identity = Files.writeString(
            temporaryDirectory.resolve("cleanup-node-id"),
            "b".repeat(64)
        ).toRealPath();
        properties.setLocalCleanupNodeIdentityFile(identity);
        var snapshot = new BimLwV2WorkerProperties.NodeIdentitySnapshot(
            true,
            false,
            "stable-node-identity",
            64L,
            0L,
            1L,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.GROUP_READ,
                PosixFilePermission.OTHERS_READ
            )
        );
        var access = new BimLwV2WorkerProperties.NodeIdentityFileAccess() {
            @Override
            public Path canonicalPath(Path path) {
                return identity;
            }

            @Override
            public void requireTrustedAncestors(Path path) {}

            @Override
            public BimLwV2WorkerProperties.NodeIdentityRead readOnce(
                Path path,
                int maximumBytes
            ) {
                return new BimLwV2WorkerProperties.NodeIdentityRead(
                    snapshot,
                    "b".repeat(64).getBytes(StandardCharsets.US_ASCII),
                    snapshot
                );
            }
        };

        assertThat(
            BimLwV2WorkerConfiguration.createLocalAttemptCleanupRepository(
                mock(NamedParameterJdbcTemplate.class),
                mock(PlatformTransactionManager.class),
                properties,
                access
            )
        ).isNotNull();
    }

    private RuntimeFixture runtimeFixture(String suffix) throws Exception {
        Path executable = Files.createFile(
            temporaryDirectory.resolve("runtime-" + suffix)
        );
        assertThat(executable.toFile().setExecutable(true)).isTrue();
        Path workRoot = Files.createDirectory(
            temporaryDirectory.resolve("work-" + suffix)
        );
        Files.setPosixFilePermissions(
            workRoot,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE
            )
        );
        for (String child : Set.of("attempts", "probe", "home", "xdg")) {
            Path directory = Files.createDirectory(workRoot.resolve(child));
            Files.setPosixFilePermissions(
                directory,
                Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE
                )
            );
        }
        workRoot = workRoot.toRealPath();
        Path nodeIdentity = Files.writeString(
            temporaryDirectory.resolve("cleanup-node-id-" + suffix),
            "c".repeat(64)
        );
        Files.setPosixFilePermissions(
            nodeIdentity,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.GROUP_READ,
                PosixFilePermission.OTHERS_READ
            )
        );
        nodeIdentity = nodeIdentity.toRealPath();
        long uid = ((Number) Files.getAttribute(workRoot, "unix:uid")).longValue();
        long gid = ((Number) Files.getAttribute(workRoot, "unix:gid")).longValue();
        return new RuntimeFixture(
            executable,
            workRoot,
            nodeIdentity,
            uid,
            gid
        );
    }

    private ApplicationContextRunner enabledRunner(
        RuntimeFixture fixture,
        BimLwV2WorkerConfiguration.RootlessRuntimePreflight preflight
    ) {
        ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(
                BimLwV2WorkerConfiguration.RootlessRuntimePreflight.class,
                () -> preflight
            )
            .withBean(
                BimLwV2AttemptClaimPort.class,
                () -> mock(BimLwV2AttemptClaimPort.class)
            )
            .withBean(
                BimLwV2AttemptContextRepository.class,
                () -> mock(BimLwV2AttemptContextRepository.class)
            )
            .withBean(
                BimLwV2AttemptLifecycleRepository.class,
                () -> mock(BimLwV2AttemptLifecycleRepository.class)
            )
            .withBean(
                ObjectificationReadPort.class,
                () -> mock(ObjectificationReadPort.class)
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
            )
            .withBean(
                BimLwV2PublicationRecoveryRepository.class,
                () -> mock(BimLwV2PublicationRecoveryRepository.class)
            )
            .withBean(
                NamedParameterJdbcTemplate.class,
                () -> mock(NamedParameterJdbcTemplate.class)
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
                BimLwV2LocalAttemptCleanupRepository.class,
                () -> mock(BimLwV2LocalAttemptCleanupRepository.class)
            )
            .withUserConfiguration(
                BimLwV2WorkerConfiguration.class,
                ExactSourceGrantWorkerConfiguration.class
            )
            .withPropertyValues(
                "delivery.bim-lw.worker.runtime-executable=" + fixture.executable(),
                "delivery.bim-lw.worker.work-root=" + fixture.workRoot(),
                "delivery.bim-lw.worker.local-cleanup-node-identity-file="
                    + fixture.nodeIdentity(),
                "delivery.bim-lw.worker.ifc-image=zhuoyu-ifc-worker@sha256:c0905b8867e4ceee024063351479493454f6fe9bb35fc4ae8bb35a5259550ab2",
                "delivery.bim-lw.worker.ifc-worker-build-id=git-366332f6493b848617d9a76746f40c3b0db183a9",
                "delivery.bim-lw.worker.fragments-image=zhuoyu-bim-fragments-worker@sha256:e828d3b1f631246bb3ecdec5c32aa02922eb9f12a22a937261e308bed583d30a",
                "delivery.bim-lw.worker.fragments-worker-build-id=sha256:e828d3b1f631246bb3ecdec5c32aa02922eb9f12a22a937261e308bed583d30a",
                "delivery.bim-lw.worker.host-uid=" + fixture.uid(),
                "delivery.bim-lw.worker.host-gid=" + fixture.gid()
            );
        return withSystemEnvironment(
            runner,
            Map.of("DELIVERY_BIM_LW_ACTIVATION_WORKER", "true")
        );
    }

    private static ApplicationContextRunner withSystemEnvironment(
        ApplicationContextRunner runner,
        Map<String, Object> values
    ) {
        return runner.withInitializer(context ->
            context.getEnvironment().getPropertySources().addFirst(
                new SystemEnvironmentPropertySource(
                    "bim-lw-test-system-environment",
                    values
                )
            )
        );
    }

    private static BimLwV2WorkerProperties preflightProperties(
        RuntimeFixture fixture
    ) {
        BimLwV2WorkerProperties properties = new BimLwV2WorkerProperties(
            () -> new BimLwV2WorkerProperties.ProcessIdentity(
                fixture.uid(),
                fixture.gid()
            )
        );
        properties.setRuntimeExecutable(fixture.executable());
        properties.setWorkRoot(fixture.workRoot());
        return properties;
    }

    private record RuntimeFixture(
        Path executable,
        Path workRoot,
        Path nodeIdentity,
        long uid,
        long gid
    ) {}

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class SchedulingProbeConfiguration {

        @Bean
        BlockingScheduledTask blockingScheduledTask() {
            return new BlockingScheduledTask();
        }
    }

    static final class BlockingScheduledTask {

        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Scheduled(initialDelay = 0L, fixedDelay = 60_000L)
        void blockSchedulerThread() throws InterruptedException {
            entered.countDown();
            release.await(10L, TimeUnit.SECONDS);
        }
    }
}
