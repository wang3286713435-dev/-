package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileStorageStatusResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageObjectificationIntegrityIssue;
import com.zhuoyu.delivery.datasteward.nas.initialization.NasLegacyExecutionFence;
import com.zhuoyu.delivery.datasteward.nas.initialization.NasLegacyFenceTestDatabase;
import com.zhuoyu.delivery.datasteward.revision.ObjectifiedFileRevisionProjector;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;

class StorageRecoveredGenerationPublicationGuardTest {
    @Test void aMirrorDifferentFromScannedContentNeverReachesThePublicationTransaction() throws Exception {
        run(false, true);
    }

    @Test void scannerFailureNeverUploadsOrPublishesANewObject() throws Exception {
        run(true, true);
    }

    @Test void ordinaryGenerationWithoutFailureHistoryStillRequiresScan() throws Exception {
        run(true, false);
    }

    @Test void sizeOnlyObjectAdoptionCannotBypassTheRepairScanner() throws Exception {
        try (var fixture = integrityFixture()) {
            when(fixture.safety.prepareForRepair(512, 103588)).thenThrow(new BusinessException(
                "STORAGE_CONTENT_SCANNER_UNAVAILABLE", "isolated scanner unavailable", HttpStatus.PRECONDITION_FAILED));
            fixture.assertRepairRejected(fixture.repair(), "STORAGE_CONTENT_SCANNER_UNAVAILABLE");
            verify(fixture.safety).prepareForRepair(512, 103588);
            verify(fixture.storage, never()).probeObject(any(), any(), any(), any());
            verify(fixture.storage, never()).mirrorNasFileToObject(any(), any(), any());
        }
    }

    @Test void failureToCloseScannedContentCannotPublishARepair() throws Exception {
        try (var fixture = integrityFixture()) {
            doThrow(new java.io.IOException("isolated close failure")).when(fixture.content).close();
            fixture.assertRepairRejected(fixture.repair(), "STORAGE_INTEGRITY_REPAIR_FAILED");
            verify(fixture.safety).prepareForRepair(512, 103588);
            verify(fixture.storage).mirrorNasFileToObject(fixture.file, "MINIO", fixture.content);
            verify(fixture.storage).probeObject("MINIO", "isolated", "fixture", 64L);
            verify(fixture.content).requireCurrentSource();
            verify(fixture.content).close();
        }
    }

    @Test void aFailedRepairObjectProbeCannotReachPublication() throws Exception {
        try (var fixture = integrityFixture()) {
            when(fixture.storage.probeObject("MINIO", "isolated", "fixture", 64L))
                .thenReturn(new StorageService.ObjectProbeResult(false, false, true, null, null, "isolated missing"));
            fixture.assertRepairRejected(fixture.repair(), "STORAGE_INTEGRITY_REPAIR_VERIFY_FAILED");
            verify(fixture.safety).prepareForRepair(512, 103588);
            verify(fixture.storage).mirrorNasFileToObject(fixture.file, "MINIO", fixture.content);
            verify(fixture.storage).probeObject("MINIO", "isolated", "fixture", 64L);
            verify(fixture.content).close();
        }
    }

    @Test void validRepairFixtureReachesPublicationOnlyAfterScanProbeAndClose() throws Exception {
        try (var fixture = integrityFixture()) {
            assertThat(fixture.repair().issueCode()).isEqualTo("REPAIRED");
            var order = inOrder(fixture.fence, fixture.safety, fixture.storage, fixture.content, fixture.projector);
            order.verify(fixture.fence).requireLegacyAdmission(512);
            order.verify(fixture.safety).prepareForRepair(512, 103588);
            order.verify(fixture.storage).mirrorNasFileToObject(fixture.file, "MINIO", fixture.content);
            order.verify(fixture.storage).probeObject("MINIO", "isolated", "fixture", 64L);
            order.verify(fixture.content).requireCurrentSource();
            order.verify(fixture.content).close();
            order.verify(fixture.fence).requireTaskPublication(eq(512L), anyLong());
            order.verify(fixture.storage).markSourceObjectified(eq(103588L), any(), eq(1L));
            order.verify(fixture.projector).project(any());
            var jdbc = fixture.database.jdbc.getJdbcTemplate();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_storage_objects", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_object_versions WHERE active=1", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT migration_status FROM data_object_migration_tasks", String.class)).isEqualTo("COMPLETED");
            assertThat(jdbc.queryForObject("SELECT task_status FROM data_object_migration_task_batches", String.class)).isEqualTo("COMPLETED");
        }
    }

