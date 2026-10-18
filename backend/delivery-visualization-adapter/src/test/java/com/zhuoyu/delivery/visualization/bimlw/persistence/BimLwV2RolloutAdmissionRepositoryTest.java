package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionDecision;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionFence;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.RetryTarget;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class BimLwV2RolloutAdmissionRepositoryTest {

    @Test
    void marksTheJdbcConstructorAsTheSpringInjectionPoint() throws Exception {
        assertThat(
            BimLwV2RolloutAdmissionRepository.class
                .getConstructor(NamedParameterJdbcTemplate.class)
                .isAnnotationPresent(Autowired.class)
        ).isTrue();
        assertThat(
            Modifier.isFinal(
                BimLwV2RolloutAdmissionRepository.class.getModifiers()
            )
        ).isFalse();
    }

    @Test
    void locksCohortProjectAndAdmissionInOneStableOrder() {
        FakeLedger ledger = new FakeLedger();
        var repository = new BimLwV2RolloutAdmissionRepository(
            ledger,
            () -> true
        );

        AdmissionSnapshot result = repository.lockAndEvaluate(
            target(),
            ledger.fence
        );

        assertThat(result.decision()).isEqualTo(AdmissionDecision.ADMITTED);
        assertThat(result.fence()).isEqualTo(ledger.fence);
        assertThat(ledger.operations).containsExactly(
            "locate",
            "cohort",
            "project",
            "admission"
        );
    }

    @Test
    void staleFenceFailsClosedEvenWhenTheRolloutWasPausedAndResumed() {
        FakeLedger ledger = new FakeLedger();
        var repository = new BimLwV2RolloutAdmissionRepository(
            ledger,
            () -> true
        );
        AdmissionFence stale = ledger.fence;
        ledger.fence = new AdmissionFence(11L, 7L, 4L, 9L, 21L, 6L);

        AdmissionSnapshot result = repository.lockAndEvaluate(target(), stale);

        assertThat(result.decision()).isEqualTo(AdmissionDecision.STALE_FENCE);
    }

    @Test
    void projectAllowlistVersionAlsoInvalidatesAnOldFence() {
        FakeLedger ledger = new FakeLedger();
        var repository = new BimLwV2RolloutAdmissionRepository(
            ledger,
            () -> true
        );
        AdmissionFence stale = ledger.fence;
        ledger.fence = new AdmissionFence(
            stale.cohortId(),
            stale.cohortVersion(),
            stale.cohortRowVersion(),
            stale.projectRowVersion() + 2L,
            stale.admissionId(),
            stale.admissionRowVersion()
        );

        AdmissionSnapshot result = repository.lockAndEvaluate(target(), stale);

        assertThat(result.decision()).isEqualTo(AdmissionDecision.STALE_FENCE);
    }

    @Test
    void refusesToReadAdmissionWithoutTheOwningTransaction() {
        var repository = new BimLwV2RolloutAdmissionRepository(
            new FakeLedger(),
            () -> false
        );

        assertThatThrownBy(() -> repository.lockAndEvaluate(target(), null))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("transaction");
    }

    private static RetryTarget target() {
        return new RetryTarget(
            31L,
            2L,
            41L,
            51L,
            61L,
            71L,
            81L,
            91L,
            "BIM_VIEW",
            "bim-lw-artifact-set/3",
            "worker-build-1",
            "converter-1",
            "a".repeat(64)
        );
    }

    private static final class FakeLedger
        implements BimLwV2RolloutAdmissionRepository.Ledger {

        private AdmissionFence fence = new AdmissionFence(
            11L,
            7L,
            3L,
            8L,
            21L,
            5L
        );
        private final List<String> operations = new ArrayList<>();

        @Override
        public BimLwV2RolloutAdmissionRepository.AdmissionLocation locate(
            RetryTarget target
        ) {
            operations.add("locate");
            return new BimLwV2RolloutAdmissionRepository.AdmissionLocation(
                fence.cohortId(),
                fence.admissionId()
            );
        }

        @Override
        public BimLwV2RolloutAdmissionRepository.CohortState lockCohort(
            long cohortId
        ) {
            operations.add("cohort");
            return new BimLwV2RolloutAdmissionRepository.CohortState(
                cohortId,
                fence.cohortVersion(),
                fence.cohortRowVersion(),
                "PILOT_2",
                "APPROVED"
            );
        }

        @Override
        public BimLwV2RolloutAdmissionRepository.ProjectState lockProject(
            long cohortId,
            long cohortVersion,
            long projectId
        ) {
            operations.add("project");
            return new BimLwV2RolloutAdmissionRepository.ProjectState(
                cohortId,
                cohortVersion,
                projectId,
                fence.projectRowVersion(),
                "ALLOWED"
            );
        }

        @Override
        public BimLwV2RolloutAdmissionRepository.AdmissionState lockAdmission(
            long admissionId
        ) {
            operations.add("admission");
            RetryTarget target = target();
            return new BimLwV2RolloutAdmissionRepository.AdmissionState(
                admissionId,
                fence.admissionRowVersion(),
                fence.cohortId(),
                fence.cohortVersion(),
                "APPROVED",
                target
            );
        }
    }
}
