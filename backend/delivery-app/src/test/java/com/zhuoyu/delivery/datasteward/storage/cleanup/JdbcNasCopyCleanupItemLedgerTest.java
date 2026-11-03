package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupCommandLedger.Lease;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupCommandLedger.Operation;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupItemLedger.ItemLease;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupNasProofService.VerifiedNasProof;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

/** Local H2 DML lifecycle only. Does not certify MySQL trigger or NAS/SDK behavior. */
class JdbcNasCopyCleanupItemLedgerTest {
    static final Instant NOW=Instant.parse("2026-11-03T00:00:00Z"), OLD=NOW.minusSeconds(1000);
    static final String CHECKSUM="a".repeat(64), PROVIDER="e".repeat(64), MANIFEST="d".repeat(64);

    @Test void requiresActualReadCommittedTransactionOnTheSameDataSource() {
        try(var f=new Fixture()) {
            assertThatThrownBy(f::prepare).hasFieldOrPropertyWithValue("code","NAS_COPY_ITEM_TRANSACTION_REQUIRED");
            var other=new TransactionTemplate(new DataSourceTransactionManager(new DriverManagerDataSource("jdbc:h2:mem:other"+UUID.randomUUID(),"sa","")));
            other.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            assertThatThrownBy(()->other.execute(s->f.prepare())).hasFieldOrPropertyWithValue("code","NAS_COPY_ITEM_TRANSACTION_REQUIRED");
            var rr=new TransactionTemplate(new DataSourceTransactionManager(f.source));rr.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            assertThatThrownBy(()->rr.execute(s->f.prepare())).hasFieldOrPropertyWithValue("code","NAS_COPY_ITEM_TRANSACTION_REQUIRED");
            assertThat(f.row().get("intent_digest")).isNull();
        }
    }

    @Test void durableIntentFenceAndAuditCommitTogetherWithSourceLocksFirstAndRenewedProofTime() {
        try(var f=new Fixture()) {
            ItemLease claim=f.tx.execute(s->f.prepare());
            assertThat(claim.rowVersion()).isEqualTo(2);
            assertThat(f.row()).containsEntry("status","DELETE_REQUESTED");
            assertThat(f.row().get("intent_digest")).asString().matches("[0-9a-f]{64}");
            assertThat(f.fence()).containsEntry("state","FENCED").containsEntry("owner_item_handle",f.item);
            assertThat(f.auditCount()).isEqualTo(1);
            var order=inOrder(f.proof,f.commands);order.verify(f.proof).requireDatabaseSnapshotCurrent();order.verify(f.commands).requireOwned(f.command);
            verify(f.proof,never()).requireCurrentSource();
            assertThat(claim.toString()).isEqualTo("NasCopyCleanupItemLease[redacted]");
            assertThat(f.json(claim)).isEqualTo("{}");
        }
    }

    @Test void sourceProofFailureBeforeItemLocksWritesNothing() {
        try(var f=new Fixture()) {
            doThrow(NasCopyCleanupPolicy.rejected("NAS_COPY_SOURCE_CHANGED")).when(f.proof).requireDatabaseSnapshotCurrent();
            assertThatThrownBy(()->f.tx.execute(s->f.prepare())).hasFieldOrPropertyWithValue("code","NAS_COPY_SOURCE_CHANGED");
            assertThat(f.row().get("intent_digest")).isNull();assertThat(f.fence().get("state")).isEqualTo("OPEN");assertThat(f.auditCount()).isZero();
        }
    }

    @ParameterizedTest @ValueSource(strings={"source_row_version","snapshot_digest","provider_digest","physical_version","row_version"})
    void frozenSourceSnapshotProviderTupleOrExpectedVersionDriftRejects(String field) {
        try(var f=new Fixture()) {
            if(field.equals("source_row_version")||field.equals("row_version")) f.sql.update("UPDATE data_nas_copy_cleanup_items SET "+field+"="+field+"+1");
            else f.sql.update("UPDATE data_nas_copy_cleanup_items SET "+field+"=?","f".repeat(64));
            assertThatThrownBy(()->f.tx.execute(s->f.prepare())).isInstanceOf(RuntimeException.class);
            assertThat(f.row().get("intent_digest")).isNull();assertThat(f.fence().get("state")).isEqualTo("OPEN");
        }
    }

