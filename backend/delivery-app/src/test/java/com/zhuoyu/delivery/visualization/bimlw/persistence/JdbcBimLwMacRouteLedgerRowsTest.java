package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.*;
import static org.assertj.core.api.Assertions.*;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Source;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Executes production read SQL against isolated rows, including audit history and two separately selected IFCs. */
class JdbcBimLwMacRouteLedgerRowsTest {
    private static final String KEY="a".repeat(64);
    private static final String BUILD="sha256:"+"b".repeat(64);
    private static final String CONFIG="c".repeat(64);
    private final BimLwV2TemporaryPreviewProperties windows=new BimLwV2TemporaryPreviewProperties();
    private final JdbcTemplate sql=new JdbcTemplate(new DriverManagerDataSource(
        "jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
    private final JdbcBimLwMacRouteLedger ledger=new JdbcBimLwMacRouteLedger(new NamedParameterJdbcTemplate(sql),
        new BimLwMacRouteSettings(KEY,8,BUILD,"ifc",CONFIG,"office","d".repeat(64),true,true),windows);

    @BeforeEach void schema() {
        sql.execute("CREATE TABLE core_projects(id BIGINT PRIMARY KEY, asset_source VARCHAR, deleted INT, status VARCHAR, asset_status VARCHAR)");
        sql.execute("CREATE TABLE visualization_bim_lw_rollout_cohorts(id BIGINT PRIMARY KEY, cohort_key VARCHAR, cohort_version BIGINT, row_version BIGINT, status VARCHAR, stage VARCHAR)");
        sql.execute("CREATE TABLE visualization_bim_lw_rollout_cohort_projects(cohort_id BIGINT, cohort_version BIGINT, project_id BIGINT, row_version BIGINT, status VARCHAR)");
        sql.execute("CREATE TABLE visualization_bim_lw_rollout_decisions(id BIGINT PRIMARY KEY, cohort_id BIGINT, project_id BIGINT, admission_id BIGINT, scope_type VARCHAR, decision_type VARCHAR, resulting_row_version BIGINT, resulting_status VARCHAR)");
        sql.execute("CREATE TABLE visualization_bim_worker_nodes(id BIGINT PRIMARY KEY, node_kind VARCHAR, node_handle VARCHAR, status VARCHAR)");
        sql.execute("CREATE TABLE visualization_bim_worker_attempt_bindings(id BIGINT PRIMARY KEY, job_id BIGINT, attempt_id BIGINT, project_id BIGINT, node_id BIGINT, state VARCHAR)");
        sql.execute("CREATE TABLE visualization_bim_lw_attempts(id BIGINT PRIMARY KEY, job_id BIGINT, active_job_id BIGINT)");
        sql.execute("INSERT INTO core_projects VALUES (1,'TEMPORARY',0,'ACTIVE','ACTIVE'),(9,'NAS',0,'ACTIVE','ACTIVE'),(10,'TEMPORARY',0,'ACTIVE','ACTIVE')");
        sql.update("INSERT INTO visualization_bim_lw_rollout_cohorts VALUES(7,?,8,0,'APPROVED','PILOT_2')",KEY);
        sql.execute("INSERT INTO visualization_bim_lw_rollout_cohort_projects VALUES(7,8,1,0,'ALLOWED'),(7,8,9,0,'ALLOWED')");
    }

    @Test void onlyLatestAuditsOfTheSameProjectCohortAndRowVersionAuthorize() {
        assertThat(ledger.assignedTo(1)).isTrue();
        assertThat(ledger.assignedTo(9)).isFalse();
        assertThat(ledger.assignedTo(10)).isFalse();
        assertThat(ledger.audited(1,false)).isEmpty();
        sql.execute("INSERT INTO visualization_bim_lw_rollout_decisions VALUES(1,7,NULL,NULL,'COHORT','COHORT_APPROVED',0,'APPROVED'),(2,7,10,NULL,'PROJECT','PROJECT_ALLOWED',0,'ALLOWED')");
        assertThat(ledger.audited(1,false)).isEmpty();
        sql.execute("INSERT INTO visualization_bim_lw_rollout_decisions VALUES(3,7,1,NULL,'PROJECT','PROJECT_ALLOWED',0,'ALLOWED')");
        assertThat(ledger.audited(1,false)).contains(new JdbcBimLwMacRouteLedger.Assignment(7,8,3));
        sql.execute("INSERT INTO visualization_bim_lw_rollout_decisions VALUES(4,7,1,NULL,'PROJECT','PROJECT_REMOVED',1,'REMOVED')");
        assertThat(ledger.audited(1,false)).isEmpty();
        sql.execute("INSERT INTO visualization_bim_lw_rollout_decisions VALUES(5,7,1,NULL,'PROJECT','PROJECT_ALLOWED',2,'ALLOWED')");
        assertThat(ledger.audited(1,false)).isEmpty();
        sql.execute("UPDATE visualization_bim_lw_rollout_cohort_projects SET row_version=2 WHERE project_id=1");
        assertThat(ledger.audited(1,false)).contains(new JdbcBimLwMacRouteLedger.Assignment(7,8,5));
        sql.execute("UPDATE visualization_bim_lw_rollout_cohorts SET status='PAUSED', row_version=1");
        assertThat(ledger.audited(1,false)).isEmpty();
        assertThat(ledger.assignedTo(1)).isTrue();
    }

    @Test void aPausedWindowsWorkerMustAlsoHaveDrainedItsProjectBindings() {
        windows.setProjectId(1);
        windows.setNodeHandle("old-office-worker");
        windows.setEnabled(true);
        assertThat(ledger.intakeStatus(1)).isEqualTo(WORKER_UNAVAILABLE);
        windows.setEnabled(false);
        sql.execute("INSERT INTO visualization_bim_worker_nodes VALUES(5,'WINDOWS_ONE_STOP','old-office-worker','ACTIVE')");
        assertThat(ledger.intakeStatus(1)).isEqualTo(WORKER_UNAVAILABLE);
        sql.execute("UPDATE visualization_bim_worker_nodes SET status='PAUSED'");
        sql.execute("INSERT INTO visualization_bim_worker_attempt_bindings VALUES(6,71,72,1,5,'ACTIVE')");
        sql.execute("INSERT INTO visualization_bim_lw_attempts VALUES(72,71,71)");
        assertThat(ledger.intakeStatus(1)).isEqualTo(WORKER_UNAVAILABLE);
        sql.execute("UPDATE visualization_bim_worker_attempt_bindings SET state='REVOKED'");
        assertThat(ledger.intakeStatus(1)).isEqualTo(WORKER_UNAVAILABLE);
        sql.execute("UPDATE visualization_bim_lw_attempts SET active_job_id=NULL");
        assertThat(ledger.intakeStatus(1)).isEqualTo(ALLOWED);
    }

    @Test void selectionFollowsEachFilesCurrentVersionInTheChosenProject() {
        sql.execute("CREATE TABLE data_file_resources(id BIGINT, project_id BIGINT, current_revision_id BIGINT)");
        sql.execute("CREATE TABLE data_file_revision_objects(id BIGINT, project_id BIGINT, file_id BIGINT, revision_id BIGINT, object_version_id BIGINT, current_read INT, retired_at TIMESTAMP)");
        sql.execute("CREATE TABLE data_file_object_versions(id BIGINT, file_id BIGINT, storage_object_id BIGINT)");
        sql.execute("CREATE TABLE data_storage_objects(id BIGINT, exact_source_pin VARCHAR)");
        sql.execute("INSERT INTO data_file_resources VALUES(20,1,21),(30,1,31)");
        sql.execute("INSERT INTO data_file_revision_objects VALUES(22,1,20,21,23,1,NULL),(32,1,30,31,33,1,NULL)");
        sql.execute("INSERT INTO data_file_object_versions VALUES(23,20,24),(33,30,34)");
        sql.execute("INSERT INTO data_storage_objects VALUES(24,'version-A'),(34,'version-B')");
        var a=new Source(1,20,21,22,23,"a".repeat(64),100);
        var b=new Source(1,30,31,32,33,"b".repeat(64),400);
        assertThat(ledger.physical(a).orElseThrow().physicalVersion()).isEqualTo("version-A");
        assertThat(ledger.physical(b).orElseThrow().physicalVersion()).isEqualTo("version-B");
        assertThat(ledger.physical(new Source(10,20,21,22,23,a.checksum(),100))).isEmpty();
        sql.execute("UPDATE data_file_resources SET current_revision_id=25 WHERE id=20");
        assertThat(ledger.physical(a)).isEmpty();
        assertThat(ledger.physical(b)).isPresent();
    }

    @Test void aDifferentAdmissionGenerationRuntimeOrLatestDecisionCannotClaimTheManualJob() {
        jobSchema();
        sql.update("INSERT INTO visualization_bim_lw_jobs VALUES(30,1,10,20,21,22,23,'BIM_VIEW','V3',?,'ifc',?,1,'PENDING',55,24,'v-A',?,100,'MANUAL_HIGH','MANUAL')", BUILD,CONFIG,"a".repeat(64));
        sql.execute("INSERT INTO data_model_integrations VALUES(10,20,1,21,'PUBLISHED',0,0,NULL)");
        sql.update("INSERT INTO visualization_bim_lw_rollout_admissions VALUES(31,30,1,10,20,21,22,23,'BIM_VIEW','V3',?,'ifc',?,1,7,8,'APPROVED',0)",BUILD,CONFIG);
        assertThat(ledger.findJob(30)).isEmpty();
        sql.execute("INSERT INTO visualization_bim_lw_rollout_decisions VALUES(50,7,1,31,'ADMISSION','ADMISSION_APPROVED',0,'APPROVED')");
        assertThat(ledger.findJob(30).orElseThrow().requester()).isEqualTo(55);
        assertThat(ledger.ownsJob(1,30)).isTrue();
        assertThat(ledger.ownsJob(9,30)).isFalse();
        sql.execute("UPDATE visualization_bim_lw_rollout_admissions SET target_generation=2");
        assertThat(ledger.findJob(30)).isEmpty();
        sql.execute("UPDATE visualization_bim_lw_rollout_admissions SET target_generation=1");
        sql.execute("INSERT INTO visualization_bim_lw_rollout_decisions VALUES(51,7,1,31,'ADMISSION','ADMISSION_REVOKED',1,'REVOKED')");
        assertThat(ledger.findJob(30)).isEmpty();
        sql.execute("DELETE FROM visualization_bim_lw_rollout_decisions WHERE id=51");
        sql.execute("UPDATE visualization_bim_lw_rollout_admissions SET desired_converter_version='other-runtime'");
        assertThat(ledger.findJob(30)).isEmpty();
        sql.execute("UPDATE visualization_bim_lw_rollout_admissions SET desired_converter_version='ifc'");
        sql.execute("INSERT INTO visualization_bim_lw_jobs(id,project_id,model_id,revision_id,source_object_version_id,desired_profile,target_generation) VALUES(32,1,10,21,23,'BIM_VIEW',2)");
        assertThat(ledger.findJob(30)).isEmpty();
    }

    @Test void pendingSkipsRevokedRequesterWithoutStarvingOtherProjects() {
        jobSchema();
        sql.execute("ALTER TABLE visualization_bim_lw_jobs ADD source_mime_type VARCHAR");
        sql.execute("ALTER TABLE visualization_bim_lw_jobs ADD first_queued_at TIMESTAMP");
        sql.execute("CREATE TABLE data_file_resources(id BIGINT, project_id BIGINT, current_revision_id BIGINT, deleted INT)");
        sql.execute("CREATE TABLE data_file_revision_objects(id BIGINT, project_id BIGINT, file_id BIGINT, revision_id BIGINT, object_version_id BIGINT, current_read INT, retired_at TIMESTAMP)");
        sql.execute("INSERT INTO core_projects VALUES (842,'NAS_INITIALIZATION',0,'ACTIVE','ACTIVE'),(844,'TEMPORARY',0,'ACTIVE','ACTIVE')");
        sql.execute("INSERT INTO visualization_bim_lw_rollout_cohort_projects VALUES(7,8,842,0,'ALLOWED'),(7,8,844,0,'ALLOWED')");
        sql.execute("""
            INSERT INTO visualization_bim_lw_rollout_decisions VALUES
            (10,7,NULL,NULL,'COHORT','COHORT_APPROVED',0,'APPROVED'),
            (11,7,842,NULL,'PROJECT','PROJECT_ALLOWED',0,'ALLOWED'),
            (12,7,844,NULL,'PROJECT','PROJECT_ALLOWED',0,'ALLOWED')
            """);
        pendingJob(1,842,145_124,125_108,113_737,112_821);
        pendingJob(2,842,145_123,125_107,113_736,112_820);
        pendingJob(3,844,700,701,702,703);
        var route=org.mockito.Mockito.mock(BimLwMacManualRoute.class);
        org.mockito.Mockito.when(route.queuedForPickup(1)).thenReturn(false);
        org.mockito.Mockito.when(route.queuedForPickup(2)).thenReturn(true);
        org.mockito.Mockito.when(route.queuedForPickup(3)).thenReturn(true);
        var pending=new BimLwMacPendingWorkRepository(new NamedParameterJdbcTemplate(sql), route,
            new BimLwMacPendingWorkRepository.Scope(844,KEY,8,BUILD,"ifc",CONFIG,true));
        var pooled = new JdbcBimLwMacRouteLedger(new NamedParameterJdbcTemplate(sql),
            new BimLwMacRouteSettings(KEY,8,BUILD,"ifc",CONFIG,"office","d".repeat(64),true,true,true),windows);
        assertThat(pooled.ownsJob(842,1)).isTrue();
        assertThat(pooled.ownsJob(842,2)).isTrue();
        assertThat(pending.next().orElseThrow().identity().jobId()).isEqualTo(2);
        sql.execute("UPDATE visualization_bim_lw_jobs SET status='READY' WHERE id=2");
        assertThat(pending.next().orElseThrow().identity().jobId()).isEqualTo(3);
    }

    private void pendingJob(long job, long project, long file, long revision, long binding, long version) {
        long model=job+40;
        sql.update("INSERT INTO data_file_resources VALUES(?,?,?,0)",file,project,revision);
        sql.update("INSERT INTO data_file_revision_objects VALUES(?,?,?,?,?,1,NULL)",binding,project,file,revision,version);
        sql.update("""
            INSERT INTO visualization_bim_lw_jobs VALUES
            (?,?,?,?,?,?,?,'BIM_VIEW',?,?,'ifc',?,1,'PENDING',55,24,'v-A',?,100,'MANUAL_HIGH','MANUAL','application/ifc',CURRENT_TIMESTAMP)
            """,job,project,model,file,revision,binding,version,
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,BUILD,CONFIG,"a".repeat(64));
        sql.update("""
            INSERT INTO visualization_bim_lw_rollout_admissions VALUES
            (?,?,?,?,?,?,?,?,'BIM_VIEW',?,?,'ifc',?,1,7,8,'APPROVED',0)
            """,job+100,job,project,model,file,revision,binding,version,
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,BUILD,CONFIG);
    }

    private void jobSchema() {
        sql.execute("CREATE TABLE data_model_integrations(id BIGINT, model_file_id BIGINT, project_id BIGINT, published_revision_id BIGINT, status VARCHAR, deleted INT, delete_token BIGINT, archived_at TIMESTAMP)");
        sql.execute("CREATE TABLE visualization_bim_lw_jobs(id BIGINT, project_id BIGINT, model_id BIGINT, file_id BIGINT, revision_id BIGINT, source_revision_object_id BIGINT, source_object_version_id BIGINT, desired_profile VARCHAR, package_schema_version VARCHAR, desired_worker_build_id VARCHAR, desired_converter_version VARCHAR, desired_config_hash VARCHAR, target_generation BIGINT, status VARCHAR, requested_by_user_id BIGINT, source_storage_object_id BIGINT, source_physical_object_version_id VARCHAR, source_checksum VARCHAR, source_size_bytes BIGINT, priority_class VARCHAR, request_origin VARCHAR)");
        sql.execute("CREATE TABLE visualization_bim_lw_rollout_admissions(id BIGINT, job_id BIGINT, project_id BIGINT, model_id BIGINT, file_id BIGINT, revision_id BIGINT, source_revision_object_id BIGINT, source_object_version_id BIGINT, desired_profile VARCHAR, package_schema_version VARCHAR, desired_worker_build_id VARCHAR, desired_converter_version VARCHAR, desired_config_hash VARCHAR, target_generation BIGINT, cohort_id BIGINT, cohort_version BIGINT, status VARCHAR, row_version BIGINT)");
    }
}
