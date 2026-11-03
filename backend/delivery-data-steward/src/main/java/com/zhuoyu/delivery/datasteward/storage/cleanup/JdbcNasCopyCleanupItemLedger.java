package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupCommandLedger.Lease;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupNasProofService.VerifiedNasProof;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.Observation;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.State;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.Target;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** SQL-only durable item lifecycle. Trusted in-package orchestration owns all NAS and SDK I/O. */
final class JdbcNasCopyCleanupItemLedger {
    private static final String INVALID = "NAS_COPY_ITEM_INVALID";
    private static final String CHANGED = "NAS_COPY_ITEM_CHANGED";
    private static final String LOST = "NAS_COPY_ITEM_LEASE_LOST";
    private static final String TRANSACTION = "NAS_COPY_ITEM_TRANSACTION_REQUIRED";
    private static final String UNAVAILABLE = "NAS_COPY_ITEM_WRITE_UNAVAILABLE";
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private final JdbcNasCopyCleanupCommandLedger commands;
    private final NasCopyCleanupReferenceInspector inspector;
    private final Authorization authorization;
    private final Audit audit;
    private final TransactionTemplate existing;

    JdbcNasCopyCleanupItemLedger(NamedParameterJdbcTemplate jdbc, Clock clock,
        JdbcNasCopyCleanupCommandLedger commands, NasCopyCleanupReferenceInspector inspector,
        Authorization authorization, Audit audit) {
        this.jdbc=Objects.requireNonNull(jdbc);this.clock=Objects.requireNonNull(clock);
        this.commands=Objects.requireNonNull(commands);this.inspector=Objects.requireNonNull(inspector);
        this.authorization=Objects.requireNonNull(authorization);this.audit=Objects.requireNonNull(audit);
        var manager=new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getJdbcTemplate().getDataSource()));
        manager.setValidateExistingTransaction(true);existing=new TransactionTemplate(manager);
        existing.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
        existing.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    ItemLease prepareDelete(Lease command, String item, long version, Target target,
        String providerDigest, VerifiedNasProof proof) {
        return atomic(()->{
            Context c=lock(command,item,version,target,providerDigest,proof,false);
            commands.requireDeleteAllowed(command);
            require("READY".equals(c.row.get("status"))&&c.row.get("intent_digest")==null
                &&c.row.get("lease_token_digest")==null&&c.row.get("lease_expires_at")==null
                &&number(c.row.get("delete_submitted"))==0&&number(c.row.get("delete_acknowledged"))==0,CHANGED);
            requireBatchRoom(command);
            String intent=hash(List.of("nas-copy-delete-intent-v1",command.plan(),item,
                c.row.get("snapshot_digest"),target.physicalDigest(),providerDigest,UUID.randomUUID().toString()));
            ItemLease claimed=newLease(command,c,intent);
            var p=cas(c).addValue("intent",intent).addValue("epoch",claimed.epoch)
                .addValue("token",claimed.token).addValue("expires",Timestamp.from(claimed.expires));
            require(jdbc.update("""
                UPDATE data_nas_copy_cleanup_items SET status='DELETE_REQUESTED',intent_digest=:intent,
                    lease_epoch=:epoch,lease_token_digest=:token,lease_expires_at=:expires,row_version=row_version+1
                """+CAS,p)==1,LOST);
            require(jdbc.update("""
                UPDATE data_nas_copy_key_fences SET state='FENCED',owner_item_handle=:item,row_version=row_version+1
                WHERE key_digest=:key AND state='OPEN' AND owner_item_handle IS NULL AND row_version=:fenceVersion
                """,p.addValue("key",target.keyDigest()).addValue("fenceVersion",number(c.fence.get("row_version"))))==1,CHANGED);
            auditAndRecheck(command,claimed,proof,providerDigest,"DELETE_INTENT","DELETE_REQUESTED");
            return claimed;
        });
    }

    /** RETRY adopts only an expired original intent; the next SDK action must be inspect, never delete. */
    ItemLease recover(Lease command, String item, long version, Target target,
        String providerDigest, VerifiedNasProof proof) {
        return atomic(()->{
            Context c=lock(command,item,version,target,providerDigest,proof,true);
            commands.requireClaimable(command);
            require(command.operation()==JdbcNasCopyCleanupCommandLedger.Operation.RETRY,"NAS_COPY_RECOVERY_REQUIRED");
            requireIntent(c.row);
            require(number(c.row.get("lease_epoch"))<command.epoch()
                &&c.row.get("lease_expires_at")!=null&&!now().isBefore(instant(c.row.get("lease_expires_at"))),LOST);
            requireBatchRoom(command);
            ItemLease claimed=newLease(command,c,(String)c.row.get("intent_digest"));
            require(jdbc.update("""
                UPDATE data_nas_copy_cleanup_items SET status='OUTCOME_UNKNOWN',lease_epoch=:epoch,
                    lease_token_digest=:token,lease_expires_at=:expires,row_version=row_version+1
                """+CAS,cas(c).addValue("epoch",claimed.epoch).addValue("token",claimed.token)
                .addValue("expires",Timestamp.from(claimed.expires)))==1,LOST);
            auditAndRecheck(command,claimed,proof,providerDigest,"INTENT_RECOVERED","OUTCOME_UNKNOWN");
            return claimed;
        });
    }

    /** The internal adapter's fresh PRESENT observation is mandatory, including on recovery. */
    ItemLease admitDelete(Lease command, ItemLease claim, VerifiedNasProof proof,
        String providerDigest, Observation present) {
        return atomic(()->{
            Context c=owned(command,claim,proof,providerDigest);
            observation(claim,present,State.PRESENT_EXACT);
            commands.requireDeleteAllowed(command);
            // Adapter check()/begin() both revalidate. The current lease's second admission is read-only.
            if(number(c.row.get("delete_submitted"))==1&&"DELETE_REQUESTED".equals(c.row.get("status")))return claim;
            ItemLease next=new ItemLease(claim.plan,claim.item,claim.command,claim.actor,claim.version+1,claim.epoch,
                claim.token,claim.expires,claim.intent,claim.target,claim.providerDigest,now(),claim.presentFloor);
            require(jdbc.update("""
                UPDATE data_nas_copy_cleanup_items SET status='DELETE_REQUESTED',delete_submitted=1,row_version=row_version+1
                """+CAS,cas(c))==1,LOST);
            auditAndRecheck(command,next,proof,providerDigest,"DELETE_SUBMITTED","DELETE_REQUESTED");
            commands.requireDeleteAllowed(command);
            return next;
        });
    }

    ItemLease outcomeUnknown(Lease command, ItemLease claim, VerifiedNasProof proof, String providerDigest) {
        return atomic(()->{
            Context c=owned(command,claim,proof,providerDigest);
            ItemLease next=advance(claim);
            require(jdbc.update("UPDATE data_nas_copy_cleanup_items SET status='OUTCOME_UNKNOWN',row_version=row_version+1"+CAS,cas(c))==1,LOST);
            auditAndRecheck(command,next,proof,providerDigest,"OUTCOME_UNKNOWN","OUTCOME_UNKNOWN");
            return next;
        });
    }

    /** Observation is not an unforgeable token: only trusted package orchestration may call this. */
    void confirmAbsent(Lease command, ItemLease claim, VerifiedNasProof proof,
        String providerDigest, Observation absent) {
        atomic(()->{
            Context c=owned(command,claim,proof,providerDigest);
            observation(claim,absent,State.ABSENT_EXACT);
            // V115 requires a still-owned intent and live item lease while the old object is tombstoned.
            require(jdbc.update("""
                UPDATE data_storage_objects SET deleted=1,delete_token=id
                WHERE id=:object AND deleted=0 AND delete_token=0
                """,new MapSqlParameterSource("object",claim.target.storageObjectId()))==1,CHANGED);
            audit.record(receipt(command,claim,c.project,"ABSENCE_CONFIRMED","ABSENT_CONFIRMED",claim.version+1));
            // Receipt callbacks may take time or revoke access. Any late failure rolls back the tombstone and audit.
            proof.requireDatabaseSnapshotCurrent();requireProof(c.row,claim.target,proof);
            commands.requireOwned(command);authorization.require(c.project,command.actor());requireFresh(claim);
            requireTransaction();
            require(jdbc.update("""
                UPDATE data_nas_copy_cleanup_items SET status='ABSENT_CONFIRMED',absence_confirmed_at=:observed,
                    lease_token_digest=NULL,lease_expires_at=NULL,row_version=row_version+1
                """+CAS,cas(c).addValue("observed",Timestamp.from(absent.observedAt())))==1,LOST);
            require(jdbc.update("""
                UPDATE data_nas_copy_key_fences SET state='OPEN',owner_item_handle=NULL,row_version=row_version+1
                WHERE key_digest=:key AND state='FENCED' AND owner_item_handle=:item AND row_version=:fenceVersion
                """,new MapSqlParameterSource("key",claim.target.keyDigest()).addValue("item",claim.item)
                .addValue("fenceVersion",number(c.fence.get("row_version"))))==1,CHANGED);
            commands.requireOwned(command);authorization.require(c.project,command.actor());requireFresh(claim);
            return null;
        });
    }

    private Context owned(Lease command, ItemLease claim, VerifiedNasProof proof, String providerDigest) {
        require(claim!=null&&command!=null&&claim.plan.equals(command.plan())&&claim.command==command.commandId()
            &&claim.actor==command.actor()&&claim.epoch==command.epoch(),LOST);
        requireFresh(claim);
        Context c=lock(command,claim.item,claim.version,claim.target,providerDigest,proof,true);
        requireIntent(c.row);
        require(claim.epoch==number(c.row.get("lease_epoch"))&&claim.token.equals(c.row.get("lease_token_digest"))
            &&claim.expires.equals(instant(c.row.get("lease_expires_at")))&&claim.intent.equals(c.row.get("intent_digest"))
            &&claim.providerDigest.equals(providerDigest),LOST);
        requireFresh(claim);return c;
    }

    private Context lock(Lease command,String item,long version,Target target,String providerDigest,
        VerifiedNasProof proof,boolean fenced) {
        require(command!=null&&item!=null&&item.matches("nci_[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
            &&version>=1&&target!=null&&digest(providerDigest)&&proof!=null,INVALID);
        // This must precede every plan/command/item/key/object lock; it performs no NAS I/O.
        proof.requireDatabaseSnapshotCurrent();
        commands.requireOwned(command);
        var p=new MapSqlParameterSource("plan",command.plan()).addValue("item",item);
        Map<String,Object> plan=one("SELECT * FROM data_nas_copy_cleanup_plans WHERE plan_handle=:plan FOR UPDATE",p);
        long project=number(plan.get("project_id"));authorization.require(project,command.actor());
        Map<String,Object> row=one("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=:plan AND item_handle=:item FOR UPDATE",p);
        require(number(row.get("row_version"))==version,CHANGED);
        requireTarget(row,target,providerDigest);requireProof(row,target,proof);
        Map<String,Object> fence=one("SELECT * FROM data_nas_copy_key_fences WHERE key_digest=:key FOR UPDATE",
            new MapSqlParameterSource("key",target.keyDigest()));
        require(target.provider().equals(fence.get("provider"))&&target.bucket().equals(fence.get("bucket"))
            &&target.objectKey().equals(fence.get("object_key"))&&(fenced
                ? "FENCED".equals(fence.get("state"))&&item.equals(fence.get("owner_item_handle"))
                : "OPEN".equals(fence.get("state"))&&fence.get("owner_item_handle")==null),CHANGED);
        Map<String,Object> object=one("SELECT * FROM data_storage_objects WHERE id=:object FOR UPDATE",
            new MapSqlParameterSource("object",target.storageObjectId()));
        require(number(object.get("deleted"))==0&&number(object.get("delete_token"))==0,CHANGED);
        require(target.provider().equals(object.get("provider"))&&target.bucket().equals(object.get("bucket"))
            &&target.objectKey().equals(object.get("object_key"))&&target.versionId().equals(object.get("object_version"))
            &&target.etag().equals(object.get("etag"))&&target.checksum().equals(object.get("checksum"))
            &&target.sizeBytes()==number(object.get("size_bytes"))
            &&instant(row.get("object_created_at")).equals(instant(object.get("created_at")))
            &&instant(row.get("object_updated_at")).equals(instant(object.get("updated_at"))),CHANGED);
        var inspection=inspector.inspect(project,number(row.get("file_id")),target,instant(plan.get("cutoff_at")),item,proof);
        require(inspection!=null&&"NAS_COPY_REFERENCES_CLEAR".equals(inspection.reasonCode()),"NAS_COPY_ITEM_REFERENCES_NOT_CLEAR");
        // Recheck after lock waits and bounded reference inspection, before any write.
        proof.requireDatabaseSnapshotCurrent();requireProof(row,target,proof);
        commands.requireOwned(command);authorization.require(project,command.actor());
        return new Context(plan,row,fence,target,project);
    }

    private void requireTarget(Map<String,Object> r,Target t,String provider) {
        require(t.storageObjectId()==number(r.get("storage_object_id"))&&t.provider().equals(r.get("provider"))
            &&t.bucket().equals(r.get("bucket"))&&t.objectKey().equals(r.get("object_key"))
            &&t.versionId().equals(r.get("physical_version"))&&t.etag().equals(r.get("etag"))
            &&t.checksum().equals(r.get("checksum"))&&t.sizeBytes()==number(r.get("size_bytes"))
            &&t.keyDigest().equals(r.get("key_digest"))&&t.physicalDigest().equals(r.get("physical_digest"))
            &&provider.equals(r.get("provider_digest")),CHANGED);
        // Original observation time is immutable plan input; a fresh proof may have a newer time.
        String frozen=hash(Arrays.asList("nas-copy-plan-item-v1",t.storageObjectId(),number(r.get("file_id")),
            number(r.get("source_binding_id")),number(r.get("source_row_version")),number(r.get("source_mtime_millis")),
            r.get("source_uri_digest"),r.get("source_path_digest"),instant(r.get("source_observed_at")).toString(),
            t.provider(),t.bucket(),t.objectKey(),t.versionId(),t.etag(),t.checksum(),t.sizeBytes(),
            instant(r.get("object_created_at")).toString(),instant(r.get("object_updated_at")).toString(),
            t.keyDigest(),t.physicalDigest(),provider,"READY",null));
        require(frozen.equals(r.get("snapshot_digest")),"NAS_COPY_ITEM_SNAPSHOT_CHANGED");
    }

    private void requireProof(Map<String,Object> row,Target target,VerifiedNasProof proof) {
        Instant observed=proof.observedAt(),now=now();
        require(observed!=null&&!observed.isAfter(now)&&!observed.isBefore(now.minusSeconds(300))
            &&proof.sourceBindingId()==number(row.get("source_binding_id"))
            &&proof.sourceRowVersion()==number(row.get("source_row_version"))
            &&proof.sourceMtimeMillis()==number(row.get("source_mtime_millis"))
            &&proof.sizeBytes()==target.sizeBytes()&&target.checksum().equals(proof.checksum())
            &&Objects.equals(row.get("source_uri_digest"),proof.sourceLocatorDigest()),"NAS_COPY_SOURCE_CHANGED");
    }

    private void auditAndRecheck(Lease command,ItemLease claim,VerifiedNasProof proof,String provider,String event,String state) {
        long project=number(one("SELECT project_id FROM data_nas_copy_cleanup_plans WHERE plan_handle=:plan",
            new MapSqlParameterSource("plan",command.plan())).get("project_id"));
        audit.record(receipt(command,claim,project,event,state,claim.version));
        requireTransaction();owned(command,claim,proof,provider);
    }

    private void observation(ItemLease claim,Observation value,State state) {
        require(value!=null&&value.state()==state&&claim.target.equals(value.target())
            &&claim.providerDigest.equals(value.providerDigest())
            &&!value.observedAt().isBefore(state==State.PRESENT_EXACT?claim.presentFloor:claim.observationFloor)
            &&!value.observedAt().isAfter(now())
            &&(state==State.PRESENT_EXACT||!value.observedAt().isBefore(now().minusSeconds(30))),
            "NAS_COPY_OBSERVATION_INVALID");
    }

    private void requireBatchRoom(Lease command) {
        Long count=jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_items WHERE plan_handle=:plan AND lease_epoch=:epoch",
            new MapSqlParameterSource("plan",command.plan()).addValue("epoch",command.epoch()),Long.class);
        require(count!=null&&count<command.limit(),"NAS_COPY_COMMAND_BATCH_LIMIT");
    }

    private ItemLease newLease(Lease command,Context c,String intent) {
        Instant now=now(),expires=command.expires();
        return new ItemLease(command.plan(),(String)c.row.get("item_handle"),command.commandId(),command.actor(),
            number(c.row.get("row_version"))+1,command.epoch(),UUID.randomUUID().toString().replace("-","")
            +UUID.randomUUID().toString().replace("-",""),expires,intent,c.target,(String)c.row.get("provider_digest"),now,now);
    }

    private ItemLease advance(ItemLease c) {
        return new ItemLease(c.plan,c.item,c.command,c.actor,c.version+1,c.epoch,c.token,c.expires,c.intent,c.target,c.providerDigest,now(),now());
    }
    private void requireFresh(ItemLease c) { require(now().isBefore(c.expires),LOST); }
    private static void requireIntent(Map<String,Object> row) {
        require(Set.of("DELETE_REQUESTED","OUTCOME_UNKNOWN").contains(String.valueOf(row.get("status")))
            &&digest((String)row.get("intent_digest")),"NAS_COPY_INTENT_REQUIRED");
    }
    private Map<String,Object> one(String sql,MapSqlParameterSource p) {
        var rows=jdbc.queryForList(sql,p);require(rows.size()==1,CHANGED);return rows.getFirst();
    }
    private static final String CAS="""
         WHERE item_handle=:item AND plan_handle=:plan AND row_version=:oldVersion AND status=:oldState
           AND lease_epoch=:oldEpoch
           AND ((lease_token_digest IS NULL AND :oldToken IS NULL) OR lease_token_digest=:oldToken)
           AND ((lease_expires_at IS NULL AND :oldExpiry IS NULL) OR lease_expires_at=:oldExpiry)
           AND ((intent_digest IS NULL AND :oldIntent IS NULL) OR intent_digest=:oldIntent)
        """;
    private static MapSqlParameterSource cas(Context c) {
        return new MapSqlParameterSource("item",c.row.get("item_handle")).addValue("plan",c.row.get("plan_handle"))
            .addValue("oldVersion",c.row.get("row_version")).addValue("oldState",c.row.get("status"))
            .addValue("oldEpoch",c.row.get("lease_epoch")).addValue("oldToken",c.row.get("lease_token_digest"))
            .addValue("oldExpiry",c.row.get("lease_expires_at")).addValue("oldIntent",c.row.get("intent_digest"));
    }
    private <T> T atomic(Supplier<T> action) {
        requireTransaction();
        try { return existing.execute(status->action.get()); }
        catch(RuntimeException error) {
            String code=error instanceof BusinessException b&&b.getCode()!=null&&b.getCode().matches("NAS_COPY_[A-Z_]{1,80}")?b.getCode():UNAVAILABLE;
            throw NasCopyCleanupPolicy.rejected(code);
        }
    }
    private void requireTransaction() {
        try {
            require(TransactionSynchronizationManager.isActualTransactionActive()
                &&!TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                &&Integer.valueOf(Connection.TRANSACTION_READ_COMMITTED).equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()),TRANSACTION);
            existing.executeWithoutResult(status->{ });
            var source=jdbc.getJdbcTemplate().getDataSource();
            Boolean bound=jdbc.getJdbcTemplate().execute((ConnectionCallback<Boolean>) connection->
                DataSourceUtils.isConnectionTransactional(DataSourceUtils.getTargetConnection(connection),source)
                    &&!connection.getAutoCommit()&&connection.getTransactionIsolation()==Connection.TRANSACTION_READ_COMMITTED);
            require(Boolean.TRUE.equals(bound),TRANSACTION);
        } catch(RuntimeException rejected) { throw NasCopyCleanupPolicy.rejected(TRANSACTION); }
    }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
    private static void require(boolean accepted,String code) { NasCopyCleanupPolicy.require(accepted,code); }
    private static boolean digest(String s) { return s!=null&&s.matches("[0-9a-f]{64}"); }
    private static long number(Object value) {
        require(value instanceof Number,CHANGED);
        try { return new BigDecimal(value.toString()).longValueExact(); }
        catch(RuntimeException invalid) { throw NasCopyCleanupPolicy.rejected(CHANGED); }
    }
    private static Instant instant(Object v) { require(v instanceof Timestamp,CHANGED);return ((Timestamp)v).toInstant(); }
    private static String hash(Object value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new ObjectMapper().writeValueAsBytes(value))); }
        catch(Exception invalid) { throw NasCopyCleanupPolicy.rejected(INVALID); }
    }
    private static Receipt receipt(Lease command,ItemLease claim,long project,String event,String state,long version) {
        return new Receipt(command.plan(),claim.item,project,command.actor(),command.commandId(),event,state,version);
    }
    private record Context(Map<String,Object> plan,Map<String,Object> row,Map<String,Object> fence,Target target,long project) { }
    @FunctionalInterface interface Authorization { void require(long projectId,long actorId); }
    @FunctionalInterface interface Audit { void record(Receipt receipt); }
    record Receipt(String planHandle,String itemHandle,long projectId,long actorId,long commandId,String event,String state,long rowVersion) { }

    /** Opaque caller-local ownership; public Observation values cannot mint this authority. */
    static final class ItemLease {
        private final String plan,item,token,intent,providerDigest;
        private final long command,actor,version,epoch;
        private final Instant expires,observationFloor,presentFloor;
        private final Target target;
        private ItemLease(String plan,String item,long command,long actor,long version,long epoch,String token,
            Instant expires,String intent,Target target,String providerDigest,Instant observationFloor,Instant presentFloor) {
            this.plan=plan;this.item=item;this.command=command;this.actor=actor;this.version=version;this.epoch=epoch;
            this.token=token;this.expires=expires;this.intent=intent;this.target=target;this.providerDigest=providerDigest;
            this.observationFloor=observationFloor;this.presentFloor=presentFloor;
        }
        String itemHandle() { return item; }
        long rowVersion() { return version; }
        Target target() { return target; }
        Instant expiresAt() { return expires; }
        @JsonValue private Map<String,Object> redactedJson() { return Map.of(); }
        @Override public String toString() { return "NasCopyCleanupItemLease[redacted]"; }
    }
}