    @ParameterizedTest @ValueSource(strings={"execution_epoch","execution_token_digest","execution_lease_expires_at"})
    void commandOwnerEpochTokenOrExpiryDriftRejects(String field) {
        try(var f=new Fixture()) {
            if(field.equals("execution_epoch"))f.sql.update("UPDATE data_nas_copy_cleanup_plans SET execution_epoch=execution_epoch+1");
            else if(field.equals("execution_token_digest"))f.sql.update("UPDATE data_nas_copy_cleanup_plans SET execution_token_digest=?","f".repeat(64));
            else f.sql.update("UPDATE data_nas_copy_cleanup_plans SET execution_lease_expires_at=?",Timestamp.from(NOW.minusSeconds(1)));
            assertThatThrownBy(()->f.tx.execute(s->f.prepare())).hasFieldOrPropertyWithValue("code","NAS_COPY_COMMAND_LEASE_LOST");
            assertThat(f.row().get("intent_digest")).isNull();
        }
    }

    @ParameterizedTest @ValueSource(strings={"lease_epoch","lease_token_digest","lease_expires_at","row_version"})
    void itemLeaseDriftRejectsBeforeDeleteSubmission(String field) {
        try(var f=new Fixture()) {
            ItemLease claim=f.tx.execute(s->f.prepare());
            if(field.equals("lease_epoch")||field.equals("row_version"))f.sql.update("UPDATE data_nas_copy_cleanup_items SET "+field+"="+field+"+1");
            else if(field.equals("lease_token_digest"))f.sql.update("UPDATE data_nas_copy_cleanup_items SET lease_token_digest=?","f".repeat(64));
            else f.sql.update("UPDATE data_nas_copy_cleanup_items SET lease_expires_at=?",Timestamp.from(NOW.minusSeconds(1)));
            assertThatThrownBy(()->f.tx.execute(s->f.ledger.admitDelete(f.command,claim,f.proof,PROVIDER,f.observation(State.PRESENT_EXACT)))).isInstanceOf(RuntimeException.class);
            assertThat(((Number)f.row().get("delete_submitted")).intValue()).isZero();
        }
    }

    @Test void auditFailureMarksCallerRollbackOnlyEvenIfCallerCatchesTheRejection() {
        try(var f=new Fixture()) {
            f.auditHook=r->{throw new IllegalStateException("sensitive audit failure");};
            assertThatThrownBy(()->f.tx.executeWithoutResult(s->{
                try{f.prepare();}catch(RuntimeException failure){assertThat(failure).hasFieldOrPropertyWithValue("code","NAS_COPY_ITEM_WRITE_UNAVAILABLE").hasNoCause();}
            })).isInstanceOf(UnexpectedRollbackException.class);
            assertThat(f.row().get("status")).isEqualTo("READY");assertThat(f.row().get("intent_digest")).isNull();
            assertThat(f.fence().get("state")).isEqualTo("OPEN");assertThat(f.auditCount()).isZero();
        }
    }

    @Test void twoLiveAdmissionsRecheckButOnlyFirstWritesSubmissionOrAudit() {
        try(var f=new Fixture()) {
            var current=new AtomicReference<>(f.tx.execute(s->f.prepare()));var present=f.observation(State.PRESENT_EXACT);
            Runnable live=()->current.set(f.tx.execute(s->f.ledger.admitDelete(f.command,current.get(),f.proof,PROVIDER,present)));
            var permit=new DeletePermit(f.target,NOW.plusSeconds(100),f.clock,live);
            permit.check(f.target);long version=current.get().rowVersion(),audits=f.auditCount();f.clock.value=NOW.plusSeconds(31);permit.begin(f.target);
            assertThat(current.get().rowVersion()).isEqualTo(version);assertThat(f.auditCount()).isEqualTo(audits);
            assertThat(((Number)f.row().get("delete_submitted")).intValue()).isEqualTo(1);
        }
    }

