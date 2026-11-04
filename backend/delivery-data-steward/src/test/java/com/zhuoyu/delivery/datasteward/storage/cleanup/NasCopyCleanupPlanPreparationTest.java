package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.repository.ProjectAccessRepository;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.Observation;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.State;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.Target;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.Proof;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.VerifiedContent;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Real H2 SQL/Access/ProofService/Writer/Reader. Only external NAS content and object SDK are doubles. */
class NasCopyCleanupPlanPreparationTest {
    @Test
    void createsReadyAndReadsSafeSummaryWithRealAuthorizationProofSqlWriterAndReader() throws Exception {
        try (var f = new Fixture()) {
            var result = f.prepare(31);
            assertThat(result.outcome()).isEqualTo(NasCopyCleanupPlanPreparation.Outcome.READ_BACK_CONFIRMED);
            assertThat(result.summary().itemCounts().get("READY")).isEqualTo(1);
            assertThat(f.count("data_nas_copy_cleanup_plans")).isEqualTo(1);
            assertThat(f.count("owned_audit")).isEqualTo(1);
            assertThat(f.closes).isEqualTo(1);
            assertThat(f.rehashes).isGreaterThanOrEqualTo(3);
            String json = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().writeValueAsString(result);
            assertThat(json).doesNotContain("synthetic/", "bucket", "etag", "locator", f.provider);
            var replay = f.prepare(31);
            assertThat(replay.planHandle()).isEqualTo(result.planHandle());
            assertThat(f.count("owned_audit")).isEqualTo(1);
            verify(f.objects, never()).deleteExact(any(), any());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"FOREIGN_LAST", "NO_OWNER", "FOREIGN_VERSION"})
    void wholeBatchScopeFailureNeverStartsAnyNasOrObjectOperation(String mode) {
        try (var f = new Fixture()) {
            if (mode.equals("FOREIGN_LAST")) f.add(32, 8);
            if (mode.equals("NO_OWNER")) f.sql.update("DELETE FROM data_object_migration_tasks WHERE target_object_id=31");
            if (mode.equals("FOREIGN_VERSION")) {
                f.add(32, 8);
                f.sql.update("INSERT INTO data_file_object_versions VALUES(900,132,31)");
            }
            List<Long> ids = mode.equals("FOREIGN_LAST") ? List.of(31L,32L) : List.of(31L);
            assertThatThrownBy(() -> f.service.prepare(1,7,"f".repeat(64),f.cutoff,100,ids))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_SCOPE_INVALID");
            verifyNoInteractions(f.verifier, f.objects);
            assertThat(f.count("data_nas_copy_cleanup_plans")).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"MULTI_OWNER", "NO_VERSION", "NO_SOURCE"})
    void provenScopeWithUncertainMetadataCreatesOnlyRetainedWithoutInventedTargets(String mode) {
        try (var f = new Fixture()) {
            if (mode.equals("MULTI_OWNER")) {
                f.add(32,7);
                f.sql.update("UPDATE data_object_migration_tasks SET target_object_id=31 WHERE target_object_id=32");
            }
            if (mode.equals("NO_VERSION")) f.sql.update("UPDATE data_storage_objects SET object_version=NULL WHERE id=31");
            if (mode.equals("NO_SOURCE")) f.sql.update("DELETE FROM data_file_source_bindings WHERE file_id=131");
            var result = f.prepare(31);
            assertThat(result.outcome()).isEqualTo(NasCopyCleanupPlanPreparation.Outcome.READ_BACK_CONFIRMED);
            assertThat(result.summary().itemCounts().get("RETAINED")).isEqualTo(1);
            assertThat(result.summary().itemCounts().get("READY")).isZero();
            verifyNoInteractions(f.verifier);
            verify(f.objects, never()).inspect(any());
            assertThat(f.sql.queryForObject("SELECT provider_digest FROM data_nas_copy_cleanup_items",String.class)).isNull();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"AFTER_REHASH", "AFTER_INSPECT", "AFTER_COMMIT"})
    void providerDriftAbortsBeforeCommitOrRequiresReadbackAfterCommit(String point) {
        try (var f = new Fixture()) {
            Runnable change = () -> f.digest.set("c".repeat(64));
            if (point.equals("AFTER_REHASH")) f.afterRehash = change;
            if (point.equals("AFTER_INSPECT")) f.afterInspect = change;
            if (point.equals("AFTER_COMMIT")) f.auditAction = () -> TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() { @Override public void afterCommit() { change.run(); } });
            if (point.equals("AFTER_COMMIT")) {
                var result = f.prepare(31);
                assertThat(result.outcome()).isEqualTo(NasCopyCleanupPlanPreparation.Outcome.RELOAD_REQUIRED);
                assertThat(result.planHandle()).startsWith("ncp_");
                assertThat(f.count("data_nas_copy_cleanup_plans")).isEqualTo(1);
            } else {
                assertThatThrownBy(() -> f.prepare(31)).hasFieldOrPropertyWithValue("code", "NAS_COPY_PROVIDER_CHANGED");
                assertThat(f.count("data_nas_copy_cleanup_plans")).isZero();
            }
            assertThat(f.closes).isEqualTo(1);
        }
    }

    @Test
    void firstCloseFailureStillClosesEveryProofAndOnlyRequestsCommittedPlanReadback() {
        try (var f = new Fixture()) {
            f.add(32,7); f.failFirstClose = true;
            var result = f.prepare(31,32);
            assertThat(result.outcome()).isEqualTo(NasCopyCleanupPlanPreparation.Outcome.RELOAD_REQUIRED);
            assertThat(result.planHandle()).startsWith("ncp_");
            assertThat(result.summary()).isNull();
            assertThat(f.closes).isEqualTo(2);
            assertThat(f.count("data_nas_copy_cleanup_items")).isEqualTo(2);
            assertThat(f.count("owned_audit")).isEqualTo(1);
            verify(f.objects, never()).deleteExact(any(), any());
        }
    }

    @Test
    void actualCommitWithLostAcknowledgmentNeverInventsAConfirmedHandle() {
        try (var f = new Fixture()) {
            f.auditAction = () -> TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { throw new IllegalStateException("secret commit reply"); }
            });
            var result = f.prepare(31);
            assertThat(result.outcome()).isEqualTo(NasCopyCleanupPlanPreparation.Outcome.RELOAD_REQUIRED);
            assertThat(result.planHandle()).isNull();
            assertThat(f.count("data_nas_copy_cleanup_plans")).isEqualTo(1);
            assertThat(f.closes).isEqualTo(1);
        }
    }

    @Test
    void sourceDriftDuringWriterAuditClosesProofOnlyAfterTheSqlTransactionEnds() {
        try (var f = new Fixture()) {
            f.auditAction = () -> f.sql.update("UPDATE data_file_source_bindings SET row_version=row_version+1 WHERE id=331");
            // The external content.close test double asserts no active transaction at its actual invocation.
            assertThatThrownBy(() -> f.prepare(31))
                .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
            assertThat(f.count("data_nas_copy_cleanup_plans")).isZero();
            assertThat(f.count("data_nas_copy_cleanup_items")).isZero();
            assertThat(f.count("owned_audit")).isZero();
            assertThat(f.closes).isEqualTo(1);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUDIT", "REVOKE", "SDK"})
    void unrelatedFailuresAreNotSwallowedIntoRetainedAndAllDescriptorsClose(String point) {
        try (var f = new Fixture()) {
            if (point.equals("AUDIT")) f.auditAction = () -> { throw new IllegalStateException("private audit password"); };
            if (point.equals("REVOKE")) f.afterInspect = () -> f.sql.update("UPDATE core_user_system_roles SET deleted=1");
            if (point.equals("SDK")) f.afterInspect = () -> { throw new IllegalStateException("private object endpoint"); };
            assertThatThrownBy(() -> f.prepare(31)).isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
                .hasNoCause().hasMessageNotContaining("private");
            assertThat(f.count("data_nas_copy_cleanup_plans")).isZero();
            assertThat(f.count("data_nas_copy_cleanup_items")).isZero();
            assertThat(f.count("owned_audit")).isZero();
            assertThat(f.closes).isEqualTo(1);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"SAME_DS", "OTHER_DS", "BOUND_RESOURCE"})
    void activeOrMiswiredCallerResourcesAreRejectedWithoutSuspension(String mode) {
        try (var f = new Fixture()) {
            if (mode.equals("BOUND_RESOURCE")) {
                var ownedResource = new Object();
                TransactionSynchronizationManager.bindResource(ownedResource, new Object());
                try { assertThatThrownBy(() -> f.prepare(31)).hasFieldOrPropertyWithValue("code", "NAS_COPY_IO_TRANSACTION_FORBIDDEN"); }
                finally { TransactionSynchronizationManager.unbindResource(ownedResource); }
            } else {
                var ds = mode.equals("SAME_DS") ? f.source : new DriverManagerDataSource("jdbc:h2:mem:wrong-"+UUID.randomUUID(),"sa","");
                var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
                tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
                tx.executeWithoutResult(status -> assertThatThrownBy(() -> f.prepare(31))
                    .hasFieldOrPropertyWithValue("code", "NAS_COPY_IO_TRANSACTION_FORBIDDEN"));
            }
            verifyNoInteractions(f.verifier, f.objects);
        }
    }

    @Test
    void nonMicrosecondCutoffAndDuplicateIdsAreRejectedWithoutChangingRequestDigest() {
        try (var f = new Fixture()) {
            assertThatThrownBy(() -> f.service.prepare(1,7,"f".repeat(64),f.cutoff.plusNanos(1),100,List.of(31L)))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_CREATE_INVALID");
            assertThatThrownBy(() -> f.service.prepare(1,7,"f".repeat(64),f.cutoff,100,List.of(31L,31L)))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_CREATE_INVALID");
            verifyNoInteractions(f.verifier, f.objects);
        }
    }

    @Test
    void aThirtyOneSecondFullRehashKeepsThisInspectionUsableWithinTheExistingProofDeadline() {
        try (var f = new Fixture()) {
            f.afterRehash = () -> f.clock.value = f.clock.value.plusSeconds(31);
            var result = f.prepare(31);
            assertThat(f.clock.instant()).isEqualTo(f.now.plusSeconds(93));
            assertThat(result.outcome()).isEqualTo(NasCopyCleanupPlanPreparation.Outcome.READ_BACK_CONFIRMED);
            assertThat(result.summary().itemCounts().get("READY")).isEqualTo(1);
        }
    }

    private static final class Fixture implements AutoCloseable {
        final DriverManagerDataSource source = new DriverManagerDataSource("jdbc:h2:mem:prep_"+UUID.randomUUID()
            +";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        final JdbcTemplate sql = new JdbcTemplate(source);
        final NamedParameterJdbcTemplate jdbc = new NamedParameterJdbcTemplate(source);
        final Instant now = Instant.parse("2026-11-03T00:00:00Z"), cutoff = now.minusSeconds(60);
        final MutableClock clock = new MutableClock(now);
        final String checksum = "a".repeat(64), provider = "e".repeat(64);
        final AtomicReference<String> digest = new AtomicReference<>(provider);
        final NasGenerationContentSafetyVerifier verifier = mock(NasGenerationContentSafetyVerifier.class);
        final NasCopyCleanupObjectPort objects = mock(NasCopyCleanupObjectPort.class);
        final NasCopyCleanupPlanPreparation service;
        Runnable afterRehash = () -> {}, afterInspect = () -> {}, auditAction = () -> {};
        int closes, rehashes;
        boolean failFirstClose;

        Fixture() {
            schema();
            var locks = new AuthorizationMutationLockService(new JdbcAuthorizationMutationLockRepository(jdbc));
            // Session mutation is never invoked by requireSuperAdmin; all role/project/lock SQL here is real.
            var roles = new SystemRoleApplicationService(new SystemRoleRepository(jdbc), null, locks);
            var authorization = new ProjectAuthorizationApplicationService(new PermissionRepository(jdbc), roles);
            var projects = new ProjectAccessApplicationService(new ProjectAccessRepository(jdbc), authorization, roles);
            var properties = new NasCopyCleanupProperties(); properties.setEnabled(true);
            when(verifier.prepareForIntake(anyLong(), anyLong())).thenAnswer(call -> {
                outside();
                long project=call.getArgument(0), file=call.getArgument(1), object=file-100;
                var content = mock(VerifiedContent.class);
                var evidence = mock(Proof.class);
                when(evidence.sourceBindingId()).thenReturn(object+300);
                when(evidence.sourceRowVersion()).thenReturn(1L);
                when(evidence.sizeBytes()).thenReturn(4L);
                when(evidence.sourceMtimeMillis()).thenReturn(1000L);
                when(evidence.checksum()).thenReturn(checksum);
                when(evidence.observedAt()).thenReturn(now);
                when(content.proof()).thenReturn(evidence);
                doAnswer(target -> { outside(); assertThat((Long)target.getArgument(0)).isEqualTo(project);
                    assertThat((Long)target.getArgument(1)).isEqualTo(file);return null; })
                    .when(content).requireTarget(anyLong(),anyLong(),anyLong(),anyLong(),anyLong(),anyLong());
                doAnswer(hash -> { outside(); rehashes++; afterRehash.run(); return null; }).when(content).requireCurrentSource();
                doAnswer(close -> { outside(); closes++; if(failFirstClose&&closes==1)throw new IllegalStateException("private close error");
                    return null; }).when(content).close();
                return content;
            });
            when(objects.configurationDigest()).thenAnswer(call -> { outside(); return digest.get(); });
            when(objects.inspect(any())).thenAnswer(call -> {
                outside(); Target target=call.getArgument(0); afterInspect.run();
                return new Observation(target,State.PRESENT_EXACT,provider,clock.instant());
            });
            service = NasCopyCleanupPlanPreparation.fromSharedJdbc(jdbc,properties,roles,projects,locks,verifier,objects,receipt -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()).isEqualTo(TransactionDefinition.ISOLATION_READ_COMMITTED);
                sql.update("INSERT INTO owned_audit VALUES (?)",receipt.planHandle()); auditAction.run();
            },clock);
            add(31,7);
        }
        NasCopyCleanupPlanPreparation.Result prepare(long... ids) {
            return service.prepare(1,7,"f".repeat(64),cutoff,100,Arrays.stream(ids).boxed().toList());
        }
        void add(long object,long project) {
            long file=object+100; String locator="/synthetic/not-opened/"+object;
            var old=Timestamp.from(now.minusSeconds(3600));
            sql.update("INSERT INTO data_file_resources VALUES(?,?,?,0,NULL)",file,project,checksum);
            sql.update("INSERT INTO data_file_source_bindings VALUES(?,?,?,1,1,4,1000,?,?,?,'NAS','SOURCE_ACTIVE','NAS_SOURCE',2,'IN_SYNC',0,0)",
                object+300,file,project,checksum,"c".repeat(64),locator);
            sql.update("INSERT INTO data_storage_objects VALUES(?,'MINIO','private-bucket',?,'v1','etag',?,4,'NAS',?,?,'OBJECT_STORED','COMPLETED',?,?,?,0,0)",
                object,"synthetic/"+object,checksum,sha(locator),"c".repeat(64),old,old,old);
            sql.update("INSERT INTO data_object_migration_tasks VALUES(?,?,?,?,'NAS','MINIO',?,?,'COMPLETED','OBJECT_STORED')",
                object+200,project,file,object,sha(locator),"c".repeat(64));
        }
        void schema() {
            sql.execute("CREATE TABLE core_projects(id BIGINT PRIMARY KEY,deleted INT,status VARCHAR(24),asset_status VARCHAR(24),code VARCHAR(32),name VARCHAR(64),industry_type VARCHAR(32),project_manager_name VARCHAR(64),project_code_prefix VARCHAR(32),project_sequence_no BIGINT)");
            sql.execute("CREATE TABLE core_users(id BIGINT PRIMARY KEY,deleted INT,status VARCHAR(24),account_type VARCHAR(32),auth_version BIGINT)");
            sql.execute("CREATE TABLE core_system_roles(id BIGINT PRIMARY KEY,code VARCHAR(64),deleted INT)");
            sql.execute("CREATE TABLE core_user_system_roles(user_id BIGINT,system_role_id BIGINT,deleted INT)");
            sql.execute("CREATE TABLE core_permissions(id BIGINT PRIMARY KEY,code VARCHAR(64),name VARCHAR(64),deleted INT)");
            sql.execute("CREATE TABLE data_file_resources(id BIGINT PRIMARY KEY,project_id BIGINT,checksum CHAR(64),deleted INT,logical_quarantine_record_id BIGINT)");
            sql.execute("CREATE TABLE data_file_source_bindings(id BIGINT PRIMARY KEY,file_id BIGINT,project_id BIGINT,mapping_id BIGINT,row_version BIGINT,size_bytes BIGINT,source_mtime_millis BIGINT,checksum CHAR(64),source_path_digest CHAR(64),source_locator VARCHAR(2048),source_provider VARCHAR(32),source_state VARCHAR(32),authority_mode VARCHAR(32),stable_observation_count INT,content_state VARCHAR(40),deleted INT,delete_token BIGINT)");
            sql.execute("CREATE TABLE data_asset_project_path_mappings(id BIGINT PRIMARY KEY,project_id BIGINT,deleted INT,enabled INT,provider_code VARCHAR(32),nas_path VARCHAR(255))");
            sql.execute("CREATE TABLE data_storage_objects(id BIGINT PRIMARY KEY,provider VARCHAR(32),bucket VARCHAR(255),object_key VARCHAR(1024),object_version VARCHAR(128),etag VARCHAR(255),checksum CHAR(64),size_bytes BIGINT,source_provider VARCHAR(32),source_uri_digest CHAR(64),source_path_digest CHAR(64),storage_state VARCHAR(32),migration_status VARCHAR(32),created_at TIMESTAMP(6),updated_at TIMESTAMP(6),last_verified_at TIMESTAMP(6),deleted INT,delete_token BIGINT)");
            sql.execute("CREATE TABLE data_object_migration_tasks(id BIGINT PRIMARY KEY,project_id BIGINT,file_id BIGINT,target_object_id BIGINT,source_provider VARCHAR(32),target_provider VARCHAR(32),source_uri_digest CHAR(64),source_path_digest CHAR(64),migration_status VARCHAR(32),storage_state VARCHAR(32))");
            sql.execute("CREATE TABLE data_file_object_versions(id BIGINT PRIMARY KEY,file_id BIGINT,storage_object_id BIGINT)");
            sql.execute("CREATE TABLE data_nas_copy_key_fences(key_digest CHAR(64) PRIMARY KEY,provider VARCHAR(32),bucket VARCHAR(255),object_key VARCHAR(1024),state VARCHAR(16),owner_item_handle CHAR(40))");
            sql.execute("CREATE TABLE data_nas_copy_cleanup_plans(plan_handle CHAR(40) PRIMARY KEY,project_id BIGINT NOT NULL,requested_by BIGINT NOT NULL,idempotency_digest CHAR(64) NOT NULL,request_digest CHAR(64) NOT NULL,manifest_digest CHAR(64) NOT NULL,cutoff_at TIMESTAMP(6) NOT NULL,expires_at TIMESTAMP(6) NOT NULL,max_delete_bytes BIGINT NOT NULL,status VARCHAR(32) DEFAULT 'DRAFT',row_version BIGINT DEFAULT 1,created_at TIMESTAMP(6),updated_at TIMESTAMP(6),UNIQUE(project_id,requested_by,idempotency_digest),FOREIGN KEY(project_id) REFERENCES core_projects(id),FOREIGN KEY(requested_by) REFERENCES core_users(id))");
            sql.execute("CREATE TABLE data_nas_copy_cleanup_items(item_handle CHAR(40) PRIMARY KEY,plan_handle CHAR(40) NOT NULL,item_sequence INT NOT NULL,storage_object_id BIGINT NOT NULL,file_id BIGINT,source_binding_id BIGINT,source_row_version BIGINT,source_mtime_millis BIGINT,source_uri_digest VARCHAR(128),source_path_digest VARCHAR(128),source_observed_at TIMESTAMP(6),provider VARCHAR(32),bucket VARCHAR(255),object_key VARCHAR(1024),physical_version VARCHAR(255),etag VARCHAR(255),checksum CHAR(64),size_bytes BIGINT,object_created_at TIMESTAMP(6),object_updated_at TIMESTAMP(6),key_digest CHAR(64),physical_digest CHAR(64),provider_digest CHAR(64),snapshot_digest CHAR(64) NOT NULL,status VARCHAR(24) NOT NULL,reason_code VARCHAR(80),row_version BIGINT DEFAULT 1,created_at TIMESTAMP(6),updated_at TIMESTAMP(6),UNIQUE(plan_handle,item_sequence),FOREIGN KEY(plan_handle) REFERENCES data_nas_copy_cleanup_plans(plan_handle),FOREIGN KEY(storage_object_id) REFERENCES data_storage_objects(id),FOREIGN KEY(file_id) REFERENCES data_file_resources(id),FOREIGN KEY(source_binding_id) REFERENCES data_file_source_bindings(id))");
            sql.execute("ALTER TABLE data_nas_copy_cleanup_items ADD (intent_digest CHAR(64),lease_epoch BIGINT NOT NULL DEFAULT 0,lease_token_digest CHAR(64),lease_expires_at TIMESTAMP(6),delete_submitted INT NOT NULL DEFAULT 0,delete_acknowledged INT NOT NULL DEFAULT 0,absence_confirmed_at TIMESTAMP(6))");
            sql.execute("CREATE TABLE owned_audit(plan_handle CHAR(40) PRIMARY KEY)");
            sql.update("INSERT INTO core_projects VALUES(7,0,'ACTIVE','ACTIVE','P7','project7','TEST','manager',NULL,NULL),(8,0,'ACTIVE','ACTIVE','P8','project8','TEST','manager',NULL,NULL)");
            sql.update("INSERT INTO core_users VALUES(1,0,'ACTIVE','COMPANY',1)");
            sql.update("INSERT INTO core_system_roles VALUES(1,'SUPER_ADMIN',0)");
            sql.update("INSERT INTO core_user_system_roles VALUES(1,1,0)");
            sql.update("INSERT INTO core_permissions VALUES(1,'CORE_PROJECT_SWITCH','project',0)");
            sql.update("INSERT INTO data_asset_project_path_mappings VALUES(1,7,0,1,'NAS','/synthetic/not-opened')");
        }
        long count(String table) { return sql.queryForObject("SELECT COUNT(*) FROM "+table,Long.class); }
        @Override public void close() { sql.execute("DROP ALL OBJECTS"); sql.execute("SHUTDOWN"); }
    }
    private static void outside() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(TransactionSynchronizationManager.getResourceMap()).isEmpty();
    }
    private static final class MutableClock extends Clock {
        Instant value;
        MutableClock(Instant value) { this.value = value; }
        @Override public Instant instant() { return value; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
    }
    private static String sha(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(Exception failure) { throw new AssertionError(failure); }
    }
}
