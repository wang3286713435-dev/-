package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

class FileDeliveryCacheWorkerSpringWiringTest {

    @Test
    void productionConstructorIsUnambiguousWhenWorkerIsEnabled() {
        try (AnnotationConfigApplicationContext context =
                 new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                "file-delivery-worker-test",
                Map.of("delivery.file-delivery.worker-enabled", "true")
            ));
            context.registerBean(FileDeliveryCacheStore.class,
                () -> mock(FileDeliveryCacheStore.class));
            context.registerBean(CloudCacheGateway.class,
                () -> mock(CloudCacheGateway.class));
            context.registerBean(FileDeliverySourceGrantService.class,
                () -> mock(FileDeliverySourceGrantService.class));
            context.registerBean(ObjectificationReadPort.class,
                () -> mock(ObjectificationReadPort.class));
            context.registerBean(FileDeliveryProperties.class, FileDeliveryProperties::new);
            context.registerBean(FileDeliveryCompletionService.class,
                () -> mock(FileDeliveryCompletionService.class));
            context.register(FileDeliveryCacheWorker.class);

            assertThatCode(context::refresh).doesNotThrowAnyException();
        }
    }
}