    @ParameterizedTest @ValueSource(strings={"PAUSE","TOKEN","AUTHORIZATION"})
    void secondLiveAdmissionCannotSkipPauseLostOwnerOrRevokedAuthorization(String change) {
        try(var f=new Fixture()) {
            var current=new AtomicReference<>(f.tx.execute(s->f.prepare()));var present=f.observation(State.PRESENT_EXACT);
            var permit=new DeletePermit(f.target,NOW.plusSeconds(100),f.clock,()->current.set(f.tx.execute(s->f.ledger.admitDelete(f.command,current.get(),f.proof,PROVIDER,present))));
            permit.check(f.target);
            if(change.equals("PAUSE"))f.sql.update("UPDATE data_nas_copy_cleanup_plans SET status='PAUSING'");
            else if(change.equals("TOKEN"))f.sql.update("UPDATE data_nas_copy_cleanup_plans SET execution_token_digest=?","f".repeat(64));
            else f.sql.update("UPDATE owned_authorization SET allowed=0");
            assertThatThrownBy(()->permit.begin(f.target)).hasFieldOrPropertyWithValue("code","NAS_COPY_DELETE_ADMISSION_REJECTED");
            assertThat(f.fence().get("state")).isEqualTo("FENCED");
        }
    }

    @Test void newReferenceBetweenIntentAndSdkAdmissionKeepsFenceAndDoesNotSubmit() {
        try(var f=new Fixture()) {
            ItemLease claim=f.tx.execute(s->f.prepare());f.sql.update("INSERT INTO owned_refs VALUES(11)");
            assertThatThrownBy(()->f.tx.execute(s->f.ledger.admitDelete(f.command,claim,f.proof,PROVIDER,f.observation(State.PRESENT_EXACT))))
                .hasFieldOrPropertyWithValue("code","NAS_COPY_ITEM_REFERENCES_NOT_CLEAR");
            assertThat(((Number)f.row().get("delete_submitted")).intValue()).isZero();assertThat(f.fence().get("state")).isEqualTo("FENCED");
        }
    }

    @Test void uncertainRecoveryKeepsOriginalIntentAndRequiresNewExactObservation() {
        try(var f=new Fixture()) {
            ItemLease first=f.tx.execute(s->f.prepare());ItemLease submitted=f.tx.execute(s->f.ledger.admitDelete(f.command,first,f.proof,PROVIDER,f.observation(State.PRESENT_EXACT)));
            ItemLease unknown=f.tx.execute(s->f.ledger.outcomeUnknown(f.command,submitted,f.proof,PROVIDER));String intent=(String)f.row().get("intent_digest");
            f.clock.value=NOW.plusSeconds(301);when(f.proof.observedAt()).thenReturn(f.clock.value);
            f.command=f.tx.execute(s->f.commands.begin(f.plan,1,"8".repeat(64),"9".repeat(64),MANIFEST,2,Operation.RETRY,1)).lease();
            ItemLease recovered=f.tx.execute(s->f.ledger.recover(f.command,f.item,unknown.rowVersion(),f.target,PROVIDER,f.proof));
            assertThat(f.row()).containsEntry("intent_digest",intent).containsEntry("status","OUTCOME_UNKNOWN");
            assertThatThrownBy(()->f.tx.execute(s->f.ledger.admitDelete(f.command,recovered,f.proof,PROVIDER,new Observation(f.target,State.PRESENT_EXACT,PROVIDER,NOW))))
                .hasFieldOrPropertyWithValue("code","NAS_COPY_OBSERVATION_INVALID");
            f.tx.executeWithoutResult(s->f.ledger.confirmAbsent(f.command,recovered,f.proof,PROVIDER,f.observation(State.ABSENT_EXACT)));
            assertThat(f.row()).containsEntry("status","ABSENT_CONFIRMED").containsEntry("lease_token_digest",null).containsEntry("lease_expires_at",null);
            assertThat(f.fence()).containsEntry("state","OPEN").containsEntry("owner_item_handle",null);
            assertThat(((Number)f.sql.queryForMap("SELECT * FROM data_storage_objects").get("delete_token")).longValue()).isEqualTo(11);
        }
    }