    @Test void mirrorWarningsDoNotPretendObjectificationIsMetadataOnly() throws Exception {
        try (var fixture = integrityFixture()) {
            List<String> warnings = ReflectionTestUtils.invokeMethod(fixture.service, "objectificationRunWarnings");
            assertThat(warnings).anyMatch(message -> message.contains("NAS 正文") && message.contains("安全检查"));
            assertThat(warnings).noneMatch(message -> message.contains("不读取文件正文"));
        }
    }

    private static IntegrityFixture integrityFixture() throws Exception {
        var database = new NasLegacyFenceTestDatabase(512);
        createStorageSchema(database);
        var assets = mock(AssetApplicationService.class);
        var storage = mock(StorageService.class);
        var tx = spy(database.manager);
        var projector = mock(ObjectifiedFileRevisionProjector.class);
        var safety = mock(NasGenerationContentSafetyVerifier.class);
        var service = new StorageMigrationApplicationService(database.jdbc, assets, storage, mock(AuditLogApplicationService.class),
            tx, mock(SystemRoleApplicationService.class), projector);
        service.configureGenerationContentSafety(safety);
        var fence = spy(new NasLegacyExecutionFence(database.jdbc));
        ReflectionTestUtils.setField(service, "executionFence", fence);
        var file = mock(FileAssetResponse.class);
        when(file.fileId()).thenReturn(103588L);
        when(file.projectId()).thenReturn(512L);
        when(file.sizeBytes()).thenReturn(64L);
        when(file.lifecycleStatus()).thenReturn("ACTIVE");
        when(file.fileName()).thenReturn("current.pdf");
        when(file.versionNo()).thenReturn("V1");
        when(assets.getFileById(1L, 103588L)).thenReturn(file);
        var status = mock(FileStorageStatusResponse.class);
        when(status.objectStored()).thenReturn(true);
        when(storage.fileStorageStatus(file)).thenReturn(status);
        when(storage.sourceRequiresObjectification(103588L)).thenReturn(true);
        when(storage.defaultBucketFor("MINIO")).thenReturn("isolated");
        when(storage.probeObject("MINIO", "isolated", "fixture", 64L))
            .thenReturn(new StorageService.ObjectProbeResult(true, true, false, 64L, "etag", null));
        var content = mock(NasGenerationContentSafetyVerifier.VerifiedContent.class);
        when(content.proof()).thenReturn(new NasGenerationContentSafetyVerifier.Proof(17, 3, 64, 1000, "a".repeat(64), Instant.now()));
        when(safety.prepareForRepair(512, 103588)).thenReturn(content);
        when(safety.prepare(512, 103588)).thenReturn(content);
        when(storage.mirrorNasFileToObject(file, "MINIO", content)).thenReturn(mirror("a".repeat(64)));
        Object config = internalRecord("IntegrityRepairConfig", 1, 100L, 100L);
        Object row = internalRecord("ActiveObjectRow", 103588L, "fixture", "current.pdf", "DRAWING", 64L,
            17L, "OBJECT_STORED", "S3", "legacy-bucket", "fixture", "a".repeat(64), "application/pdf",
            "NAS", "fixture", "fixture", 64L);
        return new IntegrityFixture(database, service, safety, storage, tx, projector, fence, file, content, config, row);
    }

