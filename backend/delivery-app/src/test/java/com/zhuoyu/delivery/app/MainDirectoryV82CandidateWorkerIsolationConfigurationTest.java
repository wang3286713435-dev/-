package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.PlatformContractOpenApiConfiguration;
import com.zhuoyu.delivery.ProjectContractQueryOpenApiConfiguration;
import com.zhuoyu.delivery.datasteward.asset.application.AssetNasScanPatrolWorker;
import com.zhuoyu.delivery.datasteward.directory.LegacyDirectoryProjectionJob;
import com.zhuoyu.delivery.datasteward.directory.LegacyDirectoryProjectionScheduler;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ResolvableType;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

class MainDirectoryV82CandidateWorkerIsolationConfigurationTest {

    private static final List<String> FORBIDDEN_BEAN_NAMES = List.of(
        "assetJobWorker",
        "assetNasScanPatrolWorker",
        "storageObjectificationQueueWorker",
        "storageObjectificationAutopilotScheduler",
        "storageObjectificationAutopilotScanListener",
        "storageRelocationAmbiguityScanListener",
        "storageRelocationAsyncConfiguration",
        "storageRelocationTaskExecutor",
        "dataStewardNotificationScheduler",
        "expiredModelUploadCleanupWorker",
        "messageNotificationDeliveryWorker",
        "blenderConversionWorker"
    );

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withInitializer(context -> context.getEnvironment().setActiveProfiles(
            "main-directory-v82-candidate"))
        .withInitializer(context -> {
            RootBeanDefinition scheduler = new RootBeanDefinition(
                LegacyDirectoryProjectionScheduler.class);
            scheduler.getConstructorArgumentValues().addIndexedArgumentValue(
                0,
                mock(LegacyDirectoryProjectionJob.class));
            ((BeanDefinitionRegistry) context.getBeanFactory()).registerBeanDefinition(
                "legacyDirectoryProjectionScheduler",
                scheduler);
        })
        .withPropertyValues(
            "delivery.directory.projection.candidate-worker-isolation.enabled=true")
        .withUserConfiguration(
            MainDirectoryV82CandidateWorkerIsolationConfiguration.class,
            AllowedSchedulingConfiguration.class);

