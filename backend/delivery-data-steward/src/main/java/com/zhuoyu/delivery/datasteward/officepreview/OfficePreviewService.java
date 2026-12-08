package com.zhuoyu.delivery.datasteward.officepreview;

import com.zhuoyu.delivery.datasteward.filetask.*;
import com.zhuoyu.delivery.datasteward.revision.*;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Authenticated callers authorize the source first; this service never issues public object URLs. */
@Service
@ConditionalOnProperty(name="delivery.office-preview.enabled", havingValue="true")
public class OfficePreviewService implements OfficePreviewTaskPort {
    private final NamedParameterJdbcTemplate jdbc;
    private final FileRevisionRepository revisions;
    private final RevisionContentAccessService sources;
    private final StorageService storage;
    private final FileTaskStore tasks;
    private final TransactionTemplate transaction;
    private final TransactionTemplate retryTransaction;
    private final BoundedOfficeConverter converter;
    private final String profile;

    public OfficePreviewService(NamedParameterJdbcTemplate jdbc, FileRevisionRepository revisions,
        RevisionContentAccessService sources, StorageService storage, FileTaskStore tasks,
        PlatformTransactionManager transactions,
        @Value("${delivery.office-preview.executable:}") String executable,
        @Value("${delivery.office-preview.work-root:}") String workRoot,
        @Value("${delivery.office-preview.engine-profile:libreoffice-26.8.2/pdf-v2}") String profile) {
        if (executable.isBlank() || workRoot.isBlank()) throw new IllegalArgumentException("Office engine and private work root are required");
        this.jdbc=jdbc; this.revisions=revisions; this.sources=sources; this.storage=storage; this.tasks=tasks;
        this.profile=profile;
        this.transaction=new TransactionTemplate(transactions);
        this.retryTransaction=new TransactionTemplate(transactions);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.converter=new BoundedOfficeConverter(Path.of(executable),Path.of(workRoot),
            new BoundedOfficeConverter.Limits(200_000_000,100_000_000,500_000_000,Duration.ofMinutes(3)));
    }

    /** Produces an ephemeral PDF from an authorized snapshot; no durable revision or artifact is created. */
    public BoundedOfficeConverter.Pdf renderReadOnlySnapshot(String extension, String sha256, long sizeBytes,
        InputStream content, Runnable checkpoint) {
        return converter.tryConvertSnapshot(extension, sha256, sizeBytes, content, checkpoint);
    }

