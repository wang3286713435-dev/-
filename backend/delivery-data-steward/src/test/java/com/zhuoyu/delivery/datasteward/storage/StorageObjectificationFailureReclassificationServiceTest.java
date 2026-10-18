package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageObjectificationFailureGovernanceDtos.ReclassificationDryRunRequest;
import com.zhuoyu.delivery.datasteward.storage.StorageObjectificationFailureGovernanceDtos.ReclassificationExecuteRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class StorageObjectificationFailureReclassificationServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void stableReobservationMayAdvanceRowVersionWithoutBlockingSafeRetry() throws Exception {
        byte[] content = "historical-stable-source".getBytes(
            java.nio.charset.StandardCharsets.UTF_8);
        Path source = tempDir.resolve("source.bin");
        Files.write(source, content);
        long size = Files.size(source);
        long mtime = Files.getLastModifiedTime(source).toMillis();
        String checksum = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(content));
        String pathDigest = "a".repeat(64);
        Instant updatedAt = Instant.parse("2026-07-25T01:00:00Z");

        ResultSet row = failureRow(
            source, tempDir, size, mtime, checksum, pathDigest, updatedAt, checksum);
        NamedParameterJdbcTemplate jdbcTemplate = jdbcFor(row);
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
        StorageObjectificationFailureReclassificationService service =
            new StorageObjectificationFailureReclassificationService(
                jdbcTemplate, audit, false);

        var dryRun = service.dryRun(
            1L,
            new ReclassificationDryRunRequest(List.of(101L)));

        assertThat(dryRun.dryRun()).isTrue();
        assertThat(dryRun.retryCandidateCount()).isEqualTo(1);
        assertThat(dryRun.items()).singleElement().satisfies(item -> {
            assertThat(item.disposition()).isEqualTo("RECLASSIFY_AND_RETRY");
            assertThat(item.retryEligible()).isTrue();
            assertThat(item.toString()).doesNotContain(source.toString());
        });

        var executed = service.execute(
            1L,
            new ReclassificationExecuteRequest(List.of(101L), true, true));

        assertThat(executed.updatedCount()).isEqualTo(1);
        assertThat(executed.scheduledRetryCount()).isEqualTo(1);
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce())
            .update(sqlCaptor.capture(), any(SqlParameterSource.class));
        assertThat(sqlCaptor.getAllValues())
            .anyMatch(sql -> sql.contains("UPDATE data_objectification_job_items"))
            .anyMatch(sql -> sql.contains("UPDATE data_objectification_jobs"))
            .noneMatch(sql -> sql.contains("INSERT INTO data_objectification"));
        String retrySql = sqlCaptor.getAllValues().stream()
            .filter(sql -> sql.contains("UPDATE data_objectification_job_items"))
            .findFirst()
            .orElseThrow();
        assertThat(retrySql)
            .doesNotContain("current_binding.row_version")
            .contains("current_binding.size_bytes = :snapshotSizeBytes")
            .contains("current_binding.source_mtime_millis = :snapshotMtimeMillis")
            .contains("current_binding.source_path_digest = :snapshotPathDigest")
            .contains("LOWER(current_binding.checksum) = LOWER(:snapshotChecksum)");
    }

    @Test
    void sourceOutsideEnabledMappingRootIsNeverReadAsRetryEvidence() throws Exception {
        Path mappingRoot = Files.createDirectory(tempDir.resolve("project-root"));
        byte[] content = "outside-project".getBytes(
            java.nio.charset.StandardCharsets.UTF_8);
        Path outside = tempDir.resolve("outside.bin");
        Files.write(outside, content);
        String checksum = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(content));
        ResultSet row = failureRow(
            outside,
            mappingRoot,
            Files.size(outside),
            Files.getLastModifiedTime(outside).toMillis(),
            checksum,
            "b".repeat(64),
            Instant.parse("2026-07-25T01:10:00Z"),
            checksum);
        NamedParameterJdbcTemplate jdbcTemplate = jdbcFor(row);
        StorageObjectificationFailureReclassificationService service =
            new StorageObjectificationFailureReclassificationService(
                jdbcTemplate,
                mock(AuditLogApplicationService.class),
                false);

        var response = service.dryRun(
            1L,
            new ReclassificationDryRunRequest(List.of(101L)));

        assertThat(response.retryCandidateCount()).isZero();
        assertThat(response.items()).singleElement().satisfies(item ->
            assertThat(item.disposition()).isEqualTo("GOVERNANCE_REQUIRED"));
    }

    @Test
    void largeFileWithoutPersistedFullScanEvidenceDoesNotHashSynchronously() throws Exception {
        long oversized = 64L * 1024L * 1024L + 1L;
        Path source = tempDir.resolve("large-model.bin");
        try (var channel = java.nio.channels.FileChannel.open(
            source,
            java.nio.file.StandardOpenOption.CREATE_NEW,
            java.nio.file.StandardOpenOption.WRITE)) {
            channel.position(oversized - 1);
            channel.write(java.nio.ByteBuffer.wrap(new byte[] {0}));
        }
        ResultSet row = failureRow(
            source,
            tempDir,
            oversized,
            Files.getLastModifiedTime(source).toMillis(),
            "c".repeat(64),
            "d".repeat(64),
            Instant.parse("2026-07-25T01:20:00Z"),
            null);
        NamedParameterJdbcTemplate jdbcTemplate = jdbcFor(row);
        StorageObjectificationFailureReclassificationService service =
            new StorageObjectificationFailureReclassificationService(
                jdbcTemplate,
                mock(AuditLogApplicationService.class),
                false);

        var response = service.dryRun(
            1L,
            new ReclassificationDryRunRequest(List.of(101L)));

        assertThat(response.retryCandidateCount()).isZero();
        assertThat(response.items()).singleElement().satisfies(item ->
            assertThat(item.disposition()).isEqualTo("GOVERNANCE_REQUIRED"));
    }

    @Test
    void stableMissingChecksumIsScheduledForVerifiedUploadBootstrap() throws Exception {
        byte[] content = "checksum-bootstrap-source".getBytes(
            java.nio.charset.StandardCharsets.UTF_8);
        Path source = tempDir.resolve("bootstrap.bin");
        Files.write(source, content);
        long size = Files.size(source);
        long mtime = Files.getLastModifiedTime(source).toMillis();
        ResultSet row = failureRow(
            source,
            tempDir,
            size,
            mtime,
            null,
            "9".repeat(64),
            Instant.parse("2026-07-25T01:25:00Z"),
            null);
        when(row.getString("failure_code"))
            .thenReturn("STORAGE_SOURCE_SNAPSHOT_CHANGED");
        when(row.getString("failure_category")).thenReturn("CHECKSUM_CONFLICT");
        when(row.getString("retry_disposition")).thenReturn("GOVERNANCE_REQUIRED");
        NamedParameterJdbcTemplate jdbcTemplate = jdbcFor(row);
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        StorageObjectificationFailureReclassificationService service =
            new StorageObjectificationFailureReclassificationService(
                jdbcTemplate,
                mock(AuditLogApplicationService.class),
                false);

        var response = service.dryRun(
            1L,
            new ReclassificationDryRunRequest(List.of(101L)));

        assertThat(response.retryCandidateCount()).isEqualTo(1);
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.failureCategory()).isEqualTo("CHECKSUM_BOOTSTRAP");
            assertThat(item.disposition()).isEqualTo("RECLASSIFY_AND_RETRY");
            assertThat(item.retryEligible()).isTrue();
        });
    }

    @Test
    void runningAutopilotGroupsSourceFailuresWithoutBindingIdsInAggregationKey()
        throws Exception {
        Path missingOne = tempDir.resolve("missing-one.bin");
        Path missingTwo = tempDir.resolve("missing-two.bin");
        Instant updatedAt = Instant.parse("2026-07-25T01:30:00Z");
        ResultSet first = failureRow(
            missingOne, tempDir, 12L, 100L, "e".repeat(64),
            "f".repeat(64), updatedAt, null);
        ResultSet second = failureRow(
            missingTwo, tempDir, 12L, 100L, "e".repeat(64),
            "1".repeat(64), updatedAt.plusSeconds(1), null);
        when(second.getLong("id")).thenReturn(102L);
        when(second.getLong("file_id")).thenReturn(402L);
        when(second.getObject("source_binding_id", Long.class)).thenReturn(502L);
        when(second.getObject("binding_mapping_id", Long.class)).thenReturn(22L);

        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<?> mapper = invocation.getArgument(2);
            if (sql.contains("SELECT operator_user_id")) {
                ResultSet operator = mock(ResultSet.class);
                when(operator.getLong("operator_user_id")).thenReturn(7L);
                return List.of(mapper.mapRow(operator, 0));
            }
            if (sql.contains("FROM data_file_source_bindings missing_binding")) {
                return List.of();
            }
            return List.of(mapper.mapRow(first, 0), mapper.mapRow(second, 1));
        });
        List<String> sqlUpdates = new ArrayList<>();
        List<SqlParameterSource> parameters = new ArrayList<>();
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class)))
            .thenAnswer(invocation -> {
                sqlUpdates.add(invocation.getArgument(0));
                parameters.add(invocation.getArgument(1));
                return 1;
            });
        StorageObjectificationFailureReclassificationService service =
            new StorageObjectificationFailureReclassificationService(
                jdbcTemplate,
                mock(AuditLogApplicationService.class),
                true);

        var result = service.runAutomaticBatch();

        assertThat(result.updatedCount()).isEqualTo(2);
        assertThat(result.scheduledRetryCount()).isZero();
        assertThat(result.governanceItemCount()).isEqualTo(2);
        assertThat(result.affectedProjectIds()).containsExactly(301L);
        assertThat(sqlUpdates).filteredOn(sql ->
            sql.contains("INSERT INTO data_file_source_governance_items"))
            .allMatch(sql -> sql.contains("JSON_ARRAY()"));
        List<Object> aggregationKeys = parameters.stream()
            .filter(source -> source.hasValue("aggregationKey"))
            .map(source -> source.getValue("aggregationKey"))
            .toList();
        assertThat(aggregationKeys).hasSize(2).allSatisfy(key ->
            assertThat(key).isEqualTo(aggregationKeys.getFirst()));
    }

    @Test
    void automaticBatchReclassifiesUnreadableRetryExhaustedItemsAndSupersedesOldEvidence()
        throws Exception {
        Path missing = tempDir.resolve("moved-source.rvt");
        ResultSet row = failureRow(
            missing,
            tempDir,
            1024L,
            200L,
            null,
            "2".repeat(64),
            Instant.parse("2026-07-25T01:40:00Z"),
            null);
        when(row.getString("failure_code")).thenReturn("STORAGE_MIGRATION_UPLOAD_FAILED");
        when(row.getString("failure_category")).thenReturn("RETRY_EXHAUSTED");
        when(row.getString("retry_disposition")).thenReturn("GOVERNANCE_REQUIRED");
        when(row.getInt("auto_retry_count")).thenReturn(4);

        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        List<String> querySql = new ArrayList<>();
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            querySql.add(sql);
            RowMapper<?> mapper = invocation.getArgument(2);
            if (sql.contains("SELECT operator_user_id")) {
                ResultSet operator = mock(ResultSet.class);
                when(operator.getLong("operator_user_id")).thenReturn(7L);
                return List.of(mapper.mapRow(operator, 0));
            }
            if (sql.contains("FROM data_file_source_bindings missing_binding")) {
                return List.of();
            }
            return List.of(mapper.mapRow(row, 0));
        });
        List<String> updateSql = new ArrayList<>();
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class)))
            .thenAnswer(invocation -> {
                updateSql.add(invocation.getArgument(0));
                return 1;
            });
        StorageObjectificationFailureReclassificationService service =
            new StorageObjectificationFailureReclassificationService(
                jdbcTemplate,
                mock(AuditLogApplicationService.class),
                true);

        var result = service.runAutomaticBatch();

        assertThat(result.updatedCount()).isEqualTo(1);
        assertThat(result.scheduledRetryCount()).isZero();
        assertThat(result.governanceItemCount()).isEqualTo(1);
        assertThat(querySql).anyMatch(sql ->
            sql.contains("i.failure_category = 'RETRY_EXHAUSTED'"));
        assertThat(updateSql)
            .anyMatch(sql -> sql.contains("INSERT INTO data_file_source_governance_items"))
            .anyMatch(sql -> sql.contains("applied_action = 'SUPERSEDED'"));
    }

    @Test
    void automaticBatchAllowsOneEvidenceRecoveryForStableRetryExhaustedItem()
        throws Exception {
        byte[] content = "stable-recovery-source".getBytes(
            java.nio.charset.StandardCharsets.UTF_8);
        Path source = tempDir.resolve("stable-recovery.rvt");
        Files.write(source, content);
        long size = Files.size(source);
        long mtime = Files.getLastModifiedTime(source).toMillis();
        ResultSet row = failureRow(
            source,
            tempDir,
            size,
            mtime,
            null,
            "3".repeat(64),
            Instant.parse("2026-07-25T01:50:00Z"),
            null);
        when(row.getString("failure_code")).thenReturn("STORAGE_MIGRATION_UPLOAD_FAILED");
        when(row.getString("failure_category")).thenReturn("RETRY_EXHAUSTED");
        when(row.getString("retry_disposition")).thenReturn("GOVERNANCE_REQUIRED");
        when(row.getInt("retry_count")).thenReturn(0);
        when(row.getInt("auto_retry_count")).thenReturn(4);

        NamedParameterJdbcTemplate jdbcTemplate = automaticJdbcFor(row);
        List<SqlParameterSource> updateParameters = new ArrayList<>();
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class)))
            .thenAnswer(invocation -> {
                updateParameters.add(invocation.getArgument(1));
                return 1;
            });
        StorageObjectificationFailureReclassificationService service =
            new StorageObjectificationFailureReclassificationService(
                jdbcTemplate,
                mock(AuditLogApplicationService.class),
                true);

        var result = service.runAutomaticBatch();

        assertThat(result.updatedCount()).isEqualTo(1);
        assertThat(result.scheduledRetryCount()).isEqualTo(1);
        assertThat(result.governanceItemCount()).isZero();
        assertThat(updateParameters).anySatisfy(parameters -> {
            assertThat(parameters.getValue("retryIncrement")).isEqualTo(1);
            assertThat(parameters.getValue("autoRetryIncrement")).isEqualTo(1);
        });
    }

    @Test
    void automaticBatchDoesNotRepeatEvidenceRecoveryForSameRetryExhaustedItem()
        throws Exception {
        byte[] content = "already-retried-source".getBytes(
            java.nio.charset.StandardCharsets.UTF_8);
        Path source = tempDir.resolve("already-retried.rvt");
        Files.write(source, content);
        long size = Files.size(source);
        long mtime = Files.getLastModifiedTime(source).toMillis();
        ResultSet row = failureRow(
            source,
            tempDir,
            size,
            mtime,
            null,
            "4".repeat(64),
            Instant.parse("2026-07-25T02:00:00Z"),
            null);
        when(row.getString("failure_code")).thenReturn("STORAGE_MIGRATION_UPLOAD_FAILED");
        when(row.getString("failure_category")).thenReturn("RETRY_EXHAUSTED");
        when(row.getString("retry_disposition")).thenReturn("GOVERNANCE_REQUIRED");
        when(row.getInt("retry_count")).thenReturn(1);
        when(row.getInt("auto_retry_count")).thenReturn(5);

        NamedParameterJdbcTemplate jdbcTemplate = automaticJdbcFor(row);
        StorageObjectificationFailureReclassificationService service =
            new StorageObjectificationFailureReclassificationService(
                jdbcTemplate,
                mock(AuditLogApplicationService.class),
                true);

        var result = service.runAutomaticBatch();

        assertThat(result.updatedCount()).isZero();
        assertThat(result.scheduledRetryCount()).isZero();
        assertThat(result.governanceItemCount()).isZero();
    }

    @Test
    void automaticBatchEscalatesRepeatedSourceChangesToDataQualityGovernance()
        throws Exception {
        byte[] content = "changing-source".getBytes(
            java.nio.charset.StandardCharsets.UTF_8);
        Path source = tempDir.resolve("changing-source.zip");
        Files.write(source, content);
        long size = Files.size(source);
        long mtime = Files.getLastModifiedTime(source).toMillis();
        ResultSet row = failureRow(
            source,
            tempDir,
            size,
            mtime,
            null,
            "5".repeat(64),
            Instant.parse("2026-07-25T02:10:00Z"),
            null);
        when(row.getString("failure_code")).thenReturn("STORAGE_SOURCE_SNAPSHOT_CHANGED");
        when(row.getString("failure_category")).thenReturn("SOURCE_CHANGED");
        when(row.getString("retry_disposition")).thenReturn("WAIT_SOURCE_STABILITY");
        when(row.getInt("retry_count")).thenReturn(3);
        when(row.getInt("auto_retry_count")).thenReturn(3);
        when(row.getObject("source_snapshot_mtime_millis", Long.class)).thenReturn(mtime - 1);

        NamedParameterJdbcTemplate jdbcTemplate = automaticJdbcFor(row);
        List<SqlParameterSource> updateParameters = new ArrayList<>();
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class)))
            .thenAnswer(invocation -> {
                updateParameters.add(invocation.getArgument(1));
                return 1;
            });
        StorageObjectificationFailureReclassificationService service =
            new StorageObjectificationFailureReclassificationService(
                jdbcTemplate,
                mock(AuditLogApplicationService.class),
                true);

        var result = service.runAutomaticBatch();

        assertThat(result.updatedCount()).isEqualTo(1);
        assertThat(result.scheduledRetryCount()).isZero();
        assertThat(result.governanceItemCount()).isEqualTo(1);
        assertThat(updateParameters)
            .filteredOn(parameters -> parameters.hasValue("evidenceKind"))
            .singleElement()
            .satisfies(parameters ->
            assertThat(parameters.getValue("evidenceKind"))
                .isEqualTo("OBJECTIFICATION_SOURCE_CHANGED"));
    }

    @Test
    void automaticBatchIncludesLegacyUnreadableFailuresWithoutGovernanceEvidence()
        throws Exception {
        Path source = tempDir.resolve("missing-source.rvt");
        ResultSet row = failureRow(
            source,
            tempDir,
            128L,
            1L,
            null,
            null,
            Instant.parse("2026-07-25T02:20:00Z"),
            null);
        when(row.getString("failure_code")).thenReturn("STORAGE_SOURCE_UNREADABLE");
        when(row.getString("failure_category")).thenReturn("SOURCE_UNREADABLE");
        when(row.getString("retry_disposition")).thenReturn("GOVERNANCE_REQUIRED");

        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        List<String> queriedSql = new ArrayList<>();
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            queriedSql.add(sql);
            RowMapper<?> mapper = invocation.getArgument(2);
            if (sql.contains("SELECT operator_user_id")) {
                ResultSet operator = mock(ResultSet.class);
                when(operator.getLong("operator_user_id")).thenReturn(7L);
                return List.of(mapper.mapRow(operator, 0));
            }
            if (sql.contains("FROM data_file_source_bindings missing_binding")) {
                return List.of();
            }
            return List.of(mapper.mapRow(row, 0));
        });
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class)))
            .thenReturn(1);
        StorageObjectificationFailureReclassificationService service =
            new StorageObjectificationFailureReclassificationService(
                jdbcTemplate,
                mock(AuditLogApplicationService.class),
                true);

        var result = service.runAutomaticBatch();

        assertThat(result.governanceItemCount()).isEqualTo(1);
        assertThat(queriedSql)
            .anySatisfy(sql -> assertThat(sql)
                .contains("i.failure_category = 'SOURCE_UNREADABLE'")
                .contains("OBJECTIFICATION_SOURCE_UNREADABLE")
                .contains("NOT EXISTS"));
        verify(jdbcTemplate).query(
            contains("FROM data_objectification_job_items i"),
            argThat((SqlParameterSource parameters) -> Integer.valueOf(100).equals(
                parameters.getValue("limit"))),
            any(RowMapper.class));
    }

    @Test
    void automaticBatchSurfacesMissingSourcesWithoutJobsOrReconciliationDrafts()
        throws Exception {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        ResultSet missingBinding = mock(ResultSet.class);
        when(missingBinding.getLong("binding_id")).thenReturn(601L);
        when(missingBinding.getLong("file_id")).thenReturn(401L);
        when(missingBinding.getLong("project_id")).thenReturn(301L);
        when(missingBinding.getObject("mapping_id", Long.class)).thenReturn(21L);
        when(missingBinding.getString("source_path_digest")).thenReturn("a".repeat(64));
        when(missingBinding.getLong("size_bytes")).thenReturn(1024L);
        when(missingBinding.getLong("source_mtime_millis")).thenReturn(1234L);
        when(missingBinding.getString("checksum")).thenReturn(null);
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<?> mapper = invocation.getArgument(2);
            if (sql.contains("SELECT operator_user_id")) {
                ResultSet operator = mock(ResultSet.class);
                when(operator.getLong("operator_user_id")).thenReturn(7L);
                return List.of(mapper.mapRow(operator, 0));
            }
            if (sql.contains("FROM data_file_source_bindings missing_binding")) {
                return List.of(mapper.mapRow(missingBinding, 0));
            }
            return List.of();
        });
        List<SqlParameterSource> updateParameters = new ArrayList<>();
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class)))
            .thenAnswer(invocation -> {
                updateParameters.add(invocation.getArgument(1));
                return 1;
            });
        StorageObjectificationFailureReclassificationService service =
            new StorageObjectificationFailureReclassificationService(
                jdbcTemplate,
                mock(AuditLogApplicationService.class),
                true);

        var result = service.runAutomaticBatch();

        assertThat(result.updatedCount()).isZero();
        assertThat(result.governanceItemCount()).isEqualTo(1);
        assertThat(result.affectedProjectIds()).containsExactly(301L);
        assertThat(updateParameters).anySatisfy(parameters -> {
            assertThat(parameters.getValue("bindingId")).isEqualTo(601L);
            assertThat(parameters.getValue("projectId")).isEqualTo(301L);
        });
    }

    private NamedParameterJdbcTemplate automaticJdbcFor(ResultSet row) throws Exception {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<?> mapper = invocation.getArgument(2);
            if (sql.contains("SELECT operator_user_id")) {
                ResultSet operator = mock(ResultSet.class);
                when(operator.getLong("operator_user_id")).thenReturn(7L);
                return List.of(mapper.mapRow(operator, 0));
            }
            if (sql.contains("FROM data_file_source_bindings missing_binding")) {
                return List.of();
            }
            return List.of(mapper.mapRow(row, 0));
        });
        return jdbcTemplate;
    }

    private NamedParameterJdbcTemplate jdbcFor(ResultSet row) {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("FROM core_users")) {
                return List.of("admin");
            }
            RowMapper<?> rowMapper = invocation.getArgument(2);
            return List.of(rowMapper.mapRow(row, 0));
        });
        return jdbcTemplate;
    }

    private ResultSet failureRow(
        Path source,
        Path mappingRoot,
        long size,
        long mtime,
        String checksum,
        String pathDigest,
        Instant updatedAt,
        String verifiedScanChecksum
    ) throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(101L);
        when(resultSet.getLong("job_id")).thenReturn(201L);
        when(resultSet.getLong("project_id")).thenReturn(301L);
        when(resultSet.getString("project_code")).thenReturn("P-301");
        when(resultSet.getString("project_name")).thenReturn("Project 301");
        when(resultSet.getLong("file_id")).thenReturn(401L);
        when(resultSet.getString("original_name")).thenReturn("source.bin");
        when(resultSet.getLong("file_project_id")).thenReturn(301L);
        when(resultSet.getString("process_status")).thenReturn("PENDING");
        when(resultSet.getString("failure_code")).thenReturn("UNCLASSIFIED");
        when(resultSet.getString("failure_category")).thenReturn("UNKNOWN");
        when(resultSet.getString("retry_disposition")).thenReturn("MANUAL_RETRY");
        when(resultSet.getInt("retry_count")).thenReturn(0);
        when(resultSet.getInt("auto_retry_count")).thenReturn(0);
        when(resultSet.getObject("item_size_bytes", Long.class)).thenReturn(size);
        when(resultSet.getString("item_checksum")).thenReturn(checksum);
        when(resultSet.getObject("source_binding_id", Long.class)).thenReturn(501L);
        when(resultSet.getObject("source_snapshot_size_bytes", Long.class)).thenReturn(size);
        when(resultSet.getObject("source_snapshot_mtime_millis", Long.class)).thenReturn(mtime);
        when(resultSet.getString("source_snapshot_path_digest")).thenReturn(pathDigest);
        when(resultSet.getObject("source_snapshot_row_version", Long.class)).thenReturn(2L);
        when(resultSet.getTimestamp("item_updated_at")).thenReturn(Timestamp.from(updatedAt));
        when(resultSet.getString("circuit_state")).thenReturn("CLOSED");
        when(resultSet.getString("job_status")).thenReturn("COMPLETED_WITH_FAILURES");
        when(resultSet.getObject("binding_project_id", Long.class)).thenReturn(301L);
        when(resultSet.getObject("binding_mapping_id", Long.class)).thenReturn(21L);
        when(resultSet.getString("source_locator")).thenReturn(source.toString());
        when(resultSet.getString("source_path_digest")).thenReturn(pathDigest);
        when(resultSet.getObject("binding_size_bytes", Long.class)).thenReturn(size);
        when(resultSet.getObject("source_mtime_millis", Long.class)).thenReturn(mtime);
        when(resultSet.getString("binding_checksum")).thenReturn(checksum);
        when(resultSet.getString("source_state")).thenReturn("SOURCE_ACTIVE");
        when(resultSet.getString("authority_mode")).thenReturn("NAS_SOURCE");
        when(resultSet.getInt("stable_observation_count")).thenReturn(2);
        when(resultSet.getObject("binding_row_version", Long.class)).thenReturn(7L);
        when(resultSet.getString("mapping_root")).thenReturn(mappingRoot.toString());
        when(resultSet.getString("verified_scan_checksum")).thenReturn(verifiedScanChecksum);
        when(resultSet.getString("autopilot_status")).thenReturn("RUNNING");
        when(resultSet.getString("pause_reason")).thenReturn(null);
        when(resultSet.getInt("active_binding_count")).thenReturn(1);
        when(resultSet.getInt("object_repair_required")).thenReturn(0);
        return resultSet;
    }
}