    private record IntegrityFixture(NasLegacyFenceTestDatabase database, StorageMigrationApplicationService service,
        NasGenerationContentSafetyVerifier safety, StorageService storage, DataSourceTransactionManager tx,
        ObjectifiedFileRevisionProjector projector, NasLegacyExecutionFence fence, FileAssetResponse file,
        NasGenerationContentSafetyVerifier.VerifiedContent content, Object config, Object row) implements AutoCloseable {
        StorageObjectificationIntegrityIssue repair() {
            Object result = ReflectionTestUtils.invokeMethod(service, "repairIntegrityRow", 1L, 512L, "MINIO", config, row);
            return (StorageObjectificationIntegrityIssue) ReflectionTestUtils.getField(result, "issue");
        }

        void assertRepairRejected(StorageObjectificationIntegrityIssue issue, String code) {
            assertThat(issue.issueCode()).isEqualTo(code);
            verify(fence).requireLegacyAdmission(512);
            verify(tx, times(1)).getTransaction(any());
            assertNoPublication();
            var jdbc = database.jdbc.getJdbcTemplate();
            assertThat(jdbc.queryForObject("SELECT id FROM data_object_migration_tasks", Long.class)).isPositive();
            assertThat(jdbc.queryForObject("SELECT task_batch_id FROM data_object_migration_tasks", Long.class)).isPositive();
            assertThat(jdbc.queryForObject("SELECT migration_status FROM data_object_migration_tasks", String.class)).isEqualTo("FAILED");
            assertThat(jdbc.queryForObject("SELECT failure_reason FROM data_object_migration_tasks", String.class)).startsWith(code + ":");
            assertThat(jdbc.queryForObject("SELECT task_status FROM data_object_migration_task_batches", String.class)).isEqualTo("FAILED");
        }

        void assertNoPublication() {
            verify(fence, never()).requireTaskPublication(anyLong(), anyLong());
            verify(projector, never()).project(any());
            verify(storage, never()).assertSourceSnapshotCurrent(any());
            verify(storage, never()).markSourceObjectified(anyLong(), any(), anyLong());
            var jdbc = database.jdbc.getJdbcTemplate();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_storage_objects", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_object_versions", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT checksum FROM data_file_resources WHERE id=103588", String.class)).isEqualTo("c".repeat(64));
        }

        @Override public void close() { database.close(); }
    }

    private static Object internalRecord(String name, Object... values) throws Exception {
        Class<?> type = Class.forName(StorageMigrationApplicationService.class.getName() + "$" + name);
        var constructor = type.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        return constructor.newInstance(values);
    }

    private static void run(boolean unavailable, boolean failedHistory) throws Exception {
        try (var fixture = integrityFixture()) {
            fixture.database.transaction.executeWithoutResult(ignored -> {
                fixture.fence.requireLegacyAdmission(512);
                var jdbc = fixture.database.jdbc.getJdbcTemplate();
                jdbc.update("INSERT INTO data_object_migration_task_batches(id,project_id,task_status) VALUES (71,512,'RUNNING')");
                jdbc.update("INSERT INTO data_object_migration_tasks(id,task_batch_id,project_id,file_id,migration_status) VALUES (72,71,512,103588,'PENDING')");
                if (failedHistory) jdbc.update("INSERT INTO data_object_migration_tasks(id,project_id,file_id,migration_status) VALUES (70,512,103588,'FAILED')");
            });
            if (unavailable) when(fixture.safety.prepare(512, 103588)).thenThrow(new BusinessException(
                "STORAGE_CONTENT_SCANNER_UNAVAILABLE", "Isolated scanner unavailable", HttpStatus.PRECONDITION_FAILED));
            else when(fixture.storage.mirrorNasFileToObject(fixture.file, "MINIO", fixture.content)).thenReturn(mirror("b".repeat(64)));

            ReflectionTestUtils.invokeMethod(fixture.service, "processRow", 1L, 512L, 71L, 72L, 103588L, "MINIO", 104857600L, (Object) null);
            verify(fixture.safety).prepare(512, 103588);
            fixture.assertNoPublication();
            String code = unavailable ? "STORAGE_CONTENT_SCANNER_UNAVAILABLE" : "STORAGE_CONTENT_SOURCE_CHANGED";
            assertThat(fixture.database.jdbc.getJdbcTemplate().queryForObject(
                "SELECT failure_reason FROM data_object_migration_tasks WHERE id=72", String.class)).startsWith(code + ":");
            if (unavailable) {
                verify(fixture.storage, never()).mirrorNasFileToObject(any(), any());
                verify(fixture.storage, never()).mirrorNasFileToObject(any(), any(), any());
            } else {
                verify(fixture.storage).mirrorNasFileToObject(fixture.file, "MINIO", fixture.content);
                verify(fixture.content).close();
            }
        }
    }

