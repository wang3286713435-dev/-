package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.app.bimlw.BimLwV2ExistingModelAdoptionService;
import com.zhuoyu.delivery.app.bimlw.BimLwV2FileSubmissionService;
import com.zhuoyu.delivery.app.bimlw.BimLwV2SubmissionProperties;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.asset.application.EventApplicationService;
import com.zhuoyu.delivery.datasteward.model.ModelIntegrationRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionApplicationService;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectBindingService;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.JdbcBimLwV2IfcOnDemandNormalizationRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

class BimLwV2ExistingModelAdoptionMysqlIntegrationTest {

    private static final String CHECKSUM =
        "77d1872ecc1d0000000000000000000000000000000000000000000000000000";
    private static final long SIZE = 34_639_036L;

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_ADOPTION_MYSQL_URL", matches = ".+")
    void adoptsOneExistingObjectVersionAndCreatesOnlyOneExactSourceJob() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            required("BIM_LW_ADOPTION_MYSQL_URL"),
            required("BIM_LW_ADOPTION_MYSQL_USER"),
            required("BIM_LW_ADOPTION_MYSQL_PASSWORD")
        );
        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .target("102")
            .cleanDisabled(true)
            .load()
            .migrate();
        JdbcTemplate sql = new JdbcTemplate(dataSource);
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(dataSource);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        Fixture fixture = Fixture.insert(sql);

        FileRevisionRepository revisionRepository = new FileRevisionRepository(named);
        RevisionObjectRepository objectRepository = new RevisionObjectRepository(named);
        FileRevisionApplicationService revisionService = new FileRevisionApplicationService(
            revisionRepository,
            new RevisionObjectBindingService(revisionRepository, objectRepository)
        );
        BimLwV2ExistingModelAdoptionService adoptionTarget =
            new BimLwV2ExistingModelAdoptionService(
                mock(ProjectAccessApplicationService.class),
                mock(AuthorizationGateway.class),
                new ControlledNasRepository(named),
                revisionService,
                objectRepository,
                new ModelIntegrationRepository(named),
                Clock.fixed(Instant.parse("2026-08-12T00:00:00Z"), ZoneOffset.UTC)
            );
        BimLwV2ExistingModelAdoptionService adoption = transactionalProxy(
            adoptionTarget,
            transactions
        );
        BimLwV2SubmissionProperties properties = new BimLwV2SubmissionProperties();
        properties.setEnabled(true);
        properties.setWorkerBuildId("sha256:" + "a".repeat(64));
        properties.setConverterVersion("windows-ifc-worker-candidate-v1");
        properties.setConfigDigest("b".repeat(64));
        properties.afterPropertiesSet();
        BimLwV2FileSubmissionService serviceTarget = new BimLwV2FileSubmissionService(
            adoption,
            new BimLwV2PublicationRepository(named, transactions),
            mock(EventApplicationService.class),
            mock(AuditLogApplicationService.class),
            properties,
            new JdbcBimLwV2IfcOnDemandNormalizationRepository(named)
        );
        BimLwV2FileSubmissionService service = transactionalProxy(
            serviceTarget,
            transactions
        );

        BimLwV2FileSubmissionService.SubmissionResult first = service.submit(
            fixture.userId(), fixture.projectId(), fixture.fileId());
        BimLwV2FileSubmissionService.SubmissionResult repeated = service.submit(
            fixture.userId(), fixture.projectId(), fixture.fileId());

        assertThat(repeated.jobId()).isEqualTo(first.jobId());
        assertThat(first.status()).isEqualTo("PENDING");
        assertThat(first.sourceObjectVersionId()).isEqualTo(fixture.objectVersionId());
        assertThat(first.format()).isEqualTo("IFC");
        assertThat(count(sql, "data_file_revisions", fixture.projectId())).isEqualTo(1);
        assertThat(count(sql, "data_file_revision_objects", fixture.projectId())).isEqualTo(1);
        assertThat(count(sql, "data_model_integrations", fixture.projectId())).isEqualTo(1);
        assertThat(count(sql, "visualization_bim_lw_jobs", fixture.projectId())).isEqualTo(1);
        assertThat(sql.queryForObject("""
            SELECT CONCAT_WS('|', file.mime_type, revision.mime_type,
                version.content_type, object.content_type)
            FROM data_file_resources file
            JOIN data_file_revisions revision ON revision.id=file.current_revision_id
            JOIN data_file_revision_objects binding
              ON binding.file_id=file.id AND binding.revision_id=revision.id
             AND binding.current_read=1
            JOIN data_file_object_versions version ON version.id=binding.object_version_id
            JOIN data_storage_objects object ON object.id=version.storage_object_id
            WHERE file.id=?
            """, String.class, fixture.fileId()))
            .isEqualTo("application/ifc|application/ifc|application/ifc|application/ifc");
        assertThat(sql.queryForObject("""
            SELECT source_physical_object_version_id
            FROM visualization_bim_lw_jobs
            WHERE id = ?
            """, String.class, first.jobId()))
            .isEqualTo("etag:" + "c".repeat(32));
        assertThat(sql.queryForObject("""
            SELECT COUNT(*)
            FROM visualization_bim_lw_jobs job
            JOIN data_file_resources file
              ON file.project_id = job.project_id
             AND file.id = job.file_id
             AND file.current_revision_id = job.revision_id
            JOIN data_model_integrations model
              ON model.project_id = job.project_id
             AND model.id = job.model_id
             AND model.published_revision_id = job.revision_id
             AND model.status = 'PUBLISHED'
            JOIN data_file_revision_objects binding
              ON binding.id = job.source_revision_object_id
             AND binding.object_version_id = job.source_object_version_id
             AND binding.current_read = 1
             AND binding.retired_at IS NULL
            WHERE job.project_id = ?
              AND job.source_checksum = ?
              AND job.source_size_bytes = ?
              AND job.status = 'PENDING'
            """, Long.class, fixture.projectId(), CHECKSUM, SIZE)).isEqualTo(1L);
        assertThat(sql.queryForObject(
            "SELECT COUNT(*) FROM visualization_bim_lw_attempts WHERE job_id = ?",
            Long.class,
            first.jobId()
        )).isZero();
    }

    private static long count(JdbcTemplate sql, String table, long projectId) {
        return sql.queryForObject(
            "SELECT COUNT(*) FROM " + table + " WHERE project_id = ?",
            Long.class,
            projectId
        );
    }

    private static BimLwV2ExistingModelAdoptionService transactionalProxy(
        BimLwV2ExistingModelAdoptionService target,
        DataSourceTransactionManager transactionManager
    ) {
        ProxyFactory proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(
            transactionManager,
            new AnnotationTransactionAttributeSource()
        ));
        return (BimLwV2ExistingModelAdoptionService) proxy.getProxy();
    }

    private static BimLwV2FileSubmissionService transactionalProxy(
        BimLwV2FileSubmissionService target,
        DataSourceTransactionManager transactionManager
    ) {
        ProxyFactory proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(
            transactionManager,
            new AnnotationTransactionAttributeSource()
        ));
        return (BimLwV2FileSubmissionService) proxy.getProxy();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }

    private record Fixture(
        long userId,
        long projectId,
        long fileId,
        long objectVersionId
    ) {
        static Fixture insert(JdbcTemplate sql) {
            String suffix = UUID.randomUUID().toString().replace("-", "");
            sql.update("""
                INSERT INTO core_users (
                    username, password_hash, display_name, status,
                    auth_version, account_type, deleted
                ) VALUES (?, '{noop}unused', 'BIM adoption test', 'ACTIVE', 1, 'COMPANY', 0)
                """, "bim-adoption-" + suffix);
            long userId = sql.queryForObject(
                "SELECT id FROM core_users WHERE username = ?",
                Long.class,
                "bim-adoption-" + suffix
            );
            sql.update("""
                INSERT INTO core_projects (
                    code, name, industry_type, status, asset_status, deleted
                ) VALUES (?, 'BIM adoption project', 'BUILDING', 'ACTIVE', 'ACTIVE', 0)
                """, "BIM-ADOPTION-" + suffix);
            long projectId = sql.queryForObject(
                "SELECT id FROM core_projects WHERE code = ?",
                Long.class,
                "BIM-ADOPTION-" + suffix
            );
            sql.update("""
                INSERT INTO data_file_resources (
                    project_id, original_name, file_kind, mime_type, size_bytes,
                    storage_uri, storage_provider, checksum, version_no,
                    process_status, deleted
                ) VALUES (?, 'candidate.ifc', 'MODEL', 'application/octet-stream', ?,
                          'object://candidate', 'MINIO', ?, 'V1', 'PROCESSED', 0)
                """, projectId, SIZE, CHECKSUM);
            long fileId = sql.queryForObject(
                "SELECT id FROM data_file_resources WHERE project_id = ?",
                Long.class,
                projectId
            );
            sql.update("""
                INSERT INTO data_storage_objects (
                    provider, bucket, object_key, etag, checksum, content_type,
                    size_bytes, storage_state, migration_status, deleted
                ) VALUES ('MINIO', 'candidate-bucket', ?, ?, ?, 'application/octet-stream',
                          ?, 'OBJECT_STORED', 'COMPLETED', 0)
                """, "candidate/" + suffix + "/source.ifc",
                '"' + "c".repeat(32) + '"', CHECKSUM, SIZE);
            long storageObjectId = sql.queryForObject(
                "SELECT id FROM data_storage_objects WHERE object_key = ?",
                Long.class,
                "candidate/" + suffix + "/source.ifc"
            );
            sql.update("""
                INSERT INTO data_file_object_versions (
                    file_id, storage_object_id, version_no, active,
                    storage_state, migration_status, checksum, content_type,
                    size_bytes, deleted
                ) VALUES (?, ?, 'V1', 1, 'OBJECT_STORED', 'COMPLETED',
                          ?, 'application/octet-stream', ?, 0)
                """, fileId, storageObjectId, CHECKSUM, SIZE);
            long objectVersionId = sql.queryForObject(
                "SELECT id FROM data_file_object_versions WHERE file_id = ? AND active = 1",
                Long.class,
                fileId
            );
            return new Fixture(userId, projectId, fileId, objectVersionId);
        }
    }
}
