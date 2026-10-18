package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContextRepository;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;

class BimLwV2SpringRepositoryContractTest {

    private static final List<Class<?>> REPOSITORIES = List.of(
        BimLwV2AttemptClaimRepository.class,
        BimLwV2AttemptContextRepository.class,
        BimLwV2AttemptLifecycleRepository.class,
        BimLwV2PublicationPreparationRepository.class,
        BimLwV2PublicationRecoveryRepository.class,
        BimLwV2PublicationRepository.class,
        BimLwV2RolloutAdmissionRepository.class
    );

    @Test
    void everyBimLwRepositoryHasOneUnambiguousProxyableInjectionPath() {
        REPOSITORIES.forEach(type -> {
            assertThat(type.isAnnotationPresent(Repository.class))
                .as("%s is a Spring repository", type.getSimpleName())
                .isTrue();
            assertThat(Modifier.isFinal(type.getModifiers()))
                .as("%s remains proxyable", type.getSimpleName())
                .isFalse();

            Constructor<?>[] constructors = type.getDeclaredConstructors();
            long explicitInjectionPoints = List.of(constructors).stream()
                .filter(constructor -> constructor.isAnnotationPresent(
                    Autowired.class
                ))
                .count();
            if (constructors.length == 1) {
                assertThat(explicitInjectionPoints)
                    .as("%s single-constructor injection", type.getSimpleName())
                    .isIn(0L, 1L);
            } else {
                assertThat(explicitInjectionPoints)
                    .as("%s selects exactly one constructor", type.getSimpleName())
                    .isEqualTo(1L);
            }
        });
    }
}