    public static boolean supports(String name) { return Set.of("doc","docx","xls","xlsx","ppt","pptx").contains(extension(name)); }
    private static String extension(String name) { return name == null ? "" : name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT); }
    private static String checksum(String value) { return value == null ? null : value.toLowerCase(Locale.ROOT).replaceFirst("^sha256:", ""); }
    private OfficePreviewSource source(long project, long file, long revision, String expected) {
        var row=revisions.findById(project,file,revision).orElseThrow(() -> error("OFFICE_SOURCE_UNAVAILABLE","源文件版本不存在。"));
        if (!supports(row.originalName())) throw error("OFFICE_PREVIEW_UNSUPPORTED","当前文件不是支持的Office格式。");
        if (!Objects.equals(checksum(expected),checksum(row.checksum())) || !"READY".equals(row.status()))
            throw error("OFFICE_SOURCE_CHANGED","源文件版本已变化，请重新打开预览。");
        return new OfficePreviewSource(project,file,revision,checksum(row.checksum()),row.sizeBytes(),extension(row.originalName()));
    }

    /** Commit enqueue intent even when the caller subsequently returns a not-ready response. */
    public long prepare(long project,long file,long revision,String expected,long user) {
        var source=source(project,file,revision,expected);
        var artifact=transaction.execute(status -> {
            var params=params(source).addValue("key",source.key(profile)).addValue("profile",profile)
                .addValue("bucket",storage.officePreviewBucket()).addValue("path","office-preview/"+source.key(profile)+"/1.pdf")
                .addValue("user",user);
            jdbc.update("""
                INSERT INTO data_preview_artifacts(file_id,artifact_type,provider,content_type,preview_status,storage_state,
                    office_key,office_project_id,office_source_revision_id,office_source_checksum,office_engine_profile,
                    office_bucket,office_object_key,created_by,updated_by)
                VALUES(:file,'OFFICE_PDF','MINIO','application/pdf','PROCESSING','PENDING',:key,:project,:revision,
                    :checksum,:profile,:bucket,:path,:user,:user)
                ON DUPLICATE KEY UPDATE office_key=office_key
                """,params);
            Artifact row=find(source.key(profile));
            if (row.taskUuid()==null) {
                var task=tasks.createOrFind(OfficePreviewTasks.create(source,profile,user,Instant.now()));
                jdbc.update("UPDATE data_preview_artifacts SET office_task_uuid=:task WHERE id=:id AND office_task_uuid IS NULL",
                    new MapSqlParameterSource("task",task.taskUuid().toString()).addValue("id",row.id()));
            }
            return find(source.key(profile));
        });
        if (artifact == null || !"AVAILABLE".equals(artifact.status())) {
            if (artifact != null && "FAILED".equals(artifact.status())) throw error("OFFICE_PREVIEW_FAILED","Office预览转换失败，请查看治理任务中的失败原因。");
            throw new BusinessException("OFFICE_PREVIEW_PROCESSING","Office预览正在生成，请稍后重试。",HttpStatus.ACCEPTED);
        }
        return artifact.id();
    }

    /** Explicit authorized retry; keeps the task identity and increments its next lease epoch. */
    public void retry(long project,long file,long revision,String expected,long user) {
        var source=source(project,file,revision,expected);
        retryTransaction.executeWithoutResult(status -> {
            Artifact artifact=find(source.key(profile));
            if(artifact==null || artifact.taskUuid()==null) throw error("OFFICE_PREVIEW_NOT_STARTED","请先请求文件预览。");
            var params=new MapSqlParameterSource("project",project).addValue("task",artifact.taskUuid()).addValue("id",artifact.id()).addValue("user",user);
            var states=jdbc.query("""
                SELECT state FROM data_collaboration_file_tasks
                WHERE project_id=:project AND task_uuid=:task AND task_type='OFFICE_PREVIEW' FOR UPDATE
                """,params,(rs,n)->rs.getString(1));
            if(states.size()!=1) throw error("OFFICE_INTENT_MISSING","预览任务记录不存在。");
            if("AVAILABLE".equals(artifact.status()) || Set.of("PENDING","RUNNING","SUCCEEDED").contains(states.getFirst())) return;
            if(!Set.of("FAILED","CANCELLED").contains(states.getFirst())) throw error("OFFICE_RETRY_NOT_ALLOWED","当前预览任务不能重试。");
            jdbc.update("""
                UPDATE data_collaboration_file_tasks SET state='PENDING',progress_current=0,row_version=row_version+1,
                    failure_code=NULL,failure_message=NULL,completed_at=NULL,started_at=NULL,last_heartbeat_at=NULL,
                    lease_owner=NULL,lease_token=NULL,lease_expires_at=NULL,result_storage_object_id=NULL,result_object_version_id=NULL
                WHERE project_id=:project AND task_uuid=:task AND task_type='OFFICE_PREVIEW'
                """,params);
            jdbc.update("""
                UPDATE data_collaboration_file_task_items i JOIN data_collaboration_file_tasks t ON t.id=i.task_id
                SET i.state='PENDING',i.error_code=NULL,i.error_message=NULL,i.started_at=NULL,i.completed_at=NULL,
                    i.result_file_id=NULL,i.result_directory_id=NULL,i.result_revision_id=NULL,
                    i.result_storage_object_id=NULL,i.result_object_version_id=NULL,i.row_version=i.row_version+1
                WHERE t.project_id=:project AND t.task_uuid=:task
                """,params);
            jdbc.update("UPDATE data_preview_artifacts SET preview_status='PROCESSING',office_error_code=NULL,updated_by=:user WHERE id=:id",params);
        });
    }

    @Override public FileTaskItemOutcome convert(FileTaskExecutionControl control,FileTaskStore.TaskItemSnapshot item) {
        OfficePreviewSource source=source(item.projectId(),item.sourceFileId(),item.sourceRevisionId(),item.sourceChecksum());
        String key=source.key(profile);
        Artifact artifact=find(key);
        if (artifact==null || !control.fence().taskUuid().toString().equals(artifact.taskUuid()))
            return FileTaskItemOutcome.failed("OFFICE_INTENT_MISSING","预览任务与持久意图不一致。");
        if ("AVAILABLE".equals(artifact.status())) {
            // A recovered lease must prove the exact committed PDF still exists before reporting success.
            open(artifact.id(),source.projectId(),source.fileId(),source.revisionId(),source.checksum());
            return FileTaskItemOutcome.succeeded(new FileTaskStore.ItemResult(source.fileId(),null,source.revisionId(),null,null));
        }
        long epoch=control.fence().leaseEpoch();
        String objectKey="office-preview/"+key+"/"+epoch+".pdf";
        var attempt=new MapSqlParameterSource("id",artifact.id()).addValue("epoch",epoch)
            .addValue("task",control.fence().taskUuid().toString()).addValue("token",control.fence().leaseToken()).addValue("bucket",storage.officePreviewBucket()).addValue("path",objectKey);
        control.heartbeat(); control.throwIfCancellationRequested();
        transaction.executeWithoutResult(status -> {
            int changed=jdbc.update("""
                UPDATE data_preview_artifacts SET office_lease_epoch=:epoch,preview_status='PROCESSING',office_error_code=NULL
                WHERE id=:id AND office_task_uuid=:task AND office_lease_epoch<=:epoch AND preview_status<>'AVAILABLE'
                """,attempt);
            if(changed!=1) throw error("OFFICE_LEASE_LOST","预览任务执行权已变更。");
            jdbc.update("""
                INSERT INTO data_office_preview_object_intents(artifact_id,lease_epoch,bucket,object_key)
                VALUES(:id,:epoch,:bucket,:path) ON DUPLICATE KEY UPDATE artifact_id=artifact_id
                """,attempt);
        });
        try {
            var fixed=sources.openRevision(source.projectId(),source.fileId(),source.revisionId(),source.checksum());
            final long[] heartbeat={System.nanoTime()};
            var pdf=converter.convert(source,fixed.resource().resource().getInputStream(),() -> {
                control.throwIfCancellationRequested();
                if(System.nanoTime()-heartbeat[0]>Duration.ofSeconds(2).toNanos()) { control.heartbeat(); heartbeat[0]=System.nanoTime(); }
            });
            control.heartbeat(); control.throwIfCancellationRequested();
            var written=storage.writeOfficePreview(storage.officePreviewBucket(),objectKey,pdf.bytes(),pdf.checksum());
            attempt.addValue("version",written.objectVersionId()).addValue("pdfChecksum",written.checksum()).addValue("size",written.sizeBytes());
            // Record physical write result even if cancellation/revocation arrives before publication.
            transaction.executeWithoutResult(status -> jdbc.update("""
                UPDATE data_office_preview_object_intents SET state='VERIFIED',object_version=:version,checksum=:pdfChecksum,size_bytes=:size
                WHERE artifact_id=:id AND lease_epoch=:epoch
                """,attempt));
            control.heartbeat(); control.throwIfCancellationRequested();
            transaction.executeWithoutResult(status -> {
                var liveLease=jdbc.query("""
                    SELECT id FROM data_collaboration_file_tasks WHERE task_uuid=:task AND lease_epoch=:epoch
                        AND lease_token=:token AND state='RUNNING' AND lease_expires_at>CURRENT_TIMESTAMP FOR UPDATE
                    """,attempt,(rs,n)->rs.getLong(1));
                if(liveLease.size()!=1) throw error("OFFICE_LEASE_LOST","预览任务执行权已变更。");
                int changed=jdbc.update("""
                    UPDATE data_preview_artifacts SET preview_status='AVAILABLE',storage_state='OBJECT_STORED',checksum=:pdfChecksum,
                        size_bytes=:size,office_bucket=:bucket,office_object_key=:path,office_object_version=:version,last_verified_at=CURRENT_TIMESTAMP
                    WHERE id=:id AND office_lease_epoch=:epoch AND office_task_uuid=:task AND deleted=0
                        AND EXISTS (SELECT 1 FROM data_collaboration_file_tasks t WHERE t.task_uuid=:task
                            AND t.lease_epoch=:epoch AND t.lease_token=:token AND t.state='RUNNING' AND t.lease_expires_at>CURRENT_TIMESTAMP)
                    """,attempt);
                if(changed!=1) throw error("OFFICE_LEASE_LOST","预览任务执行权已变更。");
                jdbc.update("UPDATE data_office_preview_object_intents SET state='PUBLISHED' WHERE artifact_id=:id AND lease_epoch=:epoch",attempt);
            });
            var result=new FileTaskStore.ItemResult(source.fileId(),null,source.revisionId(),null,null);
            control.recordAppliedEffect(item.ordinal(),result);
            return FileTaskItemOutcome.succeeded(result);
        } catch (Exception failure) {
            control.throwIfCancellationRequested();
            control.heartbeat();
            // Persist only reviewed, non-sensitive storage diagnostics; never arbitrary exception details.
            String code=failure instanceof OfficePreviewException office ? office.getMessage()
                : failure instanceof BusinessException business && business.getCode()!=null && Set.of(
                    "OFFICE_BUCKET_VERSIONING_REQUIRED", "OFFICE_BUCKET_VERSIONING_UNAVAILABLE").contains(business.getCode())
                    ? business.getCode() : "OFFICE_PREVIEW_FAILED";
            transaction.executeWithoutResult(status -> jdbc.update("""
                UPDATE data_preview_artifacts SET preview_status='FAILED',office_error_code=:error
                WHERE id=:id AND office_lease_epoch=:epoch AND preview_status<>'AVAILABLE'
                """,attempt.addValue("error",code)));
            return FileTaskItemOutcome.failed(code,"Office预览转换未完成，源文件保持不变。");
        }
    }

    public StorageService.StoredResource open(long id,long project,long file,long revision,String expected) {
        var source=source(project,file,revision,expected);
        Artifact artifact=find(source.key(profile));
        if(artifact==null || artifact.id()!=id || !"AVAILABLE".equals(artifact.status())) throw error("OFFICE_ARTIFACT_UNAVAILABLE","预览产物不可用。");
        return storage.openOfficePreview(artifact.bucket(),artifact.path(),artifact.version(),artifact.checksum(),artifact.size());
    }
    private Artifact find(String key) {
        return jdbc.query("""
            SELECT id,preview_status,office_task_uuid,office_bucket,office_object_key,office_object_version,checksum,size_bytes
            FROM data_preview_artifacts WHERE office_key=:key AND deleted=0
            """,new MapSqlParameterSource("key",key),(rs,n)->new Artifact(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getLong(8))).stream().findFirst().orElse(null);
    }
    private static MapSqlParameterSource params(OfficePreviewSource source) { return new MapSqlParameterSource("project",source.projectId()).addValue("file",source.fileId()).addValue("revision",source.revisionId()).addValue("checksum",source.checksum()); }
    private static BusinessException error(String code,String message) { return new BusinessException(code,message,HttpStatus.CONFLICT); }
    private record Artifact(long id,String status,String taskUuid,String bucket,String path,String version,String checksum,long size) {}
}