    private static StorageService.ObjectMirrorResult mirror(String checksum) {
        return new StorageService.ObjectMirrorResult("MINIO", "isolated", "fixture", "etag", checksum,
            "application/pdf", 64L, "NAS", "fixture", "fixture", Instant.now(), 17L, 1000L, 3L, null);
    }

    private static void createStorageSchema(NasLegacyFenceTestDatabase database) {
        var jdbc = database.jdbc.getJdbcTemplate();
        for (String sql : List.of(
            "CREATE TABLE core_user_project_roles(user_id BIGINT,project_id BIGINT,deleted INT DEFAULT 0)",
            """
            CREATE TABLE data_object_migration_task_batches (
                id BIGINT AUTO_INCREMENT PRIMARY KEY, project_id BIGINT, target_provider VARCHAR(32),
                task_status VARCHAR(32), storage_state VARCHAR(32), total_count INT DEFAULT 0,
                success_count INT DEFAULT 0, failure_count INT DEFAULT 0, skipped_count INT DEFAULT 0,
                failure_reason VARCHAR(2048), requested_by BIGINT, started_at TIMESTAMP, completed_at TIMESTAMP,
                created_by BIGINT, updated_by BIGINT, deleted INT DEFAULT 0
            )
            """,
            """
            CREATE TABLE data_object_migration_tasks (
                id BIGINT AUTO_INCREMENT PRIMARY KEY, task_batch_id BIGINT, project_id BIGINT, file_id BIGINT,
                source_provider VARCHAR(32), target_provider VARCHAR(32), target_object_id BIGINT,
                source_uri_digest VARCHAR(128), source_path_digest VARCHAR(128), migration_status VARCHAR(32),
                storage_state VARCHAR(32), failure_reason VARCHAR(2048), requested_by BIGINT, started_at TIMESTAMP,
                completed_at TIMESTAMP, last_verified_at TIMESTAMP, created_by BIGINT, updated_by BIGINT, deleted INT DEFAULT 0
            )
            """,
            """
            CREATE TABLE data_storage_objects (
                id BIGINT AUTO_INCREMENT PRIMARY KEY, provider VARCHAR(32), bucket VARCHAR(255), object_key VARCHAR(255),
                etag VARCHAR(128), checksum VARCHAR(64), content_type VARCHAR(128), size_bytes BIGINT,
                source_provider VARCHAR(32), source_uri_digest VARCHAR(128), source_path_digest VARCHAR(128),
                storage_state VARCHAR(32), migration_status VARCHAR(32), last_verified_at TIMESTAMP,
                created_by BIGINT, updated_by BIGINT, deleted INT DEFAULT 0, delete_token BIGINT DEFAULT 0,
                UNIQUE(provider,bucket,object_key)
            )
            """,
            """
            CREATE TABLE data_file_object_versions (
                id BIGINT AUTO_INCREMENT PRIMARY KEY, file_id BIGINT, storage_object_id BIGINT, version_no VARCHAR(32),
                active INT, storage_state VARCHAR(32), migration_status VARCHAR(32), checksum VARCHAR(64),
                content_type VARCHAR(128), size_bytes BIGINT, last_verified_at TIMESTAMP,
                created_by BIGINT, updated_by BIGINT, deleted INT DEFAULT 0
            )
            """,
            """
            CREATE TABLE data_file_resources (
                id BIGINT PRIMARY KEY, project_id BIGINT, checksum VARCHAR(64), last_verified_at TIMESTAMP,
                updated_by BIGINT, deleted INT DEFAULT 0
            )
            """)) jdbc.execute(sql);
        jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id) VALUES (1,512)");
        jdbc.update("INSERT INTO data_file_resources(id,project_id,checksum) VALUES (103588,512,?)", "c".repeat(64));
    }
}
