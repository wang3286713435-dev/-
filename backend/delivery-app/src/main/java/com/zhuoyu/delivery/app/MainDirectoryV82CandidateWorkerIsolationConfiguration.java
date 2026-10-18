package com.zhuoyu.delivery.app;

import com.zhuoyu.delivery.datasteward.directory.LegacyDirectoryProjectionScheduler;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.support.ScheduledMethodRunnable;
import org.springframework.util.ClassUtils;

@Configuration(proxyBeanMethods = false)
public class MainDirectoryV82CandidateWorkerIsolationConfiguration {

    static final String CANDIDATE_PROFILE = "main-directory-v82-candidate";
    static final String VERIFIED_MARKER =
        "MAIN_DIRECTORY_V82_DIRECTORY_ONLY_PROFILE_VERIFIED";
    private static final Set<String> FORBIDDEN_PRODUCTION_PROFILES = Set.of(
        "prod", "production", "preprod");
    private static final Set<String> FORBIDDEN_BEAN_NAMES = Set.of(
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
    private static final Set<String> FORBIDDEN_BEAN_CLASS_NAMES = Set.of(
        "com.zhuoyu.delivery.datasteward.asset.application.AssetJobWorker",
        "com.zhuoyu.delivery.datasteward.asset.application.AssetNasScanPatrolWorker",
        "com.zhuoyu.delivery.datasteward.storage.StorageObjectificationQueueWorker",
        "com.zhuoyu.delivery.datasteward.storage.StorageObjectificationAutopilotScheduler",
        "com.zhuoyu.delivery.datasteward.storage.StorageObjectificationAutopilotScanListener",
        "com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageRelocationAmbiguityScanListener",
        "com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageRelocationAsyncConfiguration",
        "com.zhuoyu.delivery.datasteward.notification.DataStewardNotificationScheduler",
        "com.zhuoyu.delivery.collaboration.modelupload.application.ExpiredModelUploadCleanupWorker",
        "com.zhuoyu.delivery.collaboration.messaging.MessageNotificationDeliveryWorker",
        "com.zhuoyu.delivery.visualization.orchestration.BlenderConversionWorker"
    );
    private static final String DIRECTORY_PROJECTION_BEAN_NAME =
        "legacyDirectoryProjectionScheduler";
    private static final Set<String> CANDIDATE_ISOLATION_FACTORY_BEAN_NAMES = Set.of(
        "mainDirectoryV82CandidateWorkerIsolationVerifier",
        "mainDirectoryV82CandidateRuntimeBeanTypeVerifier",
        "mainDirectoryV82CandidateRuntimeIsolationVerifier");
    private static final String APPLICATION_PACKAGE_PREFIX = "com.zhuoyu.delivery.";
    private static final Map<String, ReviewedApplicationFactoryBean>
        REVIEWED_APPLICATION_FACTORY_BEANS = Map.ofEntries(
        Map.entry(
            "platformContractOpenApiCustomizer",
            reviewedFactory(
                "org.springdoc.core.customizers.OpenApiCustomizer",
                "com.zhuoyu.delivery.PlatformContractOpenApiConfiguration")),
        Map.entry(
            "unifiedFileContractOpenApiCustomizer",
            reviewedFactory(
                "org.springdoc.core.customizers.OpenApiCustomizer",
                "com.zhuoyu.delivery.UnifiedFileContractOpenApiConfiguration")),
        Map.entry(
            "projectContractQueryOpenApiCustomizer",
            reviewedFactory(
                "org.springdoc.core.customizers.OpenApiCustomizer",
                "com.zhuoyu.delivery.ProjectContractQueryOpenApiConfiguration")),
        Map.entry(
            "mobileSecurityFilterChain",
            reviewedFactory(
                "org.springframework.security.web.SecurityFilterChain",
                "com.zhuoyu.delivery.mobile.config.MobileSecurityConfiguration")),
        Map.entry(
            "mobileAccessTokenFilterServletRegistration",
            reviewedFactory(
                "org.springframework.boot.web.servlet.FilterRegistrationBean",
                "com.zhuoyu.delivery.mobile.config.MobileSecurityConfiguration")),
        Map.entry(
            "jwtAuthenticationFilterServletRegistration",
            reviewedFactory(
                "org.springframework.boot.web.servlet.FilterRegistrationBean",
                "com.zhuoyu.delivery.mobile.config.MobileSecurityConfiguration")),
        Map.entry(
            "securityFilterChain",
            reviewedFactory(
                "org.springframework.security.web.SecurityFilterChain",
                "com.zhuoyu.delivery.core.config.SecurityConfig")),
        Map.entry(
            "passwordEncoder",
            reviewedFactory(
                "org.springframework.security.crypto.password.PasswordEncoder",
                "com.zhuoyu.delivery.core.config.SecurityConfig")),
        Map.entry(
            "corsConfigurationSource",
            reviewedFactory(
                "org.springframework.web.cors.CorsConfigurationSource",
                "com.zhuoyu.delivery.core.config.SecurityConfig")),
        Map.entry(
            "collaborationClock",
            reviewedFactory(
                "java.time.Clock",
                "com.zhuoyu.delivery.collaboration.config.CollaborationConfiguration")),
        Map.entry(
            "providerSubjectHasher",
            reviewedFactory(
                "com.zhuoyu.delivery.collaboration.identity.ProviderSubjectHasher",
                "com.zhuoyu.delivery.collaboration.config.CollaborationConfiguration"))
    );
    private static final Map<String, String> REVIEWED_INFRASTRUCTURE_INSTANCE_SUPPLIERS = Map.of(
        "org.springframework.boot.autoconfigure.internalCachingMetadataReaderFactory",
        "org.springframework.boot.autoconfigure.SharedMetadataReaderFactoryContextInitializer$"
            + "SharedMetadataReaderFactoryBean"
    );

    private static final Logger log = LoggerFactory.getLogger(
        MainDirectoryV82CandidateWorkerIsolationConfiguration.class);

    @Bean
    static BeanFactoryPostProcessor mainDirectoryV82CandidateWorkerIsolationVerifier(
        ConfigurableEnvironment environment
    ) {
        return beanFactory -> {
            boolean candidateProfileActive = Arrays.stream(
                environment.getActiveProfiles()).anyMatch(CANDIDATE_PROFILE::equals);
            boolean productionProfileActive = Arrays.stream(
                environment.getActiveProfiles())
                .anyMatch(FORBIDDEN_PRODUCTION_PROFILES::contains);
            if (candidateProfileActive && productionProfileActive) {
                throw new IllegalStateException(
                    "Directory-only candidate cannot use a production profile");
            }
            boolean isolationEnabled = environment.getProperty(
                "delivery.directory.projection.candidate-worker-isolation.enabled",
                Boolean.class,
                false);
            if (isolationEnabled && !candidateProfileActive) {
                throw new IllegalStateException(
                    "Directory-only worker isolation requires its candidate profile");
            }
            if (!candidateProfileActive) {
                return;
            }
            if (containsForbiddenBeanNameOrAlias(beanFactory)) {
                throw new IllegalStateException(
                    "Directory-only candidate contains a forbidden worker bean");
            }
            String unreviewedFactoryBean = findUnreviewedApplicationFactoryBean(beanFactory);
            if (unreviewedFactoryBean != null) {
                throw new IllegalStateException(
                    "Directory-only candidate contains an unreviewed application factory bean: "
                        + unreviewedFactoryBean);
            }
            String[] schedulers = beanFactory.getBeanNamesForType(
                LegacyDirectoryProjectionScheduler.class, false, false);
            int expectedSchedulerCount = isolationEnabled ? 1 : 0;
            if (schedulers.length != expectedSchedulerCount) {
                throw new IllegalStateException(
                    "Directory-only candidate has an invalid projection scheduler count");
            }
            if (isolationEnabled && !hasExactProjectionBeanDefinition(beanFactory)) {
                throw new IllegalStateException(
                    "Directory-only candidate has an invalid projection scheduler definition");
            }
            if (containsForbiddenBean(beanFactory)) {
                throw new IllegalStateException(
                    "Directory-only candidate contains a forbidden worker bean");
            }
            List<DeclaredScheduledTask> declaredTasks = declaredScheduledTasks(beanFactory);
            if (declaredTasks.size() != expectedSchedulerCount
                || declaredTasks.stream().anyMatch(
                    task -> !isDirectoryProjectionTask(task))) {
                throw new IllegalStateException(
                    "Directory-only candidate has an invalid declared scheduled task inventory");
            }
        };
    }

    @Bean
    static BeanPostProcessor mainDirectoryV82CandidateRuntimeBeanTypeVerifier(
        ConfigurableEnvironment environment
    ) {
        boolean candidateProfileActive = Arrays.stream(
            environment.getActiveProfiles()).anyMatch(CANDIDATE_PROFILE::equals);
        boolean isolationEnabled = environment.getProperty(
            "delivery.directory.projection.candidate-worker-isolation.enabled",
            Boolean.class,
            false);
        return new CandidateScheduledBeanTypeVerifier(
            candidateProfileActive,
            isolationEnabled);
    }

    @Bean
    static ApplicationRunner mainDirectoryV82CandidateRuntimeIsolationVerifier(
        ConfigurableEnvironment environment,
        ObjectProvider<ScheduledTaskHolder> scheduledTaskHolders
    ) {
        return arguments -> {
            boolean candidateProfileActive = Arrays.stream(
                environment.getActiveProfiles()).anyMatch(CANDIDATE_PROFILE::equals);
            if (!candidateProfileActive) {
                return;
            }
            boolean isolationEnabled = environment.getProperty(
                "delivery.directory.projection.candidate-worker-isolation.enabled",
                Boolean.class,
                false);
            Set<ScheduledTask> scheduledTasks = new HashSet<>();
            scheduledTaskHolders.orderedStream()
                .forEach(holder -> scheduledTasks.addAll(holder.getScheduledTasks()));
            int expectedTaskCount = isolationEnabled ? 1 : 0;
            if (scheduledTasks.size() != expectedTaskCount
                || scheduledTasks.stream().anyMatch(task -> !isDirectoryProjectionTask(task))) {
                throw new IllegalStateException(
                    "Directory-only candidate has an invalid runtime scheduled task inventory");
            }
            if (isolationEnabled) {
                log.info(VERIFIED_MARKER);
            }
        };
    }

    private static boolean isDirectoryProjectionTask(ScheduledTask scheduledTask) {
        Runnable runnable = scheduledTask.getTask().getRunnable();
        return runnable instanceof ScheduledMethodRunnable scheduledMethod
            && ClassUtils.getUserClass(scheduledMethod.getTarget()).equals(
                LegacyDirectoryProjectionScheduler.class)
            && isExactDirectoryProjectionMethod(scheduledMethod.getMethod());
    }

    private static boolean isDirectoryProjectionTask(
        DeclaredScheduledTask scheduledTask
    ) {
        return DIRECTORY_PROJECTION_BEAN_NAME.equals(scheduledTask.beanName())
            && scheduledTask.beanType().equals(LegacyDirectoryProjectionScheduler.class)
            && isExactDirectoryProjectionMethod(scheduledTask.method());
    }

    private static boolean isExactDirectoryProjectionMethod(Method method) {
        return method.getDeclaringClass().equals(LegacyDirectoryProjectionScheduler.class)
            && "runScheduledBatch".equals(method.getName())
            && method.getParameterCount() == 0
            && method.getReturnType().equals(Void.TYPE);
    }

    private static List<DeclaredScheduledTask> declaredScheduledTasks(
        ConfigurableListableBeanFactory beanFactory
    ) {
        return Arrays.stream(beanFactory.getBeanDefinitionNames())
            .flatMap(beanName -> {
                Class<?> beanType = beanFactory.getType(beanName, false);
                if (beanType == null) {
                    return java.util.stream.Stream.empty();
                }
                Class<?> userType = ClassUtils.getUserClass(beanType);
                return declaredScheduledTasks(beanName, userType).stream();
            })
            .toList();
    }

    private static boolean containsForbiddenBean(
        ConfigurableListableBeanFactory beanFactory
    ) {
        return Arrays.stream(beanFactory.getBeanDefinitionNames()).anyMatch(beanName -> {
            if (FORBIDDEN_BEAN_NAMES.contains(beanName)
                || Arrays.stream(beanFactory.getAliases(beanName))
                    .anyMatch(FORBIDDEN_BEAN_NAMES::contains)) {
                return true;
            }
            Class<?> beanType = beanFactory.getType(beanName, false);
            return beanType != null
                && FORBIDDEN_BEAN_CLASS_NAMES.contains(beanType.getName());
        });
    }

    private static boolean containsForbiddenBeanNameOrAlias(
        ConfigurableListableBeanFactory beanFactory
    ) {
        return Arrays.stream(beanFactory.getBeanDefinitionNames()).anyMatch(beanName ->
            FORBIDDEN_BEAN_NAMES.contains(beanName)
                || Arrays.stream(beanFactory.getAliases(beanName))
                    .anyMatch(FORBIDDEN_BEAN_NAMES::contains));
    }

    private static boolean hasExactProjectionBeanDefinition(
        ConfigurableListableBeanFactory beanFactory
    ) {
        if (!beanFactory.containsBeanDefinition(DIRECTORY_PROJECTION_BEAN_NAME)) {
            return false;
        }
        BeanDefinition definition = beanFactory.getBeanDefinition(
            DIRECTORY_PROJECTION_BEAN_NAME);
        Class<?> beanType = beanFactory.getType(DIRECTORY_PROJECTION_BEAN_NAME, false);
        return beanType != null
            && beanType.equals(LegacyDirectoryProjectionScheduler.class)
            && LegacyDirectoryProjectionScheduler.class.getName().equals(
                definition.getBeanClassName())
            && definition.getFactoryBeanName() == null
            && definition.getFactoryMethodName() == null
            && (!(definition instanceof AbstractBeanDefinition abstractDefinition)
                || abstractDefinition.getInstanceSupplier() == null);
    }

    private static String findUnreviewedApplicationFactoryBean(
        ConfigurableListableBeanFactory beanFactory
    ) {
        return Arrays.stream(beanFactory.getBeanDefinitionNames())
            .filter(beanName -> isUnreviewedApplicationFactoryBean(
                beanName,
                beanFactory))
            .findFirst()
            .orElse(null);
    }

    private static boolean isUnreviewedApplicationFactoryBean(
        String beanName,
        ConfigurableListableBeanFactory beanFactory
    ) {
        BeanDefinition definition = beanFactory.getBeanDefinition(beanName);
        if (isExactCandidateIsolationFactoryMethod(
            beanName,
            definition,
            beanFactory)) {
            return false;
        }
        if (isApplicationFactoryMethod(definition, beanFactory)) {
            ReviewedApplicationFactoryBean reviewed =
                REVIEWED_APPLICATION_FACTORY_BEANS.get(beanName);
            Class<?> declaredType = definition.getResolvableType().resolve();
            if (declaredType == null) {
                declaredType = beanFactory.getType(beanName, false);
            }
            return reviewed == null
                || declaredType == null
                || !declaredType.getName().equals(reviewed.beanTypeName())
                || !beanName.equals(definition.getFactoryMethodName())
                || !reviewed.ownerTypeName().equals(
                    factoryOwnerTypeName(definition, beanFactory));
        }
        if (definition instanceof AbstractBeanDefinition abstractDefinition
            && abstractDefinition.getInstanceSupplier() != null) {
            return !isReviewedInfrastructureInstanceSupplier(
                beanName,
                definition);
        }
        Class<?> factoryBeanType = resolveDefinitionType(definition, beanFactory);
        return factoryBeanType != null
            && FactoryBean.class.isAssignableFrom(factoryBeanType)
            && isApplicationType(factoryBeanType);
    }

    private static boolean isExactCandidateIsolationFactoryMethod(
        String beanName,
        BeanDefinition definition,
        ConfigurableListableBeanFactory beanFactory
    ) {
        if (!CANDIDATE_ISOLATION_FACTORY_BEAN_NAMES.contains(beanName)
            || !beanName.equals(definition.getFactoryMethodName())) {
            return false;
        }
        String factoryBeanName = definition.getFactoryBeanName();
        if (factoryBeanName != null) {
            Class<?> factoryType = beanFactory.getType(factoryBeanName, false);
            return factoryType != null
                && ClassUtils.getUserClass(factoryType).equals(
                    MainDirectoryV82CandidateWorkerIsolationConfiguration.class);
        }
        return MainDirectoryV82CandidateWorkerIsolationConfiguration.class
            .getName().equals(definition.getBeanClassName());
    }

    private static boolean isReviewedInfrastructureInstanceSupplier(
        String beanName,
        BeanDefinition definition
    ) {
        String reviewedType = REVIEWED_INFRASTRUCTURE_INSTANCE_SUPPLIERS.get(beanName);
        Class<?> declaredType = definition.getResolvableType().resolve();
        return reviewedType != null
            && declaredType != null
            && declaredType.getName().equals(reviewedType)
            && definition.getFactoryBeanName() == null
            && definition.getFactoryMethodName() == null;
    }

    private static Class<?> resolveDefinitionType(
        BeanDefinition definition,
        ConfigurableListableBeanFactory beanFactory
    ) {
        if (definition instanceof AbstractBeanDefinition abstractDefinition
            && abstractDefinition.hasBeanClass()) {
            return abstractDefinition.getBeanClass();
        }
        String beanClassName = definition.getBeanClassName();
        return beanClassName == null
            ? null
            : ClassUtils.resolveClassName(
                beanClassName,
                beanFactory.getBeanClassLoader());
    }

    private static boolean isApplicationFactoryMethod(
        BeanDefinition definition,
        ConfigurableListableBeanFactory beanFactory
    ) {
        if (definition.getFactoryMethodName() == null) {
            return false;
        }
        String factoryBeanName = definition.getFactoryBeanName();
        if (factoryBeanName != null) {
            return isApplicationType(beanFactory.getType(factoryBeanName, false));
        }
        String factoryClassName = definition.getBeanClassName();
        return factoryClassName != null
            && factoryClassName.startsWith(APPLICATION_PACKAGE_PREFIX);
    }

    private static String factoryOwnerTypeName(
        BeanDefinition definition,
        ConfigurableListableBeanFactory beanFactory
    ) {
        String factoryBeanName = definition.getFactoryBeanName();
        if (factoryBeanName == null) {
            return definition.getBeanClassName();
        }
        Class<?> factoryType = beanFactory.getType(factoryBeanName, false);
        return factoryType == null
            ? null
            : ClassUtils.getUserClass(factoryType).getName();
    }

    private static ReviewedApplicationFactoryBean reviewedFactory(
        String beanTypeName,
        String ownerTypeName
    ) {
        return new ReviewedApplicationFactoryBean(
            beanTypeName,
            ownerTypeName
        );
    }

    private static boolean isApplicationType(Class<?> beanType) {
        return beanType != null
            && ClassUtils.getUserClass(beanType).getName()
                .startsWith(APPLICATION_PACKAGE_PREFIX);
    }

    private static final class CandidateScheduledBeanTypeVerifier
        implements BeanPostProcessor, PriorityOrdered {

        private final boolean candidateProfileActive;
        private final boolean isolationEnabled;

        private CandidateScheduledBeanTypeVerifier(
            boolean candidateProfileActive,
            boolean isolationEnabled
        ) {
            this.candidateProfileActive = candidateProfileActive;
            this.isolationEnabled = isolationEnabled;
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }

        @Override
        public Object postProcessBeforeInitialization(Object bean, String beanName) {
            if (!candidateProfileActive) {
                return bean;
            }
            Class<?> userType = ClassUtils.getUserClass(bean);
            List<DeclaredScheduledTask> scheduledTasks = declaredScheduledTasks(
                beanName,
                userType);
            if (!scheduledTasks.isEmpty()
                && (!isolationEnabled
                    || scheduledTasks.size() != 1
                    || scheduledTasks.stream().anyMatch(
                        task -> !isDirectoryProjectionTask(task)))) {
                throw new IllegalStateException(
                    "Directory-only candidate has an invalid runtime bean scheduled task inventory");
            }
            return bean;
        }
    }

    private static List<DeclaredScheduledTask> declaredScheduledTasks(
        String beanName,
        Class<?> beanType
    ) {
        Map<Method, Set<Scheduled>> methods = MethodIntrospector.selectMethods(
            beanType,
            (MethodIntrospector.MetadataLookup<Set<Scheduled>>) method -> {
                Set<Scheduled> schedules = AnnotatedElementUtils
                    .getMergedRepeatableAnnotations(method, Scheduled.class);
                return schedules.isEmpty() ? null : schedules;
            });
        return methods.entrySet().stream().flatMap(entry ->
            entry.getValue().stream().map(schedule ->
                new DeclaredScheduledTask(beanName, beanType, entry.getKey())))
            .toList();
    }

    private record DeclaredScheduledTask(
        String beanName,
        Class<?> beanType,
        Method method
    ) {
    }

    private record ReviewedApplicationFactoryBean(
        String beanTypeName,
        String ownerTypeName
    ) {
    }
}
