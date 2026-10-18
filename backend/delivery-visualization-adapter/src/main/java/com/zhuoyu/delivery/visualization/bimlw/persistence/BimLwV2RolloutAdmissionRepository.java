package com.zhuoyu.delivery.visualization.bimlw.persistence;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionDecision;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionFence;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.RetryTarget;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Locks one rollout in cohort -> project -> admission order and verifies its
 * complete canonical and desired-target identity.
 */
@Repository
public class BimLwV2RolloutAdmissionRepository
    implements BimLwV2RetryAdmissionPort {

    private final Ledger ledger;
    private final TransactionProbe transactions;

    @Autowired
    public BimLwV2RolloutAdmissionRepository(
        NamedParameterJdbcTemplate jdbcTemplate
    ) {
        this(
            new JdbcLedger(jdbcTemplate),
            TransactionSynchronizationManager::isActualTransactionActive
        );
    }

    BimLwV2RolloutAdmissionRepository(
        Ledger ledger,
        TransactionProbe transactions
    ) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
    }

    @Override
    public AdmissionSnapshot lockAndEvaluate(
        RetryTarget target,
        AdmissionFence expectedFence
    ) {
        RetryTarget safe = Objects.requireNonNull(target, "target");
        if (!transactions.active()) {
            throw new IllegalStateException(
                "BIM-LW rollout admission requires an active transaction"
            );
        }
        AdmissionLocation location = ledger.locate(safe);
        if (location == null) {
            return AdmissionSnapshot.rejected(AdmissionDecision.NOT_IN_COHORT);
        }

        CohortState cohort = ledger.lockCohort(location.cohortId());
        if (cohort == null || cohort.cohortId() != location.cohortId()) {
            return AdmissionSnapshot.rejected(AdmissionDecision.NOT_IN_COHORT);
        }
        ProjectState project = ledger.lockProject(
            cohort.cohortId(),
            cohort.cohortVersion(),
            safe.projectId()
        );
        AdmissionState admission = ledger.lockAdmission(location.admissionId());
        if (project == null || admission == null) {
            return AdmissionSnapshot.rejected(AdmissionDecision.NOT_IN_COHORT);
        }

        AdmissionFence currentFence = new AdmissionFence(
            cohort.cohortId(),
            cohort.cohortVersion(),
            cohort.rowVersion(),
            project.rowVersion(),
            admission.admissionId(),
            admission.rowVersion()
        );
        if (
            expectedFence != null
            && !expectedFence.equals(currentFence)
        ) {
            return new AdmissionSnapshot(
                AdmissionDecision.STALE_FENCE,
                currentFence
            );
        }
        if (
            admission.cohortId() != cohort.cohortId()
            || admission.cohortVersion() != cohort.cohortVersion()
        ) {
            return new AdmissionSnapshot(
                AdmissionDecision.SCOPE_MISMATCH,
                currentFence
            );
        }
        if (!safe.equals(admission.target())) {
            return new AdmissionSnapshot(
                AdmissionDecision.TARGET_MISMATCH,
                currentFence
            );
        }
        if (!"APPROVED".equals(cohort.status())) {
            return new AdmissionSnapshot(
                AdmissionDecision.ROLLOUT_PAUSED,
                currentFence
            );
        }
        if (
            project == null
            || project.cohortId() != cohort.cohortId()
            || project.cohortVersion() != cohort.cohortVersion()
            || project.projectId() != safe.projectId()
            || !"ALLOWED".equals(project.status())
        ) {
            return new AdmissionSnapshot(
                AdmissionDecision.PROJECT_NOT_ALLOWED,
                currentFence
            );
        }
        if (!"APPROVED".equals(admission.status())) {
            AdmissionDecision decision = "PAUSED".equals(admission.status())
                ? AdmissionDecision.ROLLOUT_PAUSED
                : AdmissionDecision.NOT_IN_COHORT;
            return new AdmissionSnapshot(decision, currentFence);
        }
        return new AdmissionSnapshot(AdmissionDecision.ADMITTED, currentFence);
    }

    @FunctionalInterface
    interface TransactionProbe {
        boolean active();
    }

    interface Ledger {
        AdmissionLocation locate(RetryTarget target);

        CohortState lockCohort(long cohortId);

        ProjectState lockProject(
            long cohortId,
            long cohortVersion,
            long projectId
        );

        AdmissionState lockAdmission(long admissionId);
    }

    record AdmissionLocation(long cohortId, long admissionId) {
        AdmissionLocation {
            if (cohortId <= 0L || admissionId <= 0L) {
                throw new IllegalArgumentException(
                    "BIM-LW rollout admission location is invalid"
                );
            }
        }
    }

    record CohortState(
        long cohortId,
        long cohortVersion,
        long rowVersion,
        String stage,
        String status
    ) {}

    record ProjectState(
        long cohortId,
        long cohortVersion,
        long projectId,
        long rowVersion,
        String status
    ) {}

    record AdmissionState(
        long admissionId,
        long rowVersion,
        long cohortId,
        long cohortVersion,
        String status,
        RetryTarget target
    ) {}

    private static final class JdbcLedger implements Ledger {

        private final NamedParameterJdbcTemplate jdbc;

        private JdbcLedger(NamedParameterJdbcTemplate jdbc) {
            this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        }

        @Override
        public AdmissionLocation locate(RetryTarget target) {
            try {
                return jdbc.queryForObject("""
                    SELECT cohort_id, id AS admission_id
                    FROM visualization_bim_lw_rollout_admissions
                    WHERE job_id = :jobId
                    """, Map.of("jobId", target.jobId()), (row, rowNumber) ->
                    new AdmissionLocation(
                        row.getLong("cohort_id"),
                        row.getLong("admission_id")
                    )
                );
            } catch (EmptyResultDataAccessException missing) {
                return null;
            }
        }

        @Override
        public CohortState lockCohort(long cohortId) {
            try {
                return jdbc.queryForObject("""
                    SELECT id, cohort_version, row_version, stage, status
                    FROM visualization_bim_lw_rollout_cohorts
                    WHERE id = :cohortId
                    FOR UPDATE
                    """, Map.of("cohortId", cohortId), (row, rowNumber) ->
                    new CohortState(
                        row.getLong("id"),
                        row.getLong("cohort_version"),
                        row.getLong("row_version"),
                        row.getString("stage"),
                        row.getString("status")
                    )
                );
            } catch (EmptyResultDataAccessException missing) {
                return null;
            }
        }

        @Override
        public ProjectState lockProject(
            long cohortId,
            long cohortVersion,
            long projectId
        ) {
            try {
                return jdbc.queryForObject("""
                    SELECT cohort_id, cohort_version, project_id, row_version,
                           status
                    FROM visualization_bim_lw_rollout_cohort_projects
                    WHERE cohort_id = :cohortId
                      AND cohort_version = :cohortVersion
                      AND project_id = :projectId
                    FOR UPDATE
                    """, Map.of(
                        "cohortId", cohortId,
                        "cohortVersion", cohortVersion,
                        "projectId", projectId
                    ), (row, rowNumber) -> new ProjectState(
                        row.getLong("cohort_id"),
                        row.getLong("cohort_version"),
                        row.getLong("project_id"),
                        row.getLong("row_version"),
                        row.getString("status")
                    )
                );
            } catch (EmptyResultDataAccessException missing) {
                return null;
            }
        }

        @Override
        public AdmissionState lockAdmission(long admissionId) {
            try {
                return jdbc.queryForObject("""
                    SELECT id, row_version, cohort_id, cohort_version, status,
                           job_id, target_generation,
                           project_id, model_id, file_id, revision_id,
                           source_revision_object_id, source_object_version_id,
                           desired_profile, package_schema_version,
                           desired_worker_build_id,
                           desired_converter_version, desired_config_hash
                    FROM visualization_bim_lw_rollout_admissions
                    WHERE id = :admissionId
                    FOR UPDATE
                    """, Map.of("admissionId", admissionId), (row, rowNumber) ->
                    new AdmissionState(
                        row.getLong("id"),
                        row.getLong("row_version"),
                        row.getLong("cohort_id"),
                        row.getLong("cohort_version"),
                        row.getString("status"),
                        new RetryTarget(
                            row.getLong("job_id"),
                            row.getLong("target_generation"),
                            row.getLong("project_id"),
                            row.getLong("model_id"),
                            row.getLong("file_id"),
                            row.getLong("revision_id"),
                            row.getLong("source_revision_object_id"),
                            row.getLong("source_object_version_id"),
                            row.getString("desired_profile"),
                            row.getString("package_schema_version"),
                            row.getString("desired_worker_build_id"),
                            row.getString("desired_converter_version"),
                            row.getString("desired_config_hash")
                        )
                    )
                );
            } catch (EmptyResultDataAccessException missing) {
                return null;
            }
        }
    }
}
