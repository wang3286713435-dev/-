package com.zhuoyu.delivery.datasteward;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.datasteward.asset.application.AssetJobWorker;
import com.zhuoyu.delivery.datasteward.asset.application.AssetNasScanPatrolWorker;
import com.zhuoyu.delivery.datasteward.notification.DataStewardNotificationApplicationService;
import com.zhuoyu.delivery.datasteward.notification.DataStewardNotificationScheduler;
import com.zhuoyu.delivery.datasteward.storage.StorageObjectificationAutopilotScanListener;
import com.zhuoyu.delivery.datasteward.storage.StorageObjectificationAutopilotScheduler;
import com.zhuoyu.delivery.datasteward.storage.StorageObjectificationQueueWorker;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageRelocationAmbiguityScanListener;
import java.lang.reflect.Method;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;

class CandidateDirectoryWorkerProfileTest {

    @Test
    void excludesNasPatrolWorkerFromDirectoryOnlyCandidate() {
        assertProfileExcludesCandidate(AssetNasScanPatrolWorker.class);
    }

    @Test
    void excludesObjectificationScanListenerFromDirectoryOnlyCandidate() {
        assertProfileExcludesCandidate(
            StorageObjectificationAutopilotScanListener.class);
    }

    @Test
    void excludesPropertyGatedWorkersFromDirectoryOnlyCandidate() {
        assertProfileExcludesCandidate(AssetJobWorker.class);
        assertProfileExcludesCandidate(StorageObjectificationQueueWorker.class);
        assertProfileExcludesCandidate(StorageObjectificationAutopilotScheduler.class);
    }

    @Test
    void excludesRelocationListenerAndExecutorConfigurationTogether() throws Exception {
        assertProfileExcludesCandidate(StorageRelocationAmbiguityScanListener.class);
        assertProfileExcludesCandidate(Class.forName(
            "com.zhuoyu.delivery.datasteward.storage.reconciliation."
                + "StorageRelocationAsyncConfiguration"));
    }

    @Test
    void keepsNotificationServiceButMovesItsScheduleToAnExcludedBean() throws Exception {
        Method serviceMethod = DataStewardNotificationApplicationService.class
            .getDeclaredMethod("scheduledRefresh");
        assertThat(serviceMethod.getAnnotation(Scheduled.class)).isNull();

        Class<?> schedulerType = Class.forName(
            "com.zhuoyu.delivery.datasteward.notification."
                + "DataStewardNotificationScheduler");
        assertProfileExcludesCandidate(schedulerType);
        assertThat(schedulerType.getDeclaredMethod("scheduledRefresh")
            .getAnnotation(Scheduled.class)).isNotNull();
    }

    @Test
    void registersNotificationSchedulerNormallyButNotInDirectoryCandidate() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(DataStewardNotificationApplicationService.class,
                () -> mock(DataStewardNotificationApplicationService.class))
            .withUserConfiguration(DataStewardNotificationScheduler.class);

        runner.run(context -> assertThat(context)
            .hasSingleBean(DataStewardNotificationScheduler.class));
        runner
            .withInitializer(context -> context.getEnvironment().setActiveProfiles(
                "main-directory-v82-candidate"))
            .run(context -> assertThat(context)
                .doesNotHaveBean(DataStewardNotificationScheduler.class));
    }

    private static void assertProfileExcludesCandidate(Class<?> beanType) {
        Profile profile = beanType.getAnnotation(Profile.class);
        assertThat(profile).isNotNull();
        assertThat(Arrays.asList(profile.value()))
            .contains("!main-directory-v82-candidate");
    }
}
