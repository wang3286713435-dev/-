package com.zhuoyu.delivery.officepreview;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.assetaccess.application.*;
import com.zhuoyu.delivery.collaboration.assetaccess.controller.AssetContentController;
import com.zhuoyu.delivery.collaboration.assetaccess.repository.JdbcAssetAccessSessionRepository;
import com.zhuoyu.delivery.collaboration.audit.*;
import com.zhuoyu.delivery.collaboration.file.*;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.shared.contract.file.*;
import com.zhuoyu.delivery.collaboration.membership.application.*;
import com.zhuoyu.delivery.collaboration.membership.repository.*;
import com.zhuoyu.delivery.collaboration.project.repository.JdbcProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.application.*;
import com.zhuoyu.delivery.collaboration.session.domain.*;
import com.zhuoyu.delivery.collaboration.session.repository.*;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.datasteward.dto.DataStewardDtos.FileResourceResponse;
import com.zhuoyu.delivery.datasteward.file.*;
import com.zhuoyu.delivery.datasteward.filetask.*;
import com.zhuoyu.delivery.datasteward.officepreview.*;
import com.zhuoyu.delivery.datasteward.revision.*;
import com.zhuoyu.delivery.datasteward.storage.*;
import com.zhuoyu.delivery.shared.exception.*;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService;
import io.minio.*;
import io.minio.messages.VersioningConfiguration;
import java.io.ByteArrayInputStream;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.boot.web.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.boot.web.servlet.server.ServletWebServerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@EnabledIfEnvironmentVariable(named="OFFICE_ISOLATED_MYSQL_URL",matches=".+")
class OfficePreviewV118IsolatedIntegrationTest {
    private JdbcTemplate jdbc;
    private NamedParameterJdbcTemplate named;
    private DataSourceTransactionManager manager;
    private FileTaskStore tasks;
    private FileRevisionRepository revisions;
    private RevisionObjectBindingService bindings;
    private RevisionContentAccessService sourceAccess;
    private StorageService storage;
    private StorageProperties properties;
    private MinioClient minio;
    private OfficePreviewService office;
    private Path evidence;
    private long project,user;
    private byte[] source;
    private String sourceSha;
    private final String bucket="office-isolated-only";
    private final String profile="libreoffice-26.8.2/pdf-v1";
    private final Map<String,Object> report=new LinkedHashMap<>();