    @Test void pausingAndExpiredPlanAllowOwnedAbsenceFinalizationButNoNewDelete() {
        try(var f=new Fixture()) {
            ItemLease claim=f.tx.execute(s->f.prepare());f.sql.update("UPDATE data_nas_copy_cleanup_plans SET status='PAUSING',expires_at=?",Timestamp.from(NOW.minusSeconds(1)));
            assertThatThrownBy(()->f.tx.execute(s->f.ledger.admitDelete(f.command,claim,f.proof,PROVIDER,f.observation(State.PRESENT_EXACT)))).hasFieldOrPropertyWithValue("code","NAS_COPY_PLAN_PAUSED");
            f.tx.executeWithoutResult(s->f.ledger.confirmAbsent(f.command,claim,f.proof,PROVIDER,f.observation(State.ABSENT_EXACT)));
            assertThat(f.row().get("status")).isEqualTo("ABSENT_CONFIRMED");
        }
    }

    @ParameterizedTest @ValueSource(strings={"AUDIT","AUTHORIZATION","ITEM_EXPIRY","SOURCE"})
    void lateReceiptFailureRollsBackTombstoneAuditItemAndFence(String failure) {
        try(var f=new Fixture()) {
            ItemLease claim=f.tx.execute(s->f.prepare());long audits=f.auditCount();
            f.auditHook=r->{if(!r.event().equals("ABSENCE_CONFIRMED"))return;
                switch(failure){
                    case "AUDIT" -> throw new IllegalStateException("secret");
                    case "AUTHORIZATION" -> f.sql.update("UPDATE owned_authorization SET allowed=0");
                    case "ITEM_EXPIRY" -> f.clock.value=NOW.plusSeconds(301);
                    case "SOURCE" -> doThrow(NasCopyCleanupPolicy.rejected("NAS_COPY_SOURCE_CHANGED")).when(f.proof).requireDatabaseSnapshotCurrent();
                }};
            assertThatThrownBy(()->f.tx.executeWithoutResult(s->f.ledger.confirmAbsent(f.command,claim,f.proof,PROVIDER,f.observation(State.ABSENT_EXACT)))).isInstanceOf(RuntimeException.class);
            assertThat(f.row().get("status")).isEqualTo("DELETE_REQUESTED");assertThat(f.fence().get("state")).isEqualTo("FENCED");
            assertThat(f.sql.queryForObject("SELECT deleted FROM data_storage_objects",Integer.class)).isZero();assertThat(f.auditCount()).isEqualTo(audits);
        }
    }

    @Test void presentWrongTupleWrongProviderAndPreIntentAbsenceCannotRetireAnObject() {
        try(var f=new Fixture()) {
            ItemLease claim=f.tx.execute(s->f.prepare());
            var wrong=new Target(11,"MINIO","private-bucket","other-key","physical-version","etag-one",CHECKSUM,3);
            for(var observation:List.of(f.observation(State.PRESENT_EXACT),new Observation(wrong,State.ABSENT_EXACT,PROVIDER,NOW),new Observation(f.target,State.ABSENT_EXACT,"f".repeat(64),NOW),new Observation(f.target,State.ABSENT_EXACT,PROVIDER,NOW.minusSeconds(1)))) {
                assertThatThrownBy(()->f.tx.executeWithoutResult(s->f.ledger.confirmAbsent(f.command,claim,f.proof,PROVIDER,observation))).hasFieldOrPropertyWithValue("code","NAS_COPY_OBSERVATION_INVALID");
            }
            assertThat(f.sql.queryForObject("SELECT deleted FROM data_storage_objects",Integer.class)).isZero();
        }
    }


