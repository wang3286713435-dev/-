package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class FileDeliverySpringConstructorContractTest {

    @Test
    void servicesWithTestClockConstructorsDeclareOneProductionInjectionPoint() {
        assertSingleInjectionPoint(FileShareApplicationService.class);
        assertSingleInjectionPoint(FileDeliveryQuotaService.class);
        assertSingleInjectionPoint(FileDeliveryCompletionService.class);
        assertSingleInjectionPoint(FileSharePreparationDeadlineScheduler.class);
    }

    private static void assertSingleInjectionPoint(Class<?> type) {
        assertThat(type.getDeclaredConstructors())
            .filteredOn(constructor -> constructor.isAnnotationPresent(Autowired.class))
            .hasSize(1)
            .allMatch(constructor -> Modifier.isPublic(constructor.getModifiers()));
    }
}
