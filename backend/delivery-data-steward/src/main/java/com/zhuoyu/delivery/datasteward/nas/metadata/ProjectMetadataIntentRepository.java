package com.zhuoyu.delivery.datasteward.nas.metadata;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectAttributes;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectCreationKind;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** All methods participate in the caller's admission or exact-lease transaction. No filesystem I/O. */
@Repository
public final class ProjectMetadataIntentRepository {
    private final NamedParameterJdbcTemplate jdbc;
    private final ProjectMetadataCodec codec;
    public ProjectMetadataIntentRepository(NamedParameterJdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc=jdbc;this.codec=new ProjectMetadataCodec(mapper);
    }

    /** Normalized values are identical for request hashing, SQL projection and frozen document. */
    public ProjectMetadataDocument normalize(String fallbackName, NasProjectAttributes attributes) {
        var a=attributes;
        var proposed=new ProjectMetadataDocument(1,1,"REQUEST",text(a==null?null:a.projectName(),fallbackName),
            a==null?null:a.projectProgressPercent(),a==null?null:a.budgetAmount(),text(a==null?null:a.currencyCode(),"CNY"),
            text(a==null?null:a.contractClientName(),null),null,a==null?null:a.plannedStartDate(),a==null?null:a.plannedDeliveryDate(),
            1,Instant.EPOCH);
        try{return codec.decode(codec.encode(proposed));}
        catch(MetadataFailure invalid){throw failure("NAS_METADATA_INVALID_DOCUMENT");}
    }
    private static String text(String value,String fallback){return value==null||value.isBlank()?fallback:value.strip();}
    public String requestDigest(ProjectMetadataDocument normalized,NasProjectCreationKind kind) {
        try{return ProjectMetadataFileStore.sha256((kind.name()+"\n"+new String(codec.encode(normalized),StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8));}
        catch(MetadataFailure invalid){throw failure("NAS_METADATA_INVALID_DOCUMENT");}
    }

    public void freeze(long actor,long project,String rootIdentity,String requestDigest,NasProjectCreationKind kind,ProjectMetadataDocument values) {
        transaction();
        var rows=jdbc.queryForList("SELECT code,project_manager_name FROM core_projects WHERE id=:project AND deleted=0 FOR UPDATE",Map.of("project",project));
        if(rows.size()!=1)throw failure("NAS_METADATA_PROJECT_CHANGED");
        var row=rows.getFirst();
        Instant updated=jdbc.queryForObject("SELECT CURRENT_TIMESTAMP(6)",Map.of(),Timestamp.class).toInstant();
        var document=new ProjectMetadataDocument(1,project,(String)row.get("code"),values.projectName(),values.projectProgressPercent(),
            values.budgetAmount(),values.currencyCode(),values.contractClientName(),text((String)row.get("project_manager_name"),null),
            values.plannedStartDate(),values.plannedDeliveryDate(),1,updated);
        byte[] payload;
        try{payload=codec.encode(document);}catch(MetadataFailure invalid){throw failure("NAS_METADATA_INVALID_DOCUMENT");}
        var params=new MapSqlParameterSource("project",project).addValue("operation","nsm_"+UUID.randomUUID())
            .addValue("kind",kind.name()).addValue("root",rootIdentity).addValue("request",requestDigest)
            .addValue("payload",payload).addValue("sha",ProjectMetadataFileStore.sha256(payload)).addValue("updated",Timestamp.from(updated))
            .addValue("actor",actor).addValue("name",document.projectName()).addValue("client",document.contractClientName())
            .addValue("progress",document.projectProgressPercent()).addValue("budget",document.budgetAmount()).addValue("currency",document.currencyCode())
            .addValue("start",document.plannedStartDate()).addValue("delivery",document.plannedDeliveryDate());
        jdbc.update("""
            INSERT INTO data_nas_project_metadata_intents(project_id,operation_id,creation_kind,root_identity_digest,request_digest,
                document_payload,document_sha256,document_version,document_updated_at)
            VALUES(:project,:operation,:kind,:root,:request,:payload,:sha,1,:updated)
            """,params);
        // Only a newly provisioned project reaches this insert. Existing profiles never get overwritten.
        jdbc.update("""
            INSERT INTO core_project_business_profiles(project_id,contract_client_name,project_progress_percent,budget_amount,currency_code,
                planned_start_date,planned_delivery_date,row_version,profile_source,last_sync_direction,created_by,updated_by)
            VALUES(:project,:client,:progress,:budget,:currency,:start,:delivery,1,'NAS_PENDING',NULL,:actor,:actor)
            """,params);
        jdbc.update("UPDATE core_projects SET name=:name,updated_by=:actor WHERE id=:project",params);
    }

    public Intent lock(long project,String rootIdentity) {
        transaction();
        var rows=jdbc.query("SELECT * FROM data_nas_project_metadata_intents WHERE project_id=:project FOR UPDATE",Map.of("project",project),(rs,i)->{
            byte[] bytes=rs.getBytes("document_payload");
            if(!ProjectMetadataFileStore.sha256(bytes).equals(rs.getString("document_sha256")))throw failure("NAS_METADATA_INTENT_CORRUPT");
            ProjectMetadataDocument document;
            try{document=codec.decode(bytes);}catch(MetadataFailure invalid){throw failure("NAS_METADATA_INTENT_CORRUPT");}
            if(document.projectId()!=project || !rootIdentity.equals(rs.getString("root_identity_digest"))
                || document.version()!=rs.getLong("document_version") || !document.updatedAt().equals(rs.getTimestamp("document_updated_at").toInstant()))
                throw failure("NAS_METADATA_INTENT_CORRUPT");
            return new Intent(project,rs.getString("operation_id"),NasProjectCreationKind.valueOf(rs.getString("creation_kind")),document,
                rs.getString("document_sha256"),rs.getString("state"),rs.getString("file_identity"),rs.getLong("row_version"));
        });
        return rows.isEmpty()?null:rows.getFirst();
    }
    public void verified(Intent intent,ProjectMetadataFileStore.WriteResult result) {
        transaction();
        if(!intent.sha256().equals(result.sha256()))throw failure("NAS_METADATA_RECEIPT_MISMATCH");
        if(intent.fileIdentity()!=null && !result.fileIdentity().equals(intent.fileIdentity()))throw failure("NAS_METADATA_SOURCE_CHANGED");
        int count=jdbc.update("""
            UPDATE data_nas_project_metadata_intents SET state='VERIFIED',file_identity=:identity,size_bytes=:size,
                failure_code=NULL,may_have_written=FALSE,verified_at=CURRENT_TIMESTAMP(6),row_version=row_version+1
            WHERE project_id=:project AND row_version=:version AND document_sha256=:sha
            """,new MapSqlParameterSource("project",intent.projectId()).addValue("version",intent.rowVersion()).addValue("sha",intent.sha256())
                .addValue("identity",result.fileIdentity()).addValue("size",result.sizeBytes()));
        if(count!=1)throw failure("NAS_METADATA_INTENT_CHANGED");
        jdbc.update("UPDATE core_project_business_profiles SET profile_source='NAS',last_sync_direction='NAS_TO_PLATFORM',last_synced_at=CURRENT_TIMESTAMP WHERE project_id=:project AND profile_source='NAS_PENDING'",
            Map.of("project",intent.projectId()));
    }
    public void failed(Intent intent,MetadataFailure failure) {
        transaction();
        int count=jdbc.update("""
            UPDATE data_nas_project_metadata_intents SET state='FAILED',failure_code=:failure,may_have_written=(may_have_written OR :written),row_version=row_version+1
            WHERE project_id=:project AND row_version=:version
            """,new MapSqlParameterSource("project",intent.projectId()).addValue("version",intent.rowVersion())
                .addValue("failure","NAS_METADATA_"+failure.reason().name()).addValue("written",failure.mayHaveWritten()));
        if(count!=1)throw failure("NAS_METADATA_INTENT_CHANGED");
    }
    public record Intent(long projectId,String operationId,NasProjectCreationKind kind,ProjectMetadataDocument document,
                         String sha256,String state,String fileIdentity,long rowVersion) {
        @Override public String toString(){return "MetadataIntent[projectId="+projectId+", state="+state+"]";}
    }
    private static void transaction(){if(!TransactionSynchronizationManager.isActualTransactionActive() || TransactionSynchronizationManager.isCurrentTransactionReadOnly())throw failure("NAS_METADATA_TRANSACTION_REQUIRED");}
    private static BusinessException failure(String code){return new BusinessException(code,"项目属性初始化未完成，请查看接入记录后重试",HttpStatus.CONFLICT);}
}
