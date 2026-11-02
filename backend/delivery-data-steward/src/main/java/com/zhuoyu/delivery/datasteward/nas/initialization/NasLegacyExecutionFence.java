package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Project row precedes run, task, queue and source-binding locks. No process-local ownership.
 * Supports READ_COMMITTED and legacy REPEATABLE_READ callers using current reads of the actual tables;
 * selector predicates are hints only and cannot replace these transactional admission checks.
 */
public final class NasLegacyExecutionFence {
    private final NamedParameterJdbcTemplate jdbc;

    public NasLegacyExecutionFence(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void lockProject(long project) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw new IllegalStateException("NAS execution fence requires a writable transaction");
        if (jdbc.queryForList("SELECT id FROM core_projects WHERE id=:project FOR UPDATE",
            Map.of("project", project), Long.class).size() != 1)
            throw conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
    }

    public void requireLegacyAdmission(long project) {
        if (!legacyAdmissionAllowed(project)) throw conflict("NAS_INITIALIZATION_PROJECT_BUSY");
    }

    public boolean legacyAdmissionAllowed(long project) {
        lockProject(project);
        // A locking read also sees a start committed while a REPEATABLE_READ caller waited for the project.
        return jdbc.queryForList("SELECT run_handle FROM data_nas_initialization_runs WHERE active_project_id=:project FOR SHARE",
            Map.of("project", project), String.class).isEmpty();
    }

    public static String legacyAllowedSql(String projectExpression) {
        return "NOT EXISTS (SELECT 1 FROM data_nas_initialization_runs intake_owner WHERE intake_owner.active_project_id="
            + projectExpression + ")";
    }

    public void requireLegacyDrained(long project) {
        lockProject(project);
        var parameters = Map.of("project", project);
        // Lock the actual tables, not an outer EXISTS: an ambient RR snapshot must not hide a prior admission.
        if (!jdbc.queryForList("""
            SELECT id FROM data_object_migration_tasks WHERE project_id=:project AND deleted=0
              AND migration_status IN ('PENDING','RUNNING') LIMIT 1 FOR SHARE
            """, parameters, Long.class).isEmpty()
            || !jdbc.queryForList("""
            SELECT id FROM data_object_migration_task_batches WHERE project_id=:project AND deleted=0
              AND task_status='RUNNING' LIMIT 1 FOR SHARE
            """, parameters, Long.class).isEmpty()
            || !jdbc.queryForList("""
            SELECT legacy_item.id FROM data_objectification_job_items legacy_item
            JOIN data_objectification_jobs legacy_job ON legacy_job.id=legacy_item.job_id
            WHERE legacy_item.project_id=:project AND legacy_item.deleted=0 AND legacy_job.deleted=0
              AND (legacy_item.item_status='RUNNING' OR legacy_job.worker_lease_until>=CURRENT_TIMESTAMP)
            LIMIT 1 FOR SHARE
            """, parameters, Long.class).isEmpty()) throw conflict("NAS_INITIALIZATION_LEGACY_BUSY");
    }

    public void requireQueueContinuation(long project, long job, long item, String owner) {
        lockProject(project);
        if (jdbc.queryForList("""
            SELECT item.id FROM data_objectification_job_items item
            JOIN data_objectification_jobs job ON job.id=item.job_id
            WHERE item.id=:item AND item.project_id=:project AND item.job_id=:job AND item.deleted=0
              AND item.item_status='RUNNING' AND job.deleted=0 AND job.job_status='RUNNING'
              AND job.worker_lease_owner=:owner AND job.worker_lease_until>=CURRENT_TIMESTAMP
            FOR UPDATE
            """, new org.springframework.jdbc.core.namedparam.MapSqlParameterSource("project", project)
                .addValue("job", job).addValue("item", item).addValue("owner", owner), Long.class).size() != 1)
            throw conflict("STORAGE_QUEUE_LEASE_LOST");
        requireNoExecutingIntake(project);
    }

    public void requireTaskPublication(long project, long row) {
        lockProject(project);
        if (jdbc.queryForList("""
            SELECT task.id FROM data_object_migration_tasks task
            JOIN data_object_migration_task_batches batch ON batch.id=task.task_batch_id AND batch.project_id=task.project_id
            WHERE task.id=:row AND task.project_id=:project AND task.deleted=0 AND task.migration_status='RUNNING'
              AND batch.deleted=0 AND batch.task_status='RUNNING' FOR UPDATE
            """, Map.of("project", project, "row", row), Long.class).size() != 1)
            throw conflict("STORAGE_MIGRATION_TASK_STALE");
        requireNoExecutingIntake(project);
    }

    private void requireNoExecutingIntake(long project) {
        if (!jdbc.queryForList("""
            SELECT run_handle FROM data_nas_initialization_runs WHERE active_project_id=:project
              AND status IN ('RUNNING','PAUSING') FOR SHARE
            """, Map.of("project", project), String.class).isEmpty()) throw conflict("NAS_INITIALIZATION_PROJECT_BUSY");
    }

    public static String legacyBusySql(String project) {
        // Do not infer item death from the shorter (180s) job lease. Existing 360s recovery owns that transition.
        return """
            (EXISTS (SELECT 1 FROM data_object_migration_tasks legacy_task
                WHERE legacy_task.project_id=%1$s AND legacy_task.deleted=0
                  AND legacy_task.migration_status IN ('PENDING','RUNNING'))
             OR EXISTS (SELECT 1 FROM data_object_migration_task_batches legacy_batch
                WHERE legacy_batch.project_id=%1$s AND legacy_batch.deleted=0 AND legacy_batch.task_status='RUNNING')
             OR EXISTS (SELECT 1 FROM data_objectification_job_items legacy_item
                JOIN data_objectification_jobs legacy_job ON legacy_job.id=legacy_item.job_id
                WHERE legacy_item.project_id=%1$s AND legacy_item.deleted=0 AND legacy_job.deleted=0
                  AND (legacy_item.item_status='RUNNING'
                    OR legacy_job.worker_lease_until>=CURRENT_TIMESTAMP)))
            """.formatted(project);
    }

    static BusinessException conflict(String code) {
        return new BusinessException(code, "NAS project execution ownership is busy or changed", HttpStatus.CONFLICT);
    }
}