    @Test void deadlineBlocksTheSecondCallbackWithoutSdkOrLateWritesAndKeepsRecoverableIntent() {
        try(var f=new Fixture()) {
            var current=new AtomicReference<>(f.tx.execute(s->f.prepare()));var present=f.observation(State.PRESENT_EXACT);
            var permit=new DeletePermit(f.target,f.command.expires(),f.clock,()->current.set(f.tx.execute(s->f.ledger.admitDelete(f.command,current.get(),f.proof,PROVIDER,present))));
            permit.check(f.target);var before=f.row();long audits=f.auditCount();f.clock.value=NOW.plusSeconds(301);
            var sdkCalls=new java.util.concurrent.atomic.AtomicInteger();
            assertThatThrownBy(()->{permit.begin(f.target);sdkCalls.incrementAndGet();}).hasFieldOrPropertyWithValue("code","NAS_COPY_DELETE_PERMIT_INVALID");
            assertThat(sdkCalls.get()).isZero();assertThat(f.row()).isEqualTo(before);assertThat(f.auditCount()).isEqualTo(audits);
            assertThat(f.row().get("status")).isEqualTo("DELETE_REQUESTED");assertThat(f.fence().get("state")).isEqualTo("FENCED");
        }
    }

    @Test void absenceOlderThanThirtySecondsIsNotACompletionReceipt() {
        try(var f=new Fixture()) {
            ItemLease claim=f.tx.execute(s->f.prepare());Observation absent=f.observation(State.ABSENT_EXACT);f.clock.value=NOW.plusSeconds(31);
            assertThatThrownBy(()->f.tx.executeWithoutResult(s->f.ledger.confirmAbsent(f.command,claim,f.proof,PROVIDER,absent)))
                .hasFieldOrPropertyWithValue("code","NAS_COPY_OBSERVATION_INVALID");
            assertThat(f.sql.queryForObject("SELECT deleted FROM data_storage_objects",Integer.class)).isZero();
        }
    }

