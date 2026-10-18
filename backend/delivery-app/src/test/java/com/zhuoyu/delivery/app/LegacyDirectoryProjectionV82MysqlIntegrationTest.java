package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.datasteward.directory.LegacyDirectoryProjectionRepository;
import com.zhuoyu.delivery.datasteward.directory.LegacyDirectoryProjectionService;
import com.zhuoyu.delivery.datasteward.nas.application.ObjectPrimaryCutoverApplicationService;
import com.zhuoyu.delivery.datasteward.nas.application.ObjectPrimaryCutoverPolicy;
import com.zhuoyu.delivery.datasteward.nas.application.ObjectFileLogicalDirectoryPathResolver;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.ObjectPrimaryCutoverRequest;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.integration.collaboration.DataHubUnifiedFileQueryGatewayAdapter;
import com.zhuoyu.delivery.integration.collaboration.UnifiedFileOpaqueCodec;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LegacyDirectoryProjectionV82MysqlIntegrationTest {

    private static final Map<String, HikariDataSource> QUERY_POOLS =
        new ConcurrentHashMap<>();

    @AfterAll
    static void closeQueryPools() {
        QUERY_POOLS.values().forEach(HikariDataSource::close);
        QUERY_POOLS.clear();
    }

    @Test
    void projectionApiExposesLeaseRetryAndReadyPublicationGates() {
        Set<String> methods = java.util.Arrays.stream(
            LegacyDirectoryProjectionRepository.class.getDeclaredMethods()
        ).map(method -> method.getName()).collect(Collectors.toSet());

        assertThat(methods).contains(
            "heartbeat",
            "markRetry",
            "repairDigestsAndPublishReady"
        );
        assertThat(java.util.Arrays.stream(
            LegacyDirectoryProjectionService.class.getDeclaredMethods()
        ).map(method -> method.getName())).contains("publishClaimedProjection");
    }

    @Test
    void workspaceLockWaitEvidenceMustComeFromOneCurrentTransactionBlock() {
        String workspaceMarker =
            "`delivery_test`.`data_project_storage_workspaces`";
        String splitEvidence = """
            ---TRANSACTION 100, ACTIVE 1 sec
            LOCK WAIT
            TRX HAS BEEN WAITING 1000000 us FOR THIS LOCK TO BE GRANTED:
            RECORD LOCKS space id 1 page no 1 n bits 1 index PRIMARY of table
            `delivery_test`.`another_table` lock_mode X locks rec but not gap waiting
            ---TRANSACTION 101, ACTIVE 1 sec
            RECORD LOCKS space id 1 page no 2 n bits 1 index PRIMARY of table
            `delivery_test`.`data_project_storage_workspaces` lock_mode X locks rec
            """;
        String completeEvidence = """
            ---TRANSACTION 102, ACTIVE 1 sec
            LOCK WAIT
            TRX HAS BEEN WAITING 1000000 us FOR THIS LOCK TO BE GRANTED:
            RECORD LOCKS space id 1 page no 2 n bits 1 index PRIMARY of table
            `delivery_test`.`data_project_storage_workspaces` lock_mode X locks rec but not gap waiting
            """;

        assertThat(hasWorkspaceXLockWait(splitEvidence, workspaceMarker)).isFalse();
        assertThat(hasWorkspaceXLockWait(completeEvidence, workspaceMarker)).isTrue();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MAIN_DIRECTORY_V82_FRESH_URL", matches = ".+")
    void freshV1ToV82CreatesAFailClosedProjectionLedger() throws Exception {
        String url = requiredEnvironment("MAIN_DIRECTORY_V82_FRESH_URL");
        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT COUNT(*)
                FROM flyway_schema_history
                WHERE version = '82' AND success = 1
                """)).isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(*)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name = 'data_legacy_directory_projection_jobs'
                """)).isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'data_project_storage_workspaces'
                  AND column_name = 'directory_projection_state'
                  AND column_default = 'FALLBACK'
                  AND is_nullable = 'NO'
                """)).isEqualTo(1L);
            assertDigestChecksRejectMalformedValues(connection);
        }
        assertPostV82WorkspaceBootstrap(url);
        assertWorkspaceIdentityAndRootStorageDriftGates(url);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MAIN_DIRECTORY_V82_FRESH_URL", matches = ".+")
    void persistedDirectoryIdentityCannotAliasARecreatedPathOrBeSilentlyRepaired()
        throws Exception {
        String url = requiredEnvironment("MAIN_DIRECTORY_V82_FRESH_URL");
        migrate(url, null);

        assertSoftDeletedPathGetsANewHandle(url);
        assertWrongNonEmptyDigestFailsClosed(url);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MAIN_DIRECTORY_V82_FRESH_URL", matches = ".+")
    void fallbackLegacyHandleSurvivesReadyRenameMoveAndRecycleRestore()
        throws Exception {
        String url = requiredEnvironment("MAIN_DIRECTORY_V82_FRESH_URL");
        migrate(url, null);

        long projectId;
        long rootDirectoryId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(connection, "V82-LEGACY-ALIAS");
            projectId = fixture.projectId();
            rootDirectoryId = fixture.rootDirectoryId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
            insertCustomFile(connection, projectId, 1, "design");
        }

        DataHubUnifiedFileQueryGatewayAdapter adapter = queryAdapter(url);
        String fallbackHandle = adapter.root(projectId, 20, null).items().stream()
            .filter(item -> "design".equals(item.name()))
            .map(item -> item.access().identity().directoryId())
            .findFirst()
            .orElseThrow();

        projectAllFilesToReady(url, projectId, 1, "legacy-alias-worker");
        assertThat(adapter.entries(projectId, fallbackHandle, 20, null).directoryId())
            .isEqualTo(fallbackHandle);

        long projectedDirectoryId;
        long archiveDirectoryId;
        try (Connection connection = connection(url)) {
            projectedDirectoryId = directoryIdByPath(connection, projectId, "design");
            archiveDirectoryId = insertDirectory(
                connection,
                projectId,
                rootDirectoryId,
                "archive",
                "归档",
                null,
                "STORED_ID",
                null
            );
            setDirectoryDigest(connection, projectId, archiveDirectoryId);
            execute(connection, """
                UPDATE data_nas_directory_records
                SET parent_id = %d,
                    parent_relative_path = 'archive',
                    relative_path = 'archive/renamed-design',
                    display_name = '更名后的设计资料'
                WHERE id = %d AND project_id = %d
                """.formatted(archiveDirectoryId, projectedDirectoryId, projectId));
        }
        assertThat(adapter.entries(projectId, fallbackHandle, 20, null).directoryId())
            .isEqualTo(fallbackHandle);

        try (Connection connection = connection(url)) {
            execute(connection, """
                UPDATE data_nas_directory_records
                SET status = 'TOMBSTONE', deleted = 1, delete_token = id
                WHERE id = %d AND project_id = %d
                """.formatted(projectedDirectoryId, projectId));
        }
        assertThatThrownBy(() -> adapter.entries(projectId, fallbackHandle, 20, null))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("目标资源不存在");

        try (Connection connection = connection(url)) {
            execute(connection, """
                UPDATE data_nas_directory_records
                SET status = 'ACTIVE', deleted = 0, delete_token = 0
                WHERE id = %d AND project_id = %d
                """.formatted(projectedDirectoryId, projectId));
            execute(connection, """
                UPDATE data_project_storage_workspaces
                SET directory_projection_state = 'READY'
                WHERE project_id = %d
                """.formatted(projectId));
            assertThat(queryLong(connection, """
                SELECT COUNT(*)
                FROM data_legacy_directory_identity_tombstones
                WHERE project_id = %d
                  AND original_directory_id = %d
                """.formatted(projectId, projectedDirectoryId))).isZero();
        }
        assertThat(adapter.entries(projectId, fallbackHandle, 20, null).directoryId())
            .isEqualTo(fallbackHandle);

        try (Connection connection = connection(url)) {
            execute(connection, """
                UPDATE data_nas_directory_records
                SET status = 'TOMBSTONE', deleted = 1, delete_token = id
                WHERE id = %d AND project_id = %d
                """.formatted(projectedDirectoryId, projectId));
        }
        assertThatThrownBy(() -> adapter.entries(projectId, fallbackHandle, 20, null))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("目标资源不存在");

        long recreatedDirectoryId;
        try (Connection connection = connection(url)) {
            recreatedDirectoryId = insertDirectory(
                connection,
                projectId,
                archiveDirectoryId,
                "archive/renamed-design",
                "更名后的设计资料",
                "archive",
                "STORED_ID",
                null
            );
            setDirectoryDigest(connection, projectId, recreatedDirectoryId);
            execute(connection, """
                UPDATE data_project_storage_workspaces
                SET directory_projection_state = 'READY'
                WHERE project_id = %d
                """.formatted(projectId));
        }
        String archiveHandle = adapter.root(projectId, 20, null).items().stream()
            .filter(item -> "归档".equals(item.name()))
            .map(item -> item.access().identity().directoryId())
            .findFirst()
            .orElseThrow();
        String recreatedHandle = adapter.entries(projectId, archiveHandle, 20, null)
            .items().stream()
            .filter(item -> "更名后的设计资料".equals(item.name()))
            .map(item -> item.access().identity().directoryId())
            .findFirst()
            .orElseThrow();
        assertThat(recreatedHandle).isNotEqualTo(fallbackHandle);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MAIN_DIRECTORY_V82_FRESH_URL", matches = ".+")
    void workerRepairsOrphanParentLinksBeforeReady() throws Exception {
        String url = requiredEnvironment("MAIN_DIRECTORY_V82_FRESH_URL");
        migrate(url, null);
        assertOrphanTreeRepair(url);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MAIN_DIRECTORY_V82_FRESH_URL", matches = ".+")
    void businessWritesWinConcurrentProjectionRacesWithoutFalseReady()
        throws Exception {
        String url = requiredEnvironment("MAIN_DIRECTORY_V82_FRESH_URL");
        migrate(url, null);

        assertPublishVersusFileUpdateFailsClosed(url);
        assertPublishVersusFileRenameFailsClosed(url);
        assertBatchVersusDirectoryMoveAndInsertDoesNotDeadlock(url);
        assertDirectoryInsertAfterPublishSnapshotBlocksReady(url);
        assertClaimVersusFileWriteUsesOneLockOrder(url);
        assertCutoverUsesSourceFirstLockOrderWithoutDeadlock(url);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MAIN_DIRECTORY_V82_FRESH_URL", matches = ".+")
    void readyKeysetPagingUsesDatabaseSortKeysForUnicodeAndLongChineseNames()
        throws Exception {
        String url = requiredEnvironment("MAIN_DIRECTORY_V82_FRESH_URL");
        migrate(url, null);

        long projectId;
        String longChineseNameA = "构".repeat(254) + "甲";
        String longChineseNameB = "构".repeat(254) + "乙";
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(
                connection,
                "V82-UNICODE-KEYSET"
            );
            projectId = fixture.projectId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
            insertDirectoryWithDigest(
                connection, fixture, "\u1c90", "\u1c90"
            );
            insertDirectoryWithDigest(
                connection, fixture, "\u10d0", "\u10d0"
            );
            insertDirectoryWithDigest(
                connection, fixture, longChineseNameA, longChineseNameA
            );
            insertDirectoryWithDigest(
                connection, fixture, longChineseNameB, longChineseNameB
            );
        }
        projectAllFilesToReady(url, projectId, 0, "unicode-keyset-worker");

        DataHubUnifiedFileQueryGatewayAdapter adapter = queryAdapter(url);
        Set<String> seen = new LinkedHashSet<>();
        Set<String> seenNames = new LinkedHashSet<>();
        String cursor = null;
        int pages = 0;
        do {
            var page = adapter.root(projectId, 1, cursor);
            assertThat(page.items()).hasSize(1);
            var item = page.items().getFirst();
            assertThat(seen.add(item.access().identity().directoryId())).isTrue();
            seenNames.add(item.name());
            cursor = page.nextCursor();
            pages++;
            assertThat(pages).isLessThanOrEqualTo(4);
        } while (cursor != null);

        assertThat(seen).hasSize(4);
        assertThat(pages).isEqualTo(4);
        assertThat(seenNames).contains(longChineseNameA, longChineseNameB);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MAIN_DIRECTORY_V82_UPGRADE_URL", matches = ".+")
    void v81ToV82PreservesStoredDirectoriesAndBackfillsTheirDigest() throws Exception {
        String url = requiredEnvironment("MAIN_DIRECTORY_V82_UPGRADE_URL");
        int fileCount = requiredFileCount();
        migrate(url, "81");
        long projectId;
        long directoryId;
        try (Connection connection = connection(url)) {
            projectId = insertProject(connection, "V82-UPGRADE");
            long rootDirectoryId = queryLong(connection, """
                SELECT root_directory_id
                FROM data_project_storage_workspaces
                WHERE project_id = %d
                """.formatted(projectId));
            directoryId = insertPreV82Directory(
                connection,
                projectId,
                rootDirectoryId,
                "升级前目录",
                "升级前目录"
            );
            insertMappingRoot(connection, projectId, "/srv/company/project");
            insertFiles(connection, projectId, fileCount);
        }

        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT COUNT(*)
                FROM data_nas_directory_records
                WHERE id = %d
                  AND project_id = %d
                  AND relative_path = '升级前目录'
                  AND legacy_identity_source = 'STORED_ID'
                """.formatted(directoryId, projectId))).isEqualTo(1L);
            assertThat(queryString(connection, """
                SELECT directory.directory_identity_digest
                FROM data_nas_directory_records directory
                JOIN data_project_storage_workspaces workspace
                  ON workspace.project_id = directory.project_id
                WHERE directory.id = %d
                """.formatted(directoryId))).isEqualTo(queryString(connection, """
                SELECT SHA2(CONCAT(namespace_key, ':D:', %d), 256)
                FROM data_project_storage_workspaces
                WHERE project_id = %d
                """.formatted(directoryId, projectId)));
        }
        ProjectionRun upgraded = projectAllFilesToReady(
            url, projectId, fileCount, "upgrade-worker"
        );
        assertThat(upgraded.generation()).isPositive();
        try (Connection connection = connection(url)) {
            assertProjectionCoverage(connection, projectId, fileCount);
        }
    }

    @Test
    @Order(Integer.MAX_VALUE)
    @EnabledIfEnvironmentVariable(named = "MAIN_DIRECTORY_V82_FRESH_URL", matches = ".+")
    void projectsTheRequestedScaleWithLeaseRecoveryAndPagedReads() throws Exception {
        String url = requiredEnvironment("MAIN_DIRECTORY_V82_FRESH_URL");
        int fileCount = requiredFileCount();
        migrate(url, null);
        long projectId;
        long rootDirectoryId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(connection, "V82-SCALE");
            projectId = fixture.projectId();
            rootDirectoryId = fixture.rootDirectoryId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
            insertScaleDirectorySkeleton(
                connection,
                projectId,
                rootDirectoryId
            );
            insertFiles(connection, projectId, fileCount);
        }
        FallbackCursorSnapshot fallbackCursor = captureFallbackCursor(
            url, projectId
        );

        ProjectionHarness firstProcess = harness(url);
        LegacyDirectoryProjectionRepository.ProjectionLease staleLease = firstProcess.repository()
            .claimProject(projectId, "worker-a", Duration.ofMinutes(5), 1L)
            .orElseThrow();
        assertThat(firstProcess.repository().claimProject(
            projectId, "worker-b", Duration.ofMinutes(5), 1L
        )).isEmpty();

        try (Connection connection = connection(url)) {
            execute(connection, """
                UPDATE data_legacy_directory_projection_jobs
                SET lease_until = DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 1 SECOND)
                WHERE project_id = %d
                """.formatted(projectId));
        }
        LegacyDirectoryProjectionRepository.ProjectionLease activeLease = firstProcess.repository()
            .claimProject(projectId, "worker-b", Duration.ofMinutes(5), 1L)
            .orElseThrow();
        assertThat(invokeHeartbeat(
            firstProcess.repository(), staleLease, Duration.ofMinutes(5)
        )).isFalse();
        assertThatThrownBy(() -> processBatch(firstProcess, staleLease, 257))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("lease");
        try (Connection connection = connection(url)) {
            assertThat(boundFileCount(connection, projectId)).isZero();
        }

        LegacyDirectoryProjectionService.BatchResult firstBatch =
            processBatch(firstProcess, activeLease, 257);
        assertThat(firstBatch.status()).isEqualTo("CHECKPOINTED");
        assertThat(firstBatch.projectedCount()).isEqualTo(257);

        ProjectionHarness restartedProcess = harness(url);
        long projected = firstBatch.projectedCount();
        long previousCursor = firstBatch.cursorFileId();
        int rounds = 0;
        int maxRounds = (int) Math.ceil((fileCount - projected) / 1000.0d) + 2;
        LegacyDirectoryProjectionRepository.ProjectionLease finalLease;
        while (true) {
            rounds++;
            assertThat(rounds)
                .as("restarted projection must make bounded progress")
                .isLessThanOrEqualTo(maxRounds);
            LegacyDirectoryProjectionRepository.ProjectionLease lease =
                restartedProcess.repository().claimProject(
                    projectId, "worker-restarted", Duration.ofMinutes(5), 1L
                ).orElseThrow();
            assertThat(lease.cursorFileId()).isGreaterThanOrEqualTo(firstBatch.cursorFileId());
            LegacyDirectoryProjectionService.BatchResult batch =
                processBatch(restartedProcess, lease, 1000);
            if (batch.status().equals("DRAINED")) {
                finalLease = lease;
                break;
            }
            assertThat(batch.status()).isEqualTo("CHECKPOINTED");
            assertThat(batch.projectedCount()).isPositive();
            assertThat(batch.cursorFileId()).isGreaterThan(previousCursor);
            previousCursor = batch.cursorFileId();
            projected += batch.projectedCount();
        }
        assertThat(projected).isEqualTo(fileCount);
        assertThat(publishStatus(publishReady(restartedProcess, finalLease, 1L)))
            .isEqualTo("READY");

        try (Connection connection = connection(url)) {
            assertProjectionCoverage(connection, projectId, fileCount);
        }
        DeepPageSnapshot deepPage = assertPagedDirectoryReads(
            url, projectId, fileCount, fallbackCursor
        );
        assertReadyQueryPlans(
            url,
            projectId,
            rootDirectoryId,
            deepPage.tailCursor()
        );
        assertScanUpperDriftFailsClosed(url);
        assertMappingRootDriftFailsClosed(url);
        assertThat(latePublishWasRejected(
            restartedProcess, staleLease, 1L
        )).isTrue();
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT directory_projection_state
                FROM data_project_storage_workspaces
                WHERE project_id = %d
                """.formatted(projectId))).isEqualTo("READY");
        }
    }

    private static ProjectionHarness harness(String url) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url,
            requiredEnvironment("MAIN_DIRECTORY_V82_TEST_USERNAME"),
            requiredEnvironment("MAIN_DIRECTORY_V82_TEST_PASSWORD")
        );
        var jdbc = new NamedParameterJdbcTemplate(dataSource);
        var transactionManager = new DataSourceTransactionManager(dataSource);
        var repositoryTarget = new LegacyDirectoryProjectionRepository(jdbc);
        var repositoryProxy = new ProxyFactory(repositoryTarget);
        repositoryProxy.setProxyTargetClass(true);
        repositoryProxy.addAdvice(new TransactionInterceptor(
            transactionManager,
            new AnnotationTransactionAttributeSource()
        ));
        var repository = (LegacyDirectoryProjectionRepository) repositoryProxy.getProxy();
        // Production applies @Transactional at this repository proxy boundary.
        // Do not wrap the whole service batch: checkpoints must commit separately.
        assertThat(AopUtils.isAopProxy(repository)).isTrue();
        assertThat(repositoryProxy.getAdvisors()).anySatisfy(advisor ->
            assertThat(advisor.getAdvice()).isInstanceOf(TransactionInterceptor.class)
        );
        var service = new LegacyDirectoryProjectionService(
            repository,
            new ObjectFileLogicalDirectoryPathResolver()
        );
        return new ProjectionHarness(
            repository,
            service
        );
    }

    private static LegacyDirectoryProjectionService.BatchResult processBatch(
        ProjectionHarness harness,
        LegacyDirectoryProjectionRepository.ProjectionLease lease,
        int batchSize
    ) {
        return harness.service().projectClaimedBatch(lease, batchSize, 1L);
    }

    private static boolean invokeHeartbeat(
        LegacyDirectoryProjectionRepository repository,
        LegacyDirectoryProjectionRepository.ProjectionLease lease,
        Duration duration
    ) {
        return (Boolean) invokeRepository(
            repository,
            "heartbeat",
            new Class<?>[]{
                LegacyDirectoryProjectionRepository.ProjectionLease.class,
                Duration.class
            },
            lease,
            duration
        );
    }

    private static Object publishReady(
        ProjectionHarness harness,
        LegacyDirectoryProjectionRepository.ProjectionLease lease,
        Long operatorId
    ) {
        return invokeMethod(
            harness.service(),
            LegacyDirectoryProjectionService.class,
            "publishClaimedProjection",
            new Class<?>[]{
                LegacyDirectoryProjectionRepository.ProjectionLease.class,
                Long.class
            },
            lease,
            operatorId
        );
    }

    private static boolean latePublishWasRejected(
        ProjectionHarness harness,
        LegacyDirectoryProjectionRepository.ProjectionLease staleLease,
        Long operatorId
    ) {
        try {
            Object result = publishReady(harness, staleLease, operatorId);
            return result == null || !"READY".equals(publishStatus(result));
        } catch (IllegalStateException exception) {
            return true;
        }
    }

    private static String publishStatus(Object result) {
        try {
            return String.valueOf(result.getClass().getMethod("status").invoke(result));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(
                "projection publication result has no readable status", exception
            );
        }
    }

    private static Object invokeRepository(
        LegacyDirectoryProjectionRepository repository,
        String methodName,
        Class<?>[] parameterTypes,
        Object... arguments
    ) {
        return invokeMethod(
            repository,
            LegacyDirectoryProjectionRepository.class,
            methodName,
            parameterTypes,
            arguments
        );
    }

    private static Object invokeMethod(
        Object target,
        Class<?> targetType,
        String methodName,
        Class<?>[] parameterTypes,
        Object... arguments
    ) {
        try {
            Method method = targetType.getMethod(
                methodName,
                parameterTypes
            );
            return method.invoke(target, arguments);
        } catch (NoSuchMethodException exception) {
            throw new IllegalStateException(
                "required projection API is unavailable: " + methodName,
                exception
            );
        } catch (IllegalAccessException exception) {
            throw new IllegalStateException("projection API is not accessible", exception);
        } catch (InvocationTargetException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException("projection API failed", cause);
        }
    }

    private static ProjectFixture insertPostV82Project(
        Connection connection,
        String prefix
    ) throws SQLException {
        String suffix = Long.toUnsignedString(System.nanoTime(), 36);
        execute(connection, """
            INSERT INTO core_projects (code, name, industry_type, status)
            VALUES ('%s-%s', '%s 隔离项目', 'BIM', 'ACTIVE')
            """.formatted(prefix, suffix, prefix));
        long projectId = queryLong(connection, "SELECT LAST_INSERT_ID()");
        execute(connection, """
            INSERT INTO data_nas_directory_records (
                project_id, parent_id, relative_path, display_name,
                parent_relative_path, sort_order, directory_mode,
                legacy_identity_source, directory_identity_digest,
                root_node, status
            ) VALUES (
                %d, NULL, '', '%s 根目录',
                NULL, 0, 'LEGACY_NAS',
                'STORED_ID', NULL,
                1, 'ACTIVE'
            )
            """.formatted(projectId, prefix));
        long rootDirectoryId = queryLong(connection, "SELECT LAST_INSERT_ID()");
        execute(connection, """
            INSERT INTO data_project_storage_workspaces (
                project_id, namespace_key, root_directory_id,
                storage_provider, storage_mode, workspace_status,
                directory_projection_state
            ) VALUES (
                %d, REPLACE(UUID(), '-', ''), %d,
                'MINIO', 'LEGACY_HYBRID', 'LEGACY_COMPATIBLE',
                'FALLBACK'
            )
            """.formatted(projectId, rootDirectoryId));
        String namespaceKey = queryString(connection, """
            SELECT namespace_key
            FROM data_project_storage_workspaces
            WHERE project_id = %d
            """.formatted(projectId));
        execute(connection, """
            UPDATE data_nas_directory_records
            SET directory_identity_digest =
                SHA2(CONCAT('%s', ':D:', id), 256)
            WHERE id = %d
            """.formatted(namespaceKey, rootDirectoryId));
        return new ProjectFixture(projectId, rootDirectoryId);
    }

    private static void assertDigestChecksRejectMalformedValues(
        Connection connection
    ) throws SQLException {
        ProjectFixture fixture = insertPostV82Project(connection, "V82-DIGEST-CHECK");
        String malformed = "z".repeat(64);
        assertThatThrownBy(() -> execute(connection, """
            UPDATE data_nas_directory_records
            SET directory_identity_digest = '%s'
            WHERE id = %d
            """.formatted(malformed, fixture.rootDirectoryId())))
            .isInstanceOf(SQLException.class);
        assertThatThrownBy(() -> execute(connection, """
            INSERT INTO data_legacy_directory_projection_jobs (
                project_id, mapping_roots_digest
            ) VALUES (%d, '%s')
            """.formatted(fixture.projectId(), malformed)))
            .isInstanceOf(SQLException.class);
        assertThat(queryLong(connection, """
            SELECT COUNT(*)
            FROM data_nas_directory_records directory
            JOIN data_project_storage_workspaces workspace
              ON workspace.project_id = directory.project_id
            WHERE directory.id = %d
              AND directory.directory_identity_digest =
                SHA2(CONCAT(workspace.namespace_key, ':D:', directory.id), 256)
            """.formatted(fixture.rootDirectoryId()))).isEqualTo(1L);
        assertThat(queryLong(connection, """
            SELECT COUNT(*)
            FROM data_legacy_directory_projection_jobs
            WHERE project_id = %d
            """.formatted(fixture.projectId()))).isZero();
    }

    private static void assertPostV82WorkspaceBootstrap(String url) throws Exception {
        long projectId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(
                connection,
                "V82-POST-MIGRATION-BOOTSTRAP"
            );
            projectId = fixture.projectId();
            assertThat(queryLong(connection, """
                SELECT COUNT(*)
                FROM data_legacy_directory_projection_jobs
                WHERE project_id = %d
                """.formatted(projectId))).isZero();
        }

        assertThat(harness(url).repository().bootstrapMissingJobs(1L)).isPositive();
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(projection_status, ':', projection_generation)
                FROM data_legacy_directory_projection_jobs
                WHERE project_id = %d
                """.formatted(projectId))).isEqualTo("FALLBACK:0");
        }
    }

    private static void assertWorkspaceIdentityAndRootStorageDriftGates(String url)
        throws Exception {
        long namespaceProjectId;
        String originalNamespace;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(connection, "V82-NAMESPACE-IMMUTABLE");
            namespaceProjectId = fixture.projectId();
            originalNamespace = queryString(connection, """
                SELECT namespace_key
                FROM data_project_storage_workspaces
                WHERE project_id = %d
                """.formatted(namespaceProjectId));
        }
        harness(url).repository().claimProject(
            namespaceProjectId,
            "namespace-immutability-worker",
            Duration.ofMinutes(5),
            1L
        ).orElseThrow();
        try (Connection connection = connection(url)) {
            assertThatThrownBy(() -> execute(connection, """
                UPDATE data_project_storage_workspaces
                SET namespace_key = REPLACE(UUID(), '-', '')
                WHERE project_id = %d
                """.formatted(namespaceProjectId)))
                .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> execute(connection, """
                UPDATE data_project_storage_workspaces
                SET namespace_key = UPPER(namespace_key)
                WHERE project_id = %d
                """.formatted(namespaceProjectId)))
                .isInstanceOf(SQLException.class);
            assertThat(queryString(connection, """
                SELECT namespace_key
                FROM data_project_storage_workspaces
                WHERE project_id = %d
                """.formatted(namespaceProjectId))).isEqualTo(originalNamespace);
        }

        long rootProjectId;
        long replacementRootId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(connection, "V82-ROOT-DRIFT-GATE");
            rootProjectId = fixture.projectId();
            replacementRootId = insertDirectory(
                connection, rootProjectId, null, "替代根", "替代根", null,
                "STORED_ID", null
            );
            setDirectoryDigest(connection, rootProjectId, replacementRootId);
            execute(connection, """
                UPDATE data_nas_directory_records
                SET root_node = 1
                WHERE id = %d
                """.formatted(replacementRootId));
        }
        harness(url).repository().claimProject(
            rootProjectId,
            "root-drift-gate-worker",
            Duration.ofMinutes(5),
            1L
        ).orElseThrow();
        try (Connection connection = connection(url)) {
            assertThat(executeCount(connection, """
                UPDATE data_project_storage_workspaces
                SET root_directory_id = %d
                WHERE project_id = %d
                """.formatted(replacementRootId, rootProjectId))).isEqualTo(1);
        }
        assertWorkspaceState(url, rootProjectId, "STALE");

        long storageProjectId;
        try (Connection connection = connection(url)) {
            storageProjectId = insertPostV82Project(
                connection,
                "V82-STORAGE-DRIFT-GATE"
            ).projectId();
        }
        harness(url).repository().claimProject(
            storageProjectId,
            "storage-drift-gate-worker",
            Duration.ofMinutes(5),
            1L
        ).orElseThrow();
        try (Connection connection = connection(url)) {
            assertThat(executeCount(connection, """
                UPDATE data_project_storage_workspaces
                SET storage_mode = 'OBJECT_PRIMARY'
                WHERE project_id = %d
                """.formatted(storageProjectId))).isEqualTo(1);
        }
        assertWorkspaceState(url, storageProjectId, "STALE");

        assertCaseOnlyFilePathDriftMarksWorkspaceStale(url);
        assertCaseOnlyDirectoryPathDriftMarksWorkspaceStale(url);
    }

    private static void assertCaseOnlyFilePathDriftMarksWorkspaceStale(String url)
        throws Exception {
        long projectId;
        long fileId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(
                connection,
                "V82-CASE-FILE-PATH"
            );
            projectId = fixture.projectId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
            fileId = insertCustomFile(connection, projectId, 31, "CaseSensitive");
        }
        projectAllFilesToReady(url, projectId, 1, "case-file-path-worker");
        try (Connection connection = connection(url)) {
            assertThat(executeCount(connection, """
                UPDATE data_file_resources
                SET logical_path = REPLACE(logical_path, 'CaseSensitive', 'casesensitive')
                WHERE id = %d AND project_id = %d
                """.formatted(fileId, projectId))).isEqualTo(1);
        }
        assertWorkspaceState(url, projectId, "STALE");
    }

    private static void assertCaseOnlyDirectoryPathDriftMarksWorkspaceStale(String url)
        throws Exception {
        long projectId;
        long directoryId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(
                connection,
                "V82-CASE-DIRECTORY-PATH"
            );
            projectId = fixture.projectId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
            directoryId = insertDirectoryWithDigest(
                connection,
                fixture,
                "CaseDirectory",
                "CaseDirectory"
            );
        }
        projectAllFilesToReady(url, projectId, 0, "case-directory-path-worker");
        try (Connection connection = connection(url)) {
            assertThat(executeCount(connection, """
                UPDATE data_nas_directory_records
                SET relative_path = 'casedirectory'
                WHERE id = %d AND project_id = %d
                """.formatted(directoryId, projectId))).isEqualTo(1);
        }
        assertWorkspaceState(url, projectId, "STALE");
    }

    private static void assertSoftDeletedPathGetsANewHandle(String url)
        throws Exception {
        long projectId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(connection, "V82-RECREATE");
            projectId = fixture.projectId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
            insertCustomFile(connection, projectId, 1, "可重建目录");
        }
        projectAllFilesToReady(url, projectId, 1, "identity-first-generation");

        long oldDirectoryId;
        String oldDigest;
        String oldHandle;
        try (Connection connection = connection(url)) {
            oldDirectoryId = directoryIdByPath(connection, projectId, "可重建目录");
            oldDigest = queryString(connection, """
                SELECT directory_identity_digest
                FROM data_nas_directory_records
                WHERE id = %d
                """.formatted(oldDirectoryId));
            oldHandle = new UnifiedFileOpaqueCodec().directoryHandleFromDigest(
                oldDigest,
                FileDirectoryIdentityMode.LEGACY_HYBRID
            );
            execute(connection, """
                UPDATE data_file_resources
                SET logical_directory_id = NULL
                WHERE project_id = %d
                  AND deleted = 0
                """.formatted(projectId));
            execute(connection, """
                UPDATE data_nas_directory_records
                SET status = 'DELETED', deleted = 1, delete_token = id
                WHERE id = %d
                """.formatted(oldDirectoryId));
        }

        ProjectionRun rebuilt = projectAllFilesToReady(
            url,
            projectId,
            1,
            "identity-recreate-generation"
        );
        assertThat(rebuilt.generation()).isGreaterThan(1L);

        long newDirectoryId;
        String newDigest;
        String newHandle;
        try (Connection connection = connection(url)) {
            newDirectoryId = directoryIdByPath(connection, projectId, "可重建目录");
            newDigest = queryString(connection, """
                SELECT directory_identity_digest
                FROM data_nas_directory_records
                WHERE id = %d
                """.formatted(newDirectoryId));
            newHandle = new UnifiedFileOpaqueCodec().directoryHandleFromDigest(
                newDigest,
                FileDirectoryIdentityMode.LEGACY_HYBRID
            );
            assertThat(newDirectoryId).isNotEqualTo(oldDirectoryId);
            assertThat(newDigest).isNotEqualTo(oldDigest);
            assertThat(queryLong(connection, """
                SELECT COUNT(*)
                FROM data_nas_directory_records directory
                JOIN data_project_storage_workspaces workspace
                  ON workspace.project_id = directory.project_id
                WHERE directory.id IN (%d, %d)
                  AND directory.directory_identity_digest =
                      SHA2(CONCAT(workspace.namespace_key, ':D:', directory.id), 256)
                """.formatted(oldDirectoryId, newDirectoryId))).isEqualTo(2L);
        }
        assertThat(newHandle).isNotEqualTo(oldHandle);
        assertThatThrownBy(() -> queryAdapter(url).entries(
            projectId,
            oldHandle,
            100,
            null
        )).isInstanceOf(BusinessException.class);
        assertThat(queryAdapter(url).entries(projectId, newHandle, 100, null).total())
            .isEqualTo(1L);
    }

    private static void assertWrongNonEmptyDigestFailsClosed(String url)
        throws Exception {
        long projectId;
        long wrongDirectoryId;
        String wrongDigest = "b".repeat(64);
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(connection, "V82-WRONG-DIGEST");
            projectId = fixture.projectId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
            wrongDirectoryId = insertDirectory(
                connection,
                projectId,
                fixture.rootDirectoryId(),
                "错误摘要目录",
                "错误摘要目录",
                null,
                "LEGACY_PATH",
                wrongDigest
            );
            insertCustomFile(connection, projectId, 2, "正常目录");
        }

        DrainedProjection drained = drainAllFiles(
            url,
            projectId,
            1,
            "wrong-digest-worker"
        );
        assertThat(publishStatus(publishReady(
            drained.harness(),
            drained.lease(),
            1L
        ))).isEqualTo("STALE");
        assertWorkspaceState(url, projectId, "STALE");
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(legacy_identity_source, ':', directory_identity_digest)
                FROM data_nas_directory_records
                WHERE id = %d
                """.formatted(wrongDirectoryId)))
                .isEqualTo("LEGACY_PATH:" + wrongDigest);
            assertThatThrownBy(() -> execute(connection, """
                UPDATE data_nas_directory_records
                SET directory_identity_digest = '%s'
                WHERE id = %d
                """.formatted("c".repeat(64), wrongDirectoryId)))
                .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> execute(connection, """
                UPDATE data_nas_directory_records
                SET legacy_identity_source = 'STORED_ID'
                WHERE id = %d
                """.formatted(wrongDirectoryId)))
                .isInstanceOf(SQLException.class);
        }
    }

    private static void assertOrphanTreeRepair(String url) throws Exception {
        long projectId;
        long rootDirectoryId;
        long directoryA;
        long directoryB;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(connection, "V82-ORPHAN-TREE");
            projectId = fixture.projectId();
            rootDirectoryId = fixture.rootDirectoryId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
            directoryA = insertDirectory(
                connection, projectId, null, "A", "A", null,
                "LEGACY_PATH", null
            );
            setDirectoryDigest(connection, projectId, directoryA);
            directoryB = insertDirectory(
                connection, projectId, null, "A/B", "B", null,
                "LEGACY_PATH", null
            );
            setDirectoryDigest(connection, projectId, directoryB);
            insertCustomFile(connection, projectId, 3, "A/B");
        }

        DrainedProjection drained = drainAllFiles(
            url,
            projectId,
            1,
            "orphan-tree-worker"
        );
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(parent_id, ':', COALESCE(parent_relative_path, '<root>'))
                FROM data_nas_directory_records
                WHERE id = %d
                """.formatted(directoryA)))
                .isEqualTo(rootDirectoryId + ":<root>");
            assertThat(queryString(connection, """
                SELECT CONCAT(parent_id, ':', parent_relative_path)
                FROM data_nas_directory_records
                WHERE id = %d
                """.formatted(directoryB)))
                .isEqualTo(directoryA + ":A");
            assertThat(queryLong(connection, """
                SELECT COUNT(*)
                FROM data_nas_directory_records
                WHERE project_id = %d
                  AND parent_id = %d
                  AND status = 'ACTIVE'
                  AND deleted = 0
                """.formatted(projectId, rootDirectoryId))).isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(*)
                FROM data_nas_directory_records
                WHERE project_id = %d
                  AND parent_id = %d
                  AND status = 'ACTIVE'
                  AND deleted = 0
                """.formatted(projectId, directoryA))).isEqualTo(1L);
        }
        assertThat(publishStatus(publishReady(
            drained.harness(),
            drained.lease(),
            1L
        ))).isEqualTo("READY");
        try (Connection connection = connection(url)) {
            assertProjectionCoverage(connection, projectId, 1);
        }
    }

    private static void assertPublishVersusFileUpdateFailsClosed(String url)
        throws Exception {
        long projectId;
        long fileId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(connection, "V82-PUBLISH-FILE-RACE");
            projectId = fixture.projectId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
            fileId = insertCustomFile(connection, projectId, 4, "发布竞态");
        }
        DrainedProjection drained = drainAllFiles(
            url, projectId, 1, "publish-file-race-worker"
        );
        LegacyDirectoryProjectionRepository.WorkspaceSnapshot snapshot =
            drained.harness().repository().loadPublishWorkspaceSnapshot(
                drained.lease()
            );
        int repaired = drained.harness().repository().repairMissingDirectoryDigests(
            drained.lease(), snapshot, 1L
        );
        String mappingDigest = mappingRootsDigest(url, projectId);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (Connection business = connection(url)) {
            business.setAutoCommit(false);
            assertThat(executeCount(business, """
                UPDATE data_file_resources
                SET logical_path = '/srv/company/project/发布竞态已修改/model-race.ifc'
                WHERE id = %d AND project_id = %d
                """.formatted(fileId, projectId))).isEqualTo(1);
            Future<LegacyDirectoryProjectionRepository.PublishResult> publication =
                executor.submit(() -> {
                    return drained.harness().repository().repairDigestsAndPublishReady(
                        drained.lease(),
                        mappingDigest,
                        snapshot,
                        new LegacyDirectoryProjectionRepository.Coverage(1, 1, 0),
                        repaired,
                        1L
                    );
                });
            awaitSqlLockWait(url, Duration.ofSeconds(5), publication);
            business.commit();
            assertThat(publication.get(10, TimeUnit.SECONDS).status())
                .isEqualTo("STALE");
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT logical_path
                FROM data_file_resources
                WHERE id = %d
                """.formatted(fileId)))
                .isEqualTo("/srv/company/project/发布竞态已修改/model-race.ifc");
        }
        assertWorkspaceState(url, projectId, "STALE");
        assertThat(drained.harness().repository().repairDigestsAndPublishReady(
            drained.lease(),
            mappingDigest,
            snapshot,
            new LegacyDirectoryProjectionRepository.Coverage(1, 1, 0),
            repaired,
            1L
        ).status()).isEqualTo("LEASE_REJECTED");
    }

    private static void assertPublishVersusFileRenameFailsClosed(String url)
        throws Exception {
        long projectId;
        long fileId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(
                connection, "V82-PUBLISH-FILE-RENAME-RACE"
            );
            projectId = fixture.projectId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
            fileId = insertCustomFile(connection, projectId, 13, "发布改名竞态");
        }
        DrainedProjection drained = drainAllFiles(
            url, projectId, 1, "publish-file-rename-race-worker"
        );
        LegacyDirectoryProjectionRepository.WorkspaceSnapshot snapshot =
            drained.harness().repository().loadPublishWorkspaceSnapshot(
                drained.lease()
            );
        int repaired = drained.harness().repository().repairMissingDirectoryDigests(
            drained.lease(), snapshot, 1L
        );
        String mappingDigest = mappingRootsDigest(url, projectId);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (Connection business = connection(url)) {
            business.setAutoCommit(false);
            assertThat(executeCount(business, """
                UPDATE data_file_resources
                SET original_name = '业务改名后.ifc'
                WHERE id = %d AND project_id = %d
                """.formatted(fileId, projectId))).isEqualTo(1);
            Future<LegacyDirectoryProjectionRepository.PublishResult> publication =
                executor.submit(() -> {
                    return drained.harness().repository().repairDigestsAndPublishReady(
                        drained.lease(),
                        mappingDigest,
                        snapshot,
                        new LegacyDirectoryProjectionRepository.Coverage(1, 1, 0),
                        repaired,
                        1L
                    );
                });
            awaitSqlLockWait(url, Duration.ofSeconds(5), publication);
            business.commit();
            assertThat(publication.get(10, TimeUnit.SECONDS).status())
                .isEqualTo("STALE");
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT original_name
                FROM data_file_resources
                WHERE id = %d
                """.formatted(fileId))).isEqualTo("业务改名后.ifc");
            assertThat(queryString(connection, """
                SELECT logical_path
                FROM data_file_resources
                WHERE id = %d
                """.formatted(fileId)))
                .endsWith("/发布改名竞态/custom-000013.ifc");
        }
        assertWorkspaceState(url, projectId, "STALE");
        assertThat(drained.harness().repository().repairDigestsAndPublishReady(
            drained.lease(),
            mappingDigest,
            snapshot,
            new LegacyDirectoryProjectionRepository.Coverage(1, 1, 0),
            repaired,
            1L
        ).status()).isEqualTo("LEASE_REJECTED");
    }

    private static void assertBatchVersusDirectoryMoveAndInsertDoesNotDeadlock(
        String url
    ) throws Exception {
        long projectId;
        long rootDirectoryId;
        long targetDirectoryId;
        long movingDirectoryId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(connection, "V82-BATCH-DIR-RACE");
            projectId = fixture.projectId();
            rootDirectoryId = fixture.rootDirectoryId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
            targetDirectoryId = insertDirectory(
                connection, projectId, rootDirectoryId, "目标目录", "目标目录", null,
                "STORED_ID", null
            );
            setDirectoryDigest(connection, projectId, targetDirectoryId);
            movingDirectoryId = insertDirectory(
                connection, projectId, rootDirectoryId, "业务目录", "业务目录", null,
                "STORED_ID", null
            );
            setDirectoryDigest(connection, projectId, movingDirectoryId);
            insertCustomFile(connection, projectId, 5, "工作目录");
        }
        ProjectionHarness harness = harness(url);
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            harness.repository().claimProject(
                projectId, "batch-directory-race-worker", Duration.ofMinutes(5), 1L
            ).orElseThrow();

        ExecutorService executor = Executors.newSingleThreadExecutor();
        long insertedDirectoryId;
        LegacyDirectoryProjectionService.BatchResult batch;
        try (Connection business = connection(url)) {
            business.setAutoCommit(false);
            assertThat(executeCount(business, """
                UPDATE data_nas_directory_records
                SET parent_id = %d,
                    relative_path = '目标目录/业务目录',
                    parent_relative_path = '目标目录'
                WHERE id = %d AND project_id = %d
                """.formatted(targetDirectoryId, movingDirectoryId, projectId)))
                .isEqualTo(1);
            insertedDirectoryId = insertDirectory(
                business, projectId, rootDirectoryId, "新增业务目录", "新增业务目录", null,
                "STORED_ID", null
            );
            setDirectoryDigest(business, projectId, insertedDirectoryId);
            Future<LegacyDirectoryProjectionService.BatchResult> worker =
                executor.submit(() -> processBatch(harness, lease, 100));
            awaitSqlLockWait(url, Duration.ofSeconds(5), worker);
            business.commit();
            batch = worker.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(batch.status()).isEqualTo("CHECKPOINTED");
        assertThat(batch.projectedCount()).isEqualTo(1);
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT CONCAT(parent_id, ':', relative_path, ':', parent_relative_path)
                FROM data_nas_directory_records
                WHERE id = %d
                """.formatted(movingDirectoryId)))
                .isEqualTo(targetDirectoryId + ":目标目录/业务目录:目标目录");
            assertThat(queryLong(connection, """
                SELECT COUNT(*)
                FROM data_nas_directory_records
                WHERE id = %d
                  AND project_id = %d
                  AND parent_id = %d
                  AND status = 'ACTIVE'
                  AND deleted = 0
                """.formatted(insertedDirectoryId, projectId, rootDirectoryId)))
                .isEqualTo(1L);
        }
        LegacyDirectoryProjectionRepository.ProjectionLease finalLease =
            harness.repository().claimProject(
                projectId, "batch-directory-race-worker", Duration.ofMinutes(5), 1L
            ).orElseThrow();
        assertThat(processBatch(harness, finalLease, 100).status()).isEqualTo("DRAINED");
        assertThat(publishStatus(publishReady(harness, finalLease, 1L)))
            .isEqualTo("READY");
        try (Connection connection = connection(url)) {
            assertProjectionCoverage(connection, projectId, 1);
        }
    }

    private static void assertDirectoryInsertAfterPublishSnapshotBlocksReady(
        String url
    ) throws Exception {
        long projectId;
        long rootDirectoryId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(
                connection,
                "V82-PUBLISH-DIRECTORY-RACE"
            );
            projectId = fixture.projectId();
            rootDirectoryId = fixture.rootDirectoryId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
        }
        ProjectionHarness harness = harness(url);
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            harness.repository().claimProject(
                projectId, "publish-directory-race-worker", Duration.ofMinutes(5), 1L
            ).orElseThrow();
        assertThat(processBatch(harness, lease, 100).status()).isEqualTo("DRAINED");
        LegacyDirectoryProjectionRepository.WorkspaceSnapshot snapshot =
            harness.repository().loadPublishWorkspaceSnapshot(lease);
        int repaired = harness.repository().repairMissingDirectoryDigests(
            lease, snapshot, 1L
        );
        long insertedDirectoryId;
        try (Connection connection = connection(url)) {
            insertedDirectoryId = insertDirectory(
                connection, projectId, rootDirectoryId, "快照后新目录", "快照后新目录", null,
                "STORED_ID", null
            );
            setDirectoryDigest(connection, projectId, insertedDirectoryId);
            assertThat(queryLong(connection, """
                SELECT row_version
                FROM data_project_storage_workspaces
                WHERE project_id = %d
                """.formatted(projectId))).isGreaterThan(snapshot.rowVersion());
        }
        String mappingDigest = mappingRootsDigest(url, projectId);
        LegacyDirectoryProjectionRepository.PublishResult result =
            harness.repository().repairDigestsAndPublishReady(
                lease,
                mappingDigest,
                snapshot,
                new LegacyDirectoryProjectionRepository.Coverage(0, 0, 0),
                repaired,
                1L
            );
        assertThat(result.status()).isEqualTo("STALE");
        assertWorkspaceState(url, projectId, "STALE");
        assertThat(harness.repository().repairDigestsAndPublishReady(
            lease,
            mappingDigest,
            snapshot,
            new LegacyDirectoryProjectionRepository.Coverage(0, 0, 0),
            repaired,
            1L
        ).status()).isEqualTo("LEASE_REJECTED");
    }

    private static void assertClaimVersusFileWriteUsesOneLockOrder(String url)
        throws Exception {
        long projectId;
        long fileId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(
                connection,
                "V82-CLAIM-FILE-LOCK-ORDER"
            );
            projectId = fixture.projectId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
            fileId = insertCustomFile(connection, projectId, 41, "LockOrder");
        }

        ProjectionHarness harness = harness(url);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (Connection business = connection(url)) {
            business.setAutoCommit(false);
            assertThat(executeCount(business, """
                UPDATE data_file_resources
                SET original_name = 'lock-order-business-write.ifc'
                WHERE id = %d AND project_id = %d
                """.formatted(fileId, projectId))).isEqualTo(1);
            Future<?> claim = executor.submit(() -> harness.repository().claimProject(
                projectId,
                "claim-file-lock-order-worker",
                Duration.ofMinutes(5),
                1L
            ));
            awaitSqlLockWait(url, Duration.ofSeconds(5), claim);
            business.commit();
            assertThatThrownBy(() -> claim.get(10, TimeUnit.SECONDS))
                .isInstanceOf(java.util.concurrent.ExecutionException.class)
                .hasRootCauseInstanceOf(IllegalStateException.class);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(harness.repository().claimProject(
            projectId,
            "claim-file-lock-order-retry",
            Duration.ofMinutes(5),
            1L
        )).isPresent();
    }

    private static void assertCutoverUsesSourceFirstLockOrderWithoutDeadlock(
        String url
    ) throws Exception {
        long projectId;
        long fileId;
        long directoryId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(
                connection,
                "V82-CUTOVER-FILE-LOCK-ORDER"
            );
            projectId = fixture.projectId();
            directoryId = insertDirectory(
                connection,
                projectId,
                fixture.rootDirectoryId(),
                "cutover",
                "cutover",
                null,
                "STORED_ID",
                null
            );
            setDirectoryDigest(connection, projectId, directoryId);
            fileId = insertCustomFile(connection, projectId, 51, "cutover");
            assertThat(executeCount(connection, """
                UPDATE data_file_resources
                SET logical_directory_id = %d,
                    logical_path = 'cutover/custom-000051.ifc'
                WHERE id = %d AND project_id = %d
                """.formatted(directoryId, fileId, projectId))).isEqualTo(1);
        }

        ObjectPrimaryCutoverApplicationService cutover = cutoverService(url);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (Connection business = connection(url)) {
            business.setAutoCommit(false);
            try (PreparedStatement lock = business.prepareStatement("""
                SELECT id
                FROM data_file_resources
                WHERE id = ? AND project_id = ?
                FOR UPDATE
                """)) {
                lock.setLong(1, fileId);
                lock.setLong(2, projectId);
                try (ResultSet resultSet = lock.executeQuery()) {
                    assertThat(resultSet.next()).isTrue();
                }
            }

            Future<?> contender = executor.submit(() -> cutover.execute(
                1L,
                projectId,
                new ObjectPrimaryCutoverRequest(true, 0L)
            ));
            awaitSqlLockWaitOnTable(
                url,
                Duration.ofSeconds(5),
                contender,
                "data_file_resources"
            );

            assertThat(executeCount(business, """
                UPDATE data_file_resources
                SET original_name = 'cutover-business-write.ifc'
                WHERE id = %d AND project_id = %d
                """.formatted(fileId, projectId))).isEqualTo(1);
            business.commit();
            assertThat(contender.get(10, TimeUnit.SECONDS)).isNotNull();
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT original_name
                FROM data_file_resources
                WHERE id = %d
                """.formatted(fileId))).isEqualTo("cutover-business-write.ifc");
            assertThat(queryLong(connection, """
                SELECT logical_directory_id
                FROM data_file_resources
                WHERE id = %d
                """.formatted(fileId))).isEqualTo(directoryId);
            assertThat(queryString(connection, """
                SELECT directory_mode
                FROM data_nas_directory_records
                WHERE id = %d
                """.formatted(directoryId))).isEqualTo("LOGICAL_OBJECT");
            assertThat(queryString(connection, """
                SELECT CONCAT(
                    storage_mode, ':', workspace_status, ':', cutover_generation
                )
                FROM data_project_storage_workspaces
                WHERE project_id = %d
                """.formatted(projectId))).isEqualTo("OBJECT_PRIMARY:READY:1");
        }
    }

    private static ObjectPrimaryCutoverApplicationService cutoverService(String url) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url,
            requiredEnvironment("MAIN_DIRECTORY_V82_TEST_USERNAME"),
            requiredEnvironment("MAIN_DIRECTORY_V82_TEST_PASSWORD")
        );
        var transactionManager = new DataSourceTransactionManager(dataSource);
        var repository = new LogicalDirectoryRepository(
            new NamedParameterJdbcTemplate(dataSource)
        );
        var target = new ObjectPrimaryCutoverApplicationService(
            org.mockito.Mockito.mock(ProjectAccessApplicationService.class),
            org.mockito.Mockito.mock(SystemRoleApplicationService.class),
            repository,
            new ObjectPrimaryCutoverPolicy(),
            org.mockito.Mockito.mock(AuditLogApplicationService.class)
        );
        var proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(
            transactionManager,
            new AnnotationTransactionAttributeSource()
        ));
        return (ObjectPrimaryCutoverApplicationService) proxy.getProxy();
    }

    private static void awaitSqlLockWait(
        String url,
        Duration timeout,
        Future<?> contender
    )
        throws Exception {
        awaitSqlLockWaitOnTable(
            url,
            timeout,
            contender,
            "data_project_storage_workspaces"
        );
    }

    private static void awaitSqlLockWaitOnTable(
        String url,
        Duration timeout,
        Future<?> contender,
        String tableName
    ) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        String lastObservedTransactions = "NONE";
        String lastObservedProcesses = "NONE";
        boolean tableLockWaitObserved = false;
        try (Connection observer = connection(url)) {
            String schema = queryString(observer, "SELECT DATABASE()");
            String tableLockMarker = "`" + schema + "`.`" + tableName + "`";
            while (System.nanoTime() < deadline) {
                if (contender.isDone()) {
                    try {
                        throw new AssertionError(
                            "contender completed before a proven InnoDB lock wait: "
                                + contender.get()
                        );
                    } catch (java.util.concurrent.ExecutionException exception) {
                        throw new AssertionError(
                            "contender failed before a proven InnoDB lock wait",
                            exception.getCause()
                        );
                    }
                }
                long waiting = queryLong(observer, """
                    SELECT COUNT(*)
                    FROM information_schema.innodb_trx trx
                    WHERE trx.trx_state = 'LOCK WAIT'
                    """);
                String innoDbStatus = queryInnoDbStatus(observer);
                tableLockWaitObserved = hasWorkspaceXLockWait(
                    innoDbStatus,
                    tableLockMarker
                );
                if (tableLockWaitObserved) {
                    return;
                }
                lastObservedTransactions = queryString(observer, """
                    SELECT COALESCE(
                        GROUP_CONCAT(
                            CONCAT(
                                trx.trx_state,
                                ':',
                                LEFT(COALESCE(trx.trx_query, ''), 120)
                            )
                            SEPARATOR ' | '
                        ),
                        'NONE'
                    )
                    FROM information_schema.innodb_trx trx
                    """) + " | lock-wait-count=" + waiting;
                lastObservedProcesses = queryString(observer, """
                    SELECT COALESCE(
                        GROUP_CONCAT(
                            CONCAT(
                                process.ID,
                                ':',
                                COALESCE(process.STATE, ''),
                                ':',
                                LEFT(COALESCE(process.INFO, ''), 160)
                            )
                            SEPARATOR ' | '
                        ),
                        'NONE'
                    )
                    FROM information_schema.processlist process
                    WHERE process.DB = DATABASE()
                      AND process.COMMAND <> 'Sleep'
                    """);
                Thread.sleep(20L);
            }
        }
        StringBuilder contenderThreads = new StringBuilder();
        Thread.getAllStackTraces().forEach((thread, stack) -> {
            if (!thread.getName().startsWith("pool-")) {
                return;
            }
            contenderThreads.append(thread.getName())
                .append('[').append(thread.getState()).append("]:");
            for (StackTraceElement frame : stack) {
                contenderThreads.append("\n  at ").append(frame);
            }
        });
        throw new AssertionError(
            "SQL did not enter a proven InnoDB lock wait; last observed transactions: "
                + lastObservedTransactions
                + "; last observed processes: "
                + lastObservedProcesses
                + "; table lock wait observed: "
                + tableLockWaitObserved
                + "; expected table: "
                + tableName
                + "; contender threads: "
                + contenderThreads
        );
    }

    private static String queryInnoDbStatus(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(
                 "SHOW ENGINE INNODB STATUS"
             )) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getString(3);
        }
    }

    private static boolean hasWorkspaceXLockWait(
        String innoDbStatus,
        String workspaceLockMarker
    ) {
        return java.util.Arrays.stream(
            innoDbStatus.split("(?m)^---TRANSACTION\\s+")
        ).anyMatch(transaction ->
            transaction.contains("LOCK WAIT")
                && transaction.contains("TRX HAS BEEN WAITING")
                && transaction.contains(workspaceLockMarker)
                && transaction.matches(
                    "(?is).*lock_mode\\s+X\\b[^\\r\\n]*\\bwaiting\\b.*"
                )
        );
    }

    private static void insertMappingRoot(
        Connection connection,
        long projectId,
        String mappingRoot
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_asset_project_path_mappings (
                project_id, provider_code, nas_path,
                match_strategy, enabled, sort_order
            ) VALUES (
                %d, 'NAS', '%s', 'PREFIX', 1, 0
            )
            """.formatted(projectId, mappingRoot));
    }

    private static void insertFiles(
        Connection connection,
        long projectId,
        int fileCount
    ) throws SQLException {
        insertFiles(connection, projectId, 0, fileCount);
    }

    private static void insertFiles(
        Connection connection,
        long projectId,
        int startIndex,
        int fileCount
    ) throws SQLException {
        boolean deepDirectoryFixture = startIndex == 0 && fileCount >= 5001;
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try (PreparedStatement statement = connection.prepareStatement("""
            INSERT INTO data_file_resources (
                project_id, original_name, file_kind, mime_type, size_bytes,
                storage_uri, storage_provider, storage_key, logical_path,
                checksum, process_status, source_type
            ) VALUES (?, ?, 'MODEL', 'application/octet-stream', 1024,
                ?, 'NAS', ?, ?, ?, 'ACTIVE', 'NAS_SCAN')
            """)) {
            for (int offset = 0; offset < fileCount; offset++) {
                int index = startIndex + offset;
                int directoryIndex = deepDirectoryFixture
                    ? 0
                    : index % 257;
                String directory = "目录-%04d".formatted(directoryIndex);
                String name = "model-%06d.ifc".formatted(index);
                String logicalPath = "/srv/company/project/" + directory + "/" + name;
                statement.setLong(1, projectId);
                statement.setString(2, name);
                statement.setString(3, "nas:///isolated/" + projectId + "/" + name);
                statement.setString(4, logicalPath);
                statement.setString(5, logicalPath);
                statement.setString(6, "a".repeat(64));
                statement.addBatch();
                if ((index + 1) % 1000 == 0) {
                    statement.executeBatch();
                }
            }
            statement.executeBatch();
            connection.commit();
        } catch (SQLException exception) {
            connection.rollback();
            throw exception;
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    private static void insertScaleDirectorySkeleton(
        Connection connection,
        long projectId,
        long rootDirectoryId
    ) throws SQLException {
        for (int index = 1; index < 257; index++) {
            String path = "目录-%04d".formatted(index);
            long directoryId = insertDirectory(
                connection,
                projectId,
                rootDirectoryId,
                path,
                path,
                null,
                "STORED_ID",
                null
            );
            setDirectoryDigest(connection, projectId, directoryId);
        }
    }

    private static long insertCustomFile(
        Connection connection,
        long projectId,
        int index,
        String relativeDirectory
    ) throws SQLException {
        String name = "custom-%06d.ifc".formatted(index);
        String logicalPath = "/srv/company/project/" + relativeDirectory + "/" + name;
        try (PreparedStatement statement = connection.prepareStatement("""
            INSERT INTO data_file_resources (
                project_id, original_name, file_kind, mime_type, size_bytes,
                storage_uri, storage_provider, storage_key, logical_path,
                checksum, process_status, source_type
            ) VALUES (?, ?, 'MODEL', 'application/octet-stream', 1024,
                ?, 'NAS', ?, ?, ?, 'ACTIVE', 'NAS_SCAN')
            """, Statement.RETURN_GENERATED_KEYS)) {
            statement.setLong(1, projectId);
            statement.setString(2, name);
            statement.setString(3, "nas:///isolated/" + projectId + "/" + name);
            statement.setString(4, logicalPath);
            statement.setString(5, logicalPath);
            statement.setString(6, "a".repeat(64));
            assertThat(statement.executeUpdate()).isEqualTo(1);
            try (ResultSet keys = statement.getGeneratedKeys()) {
                assertThat(keys.next()).isTrue();
                return keys.getLong(1);
            }
        }
    }

    private static long insertDirectory(
        Connection connection,
        long projectId,
        Long parentId,
        String relativePath,
        String displayName,
        String parentRelativePath,
        String identitySource,
        String identityDigest
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
            INSERT INTO data_nas_directory_records (
                project_id, parent_id, relative_path, display_name,
                parent_relative_path, sort_order, directory_mode,
                legacy_identity_source, directory_identity_digest,
                root_node, status
            ) VALUES (?, ?, ?, ?, ?, 0, 'LEGACY_NAS', ?, ?, 0, 'ACTIVE')
            """, Statement.RETURN_GENERATED_KEYS)) {
            statement.setLong(1, projectId);
            if (parentId == null) {
                statement.setNull(2, java.sql.Types.BIGINT);
            } else {
                statement.setLong(2, parentId);
            }
            statement.setString(3, relativePath);
            statement.setString(4, displayName);
            if (parentRelativePath == null) {
                statement.setNull(5, java.sql.Types.VARCHAR);
            } else {
                statement.setString(5, parentRelativePath);
            }
            statement.setString(6, identitySource);
            if (identityDigest == null) {
                statement.setNull(7, java.sql.Types.CHAR);
            } else {
                statement.setString(7, identityDigest);
            }
            assertThat(statement.executeUpdate()).isEqualTo(1);
            try (ResultSet keys = statement.getGeneratedKeys()) {
                assertThat(keys.next()).isTrue();
                return keys.getLong(1);
            }
        }
    }

    private static long insertDirectoryWithDigest(
        Connection connection,
        ProjectFixture fixture,
        String relativePath,
        String displayName
    ) throws SQLException {
        long directoryId = insertDirectory(
            connection,
            fixture.projectId(),
            fixture.rootDirectoryId(),
            relativePath,
            displayName,
            null,
            "STORED_ID",
            null
        );
        setDirectoryDigest(connection, fixture.projectId(), directoryId);
        return directoryId;
    }

    private static void setDirectoryDigest(
        Connection connection,
        long projectId,
        long directoryId
    ) throws SQLException {
        String namespaceKey = queryString(connection, """
            SELECT namespace_key
            FROM data_project_storage_workspaces
            WHERE project_id = %d
            """.formatted(projectId));
        assertThat(executeCount(connection, """
            UPDATE data_nas_directory_records
            SET directory_identity_digest = SHA2(CONCAT('%s', ':D:', id), 256)
            WHERE id = %d
              AND project_id = %d
              AND directory_identity_digest IS NULL
            """.formatted(namespaceKey, directoryId, projectId))).isEqualTo(1);
    }

    private static long directoryIdByPath(
        Connection connection,
        long projectId,
        String relativePath
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
            SELECT id
            FROM data_nas_directory_records
            WHERE project_id = ?
              AND relative_path = ?
              AND status = 'ACTIVE'
              AND deleted = 0
              AND delete_token = 0
            """)) {
            statement.setLong(1, projectId);
            statement.setString(2, relativePath);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertThat(resultSet.next()).isTrue();
                long value = resultSet.getLong(1);
                assertThat(resultSet.next()).isFalse();
                return value;
            }
        }
    }

    private static String mappingRootsDigest(String url, long projectId)
        throws SQLException {
        try (Connection connection = connection(url)) {
            return queryString(connection, """
                SELECT mapping_roots_digest
                FROM data_legacy_directory_projection_jobs
                WHERE project_id = %d
                """.formatted(projectId));
        }
    }

    private static long boundFileCount(Connection connection, long projectId)
        throws SQLException {
        return queryLong(connection, """
            SELECT COUNT(*)
            FROM data_file_resources
            WHERE project_id = %d
              AND deleted = 0
              AND logical_directory_id IS NOT NULL
            """.formatted(projectId));
    }

    private static void assertProjectionCoverage(
        Connection connection,
        long projectId,
        int fileCount
    ) throws SQLException {
        assertThat(queryLong(connection, """
            SELECT COUNT(*)
            FROM data_file_resources
            WHERE project_id = %d AND deleted = 0
            """.formatted(projectId))).isEqualTo(fileCount);
        assertThat(boundFileCount(connection, projectId)).isEqualTo(fileCount);
        assertThat(queryLong(connection, """
            SELECT COUNT(*)
            FROM data_file_resources file
            LEFT JOIN data_nas_directory_records directory
              ON directory.id = file.logical_directory_id
             AND directory.project_id = file.project_id
             AND directory.status = 'ACTIVE'
             AND directory.deleted = 0
            WHERE file.project_id = %d
              AND file.deleted = 0
              AND directory.id IS NULL
            """.formatted(projectId))).isZero();
        assertThat(queryLong(connection, """
            SELECT COUNT(*)
            FROM data_nas_directory_records directory
            JOIN data_project_storage_workspaces workspace
              ON workspace.project_id = directory.project_id
            WHERE directory.project_id = %d
              AND directory.deleted = 0
              AND directory.directory_identity_digest <>
                SHA2(CONCAT(workspace.namespace_key, ':D:', directory.id), 256)
            """.formatted(projectId))).isZero();
        assertThat(queryLong(connection, """
            SELECT COUNT(*)
            FROM data_nas_directory_records
            WHERE project_id = %d
              AND deleted = 0
              AND directory_identity_digest IS NULL
            """.formatted(projectId))).isZero();
        assertThat(queryString(connection, """
            SELECT CONCAT(
                projection_status, ':', eligible_file_count, ':',
                bound_file_count, ':', uncovered_file_count, ':',
                CHAR_LENGTH(mapping_roots_digest)
            )
            FROM data_legacy_directory_projection_jobs
            WHERE project_id = %d
            """.formatted(projectId))).isEqualTo(
                "READY:" + fileCount + ":" + fileCount + ":0:64"
            );
    }

    private static FallbackCursorSnapshot captureFallbackCursor(
        String url,
        long projectId
    ) {
        DataHubUnifiedFileQueryGatewayAdapter adapter = queryAdapter(url);
        var page = adapter.root(projectId, 100, null);
        assertThat(page.total()).isEqualTo(257L);
        assertThat(page.hasMore()).isTrue();
        assertThat(page.nextCursor()).isNotBlank();
        Set<String> directoryIds = page.items().stream()
            .map(item -> item.access().identity().directoryId())
            .collect(Collectors.toSet());
        assertThat(directoryIds).hasSize(100);
        return new FallbackCursorSnapshot(page.nextCursor());
    }

    private static void assertScanUpperDriftFailsClosed(String url) throws Exception {
        long projectId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(connection, "V82-SCAN-DRIFT");
            projectId = fixture.projectId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
            insertFiles(connection, projectId, 0, 2);
        }
        ProjectionHarness harness = harness(url);
        LegacyDirectoryProjectionRepository.ProjectionLease initialLease =
            harness.repository().claimProject(
                projectId, "scan-upper-worker", Duration.ofMinutes(5), 1L
            ).orElseThrow();
        try (Connection connection = connection(url)) {
            insertFiles(connection, projectId, 2, 1);
        }
        LegacyDirectoryProjectionService.BatchResult batch =
            processBatch(harness, initialLease, 100);
        assertThat(batch.projectedCount()).isEqualTo(2);
        assertWorkspaceState(url, projectId, "STALE");
        assertThat(publishStatus(publishReady(harness, initialLease, 1L)))
            .isEqualTo("LEASE_REJECTED");

        ProjectionRun recovered = projectAllFilesToReady(
            url, projectId, 3, "scan-upper-recovery"
        );
        assertThat(recovered.generation()).isGreaterThan(initialLease.generation());
        try (Connection connection = connection(url)) {
            assertProjectionCoverage(connection, projectId, 3);
        }
    }

    private static void assertMappingRootDriftFailsClosed(String url) throws Exception {
        long projectId;
        try (Connection connection = connection(url)) {
            ProjectFixture fixture = insertPostV82Project(connection, "V82-ROOT-DRIFT");
            projectId = fixture.projectId();
            insertMappingRoot(connection, projectId, "/srv/company/project");
            insertFiles(connection, projectId, 0, 2);
        }
        ProjectionHarness harness = harness(url);
        LegacyDirectoryProjectionRepository.ProjectionLease initialLease =
            harness.repository().claimProject(
                projectId, "mapping-worker", Duration.ofMinutes(5), 1L
            ).orElseThrow();
        assertThat(processBatch(harness, initialLease, 100).projectedCount())
            .isEqualTo(2);
        LegacyDirectoryProjectionRepository.ProjectionLease finalLease =
            harness.repository().claimProject(
                projectId, "mapping-worker", Duration.ofMinutes(5), 1L
            ).orElseThrow();
        assertThat(processBatch(harness, finalLease, 100).status())
            .isEqualTo("DRAINED");
        try (Connection connection = connection(url)) {
            insertMappingRoot(connection, projectId, "/srv/company/alternate");
        }
        assertThat(publishStatus(publishReady(harness, finalLease, 1L)))
            .isEqualTo("STALE");
        assertWorkspaceState(url, projectId, "STALE");
        assertThat(publishStatus(publishReady(harness, finalLease, 1L)))
            .isEqualTo("LEASE_REJECTED");

        ProjectionRun recovered = projectAllFilesToReady(
            url, projectId, 2, "mapping-recovery"
        );
        assertThat(recovered.generation()).isGreaterThan(finalLease.generation());
        try (Connection connection = connection(url)) {
            assertProjectionCoverage(connection, projectId, 2);
        }
    }

    private static void assertWorkspaceState(
        String url,
        long projectId,
        String expectedState
    )
        throws SQLException {
        try (Connection connection = connection(url)) {
            assertThat(queryString(connection, """
                SELECT directory_projection_state
                FROM data_project_storage_workspaces
                WHERE project_id = %d
                """.formatted(projectId))).isEqualTo(expectedState);
        }
    }

    private static ProjectionRun projectAllFilesToReady(
        String url,
        long projectId,
        int expectedFiles,
        String workerId
    ) {
        DrainedProjection drained = drainAllFiles(
            url,
            projectId,
            expectedFiles,
            workerId
        );
        assertThat(publishStatus(publishReady(
            drained.harness(),
            drained.lease(),
            1L
        ))).isEqualTo("READY");
        return new ProjectionRun(
            drained.lease().generation(),
            drained.projectedCount()
        );
    }

    private static DrainedProjection drainAllFiles(
        String url,
        long projectId,
        int expectedFiles,
        String workerId
    ) {
        ProjectionHarness harness = harness(url);
        long projected = 0;
        Long generation = null;
        long previousCursor = -1L;
        int rounds = 0;
        int maxRounds = Math.max(
            2,
            (int) Math.ceil(expectedFiles / 1000.0d) + 2
        );
        LegacyDirectoryProjectionRepository.ProjectionLease drainedLease;
        while (true) {
            rounds++;
            assertThat(rounds)
                .as("projection must drain within a bounded number of batches")
                .isLessThanOrEqualTo(maxRounds);
            LegacyDirectoryProjectionRepository.ProjectionLease lease =
                harness.repository().claimProject(
                    projectId, workerId, Duration.ofMinutes(5), 1L
                ).orElseThrow();
            if (generation == null) {
                generation = lease.generation();
            } else {
                assertThat(lease.generation()).isEqualTo(generation);
            }
            LegacyDirectoryProjectionService.BatchResult batch =
                processBatch(harness, lease, 1000);
            if (batch.status().equals("DRAINED")) {
                drainedLease = lease;
                break;
            }
            assertThat(batch.status()).isEqualTo("CHECKPOINTED");
            assertThat(batch.projectedCount()).isPositive();
            assertThat(batch.cursorFileId()).isGreaterThan(previousCursor);
            previousCursor = batch.cursorFileId();
            projected += batch.projectedCount();
        }
        assertThat(projected).isEqualTo(expectedFiles);
        return new DrainedProjection(harness, drainedLease, projected);
    }

    private static DeepPageSnapshot assertPagedDirectoryReads(
        String url,
        long projectId,
        int fileCount,
        FallbackCursorSnapshot fallbackCursor
    ) throws Exception {
        DataHubUnifiedFileQueryGatewayAdapter adapter = queryAdapter(url);
        assertThatThrownBy(() -> adapter.root(
            projectId, 100, fallbackCursor.cursor()
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_ACCESS_CONTEXT_INVALID")
        );

        Set<String> directoryIds = new HashSet<>();
        String cursor = null;
        int pageCount = 0;
        do {
            var page = adapter.root(projectId, 100, cursor);
            assertThat(page.total()).isEqualTo(257L);
            for (var item : page.items()) {
                String directoryId = item.access().identity().directoryId();
                assertThat(directoryId).isNotBlank();
                assertThat(directoryIds.add(directoryId)).isTrue();
            }
            cursor = page.nextCursor();
            pageCount++;
            assertThat(pageCount).isLessThanOrEqualTo(3);
        } while (cursor != null);
        assertThat(directoryIds).hasSize(257);
        String fixedDirectoryId = fixedDirectoryHandle(url, projectId);
        assertThat(directoryIds).contains(fixedDirectoryId);

        Set<String> fileIds = new HashSet<>();
        cursor = null;
        int expectedFiles = expectedFilesInFixedDirectory(url, projectId);
        assertThat(expectedFiles).isEqualTo(fileCount);
        String tailCursor = null;
        List<String> tailFileIds = List.of();
        do {
            String requestCursor = cursor;
            var page = adapter.entries(projectId, fixedDirectoryId, 100, cursor);
            assertThat(page.total()).isEqualTo(expectedFiles);
            page.items().forEach(item ->
                assertThat(fileIds.add(item.access().identity().fileId())).isTrue()
            );
            cursor = page.nextCursor();
            if (cursor == null) {
                tailCursor = requestCursor;
                tailFileIds = page.items().stream()
                    .map(item -> item.access().identity().fileId())
                    .toList();
            }
        } while (cursor != null);
        assertThat(fileIds).hasSize(expectedFiles);
        assertThat(tailCursor).isNotBlank();
        assertThat(tailFileIds).isNotEmpty();
        DataHubUnifiedFileQueryGatewayAdapter restartedReader = queryAdapter(url);
        assertThat(restartedReader.entries(
            projectId,
            fixedDirectoryId,
            100,
            tailCursor
        ).items().stream().map(item -> item.access().identity().fileId()).toList())
            .containsExactlyElementsOf(tailFileIds);
        recordAndAssertQueryLatency(
            adapter,
            projectId,
            fixedDirectoryId,
            tailCursor,
            fileCount
        );
        return new DeepPageSnapshot(tailCursor, tailFileIds.size());
    }

    private static String fixedDirectoryHandle(String url, long projectId)
        throws SQLException {
        try (Connection connection = connection(url)) {
            String digest = queryString(connection, """
                SELECT COALESCE(legacy_alias_digest, directory_identity_digest)
                FROM data_nas_directory_records
                WHERE project_id = %d
                  AND relative_path = '目录-0000'
                  AND status = 'ACTIVE'
                  AND deleted = 0
                """.formatted(projectId));
            return new UnifiedFileOpaqueCodec().directoryHandleFromDigest(
                digest,
                FileDirectoryIdentityMode.LEGACY_HYBRID
            );
        }
    }

    private static int expectedFilesInFixedDirectory(String url, long projectId)
        throws SQLException {
        try (Connection connection = connection(url)) {
            return Math.toIntExact(queryLong(connection, """
                SELECT COUNT(*)
                FROM data_file_resources file
                JOIN data_nas_directory_records directory
                  ON directory.id = file.logical_directory_id
                 AND directory.project_id = file.project_id
                WHERE file.project_id = %d
                  AND directory.relative_path = '目录-0000'
                  AND file.deleted = 0
                """.formatted(projectId)));
        }
    }

    private static DataHubUnifiedFileQueryGatewayAdapter queryAdapter(String url) {
        HikariDataSource dataSource = QUERY_POOLS.computeIfAbsent(url, jdbcUrl -> {
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl(jdbcUrl);
            config.setUsername(requiredEnvironment("MAIN_DIRECTORY_V82_TEST_USERNAME"));
            config.setPassword(requiredEnvironment("MAIN_DIRECTORY_V82_TEST_PASSWORD"));
            config.setMaximumPoolSize(4);
            config.setMinimumIdle(0);
            config.setConnectionTimeout(5_000L);
            config.setPoolName("main-directory-v82-query-"
                + Integer.toUnsignedString(jdbcUrl.hashCode()));
            return new HikariDataSource(config);
        });
        return new DataHubUnifiedFileQueryGatewayAdapter(
            new NamedParameterJdbcTemplate(dataSource),
            new UnifiedFileOpaqueCodec()
        );
    }

    private static void recordAndAssertQueryLatency(
        DataHubUnifiedFileQueryGatewayAdapter adapter,
        long projectId,
        String directoryId,
        String tailCursor,
        int fileCount
    ) throws Exception {
        final int rounds = 12;
        for (int warmup = 0; warmup < 2; warmup++) {
            adapter.root(projectId, 100, null);
            adapter.entries(projectId, directoryId, 100, null);
            adapter.entries(projectId, directoryId, 100, tailCursor);
        }
        List<Long> rootNanos = new ArrayList<>();
        List<Long> depthNanos = new ArrayList<>();
        List<Long> tailNanos = new ArrayList<>();
        for (int round = 0; round < rounds; round++) {
            long started = System.nanoTime();
            adapter.root(projectId, 100, null);
            rootNanos.add(System.nanoTime() - started);
            started = System.nanoTime();
            adapter.entries(projectId, directoryId, 100, null);
            depthNanos.add(System.nanoTime() - started);
            started = System.nanoTime();
            adapter.entries(projectId, directoryId, 100, tailCursor);
            tailNanos.add(System.nanoTime() - started);
        }
        long rootP95Ms = p95Millis(rootNanos);
        long depthP95Ms = p95Millis(depthNanos);
        long tailP95Ms = p95Millis(tailNanos);
        if (fileCount == 100000) {
            assertThat(rootP95Ms).isLessThanOrEqualTo(1000L);
            assertThat(depthP95Ms).isLessThanOrEqualTo(1000L);
            assertThat(tailP95Ms).isLessThanOrEqualTo(1000L);
        }
        String metrics = """
            {"rootP95Ms":%d,"depthP95Ms":%d,"tailP95Ms":%d,"samplesPerQuery":%d}
            """.formatted(rootP95Ms, depthP95Ms, tailP95Ms, rounds);
        Path metricsFile = Path.of(requiredEnvironment(
            "MAIN_DIRECTORY_V82_METRICS_FILE"
        ));
        Files.writeString(metricsFile, metrics, StandardCharsets.UTF_8);
    }

    private static long p95Millis(List<Long> values) {
        List<Long> sorted = values.stream().sorted(Comparator.naturalOrder()).toList();
        int index = Math.max(0, (int) Math.ceil(sorted.size() * 0.95d) - 1);
        long nanos = sorted.get(index);
        return (nanos + 999_999L) / 1_000_000L;
    }

    private static void assertReadyQueryPlans(
        String url,
        long projectId,
        long rootDirectoryId,
        String tailCursor
    ) throws SQLException {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url,
            requiredEnvironment("MAIN_DIRECTORY_V82_TEST_USERNAME"),
            requiredEnvironment("MAIN_DIRECTORY_V82_TEST_PASSWORD")
        );
        RecordingNamedParameterJdbcTemplate recording =
            new RecordingNamedParameterJdbcTemplate(dataSource);
        DataHubUnifiedFileQueryGatewayAdapter adapter =
            new DataHubUnifiedFileQueryGatewayAdapter(
                recording,
                new UnifiedFileOpaqueCodec()
            );
        adapter.root(projectId, 100, null);
        adapter.entries(
            projectId,
            fixedDirectoryHandle(url, projectId),
            100,
            tailCursor
        );

        RecordedQuery directoryQuery = recording.recorded().stream()
            .filter(query -> query.sql().contains("d.parent_id = :parentId"))
            .filter(query -> query.sql().contains("ORDER BY d.display_name"))
            .findFirst()
            .orElseThrow();
        RecordedQuery fileQuery = recording.recorded().stream()
            .filter(query -> query.sql().contains("f.logical_directory_id = :directoryId"))
            .filter(query -> query.sql().contains("ORDER BY f.original_name ASC, f.id ASC"))
            .findFirst()
            .orElseThrow();

        assertThat(directoryQuery.parameters().getValue("parentId"))
            .isEqualTo(rootDirectoryId);
        assertThat(fileQuery.sql())
            .contains(":afterFileName")
            .contains(":afterFileId")
            .doesNotContain("OFFSET");
        assertThat(fileQuery.parameters().getValue("afterFileId")).isNotNull();
        String activeDirectoryIndexColumns = new NamedParameterJdbcTemplate(dataSource)
            .queryForObject("""
                SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index)
                FROM information_schema.statistics
                WHERE table_schema = DATABASE()
                  AND table_name = 'data_nas_directory_records'
                  AND index_name = 'idx_nas_directory_parent_active'
                """, new MapSqlParameterSource(), String.class);
        assertThat(activeDirectoryIndexColumns)
            .isEqualTo("parent_id,project_id,status,deleted,delete_token");
        assertThat(recording.explainAnalyze(directoryQuery))
            .containsIgnoringCase("actual time")
            .containsIgnoringCase("rows=")
            .containsIgnoringCase("index lookup on child")
            .doesNotContainIgnoringCase("table scan on child");
        assertThat(recording.explainAnalyze(fileQuery))
            .containsIgnoringCase("actual time")
            .containsIgnoringCase("rows=")
            .containsAnyOf(
                "idx_data_file_logical_directory",
                "uk_data_file_logical_name_token"
            );
    }

    private static int requiredFileCount() {
        int value = Integer.parseInt(requiredEnvironment("MAIN_DIRECTORY_V82_FILE_COUNT"));
        if (value != 5001 && value != 100000) {
            throw new IllegalStateException(
                "MAIN_DIRECTORY_V82_FILE_COUNT must be 5001 or 100000"
            );
        }
        return value;
    }

    private record ProjectionHarness(
        LegacyDirectoryProjectionRepository repository,
        LegacyDirectoryProjectionService service
    ) {
    }

    private record ProjectFixture(long projectId, long rootDirectoryId) {
    }

    private record FallbackCursorSnapshot(
        String cursor
    ) {
    }

    private record ProjectionRun(Long generation, long projectedCount) {
    }

    private record DrainedProjection(
        ProjectionHarness harness,
        LegacyDirectoryProjectionRepository.ProjectionLease lease,
        long projectedCount
    ) {
    }

    private record DeepPageSnapshot(String tailCursor, int tailSize) {
    }

    private record RecordedQuery(
        String sql,
        SqlParameterSource parameters
    ) {
    }

    /**
     * Captures the exact SQL and bound parameters used by the production query
     * adapter. The acceptance test then prefixes that same statement with
     * EXPLAIN ANALYZE instead of maintaining a simplified look-alike query.
     */
    private static final class RecordingNamedParameterJdbcTemplate
        extends NamedParameterJdbcTemplate {

        private final List<RecordedQuery> recorded = new ArrayList<>();

        private RecordingNamedParameterJdbcTemplate(DataSource dataSource) {
            super(dataSource);
        }

        @Override
        public <T> List<T> query(
            String sql,
            SqlParameterSource parameters,
            RowMapper<T> rowMapper
        ) {
            recorded.add(new RecordedQuery(sql, parameters));
            return super.query(sql, parameters, rowMapper);
        }

        @Override
        public <T> T queryForObject(
            String sql,
            SqlParameterSource parameters,
            Class<T> requiredType
        ) {
            recorded.add(new RecordedQuery(sql, parameters));
            return super.queryForObject(sql, parameters, requiredType);
        }

        private List<RecordedQuery> recorded() {
            return List.copyOf(recorded);
        }

        private String explainAnalyze(RecordedQuery query) {
            return super.query(
                "EXPLAIN ANALYZE " + query.sql(),
                query.parameters(),
                resultSet -> {
                    List<String> lines = new ArrayList<>();
                    while (resultSet.next()) {
                        lines.add(resultSet.getString(1));
                    }
                    return String.join("\n", lines);
                }
            );
        }
    }

    private static long insertProject(Connection connection, String prefix) throws SQLException {
        String suffix = Long.toUnsignedString(System.nanoTime(), 36);
        execute(connection, """
            INSERT INTO core_projects (code, name, industry_type, status)
            VALUES ('%s-%s', '%s 隔离项目', 'BIM', 'ACTIVE')
            """.formatted(prefix, suffix, prefix));
        long projectId = queryLong(connection, "SELECT LAST_INSERT_ID()");
        long rootId = insertPreV82Directory(connection, projectId, null, "", prefix + " 根目录");
        execute(connection, """
            UPDATE data_nas_directory_records
            SET root_node = 1
            WHERE id = %d
            """.formatted(rootId));
        execute(connection, """
            INSERT INTO data_project_storage_workspaces (
                project_id, namespace_key, root_directory_id,
                storage_provider, storage_mode, workspace_status
            ) VALUES (
                %d, REPLACE(UUID(), '-', ''), %d,
                'MINIO', 'LEGACY_HYBRID', 'LEGACY_COMPATIBLE'
            )
            """.formatted(projectId, rootId));
        return projectId;
    }

    private static long insertPreV82Directory(
        Connection connection,
        long projectId,
        Long parentId,
        String relativePath,
        String displayName
    ) throws SQLException {
        String parent = parentId == null ? "NULL" : parentId.toString();
        execute(connection, """
            INSERT INTO data_nas_directory_records (
                project_id, parent_id, relative_path, display_name,
                parent_relative_path, sort_order, directory_mode,
                root_node, status
            ) VALUES (
                %d, %s, '%s', '%s', NULL, 0, 'LEGACY_NAS',
                0, 'ACTIVE'
            )
            """.formatted(projectId, parent, relativePath, displayName));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static void migrate(String url, String target) {
        var configuration = Flyway.configure()
            .dataSource(
                url,
                requiredEnvironment("MAIN_DIRECTORY_V82_TEST_USERNAME"),
                requiredEnvironment("MAIN_DIRECTORY_V82_TEST_PASSWORD")
            )
            .locations("classpath:db/migration")
            .cleanDisabled(true);
        if (target != null) {
            configuration.target(target);
        }
        configuration.load().migrate();
    }

    private static Connection connection(String url) throws SQLException {
        return DriverManager.getConnection(
            url,
            requiredEnvironment("MAIN_DIRECTORY_V82_TEST_USERNAME"),
            requiredEnvironment("MAIN_DIRECTORY_V82_TEST_PASSWORD")
        );
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private static int executeCount(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            return statement.executeUpdate(sql);
        }
    }

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getLong(1);
        }
    }

    private static String queryString(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getString(1);
        }
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
