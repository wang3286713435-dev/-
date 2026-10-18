package com.zhuoyu.delivery.datasteward.filetask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;

class FileTaskWorkerSchedulerTest {

    @Test
    void optInSchedulerDrivesMaintenanceAndEveryTaskType() throws Exception {
        ConditionalOnProperty condition = FileTaskWorkerScheduler.class
            .getAnnotation(ConditionalOnProperty.class);
        Method tick = FileTaskWorkerScheduler.class.getDeclaredMethod("tick");

        assertThat(condition).isNotNull();
        assertThat(condition.prefix()).isEqualTo("delivery.file-task");
        assertThat(condition.name()).containsExactly("worker-enabled");
        assertThat(condition.matchIfMissing()).isFalse();
        assertThat(tick.getAnnotation(Scheduled.class).fixedDelayString())
            .isEqualTo("${delivery.file-task.poll-delay-ms:1000}");

        FileTaskWorkerBoundary worker = mock(FileTaskWorkerBoundary.class);
        new FileTaskWorkerScheduler(worker).tick();

        InOrder order = inOrder(worker);
        order.verify(worker).runMaintenance(100);
        order.verify(worker).runNextDirectoryCopy(startsWith("file-task:"));
        order.verify(worker).runNextBatch(startsWith("file-task:"));
        order.verify(worker).runNextZip(startsWith("file-task:"));
    }
}