    static final class Fixture implements AutoCloseable {
        final DriverManagerDataSource source=new DriverManagerDataSource("jdbc:h2:mem:item_"+UUID.randomUUID().toString().replace("-","")+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        final JdbcTemplate sql=new JdbcTemplate(source);
        final NamedParameterJdbcTemplate jdbc=new NamedParameterJdbcTemplate(source);
        final TransactionTemplate tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        final MutableClock clock=new MutableClock();
        final JdbcNasCopyCleanupCommandLedger commands=spy(new JdbcNasCopyCleanupCommandLedger(jdbc,clock));
        final VerifiedNasProof proof=mock(VerifiedNasProof.class);
        final NasCopyCleanupReferenceInspector inspector=mock(NasCopyCleanupReferenceInspector.class);
        final String plan="ncp_"+UUID.randomUUID(),item="nci_"+UUID.randomUUID();
        final Target target=new Target(11,"MINIO","private-bucket","synthetic/key","physical-version","etag-one",CHECKSUM,3);
        final JdbcNasCopyCleanupItemLedger ledger;
        Lease command;
        Consumer<JdbcNasCopyCleanupItemLedger.Receipt> auditHook=r->{};
        Fixture() {
            tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            sql.execute("CREATE TABLE core_projects(id BIGINT PRIMARY KEY,deleted INT,status VARCHAR(24))");
            sql.execute("CREATE TABLE core_users(id BIGINT PRIMARY KEY,deleted INT,status VARCHAR(24))");
            sql.execute("CREATE TABLE data_file_resources(id BIGINT PRIMARY KEY,project_id BIGINT,checksum CHAR(64),deleted INT,logical_quarantine_record_id BIGINT)");
            sql.execute("CREATE TABLE data_file_source_bindings(id BIGINT PRIMARY KEY,file_id BIGINT,project_id BIGINT,row_version BIGINT,size_bytes BIGINT,source_mtime_millis BIGINT,checksum CHAR(64),source_path_digest CHAR(64),source_locator VARCHAR(2048),source_provider VARCHAR(32),source_state VARCHAR(32),authority_mode VARCHAR(32),deleted INT,delete_token BIGINT)");
            sql.execute("CREATE TABLE data_storage_objects(id BIGINT PRIMARY KEY,provider VARCHAR(32),bucket VARCHAR(255),object_key VARCHAR(1024),object_version VARCHAR(128),etag VARCHAR(255),checksum CHAR(64),size_bytes BIGINT,source_provider VARCHAR(32),source_uri_digest CHAR(64),source_path_digest CHAR(64),storage_state VARCHAR(32),migration_status VARCHAR(32),created_at TIMESTAMP(6),updated_at TIMESTAMP(6),last_verified_at TIMESTAMP(6),deleted INT,delete_token BIGINT)");
            sql.execute("CREATE TABLE data_object_migration_tasks(id BIGINT PRIMARY KEY,project_id BIGINT,file_id BIGINT,target_object_id BIGINT)");
            sql.execute("CREATE TABLE data_file_object_versions(id BIGINT PRIMARY KEY,file_id BIGINT,storage_object_id BIGINT)");
            sql.execute("CREATE TABLE data_nas_copy_key_fences(key_digest CHAR(64) PRIMARY KEY,provider VARCHAR(32),bucket VARCHAR(255),object_key VARCHAR(1024),state VARCHAR(16),owner_item_handle CHAR(40))");
            sql.execute("CREATE TABLE data_nas_copy_cleanup_plans(plan_handle CHAR(40) PRIMARY KEY,project_id BIGINT NOT NULL,requested_by BIGINT NOT NULL,idempotency_digest CHAR(64) NOT NULL,request_digest CHAR(64) NOT NULL,manifest_digest CHAR(64) NOT NULL,cutoff_at TIMESTAMP(6) NOT NULL,expires_at TIMESTAMP(6) NOT NULL,max_delete_bytes BIGINT NOT NULL,status VARCHAR(32) DEFAULT 'DRAFT',row_version BIGINT DEFAULT 1,created_at TIMESTAMP(6),updated_at TIMESTAMP(6),CONSTRAINT uk_nas_copy_plan_request UNIQUE(project_id,requested_by,idempotency_digest),FOREIGN KEY(project_id) REFERENCES core_projects(id),FOREIGN KEY(requested_by) REFERENCES core_users(id))");
            sql.execute("CREATE TABLE data_nas_copy_cleanup_items(item_handle CHAR(40) PRIMARY KEY,plan_handle CHAR(40) NOT NULL,item_sequence INT NOT NULL,storage_object_id BIGINT NOT NULL,file_id BIGINT,source_binding_id BIGINT,source_row_version BIGINT,source_mtime_millis BIGINT,source_uri_digest VARCHAR(128),source_path_digest VARCHAR(128),source_observed_at TIMESTAMP(6),provider VARCHAR(32),bucket VARCHAR(255),object_key VARCHAR(1024),physical_version VARCHAR(255),etag VARCHAR(255),checksum CHAR(64),size_bytes BIGINT,object_created_at TIMESTAMP(6),object_updated_at TIMESTAMP(6),key_digest CHAR(64),physical_digest CHAR(64),provider_digest CHAR(64),snapshot_digest CHAR(64) NOT NULL,status VARCHAR(24) NOT NULL,reason_code VARCHAR(80),row_version BIGINT DEFAULT 1,created_at TIMESTAMP(6),updated_at TIMESTAMP(6),UNIQUE(plan_handle,item_sequence),FOREIGN KEY(plan_handle) REFERENCES data_nas_copy_cleanup_plans(plan_handle),FOREIGN KEY(storage_object_id) REFERENCES data_storage_objects(id),FOREIGN KEY(file_id) REFERENCES data_file_resources(id),FOREIGN KEY(source_binding_id) REFERENCES data_file_source_bindings(id))");
            sql.execute("CREATE TABLE owned_audit(plan_handle CHAR(40) PRIMARY KEY)");
            sql.execute("ALTER TABLE data_nas_copy_cleanup_plans ADD (execution_command_id BIGINT,execution_epoch BIGINT DEFAULT 0,execution_token_digest CHAR(64),execution_lease_expires_at TIMESTAMP(6))");
            sql.execute("ALTER TABLE data_nas_copy_cleanup_items ADD (lease_epoch BIGINT DEFAULT 0,lease_token_digest CHAR(64),lease_expires_at TIMESTAMP(6),intent_digest CHAR(64),delete_submitted INT DEFAULT 0,delete_acknowledged INT DEFAULT 0,absence_confirmed_at TIMESTAMP(6))");
            sql.execute("ALTER TABLE data_nas_copy_key_fences ADD row_version BIGINT DEFAULT 0");
            sql.execute("CREATE TABLE data_nas_copy_cleanup_commands(id BIGINT AUTO_INCREMENT PRIMARY KEY,plan_handle CHAR(40),requested_by BIGINT,idempotency_digest CHAR(64),request_digest CHAR(64),operation VARCHAR(16),status VARCHAR(16),safe_receipt_json JSON,created_at TIMESTAMP(6),completed_at TIMESTAMP(6))");
            sql.execute("CREATE TABLE owned_item_audit(event VARCHAR(32),state VARCHAR(24))");
            sql.execute("CREATE TABLE owned_authorization(project BIGINT,actor BIGINT,allowed INT)");
            sql.execute("CREATE TABLE owned_refs(object_id BIGINT)");
            sql.update("INSERT INTO core_projects VALUES(7,0,'ACTIVE')");sql.update("INSERT INTO core_users VALUES(1,0,'ACTIVE')");
            sql.update("INSERT INTO data_file_resources VALUES(9,7,?,0,NULL)",CHECKSUM);
            sql.update("INSERT INTO data_file_source_bindings VALUES(13,9,7,2,3,1000,?,?,?,'NAS','SOURCE_ACTIVE','NAS_SOURCE',0,0)",CHECKSUM,"c".repeat(64),"synthetic-source");
            sql.update("INSERT INTO data_storage_objects VALUES(11,'MINIO','private-bucket','synthetic/key','physical-version','etag-one',?,3,'NAS',?,?,'OBJECT_STORED','COMPLETED',?,?,?,0,0)",CHECKSUM,"b".repeat(64),"c".repeat(64),Timestamp.from(OLD),Timestamp.from(OLD),Timestamp.from(OLD));
            sql.update("INSERT INTO owned_authorization VALUES(7,1,1)");
            sql.update("INSERT INTO data_nas_copy_cleanup_plans(plan_handle,project_id,requested_by,idempotency_digest,request_digest,manifest_digest,cutoff_at,expires_at,max_delete_bytes,status,row_version) VALUES(?,7,1,?,?,?, ?,?,3,'DRAFT',1)",plan,"1".repeat(64),"2".repeat(64),MANIFEST,Timestamp.from(NOW.minusSeconds(500)),Timestamp.from(NOW.plusSeconds(3600)));
            String snapshot=hash(Arrays.asList("nas-copy-plan-item-v1",11L,9L,13L,2L,1000L,"b".repeat(64),"c".repeat(64),NOW.minusSeconds(2).toString(),target.provider(),target.bucket(),target.objectKey(),target.versionId(),target.etag(),target.checksum(),3L,OLD.toString(),OLD.toString(),target.keyDigest(),target.physicalDigest(),PROVIDER,"READY",null));
            sql.update("INSERT INTO data_nas_copy_cleanup_items(item_handle,plan_handle,item_sequence,storage_object_id,file_id,source_binding_id,source_row_version,source_mtime_millis,source_uri_digest,source_path_digest,source_observed_at,provider,bucket,object_key,physical_version,etag,checksum,size_bytes,object_created_at,object_updated_at,key_digest,physical_digest,provider_digest,snapshot_digest,status,row_version) VALUES(?,?,1,11,9,13,2,1000,?,?,?,'MINIO','private-bucket','synthetic/key','physical-version','etag-one',?,3,?,?,?,?,?,?,'READY',1)",item,plan,"b".repeat(64),"c".repeat(64),Timestamp.from(NOW.minusSeconds(2)),CHECKSUM,Timestamp.from(OLD),Timestamp.from(OLD),target.keyDigest(),target.physicalDigest(),PROVIDER,snapshot);
            sql.update("INSERT INTO data_nas_copy_key_fences(key_digest,provider,bucket,object_key,state) VALUES(?,'MINIO','private-bucket','synthetic/key','OPEN')",target.keyDigest());
            when(proof.sourceBindingId()).thenReturn(13L);when(proof.sourceRowVersion()).thenReturn(2L);
            when(proof.sourceMtimeMillis()).thenReturn(1000L);when(proof.sizeBytes()).thenReturn(3L);
            when(proof.checksum()).thenReturn(CHECKSUM);when(proof.observedAt()).thenReturn(NOW.minusSeconds(1));when(proof.sourceLocatorDigest()).thenReturn("b".repeat(64));
            when(inspector.inspect(anyLong(),anyLong(),any(),any(),any(),any())).thenAnswer(inv->{
                var result=mock(NasCopyCleanupReferenceInspector.Inspection.class);
                when(result.reasonCode()).thenReturn(sql.queryForObject("SELECT COUNT(*) FROM owned_refs",Long.class)==0?"NAS_COPY_REFERENCES_CLEAR":"NAS_COPY_REFERENCE_PRESENT");return result;});
            ledger=new JdbcNasCopyCleanupItemLedger(jdbc,clock,commands,inspector,(project,actor)->{
                NasCopyCleanupPolicy.require(sql.queryForObject("SELECT COUNT(*) FROM owned_authorization WHERE project=? AND actor=? AND allowed=1",Long.class,project,actor)==1,"NAS_COPY_ACCESS_REVOKED");
            },r->{sql.update("INSERT INTO owned_item_audit VALUES(?,?)",r.event(),r.state());auditHook.accept(r);});
            command=tx.execute(s->commands.begin(plan,1,"3".repeat(64),"4".repeat(64),MANIFEST,1,Operation.EXECUTE,1)).lease();
        }
        ItemLease prepare(){return ledger.prepareDelete(command,item,1,target,PROVIDER,proof);}
        Observation observation(State state){return new Observation(target,state,PROVIDER,clock.instant());}
        Map<String,Object> row(){return sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items");}
        Map<String,Object> fence(){return sql.queryForMap("SELECT * FROM data_nas_copy_key_fences");}
        long auditCount(){return sql.queryForObject("SELECT COUNT(*) FROM owned_item_audit",Long.class);}
        String json(Object o){try{return new ObjectMapper().writeValueAsString(o);}catch(Exception e){throw new AssertionError(e);}}
        @Override public void close(){sql.execute("DROP ALL OBJECTS");sql.execute("SHUTDOWN");}
    }
    static String hash(Object value){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(new ObjectMapper().writeValueAsBytes(value)));}catch(Exception e){throw new AssertionError(e);}}
    static final class MutableClock extends Clock {
        Instant value=NOW;
        @Override public ZoneId getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone){return this;}
        @Override public Instant instant(){return value;}
    }
}