    @Test void migrationRealObjectsTicketsRevocationAndRecovery() throws Exception {
        String url=env("OFFICE_ISOLATED_MYSQL_URL");
        assertThat(url).startsWith("jdbc:mysql://127.0.0.1:").contains("/office_preview_isolated?");
        assertThat(url).doesNotContain(":3306/",":13357/");
        evidence=Path.of(env("OFFICE_ISOLATED_EVIDENCE"));
        var dataSource=new DriverManagerDataSource(url,"root",env("OFFICE_ISOLATED_MYSQL_PASSWORD"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("118").cleanDisabled(true).load().migrate();
        jdbc=new JdbcTemplate(dataSource);named=new NamedParameterJdbcTemplate(dataSource);manager=new DataSourceTransactionManager(dataSource);
        assertThat(jdbc.queryForObject("SELECT version FROM flyway_schema_history WHERE success=1 ORDER BY installed_rank DESC LIMIT 1",String.class)).isEqualTo("118");
        report.put("mysql",jdbc.queryForObject("SELECT VERSION()",String.class));report.put("migration","V1..V115,V118 PASS");checkpoint();
        project=number("SELECT id FROM core_projects ORDER BY id LIMIT 1");user=number("SELECT id FROM core_users WHERE status='ACTIVE' ORDER BY id LIMIT 1");
        properties=new StorageProperties();var config=properties.getMinio();config.setEnabled(true);config.setEndpoint(env("OFFICE_ISOLATED_MINIO_URL"));
        config.setAccessKey(env("OFFICE_ISOLATED_MINIO_ACCESS_KEY"));config.setSecretKey(env("OFFICE_ISOLATED_MINIO_SECRET_KEY"));config.setDefaultBucket(bucket);
        assertThat(config.getEndpoint()).startsWith("http://127.0.0.1:").doesNotEndWith(":9000");
        minio=MinioClient.builder().endpoint(config.getEndpoint()).credentials(config.getAccessKey(),config.getSecretKey()).build();
        minio.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        minio.setBucketVersioning(SetBucketVersioningArgs.builder().bucket(bucket).config(new VersioningConfiguration(VersioningConfiguration.Status.ENABLED,null)).build());
        storage=new StorageService(properties,named,manager);
        revisions=new FileRevisionRepository(named);bindings=new RevisionObjectBindingService(revisions,new RevisionObjectRepository(named));
        sourceAccess=new RevisionContentAccessService(revisions,bindings,new FileResourceRepository(named),storage);
        tasks=transactional(new FileTaskRepository(named),FileTaskStore.class);
        office=office(storage);
        source=Files.readAllBytes(Path.of(System.getProperty("user.home"),".zhuoyu-delivery/acceptance/office-preview-core-20261105/six-formats/sample.docx"));sourceSha=sha(source);
        var normal=fixture("normal");
        // Keep the existing root-account/project-access services outside this narrow fixture;
        // real workspace, membership, role permissions, revision, ticket and audit repositories execute below.
        var http=http(normal);
        try(var server=http.context()) {
            String ticketPath=ticketPath(normal);
            var pending=request(http,"POST",ticketPath,http.workspaceToken(),null);
            assertThat(pending.statusCode()).isEqualTo(202);
            assertThat(new String(pending.body())).contains("OFFICE_PREVIEW_PROCESSING");
            assertThat(number("SELECT COUNT(*) FROM data_preview_artifacts WHERE file_id=?",normal.file())).isEqualTo(1);
            var completed=worker(office).runNextOfficePreview("isolated-normal").orElseThrow();
            assertThat(completed.state()).isEqualTo(FileTaskStore.TaskState.SUCCEEDED);
            long artifact=office.prepare(project,normal.file(),normal.revision(),sourceSha,user);
            byte[] pdf=office.open(artifact,project,normal.file(),normal.revision(),sourceSha).resource().getInputStream().readAllBytes();
            assertThat(new String(pdf,0,5)).isEqualTo("%PDF-");
            var ticket=request(http,"POST",ticketPath,http.workspaceToken(),null);assertThat(ticket.statusCode()).isEqualTo(200);
            String contentPath=new ObjectMapper().readTree(ticket.body()).path("data").path("contentPath").asText();assertThat(contentPath).startsWith("/api/collaboration/asset-content/");
            var content=request(http,"GET",contentPath,null,null);
            assertThat(content.statusCode()).isEqualTo(200);assertThat(content.body()).isEqualTo(pdf);
            assertThat(content.headers().firstValue("content-type").orElse("")).contains("application/pdf");
            var range=request(http,"GET",contentPath,null,"bytes=0-9");
            assertThat(range.statusCode()).isEqualTo(206);assertThat(range.body()).isEqualTo(Arrays.copyOf(pdf,10));
            report.put("httpPdfAndRange","200 PDF bytes + 206 exact range PASS");
            String objectKey=jdbc.queryForObject("SELECT office_object_key FROM data_preview_artifacts WHERE id=?",String.class,artifact);
            String exactVersion=jdbc.queryForObject("SELECT office_object_version FROM data_preview_artifacts WHERE id=?",String.class,artifact);
            assertThatThrownBy(()->jdbc.update("UPDATE data_preview_artifacts SET office_object_version=NULL WHERE id=?",artifact))
                .isInstanceOf(org.springframework.dao.DataAccessException.class).hasMessageContaining("chk_office_preview_ready");
            report.put("readyConstraint","MySQL rejects AVAILABLE without exact physical version PASS");
            byte[] shadow="wrong-latest-content".getBytes();minio.putObject(PutObjectArgs.builder().bucket(bucket).object(objectKey).stream(new ByteArrayInputStream(shadow),shadow.length,-1).build());
            assertThat(office.open(artifact,project,normal.file(),normal.revision(),sourceSha).resource().getInputStream().readAllBytes()).isEqualTo(pdf);
            report.put("exactVersion","newer wrong content at same key does not substitute the bound PDF PASS");
            verifyAckUnknown(http);
            verifyCrashRecovery();
            // Both owned infrastructure processes have restarted; the original exact PDF remains readable.
            assertThat(office.open(artifact,project,normal.file(),normal.revision(),sourceSha).resource().getInputStream().readAllBytes()).isEqualTo(pdf);
            report.put("infrastructureRestart","owned MySQL+MinIO restart persisted source/task/artifact/version PASS");
            jdbc.update("UPDATE collab_project_members SET auth_version=auth_version+1 WHERE id=?",http.member());
            var denied=request(http,"GET",contentPath,null,null);
            assertThat(denied.statusCode()).isEqualTo(401);assertThat(new String(denied.body())).contains("COLLAB_SESSION_STALE");
            assertThat(jdbc.queryForObject("SELECT status FROM collab_workspace_sessions WHERE id=?",String.class,http.workspace())).isEqualTo("REVOKED");
            report.put("revocation","real membership auth_version change rejects existing HTTP PDF ticket and revokes workspace PASS");
            minio.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(objectKey).versionId(exactVersion).build());
            assertThatThrownBy(()->office.open(artifact,project,normal.file(),normal.revision(),sourceSha)).isInstanceOf(BusinessException.class).extracting("code").isEqualTo("OFFICE_ARTIFACT_UNAVAILABLE");
            report.put("missingExactVersion","removed bound version fails closed despite newer current object PASS");
        }
        report.put("formalServicesTouched",false);report.put("realEmployeeBrowserAcceptance",false);
        Files.writeString(evidence.resolve("acceptance.json"),new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(report));
    }

    private void verifyAckUnknown(HttpFixture http) throws Exception {
        var target=fixture("ack-unknown");
        var fault=new StorageService(properties,named,manager) {
            @Override public ObjectWriteResult writeOfficePreview(String b,String key,byte[] bytes,String checksum) {
                super.writeOfficePreview(b,key,bytes,checksum);
                throw new IllegalStateException("injected response lost after verified physical write");
            }
        };
        OfficePreviewService failedOffice=office(fault);
        assertThatThrownBy(()->failedOffice.prepare(project,target.file(),target.revision(),sourceSha,user)).isInstanceOf(BusinessException.class);
        assertThat(worker(failedOffice).runNextOfficePreview("isolated-ack").orElseThrow().state()).isEqualTo(FileTaskStore.TaskState.FAILED);
        long artifact=number("SELECT id FROM data_preview_artifacts WHERE file_id=?",target.file());
        String task=jdbc.queryForObject("SELECT office_task_uuid FROM data_preview_artifacts WHERE id=?",String.class,artifact);
        String firstKey=jdbc.queryForObject("SELECT object_key FROM data_office_preview_object_intents WHERE artifact_id=?",String.class,artifact);
        assertThat(minio.statObject(StatObjectArgs.builder().bucket(bucket).object(firstKey).build()).versionId()).isNotBlank();
        assertThat(jdbc.queryForObject("SELECT state FROM data_office_preview_object_intents WHERE artifact_id=?",String.class,artifact)).isEqualTo("PLANNED");
        OfficePreviewService restarted=office(storage);
        String retryPath=ticketPath(target).replace("preview-tickets","preview-tasks:retry");
        assertThat(request(http,"POST",retryPath,null,null).statusCode()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT state FROM data_collaboration_file_tasks WHERE task_uuid=?",String.class,task)).isEqualTo("FAILED");
        assertThat(request(http,"POST",retryPath,http.workspaceToken(),null).statusCode()).isEqualTo(202);
        assertThat(request(http,"POST",retryPath,http.workspaceToken(),null).statusCode()).isEqualTo(202); // idempotent
        assertThat(worker(restarted).runNextOfficePreview("isolated-ack-retry").orElseThrow().state()).isEqualTo(FileTaskStore.TaskState.SUCCEEDED);
        assertThat(number("SELECT COUNT(*) FROM data_office_preview_object_intents WHERE artifact_id=?",artifact)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT office_task_uuid FROM data_preview_artifacts WHERE id=?",String.class,artifact)).isEqualTo(task);
        assertThat(number("SELECT lease_epoch FROM data_collaboration_file_tasks WHERE task_uuid=?",task)).isEqualTo(2);
        report.put("ackUnknown","physical object retained in PLANNED attempt; explicit retry same task/new epoch succeeds; both attempts retained PASS");
    }

    private void verifyCrashRecovery() throws Exception {
        var target=fixture("crash-before-convert");
        assertThatThrownBy(()->office.prepare(project,target.file(),target.revision(),sourceSha,user)).isInstanceOf(BusinessException.class);
        Instant now=Instant.now();var lease=tasks.claimNext(FileTaskStore.TaskType.OFFICE_PREVIEW,"crashed-worker","c".repeat(64),now,now.plusSeconds(30)).orElseThrow();
        tasks.startItem(lease,1,now);
        jdbc.update("UPDATE data_collaboration_file_tasks SET lease_expires_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP) WHERE task_uuid=?",lease.taskUuid().toString());
        Files.writeString(evidence.resolve("restart-owned-infrastructure.request"),"restart only recorded own CIDs\n");
        long deadline=System.nanoTime()+Duration.ofSeconds(80).toNanos();
        while(!Files.exists(evidence.resolve("restart-owned-infrastructure.done"))) {
            if(System.nanoTime()>deadline) throw new IllegalStateException("owned restart coordinator timeout");
            Thread.sleep(250);
        }
        OfficePreviewService restarted=office(storage);
        var worker=worker(restarted);worker.runMaintenance(100);
        assertThat(worker.runNextOfficePreview("fresh-worker-after-restart").orElseThrow().state()).isEqualTo(FileTaskStore.TaskState.SUCCEEDED);
        assertThat(number("SELECT recovery_count FROM data_collaboration_file_tasks WHERE task_uuid=?",lease.taskUuid().toString())).isEqualTo(1);
        assertThat(number("SELECT lease_epoch FROM data_collaboration_file_tasks WHERE task_uuid=?",lease.taskUuid().toString())).isEqualTo(2);
        report.put("workerCrash","RUNNING lease persisted through owned DB+object service restart, fresh worker reclaimed epoch2 PASS");
    }

    private OfficePreviewService office(StorageService objects) {
        return new OfficePreviewService(named,revisions,sourceAccess,objects,tasks,manager,env("OFFICE_TEST_EXECUTABLE"),evidence.resolve("jobs").toString(),profile);
    }
    private FileTaskWorkerBoundary worker(OfficePreviewService service) {
        var worker=new FileTaskWorkerBoundary(tasks,new ZipTaskArtifactRepository(named),mock(DirectoryCopyTaskPort.class),mock(ZipTaskGenerationPort.class),mock(BatchTaskItemPort.class),mock(FileTaskCleanupPort.class),manager);
        ObjectProvider<OfficePreviewTaskPort> provider=mock(ObjectProvider.class);when(provider.getIfAvailable()).thenReturn(service);worker.configureOfficePreview(provider);return worker;
    }
    private Target fixture(String suffix) {
        var object=storage.writeDerivedObject(sourceSha,"application/vnd.openxmlformats-officedocument.wordprocessingml.document",(long)source.length,new ByteArrayInputStream(source),"MINIO","docx");
        jdbc.update("INSERT INTO data_storage_objects(provider,bucket,object_key,object_version,etag,checksum,content_type,size_bytes,storage_state) VALUES('MINIO',?,?,?,?,?,?,?,'OBJECT_STORED')",bucket,object.objectKey(),object.objectVersionId(),object.etag(),sourceSha,object.contentType(),source.length);
        long storageId=number("SELECT id FROM data_storage_objects WHERE bucket=? AND object_key=?",bucket,object.objectKey());
        jdbc.update("""
            INSERT INTO data_file_resources(project_id,original_name,file_kind,mime_type,size_bytes,storage_uri,logical_path,
                storage_provider,storage_key,checksum,row_version,process_status,review_status,created_by)
            VALUES(?,?,'DOCUMENT',?,?,?,?,'MINIO',?,?,0,'AVAILABLE','APPROVED',?)
            """,project,"fixture-"+suffix+".docx",object.contentType(),source.length,"minio://"+bucket+"/"+object.objectKey(),"fixture-"+suffix+".docx",bucket+"/"+object.objectKey(),sourceSha,user);
        long file=number("SELECT id FROM data_file_resources WHERE project_id=? AND original_name=?",project,"fixture-"+suffix+".docx");
        jdbc.update("INSERT INTO data_file_object_versions(file_id,storage_object_id,version_no,active,storage_state,checksum,content_type,size_bytes) VALUES(?,?,'1',1,'OBJECT_STORED',?,?,?)",file,storageId,sourceSha,object.contentType(),source.length);
        long version=number("SELECT id FROM data_file_object_versions WHERE file_id=?",file);
        jdbc.update("INSERT INTO data_file_revisions(project_id,file_id,revision_no,version_label,source_upload_session_id,original_name,mime_type,size_bytes,checksum,status,uploaded_by,processed_at) VALUES(?,?,1,'V1',?,?,?,?,?,'READY',?,CURRENT_TIMESTAMP)",project,file,"office-fixture-"+suffix,"fixture-"+suffix+".docx",object.contentType(),source.length,sourceSha,user);
        long revision=number("SELECT id FROM data_file_revisions WHERE file_id=?",file);
        new TransactionTemplate(manager).executeWithoutResult(status->bindings.bindCurrent(project,file,revision,version,sourceSha,"UPLOAD_SOURCE",user));
        jdbc.update("UPDATE data_file_resources SET current_revision_id=? WHERE id=?",revision,file);
        return new Target(file,revision);
    }
    private HttpFixture http(Target target) throws Exception {
        var codec=new CollaborationTokenCodec();var memberships=new JdbcProjectMembershipRepository(named);
        var spaces=new JdbcProjectSpaceRepository(named);spaces.insertIfAbsent(project,user);
        var member=memberships.upsertActiveInternal(project,user,user);
        var roles=new JdbcProjectRoleRepository(named);roles.ensureMissingDefaults(project,user);
        roles.assignIfAbsent(project,member.id(),roles.requireByCode(project,"PROJECT_OWNER").id(),user);
        var sessions=new JdbcWorkspaceSessionRepository(named);
        String token=codec.randomToken();
        long workspace=sessions.insert(new WorkspaceSession.New(new TokenDigest(codec.sha256(token)),user,project,member.id(),member.authVersion(),Instant.now().plusSeconds(1800)));
        var reconciliation=mock(ProjectTeamReconciliationService.class);
        when(reconciliation.reconcileMemberCommitted(project,user)).thenReturn(new ProjectTeamReconciliationService.MemberReconciliationResult(member.id(),null,false));
        var identity=mock(BoundWorkspaceIdentityProvider.class);when(identity.current()).thenReturn(Optional.empty());
        var access=new WorkspaceAccessService(sessions,mock(WebSessionStore.class),new UserAccountRepository(named),mock(ProjectAccessApplicationService.class),spaces,reconciliation,new ProjectMembershipGuard(memberships),memberships,roles,identity,mock(ArchivedProjectReadRepository.class),codec,Clock.systemUTC());
        var files=mock(FileResourceApplicationService.class);
        when(files.requireFile(anyLong(),anyLong())).thenAnswer(call->{
            long p=call.getArgument(0),f=call.getArgument(1);
            if(number("SELECT COUNT(*) FROM data_file_resources WHERE id=? AND project_id=? AND deleted=0",f,p)!=1)throw new BusinessException("DATA_FILE_NOT_FOUND","fixture file unavailable",org.springframework.http.HttpStatus.NOT_FOUND);
            var row=mock(FileResourceResponse.class);when(row.id()).thenReturn(f);when(row.projectId()).thenReturn(p);when(row.originalName()).thenReturn("fixture.docx");return row;
        });
        var gateway=new AuthoritativeAssetContentGateway(files,new FileRevisionApplicationService(revisions,bindings),mock(RevisionPreviewSourceService.class),sourceAccess,mock(ObjectProvider.class),named);
        ReflectionTestUtils.setField(gateway,"office",office);
        var service=transactional(new AssetAccessService(access,new JdbcAssetAccessSessionRepository(named),gateway,codec,Clock.systemUTC(),new ProjectAuditService(new JdbcProjectAuditRepository(named))),AssetAccessService.class);
        var context=new AnnotationConfigServletWebServerApplicationContext();
        context.register(HttpConfiguration.class);
        var config=new CollaborationProperties();config.setAssetShareEnabled(true);
        context.registerBean(AssetContentController.class,()->new AssetContentController(service,config));
        var query=mock(UnifiedFileQueryService.class);
        when(query.detail(eq(project),nullable(String.class),anyString())).thenAnswer(call->{
            String opaque=call.getArgument(2);long file=Long.parseLong(opaque.substring("fixture-file-".length()));
            long revision=number("SELECT current_revision_id FROM data_file_resources WHERE project_id=? AND id=?",project,file);
            var detail=mock(UnifiedFileDtos.FileDetail.class);
            when(detail.access()).thenReturn(new UnifiedFileDtos.ResourceAccess(Long.toString(project),
                new UnifiedFileDtos.ResourceIdentity(null,null,opaque,"fixture-revision-"+revision,null,null,null,null),
                "FILE","ACTIVE","OBJECT_STORED",FileAvailabilityReason.AVAILABLE,Set.of(FileAction.VIEW,FileAction.PREVIEW,FileAction.DOWNLOAD)));
            return detail;
        });
        var targets=mock(UnifiedFileAccessTargetGateway.class);
        when(targets.resolveRevision(eq(project),anyString(),anyString())).thenAnswer(call->{
            String f=call.getArgument(1),r=call.getArgument(2);
            return new UnifiedFileAccessTargetGateway.ResolvedTarget(project,f,r,
                Long.parseLong(f.substring("fixture-file-".length())),Long.parseLong(r.substring("fixture-revision-".length())));
        });
        context.registerBean(UnifiedFileAccessController.class,()->new UnifiedFileAccessController(new UnifiedFileAccessService(query,targets,service),config));
        context.registerBean(GlobalExceptionHandler.class);
        context.registerBean(ServletWebServerFactory.class,()->{
            var factory=new TomcatServletWebServerFactory(0);factory.setAddress(InetAddress.getLoopbackAddress());return factory;
        });
        context.registerBean("officeDispatcher",ServletRegistrationBean.class,()->new ServletRegistrationBean<>(new DispatcherServlet(context),"/"));
        context.refresh();
        return new HttpFixture(context,"http://127.0.0.1:"+context.getWebServer().getPort(),token,workspace,member.id());
    }
    private String ticketPath(Target target) {
        return "/api/collaboration/projects/"+project+"/files-v2/files/fixture-file-"+target.file()+"/revisions/fixture-revision-"+target.revision()+"/preview-tickets";
    }
    private static HttpResponse<byte[]> request(HttpFixture fixture,String method,String path,String workspace,String range) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create(fixture.base()+path)).timeout(Duration.ofSeconds(20));
        if(workspace!=null) builder.header("X-Collaboration-Session",workspace);
        if(range!=null) builder.header("Range",range);
        builder.method(method,HttpRequest.BodyPublishers.noBody());
        return HttpClient.newHttpClient().send(builder.build(),HttpResponse.BodyHandlers.ofByteArray());
    }
    private <T> T transactional(Object target,Class<T> type) {
        var factory=new ProxyFactory(target);factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(manager,new AnnotationTransactionAttributeSource()));
        return type.cast(factory.getProxy());
    }
    private long number(String sql,Object...args) { return Objects.requireNonNull(jdbc.queryForObject(sql,Long.class,args)); }
    private static String sha(byte[] bytes) {try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(Exception impossible){throw new IllegalStateException(impossible);}}
    private void checkpoint() throws Exception {
        Files.writeString(evidence.resolve("acceptance-checkpoint.json"),new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(report));
    }
    private static String env(String name) {return Objects.requireNonNull(System.getenv(name),name);}
    private record Target(long file,long revision) {}
    private record HttpFixture(AnnotationConfigServletWebServerApplicationContext context,String base,String workspaceToken,long workspace,long member) {}
    @Configuration @EnableWebMvc static class HttpConfiguration {}
}