    @Test
    void startsWhenExactlyTheDirectoryProjectionSchedulerIsPresent() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(LegacyDirectoryProjectionScheduler.class);
            runRuntimeVerifier(context.getBean(
                "mainDirectoryV82CandidateRuntimeIsolationVerifier",
                ApplicationRunner.class));
        });
    }

    @Test
    void rejectsAZeroDelayUnexpectedTaskBeforeInstantiationOrExecution() {
        UnexpectedScheduler.CONSTRUCTED.set(false);
        UnexpectedScheduler.EXECUTED.set(false);
        contextRunner
            .withUserConfiguration(UnexpectedSchedulerConfiguration.class)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage(
                        "Directory-only candidate contains an unreviewed application factory bean: "
                            + "unexpectedScheduler");
                assertThat(UnexpectedScheduler.CONSTRUCTED).isFalse();
                assertThat(UnexpectedScheduler.EXECUTED).isFalse();
            });
    }

    @Test
    void rejectsAHiddenRuntimeSchedulerBeforeItsZeroDelayTaskCanExecute() {
        UnexpectedScheduler.CONSTRUCTED.set(false);
        UnexpectedScheduler.EXECUTED.set(false);
        contextRunner
            .withUserConfiguration(HiddenUnexpectedSchedulerConfiguration.class)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage(
                        "Directory-only candidate contains an unreviewed application factory bean: "
                            + "hiddenUnexpectedScheduler");
                assertThat(UnexpectedScheduler.CONSTRUCTED).isFalse();
                assertThat(UnexpectedScheduler.EXECUTED).isFalse();
            });
    }

    @Test
    void rejectsAnInstanceSupplierBeforeItCanConstructAHiddenScheduler() {
        UnexpectedScheduler.CONSTRUCTED.set(false);
        UnexpectedScheduler.EXECUTED.set(false);
        candidatePhaseOneRunner()
            .withInitializer(context -> {
                RootBeanDefinition definition = new RootBeanDefinition(Object.class);
                definition.setInstanceSupplier(UnexpectedScheduler::new);
                ((BeanDefinitionRegistry) context.getBeanFactory())
                    .registerBeanDefinition("hiddenSupplier", definition);
            })
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage(
                        "Directory-only candidate contains an unreviewed application factory bean: "
                            + "hiddenSupplier");
                assertThat(UnexpectedScheduler.CONSTRUCTED).isFalse();
                assertThat(UnexpectedScheduler.EXECUTED).isFalse();
            });
    }

    @Test
    void allowsTheExactSpringSharedMetadataReaderFactoryInfrastructureDefinition() {
        AtomicBoolean created = new AtomicBoolean();
        candidatePhaseOneRunner()
            .withInitializer(context -> registerSpringMetadataReaderFactoryDefinition(
                context,
                "org.springframework.boot.autoconfigure.internalCachingMetadataReaderFactory",
                springSharedMetadataReaderFactoryBeanClass(),
                created))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(created).isTrue();
            });
    }

    @Test
    void rejectsANearNamedSpringMetadataReaderFactoryDefinition() {
        AtomicBoolean created = new AtomicBoolean();
        candidatePhaseOneRunner()
            .withInitializer(context -> registerSpringMetadataReaderFactoryDefinition(
                context,
                "org.springframework.boot.autoconfigure.internalCachingMetadataReaderFactoryShadow",
                springSharedMetadataReaderFactoryBeanClass(),
                created))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage(
                        "Directory-only candidate contains an unreviewed application factory bean: "
                            + "org.springframework.boot.autoconfigure."
                            + "internalCachingMetadataReaderFactoryShadow");
                assertThat(created).isFalse();
            });
    }

    @Test
    void rejectsTheSpringMetadataReaderFactoryNameWithAnUnexpectedType() {
        AtomicBoolean created = new AtomicBoolean();
        candidatePhaseOneRunner()
            .withInitializer(context -> registerSpringMetadataReaderFactoryDefinition(
                context,
                "org.springframework.boot.autoconfigure.internalCachingMetadataReaderFactory",
                Object.class,
                created))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage(
                        "Directory-only candidate contains an unreviewed application factory bean: "
                            + "org.springframework.boot.autoconfigure."
                            + "internalCachingMetadataReaderFactory");
                assertThat(created).isFalse();
            });
    }

    @Test
    void rejectsAnApplicationFactoryBeanBeforeItCanConstructAHiddenScheduler() {
        HiddenScheduledFactoryBean.PRODUCT_CREATED.set(false);
        UnexpectedScheduler.CONSTRUCTED.set(false);
        UnexpectedScheduler.EXECUTED.set(false);
        candidatePhaseOneRunner()
            .withInitializer(context -> {
                RootBeanDefinition definition = new RootBeanDefinition(
                    HiddenScheduledFactoryBean.class);
                ((BeanDefinitionRegistry) context.getBeanFactory())
                    .registerBeanDefinition("hiddenScheduledFactory", definition);
            })
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage(
                        "Directory-only candidate contains an unreviewed application factory bean: "
                            + "hiddenScheduledFactory");
                assertThat(HiddenScheduledFactoryBean.PRODUCT_CREATED).isFalse();
                assertThat(UnexpectedScheduler.CONSTRUCTED).isFalse();
                assertThat(UnexpectedScheduler.EXECUTED).isFalse();
            });
    }

    @Test
    void rejectsASubclassMasqueradingAsTheAllowedScheduler() {
        MasqueradingDirectoryScheduler.EXECUTED.set(false);
        MasqueradingDirectoryScheduler.CONSTRUCTED.set(false);
        candidateIsolationRunner(MasqueradingSchedulerConfiguration.class)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage(
                        "Directory-only candidate contains an unreviewed application factory bean: "
                            + "legacyDirectoryProjectionScheduler");
                assertThat(MasqueradingDirectoryScheduler.CONSTRUCTED).isFalse();
                assertThat(MasqueradingDirectoryScheduler.EXECUTED).isFalse();
            });
    }

    @Test
    void rejectsCandidateIsolationCombinedWithProductionProfile() {
        contextRunner
            .withInitializer(context -> context.getEnvironment().setActiveProfiles(
                "main-directory-v82-candidate", "production"))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage(
                        "Directory-only candidate cannot use a production profile");
            });
    }

    @Test
    void rejectsCandidateAndProductionProfilesEvenWhenInventoryCheckIsDisabled() {
        contextRunner
            .withPropertyValues(
                "delivery.directory.projection.candidate-worker-isolation.enabled=false")
            .withInitializer(context -> context.getEnvironment().setActiveProfiles(
                "main-directory-v82-candidate", "production"))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage(
                        "Directory-only candidate cannot use a production profile");
            });
    }

    @Test
    void rejectsAForbiddenWorkerBeanBeforeItCanBeInstantiated() {
        contextRunner
            .withUserConfiguration(ForbiddenWorkerConfiguration.class)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage("Directory-only candidate contains a forbidden worker bean");
            });
    }

    @Test
    void protectsEveryDeclaredForbiddenWorkerAndExecutorName() {
        FORBIDDEN_BEAN_NAMES.forEach(beanName -> contextRunner
            .withBean(beanName, Object.class, () -> {
                throw new AssertionError("Forbidden bean must not be instantiated");
            })
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage("Directory-only candidate contains a forbidden worker bean");
            }));
    }

    @Test
    void rejectsIsolationPropertyWithoutCandidateProfile() {
        contextRunner
            .withInitializer(context -> context.getEnvironment().setActiveProfiles("test"))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage(
                        "Directory-only worker isolation requires its candidate profile");
            });
    }

    @Test
    void startsCandidatePhaseOneWithoutIsolationOrProjectionScheduler() {
        candidatePhaseOneRunner().run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context)
                .doesNotHaveBean(LegacyDirectoryProjectionScheduler.class);
        });
    }

    @Test
    void allowsTheReviewedPlatformContractOpenApiCustomizer() {
        candidatePhaseOneRunner()
            .withUserConfiguration(PlatformContractOpenApiConfiguration.class)
            .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void allowsTheReviewedProjectContractQueryOpenApiCustomizer() {
        candidatePhaseOneRunner()
            .withUserConfiguration(
                ProjectContractQueryOpenApiConfiguration.class
            )
            .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void allowsTheReviewedOpenApiFactoryMethodBeforeItsTargetTypeIsResolved() {
        candidatePhaseOneRunner()
            .withInitializer(context -> {
                BeanDefinitionRegistry registry = (BeanDefinitionRegistry) context
                    .getBeanFactory();
                context.getBeanFactory().registerSingleton(
                    "platformContractOpenApiConfiguration",
                    new PlatformContractOpenApiConfiguration());
                RootBeanDefinition customizer = new RootBeanDefinition();
                customizer.setFactoryBeanName("platformContractOpenApiConfiguration");
                customizer.setFactoryMethodName("platformContractOpenApiCustomizer");
                registry.registerBeanDefinition(
                    "platformContractOpenApiCustomizer",
                    customizer);
            })
            .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void rejectsAReviewedNameAndTypeFromAnUnreviewedFactoryOwner() {
        candidatePhaseOneRunner()
            .withInitializer(context -> {
                BeanDefinitionRegistry registry = (BeanDefinitionRegistry) context
                    .getBeanFactory();
                registry.registerBeanDefinition(
                    "platformContractOpenApiConfiguration",
                    new RootBeanDefinition(OpenApiCustomizerFactory.class));
                RootBeanDefinition customizer = new RootBeanDefinition();
                customizer.setTargetType(
                    org.springdoc.core.customizers.OpenApiCustomizer.class
                );
                customizer.setFactoryBeanName(
                    "platformContractOpenApiConfiguration"
                );
                customizer.setFactoryMethodName(
                    "platformContractOpenApiCustomizer"
                );
                registry.registerBeanDefinition(
                    "platformContractOpenApiCustomizer",
                    customizer
                );
            })
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage(
                        "Directory-only candidate contains an unreviewed "
                            + "application factory bean: "
                            + "platformContractOpenApiCustomizer"
                    );
            });
    }

    @Test
    void allowsTheExactIsolationConfigurationBeansAfterSpringInstantiatesThem() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.setActiveProfiles("main-directory-v82-candidate");
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        beanFactory.registerBeanDefinition(
            "mainDirectoryV82CandidateWorkerIsolationConfiguration",
            new RootBeanDefinition(
                MainDirectoryV82CandidateWorkerIsolationConfiguration.class));
        BeanFactoryPostProcessor verifier =
            MainDirectoryV82CandidateWorkerIsolationConfiguration
                .mainDirectoryV82CandidateWorkerIsolationVerifier(environment);
        registerInstantiatedIsolationConfigurationBean(
            beanFactory,
            "mainDirectoryV82CandidateWorkerIsolationVerifier",
            verifier);
        registerInstantiatedIsolationConfigurationBean(
            beanFactory,
            "mainDirectoryV82CandidateRuntimeBeanTypeVerifier",
            new Object());
        registerInstantiatedIsolationConfigurationBean(
            beanFactory,
            "mainDirectoryV82CandidateRuntimeIsolationVerifier",
            new Object());

        assertThatCode(() -> verifier.postProcessBeanFactory(beanFactory))
            .doesNotThrowAnyException();
    }

    private static void registerInstantiatedIsolationConfigurationBean(
        DefaultListableBeanFactory beanFactory,
        String beanName,
        Object singleton
    ) {
        RootBeanDefinition definition = new RootBeanDefinition();
        definition.setFactoryBeanName(
            "mainDirectoryV82CandidateWorkerIsolationConfiguration");
        definition.setFactoryMethodName(beanName);
        beanFactory.registerBeanDefinition(beanName, definition);
        beanFactory.registerSingleton(beanName, singleton);
    }

    @Test
    void rejectsForbiddenBeanInCandidateEvenWhenIsolationFlagIsFalse() {
        candidatePhaseOneRunner()
            .withBean("assetJobWorker", Object.class, Object::new)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage("Directory-only candidate contains a forbidden worker bean");
            });
    }

    @Test
    void rejectsRenamedForbiddenClassBeforeInstantiation() {
        candidatePhaseOneRunner()
            .withUserConfiguration(RenamedForbiddenWorkerConfiguration.class)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage(
                        "Directory-only candidate contains an unreviewed application factory bean: "
                            + "renamedPatrol");
            });
    }

    @Test
    void rejectsAForbiddenWorkerNameRegisteredAsAnAlias() {
        candidatePhaseOneRunner()
            .withUserConfiguration(AliasedForbiddenWorkerConfiguration.class)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasMessage("Directory-only candidate contains a forbidden worker bean");
            });
    }

    private static void registerSpringMetadataReaderFactoryDefinition(
        org.springframework.context.ConfigurableApplicationContext context,
        String beanName,
        Class<?> beanClass,
        AtomicBoolean created
    ) {
        RootBeanDefinition definition = (RootBeanDefinition) BeanDefinitionBuilder
            .rootBeanDefinition(ResolvableType.forClass(beanClass), () -> {
                created.set(true);
                return instantiate(beanClass);
            })
            .getBeanDefinition();
        definition.setLazyInit(true);
        ((BeanDefinitionRegistry) context.getBeanFactory()).registerBeanDefinition(
            beanName,
            definition);
    }

    private static Object instantiate(Class<?> beanClass) {
        try {
            var constructor = beanClass.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError("Expected constructible infrastructure bean", exception);
        }
    }

    private static Class<?> springSharedMetadataReaderFactoryBeanClass() {
        try {
            return Class.forName(
                "org.springframework.boot.autoconfigure."
                    + "SharedMetadataReaderFactoryContextInitializer$"
                    + "SharedMetadataReaderFactoryBean");
        } catch (ClassNotFoundException exception) {
            throw new AssertionError("Expected Spring Boot metadata reader factory", exception);
        }
    }

    private static ApplicationContextRunner candidatePhaseOneRunner() {
        return new ApplicationContextRunner()
            .withInitializer(context -> context.getEnvironment().setActiveProfiles(
                "main-directory-v82-candidate"))
            .withUserConfiguration(
                MainDirectoryV82CandidateWorkerIsolationConfiguration.class);
    }

    private static ApplicationContextRunner candidateIsolationRunner(
        Class<?> workerConfiguration
    ) {
        return candidatePhaseOneRunner()
            .withPropertyValues(
                "delivery.directory.projection.candidate-worker-isolation.enabled=true")
            .withUserConfiguration(workerConfiguration);
    }

    private static void runRuntimeVerifier(ApplicationRunner verifier) throws Exception {
        verifier.run(new DefaultApplicationArguments(new String[0]));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class AllowedSchedulingConfiguration {
    }

    static class OpenApiCustomizerFactory {

        org.springdoc.core.customizers.OpenApiCustomizer platformContractOpenApiCustomizer() {
            return openApi -> { };
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class UnexpectedSchedulerConfiguration {

        @Bean
        UnexpectedScheduler unexpectedScheduler() {
            return new UnexpectedScheduler();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class HiddenUnexpectedSchedulerConfiguration {

        @Bean
        Object hiddenUnexpectedScheduler() {
            return new UnexpectedScheduler();
        }
    }

    static class UnexpectedScheduler {

        private static final AtomicBoolean CONSTRUCTED = new AtomicBoolean();
        private static final AtomicBoolean EXECUTED = new AtomicBoolean();

        UnexpectedScheduler() {
            CONSTRUCTED.set(true);
        }

        @Scheduled(fixedDelay = 1, initialDelay = 0)
        void tick() {
            EXECUTED.set(true);
        }
    }

    static class HiddenScheduledFactoryBean implements FactoryBean<Object> {

        private static final AtomicBoolean PRODUCT_CREATED = new AtomicBoolean();

        @Override
        public Object getObject() {
            PRODUCT_CREATED.set(true);
            return new UnexpectedScheduler();
        }

        @Override
        public Class<?> getObjectType() {
            return Object.class;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class MasqueradingSchedulerConfiguration {

        @Bean("legacyDirectoryProjectionScheduler")
        LegacyDirectoryProjectionScheduler legacyDirectoryProjectionScheduler() {
            return new MasqueradingDirectoryScheduler();
        }
    }

    static class MasqueradingDirectoryScheduler extends LegacyDirectoryProjectionScheduler {

        private static final AtomicBoolean CONSTRUCTED = new AtomicBoolean();
        private static final AtomicBoolean EXECUTED = new AtomicBoolean();

        MasqueradingDirectoryScheduler() {
            super(mock(LegacyDirectoryProjectionJob.class));
            CONSTRUCTED.set(true);
        }

        @Override
        @Scheduled(fixedDelay = 1, initialDelay = 0)
        public void runScheduledBatch() {
            EXECUTED.set(true);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ForbiddenWorkerConfiguration {

        @Bean("assetNasScanPatrolWorker")
        Object forbiddenWorker() {
            throw new AssertionError("Forbidden worker must not be instantiated");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class RenamedForbiddenWorkerConfiguration {

        @Bean("renamedPatrol")
        AssetNasScanPatrolWorker renamedWorker() {
            throw new AssertionError("Forbidden worker must not be instantiated");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class AliasedForbiddenWorkerConfiguration {

        @Bean(name = {"safeWorkerName", "assetJobWorker"})
        Object aliasedForbiddenWorker() {
            throw new AssertionError("Forbidden alias must be rejected before instantiation");
        }
    }
}
