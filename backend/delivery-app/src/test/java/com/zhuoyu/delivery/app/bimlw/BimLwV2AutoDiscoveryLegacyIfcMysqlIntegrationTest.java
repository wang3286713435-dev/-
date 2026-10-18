package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwV2AutoDiscoveryRepository;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.JdbcBimLwV2IfcOnDemandNormalizationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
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

@EnabledIfEnvironmentVariable(
    named = "BIM_LW_AUTO_DISCOVERY_MYSQL_URL",
    matches = ".+"
)
class BimLwV2AutoDiscoveryLegacyIfcMysqlIntegrationTest {

    private static final String CHECKSUM = "a".repeat(64);
    private static final long SIZE = 4096L;

    @Test
    void legacyIfcNormalizesAndCreatesOneAutomaticAdmittedJob() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            required("BIM_LW_AUTO_DISCOVERY_MYSQL_URL"),
            required("BIM_LW_AUTO_DISCOVERY_MYSQL_USER"),
            required("BIM_LW_AUTO_DISCOVERY_MYSQL_PASSWORD")
        );
        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .target("104")
            .cleanDisabled(true)
            .load()
            .migrate();
        JdbcTemplate sql = new JdbcTemplate(dataSource);
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(dataSource);
        DataSourceTransactionManager transactions =
            new DataSourceTransactionManager(dataSource);
        Fixture fixture = Fixture.insert(sql);

        BimLwV2ExistingModelAdoptionService adoption = transactionalProxy(
            adoption(named), transactions
        );
        BimLwV2ExistingModelAdoptionService.AdoptedModel adopted =
            adoption.adoptForAutomation(
                fixture.userId(), fixture.projectId(), fixture.fileId()
            );
        approveProject(sql, fixture.projectId());
        enablePolicy(sql, fixture.projectId(), fixture.userId());

        BimLwV2SubmissionProperties submissionProperties =
            new BimLwV2SubmissionProperties();
        submissionProperties.setEnabled(true);
        submissionProperties.setWorkerBuildId("sha256:" + "b".repeat(64));
        submissionProperties.setConverterVersion("isolated-ifc-worker-v1");
        submissionProperties.setConfigDigest("c".repeat(64));
        submissionProperties.afterPropertiesSet();
        BimLwV2FileSubmissionService submissions = new BimLwV2FileSubmissionService(
            adoption,
            new BimLwV2PublicationRepository(named, transactions),
            mock(EventApplicationService.class),
            mock(AuditLogApplicationService.class),
            submissionProperties,
            new JdbcBimLwV2IfcOnDemandNormalizationRepository(named)
        );
        BimLwV2AutomationPolicyService policies = mock(
            BimLwV2AutomationPolicyService.class
        );
        when(policies.autoSubmissionAllowed(fixture.projectId())).thenReturn(true);
        BimLwV2LegacyIfcContentProbe contentProbe = mock(
            BimLwV2LegacyIfcContentProbe.class
        );
        BimLwV2AutoDiscoveryProperties discoveryProperties =
            new BimLwV2AutoDiscoveryProperties();
        discoveryProperties.setDiscoveryEnabled(true);
        discoveryProperties.setServiceUserId(fixture.userId());
        BimLwV2AutoDiscoveryRepository discovery =
            new BimLwV2AutoDiscoveryRepository(named);
        BimLwV2AutoDiscoveryService service = new BimLwV2AutoDiscoveryService(
            discoveryProperties, policies, discovery, submissions, contentProbe
        );

        assertThat(service.discover(fixture.projectId(), fixture.fileId())).isTrue();
        assertThat(service.discover(fixture.projectId(), fixture.fileId())).isFalse();

        verify(contentProbe, times(1)).requireIfc(anyString(), any());
        assertThat(count(sql, "visualization_bim_lw_jobs", fixture.projectId()))
            .isOne();
        assertThat(count(sql, "visualization_bim_lw_rollout_admissions", fixture.projectId()))
            .isOne();
        assertThat(count(sql, "visualization_bim_lw_auto_discovery_events", fixture.projectId()))
            .isOne();
        assertThat(sql.queryForObject("""
            SELECT CONCAT_WS('|', file.mime_type, revision.mime_type,
                version.content_type, object.content_type)
            FROM data_file_resources file
            JOIN data_file_revisions revision ON revision.id = file.current_revision_id
            JOIN data_file_revision_objects binding
              ON binding.file_id = file.id
             AND binding.revision_id = revision.id
             AND binding.current_read = 1
            JOIN data_file_object_versions version
              ON version.id = binding.object_version_id
            JOIN data_storage_objects object
              ON object.id = version.storage_object_id
            WHERE file.project_id = ? AND file.id = ?
            """, String.class, fixture.projectId(), fixture.fileId()))
            .isEqualTo("application/ifc|application/ifc|application/ifc|application/ifc");
        assertThat(sql.queryForObject("""
            SELECT CONCAT(priority_class, '|', request_origin, '|', source_mime_type)
            FROM visualization_bim_lw_jobs
            WHERE project_id = ?
            """, String.class, fixture.projectId()))
            .isEqualTo("AUTO_NORMAL|AUTO|application/ifc");
        assertThat(sql.queryForObject("""
            SELECT CONCAT(revision_id, '|', source_revision_object_id, '|',
                          source_object_version_id, '|', source_checksum, '|',
                          source_size_bytes)
            FROM visualization_bim_lw_jobs
            WHERE project_id = ?
            """, String.class, fixture.projectId()))
            .isEqualTo("%d|%d|%d|%s|%d".formatted(
                adopted.revisionId(), adopted.sourceRevisionObjectId(),
                adopted.sourceObjectVersionId(), CHECKSUM, SIZE
            ));
        assertThat(sql.queryForObject("""
            SELECT object_key FROM data_storage_objects WHERE id = ?
            """, String.class, fixture.storageObjectId()))
            .contains("中文模型");
    }

    private static BimLwV2ExistingModelAdoptionService adoption(
        NamedParameterJdbcTemplate named
    ) {
        FileRevisionRepository revisions = new FileRevisionRepository(named);
        RevisionObjectRepository objects = new RevisionObjectRepository(named);
        return new BimLwV2ExistingModelAdoptionService(
            mock(ProjectAccessApplicationService.class),
            mock(AuthorizationGateway.class),
            new ControlledNasRepository(named),
            new FileRevisionApplicationService(
                revisions,
                new RevisionObjectBindingService(revisions, objects)
            ),
            objects,
            new ModelIntegrationRepository(named),
            Clock.fixed(Instant.parse("2026-08-28T00:00:00Z"), ZoneOffset.UTC)
        );
    }

    private static void approveProject(JdbcTemplate sql, long projectId) {
        String cohortKey = "d".repeat(64);
        sql.update("""
            INSERT INTO visualization_bim_lw_rollout_cohorts (
                cohort_key, stage, cohort_version, status,
                approved_by, approval_reason
            ) VALUES (?, 'PILOT_2', 1, 'APPROVED',
                      'isolated-test', 'legacy IFC discovery integration')
            """, cohortKey);
        long cohortId = sql.queryForObject(
            "SELECT id FROM visualization_bim_lw_rollout_cohorts WHERE cohort_key = ?",
            Long.class,
            cohortKey
        );
        long cohortVersion = sql.queryForObject(
            "SELECT cohort_version FROM visualization_bim_lw_rollout_cohorts WHERE id = ?",
            Long.class,
            cohortId
        );
        sql.update("""
            INSERT INTO visualization_bim_lw_rollout_cohort_projects (
                cohort_id, cohort_version, project_id, status,
                approved_by, approval_reason
            ) VALUES (?, ?, ?, 'ALLOWED',
                      'isolated-test', 'legacy IFC discovery integration')
            """, cohortId, cohortVersion, projectId);
    }

    private static void enablePolicy(
        JdbcTemplate sql,
        long projectId,
        long userId
    ) {
        sql.update("""
            UPDATE visualization_bim_lw_global_automation_policy
            SET enabled = 1, updated_by_user_id = ?
            WHERE singleton_id = 1
            """, userId);
        sql.update("""
            INSERT INTO visualization_bim_lw_project_automation_policies (
                project_id, enabled, row_version, updated_by_user_id
            ) VALUES (?, 1, 0, ?)
            """, projectId, userId);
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

    private static long count(JdbcTemplate sql, String table, long projectId) {
        return sql.queryForObject(
            "SELECT COUNT(*) FROM " + table + " WHERE project_id = ?",
            Long.class,
            projectId
        );
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private record Fixture(
        long userId,
        long projectId,
        long fileId,
        long storageObjectId
    ) {
        static Fixture insert(JdbcTemplate sql) {
            String suffix = UUID.randomUUID().toString().replace("-", "");
            sql.update("""
                INSERT INTO core_users (
                    username, password_hash, display_name, status,
                    auth_version, account_type, deleted
                ) VALUES (?, '{noop}unused', 'auto discovery test',
                          'ACTIVE', 1, 'COMPANY', 0)
                """, "bim-auto-" + suffix);
            long userId = sql.queryForObject(
                "SELECT id FROM core_users WHERE username = ?",
                Long.class,
                "bim-auto-" + suffix
            );
            sql.update("""
                INSERT INTO core_projects (
                    code, name, industry_type, status, asset_status, deleted
                ) VALUES (?, 'auto discovery project', 'BUILDING',
                          'ACTIVE', 'ACTIVE', 0)
                """, "BIM-AUTO-" + suffix);
            long projectId = sql.queryForObject(
                "SELECT id FROM core_projects WHERE code = ?",
                Long.class,
                "BIM-AUTO-" + suffix
            );
            sql.update("""
                INSERT INTO data_file_resources (
                    project_id, original_name, file_kind, mime_type, size_bytes,
                    storage_uri, storage_provider, checksum, version_no,
                    process_status, source_state, deleted
                ) VALUES (?, '中文模型.ifc', 'MODEL', 'application/octet-stream', ?,
                          'object://candidate', 'MINIO', ?, 'V1',
                          'PROCESSED', 'SOURCE_ACTIVE', 0)
                """, projectId, SIZE, CHECKSUM);
            long fileId = sql.queryForObject(
                "SELECT id FROM data_file_resources WHERE project_id = ?",
                Long.class,
                projectId
            );
            String objectKey = "项目/中文模型/" + suffix + ".ifc";
            sql.update("""
                INSERT INTO data_storage_objects (
                    provider, bucket, object_key, etag,
                    checksum, content_type, size_bytes,
                    storage_state, migration_status, deleted
                ) VALUES ('MINIO', 'isolated-bucket', ?, ?, ?,
                          'application/octet-stream', ?,
                          'OBJECT_STORED', 'COMPLETED', 0)
                """, objectKey, '"' + "e".repeat(32) + '"',
                CHECKSUM, SIZE);
            long storageObjectId = sql.queryForObject(
                "SELECT id FROM data_storage_objects WHERE object_key = ?",
                Long.class,
                objectKey
            );
            sql.update("""
                INSERT INTO data_file_object_versions (
                    file_id, storage_object_id, version_no, active,
                    storage_state, migration_status, checksum, content_type,
                    size_bytes, deleted
                ) VALUES (?, ?, 'V1', 1, 'OBJECT_STORED', 'COMPLETED',
                          ?, 'application/octet-stream', ?, 0)
                """, fileId, storageObjectId, CHECKSUM, SIZE);
            return new Fixture(userId, projectId, fileId, storageObjectId);
        }
    }
}
