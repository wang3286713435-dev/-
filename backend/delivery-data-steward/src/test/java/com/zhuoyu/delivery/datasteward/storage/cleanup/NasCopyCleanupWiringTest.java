package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class NasCopyCleanupWiringTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
        .withUserConfiguration(NasCopyCleanupApplicationService.class, NasCopyCleanupController.class, NasCopyCleanupCacheFilter.class)
        .withBean(NasCopyCleanupProperties.class, NasCopyCleanupProperties::new)
        .withBean(NamedParameterJdbcTemplate.class, () -> new NamedParameterJdbcTemplate(mock(DataSource.class)))
        .withBean(SecurityPrincipalAccessor.class, () -> mock(SecurityPrincipalAccessor.class))
        .withBean(SystemRoleApplicationService.class, () -> mock(SystemRoleApplicationService.class))
        .withBean(ProjectAccessApplicationService.class, () -> mock(ProjectAccessApplicationService.class))
        .withBean(AuthorizationMutationLockService.class, () -> mock(AuthorizationMutationLockService.class))
        .withBean(NasGenerationContentSafetyVerifier.class, () -> mock(NasGenerationContentSafetyVerifier.class))
        .withBean(com.zhuoyu.delivery.datasteward.nas.intake.content.NasIntakeScannerProperties.class,
            com.zhuoyu.delivery.datasteward.nas.intake.content.NasIntakeScannerProperties::new)
        .withBean(NasCopyCleanupObjectPort.class, () -> mock(NasCopyCleanupObjectPort.class))
        .withBean(AuditLogApplicationService.class, () -> mock(AuditLogApplicationService.class))
        .withBean(FileWorkGate.class, () -> new FileWorkGate(FileWorkGate.Mode.OPEN));

    @Test void explicitlyEnabledApplicationComposesWithoutAnUnrelatedGlobalClockBean() {
        context.withPropertyValues("delivery.storage.nas-copy-cleanup.enabled=true").run(c -> {
            assertThat(c).hasNotFailed().hasSingleBean(NasCopyCleanupApplicationService.class)
                .hasSingleBean(NasCopyCleanupController.class).hasSingleBean(FileWorkGate.class);
        });
    }

    @Test void defaultOffAndWorkerGatewayNeverExposeTheCleanupEntry() {
        context.run(c -> assertThat(c).hasNotFailed().doesNotHaveBean(NasCopyCleanupApplicationService.class)
            .doesNotHaveBean(NasCopyCleanupController.class).doesNotHaveBean(NasCopyCleanupCacheFilter.class));
        context.withPropertyValues("delivery.storage.nas-copy-cleanup.enabled=true", "spring.profiles.active=bim-worker-gateway")
            .run(c -> assertThat(c).hasNotFailed().doesNotHaveBean(NasCopyCleanupApplicationService.class)
                .doesNotHaveBean(NasCopyCleanupController.class).doesNotHaveBean(NasCopyCleanupCacheFilter.class));
    }
}
