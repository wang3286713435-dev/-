package com.zhuoyu.delivery.datasteward.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class LegacyDirectoryProjectionRepositoryTest {

    @Test
    void bootstrapsJobsForLegacyHybridWorkspacesCreatedAfterTheMigration() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(2);
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);

        assertThat(repository.bootstrapMissingJobs(7L)).isEqualTo(2);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(sql.capture(), any(SqlParameterSource.class));
        assertThat(sql.getValue())
            .contains("INSERT INTO data_legacy_directory_projection_jobs")
            .contains("workspace.storage_mode = 'LEGACY_HYBRID'")
            .contains("missing_job.project_id IS NULL")
            .contains("ON DUPLICATE KEY UPDATE project_id = VALUES(project_id)");
    }

    @Test
    void claimsAProjectOnlyWhenItsLeaseIsFreeExpiredOrAlreadyOwned() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        LegacyDirectoryProjectionRepository.ProjectionLease leased =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 3L, 120L, 500L, "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );
        LegacyDirectoryProjectionRepository.WorkspaceClaimSnapshot workspace =
            new LegacyDirectoryProjectionRepository.WorkspaceClaimSnapshot(
                9L, 2L, "STALE", 17L
            );
        when(jdbc.query(
            anyString(),
            any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<RowMapper<LegacyDirectoryProjectionRepository.ProjectionLease>>any()
        )).thenAnswer(invocation -> {
            String statement = invocation.getArgument(0);
            return statement.contains("FROM data_project_storage_workspaces")
                ? List.of(workspace)
                : List.of(leased);
        });
        when(jdbc.queryForObject(
            anyString(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.eq(Long.class)
        )).thenReturn(500L);

        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);
        Optional<LegacyDirectoryProjectionRepository.ProjectionLease> result =
            repository.claimProject(9L, "worker-a", Duration.ofMinutes(5), 7L);

        assertThat(result).contains(leased);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeastOnce()).update(sql.capture(), any(SqlParameterSource.class));
        assertThat(sql.getAllValues())
            .anySatisfy(statement -> assertThat(statement)
                .contains("lease_until < CURRENT_TIMESTAMP")
                .contains("lease_owner = :workerId")
                .contains("scan_upper_file_id")
                .contains("projection_status = 'RUNNING'")
                .contains(":scanUpperFileId")
                .doesNotContain("JOIN data_project_storage_workspaces")
                .doesNotContain("MAX(file.id)"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("directory_projection_generation = :workspaceGeneration")
                .contains("directory_projection_state = :workspaceProjectionState")
                .contains("row_version = :workspaceRowVersion"));
    }

    @Test
    void upsertsAProjectedAncestorIntoTheExistingDirectoryLedger() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.eq(Long.class))).thenReturn(73L);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.eq(Integer.class))).thenReturn(1);
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);

        Long directoryId = repository.upsertLegacyDirectory(
            lease(), "namespace", 11L, "01_文件收发/图纸", "图纸", "01_文件收发", 7L
        );

        assertThat(directoryId).isEqualTo(73L);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeastOnce()).update(sql.capture(), any(SqlParameterSource.class));
        assertThat(sql.getAllValues())
            .anySatisfy(statement -> assertThat(statement)
                .contains("INSERT INTO data_nas_directory_records")
                .contains("'LEGACY_PATH'")
                .contains("ON DUPLICATE KEY UPDATE")
                .doesNotContain("nas_path")
                .doesNotContain("storage_uri"));
    }

    @Test
    void preservesTheFallbackLegacyPathDigestDuringTheIdempotentUpsert() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.eq(Long.class))).thenReturn(73L);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.eq(Integer.class))).thenReturn(1);
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);

        repository.upsertLegacyDirectory(
            lease(), "namespace", 11L, "交付资料/图纸", "图纸", "交付资料", 7L
        );

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeastOnce()).update(sql.capture(), any(SqlParameterSource.class));
        assertThat(sql.getAllValues())
            .anySatisfy(statement -> assertThat(statement)
                .contains("directory_identity_digest")
                .contains("SHA2(CONCAT(:namespaceKey, ':P:', :relativePath), 256)")
                .doesNotContain("SHA2(CONCAT(:namespaceKey, ':D:', id), 256)"));
    }

    @Test
    void scansEveryActiveVisibleFileSoAnExistingWrongBindingCanBeCorrected() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);

        repository.loadEligibleBatch(9L, 20L, 200L, 50);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(SqlParameterSource.class), any(RowMapper.class));
        assertThat(sql.getValue())
            .contains("file.delete_token = 0")
            .contains("'QUARANTINED', 'DELETED', 'DELETE_REQUESTED', 'PENDING_DELETE'")
            .contains("file.logical_quarantine_record_id IS NULL")
            .doesNotContain("file.logical_path IS NOT NULL")
            .doesNotContain("current_directory.id IS NULL");
    }

    @Test
    void pinsOneMappingDigestAndRejectsAnotherWithinTheSameLeaseGeneration() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 4L, 20L, 200L, "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );
        String digest = "a".repeat(64);

        assertThat(repository.pinOrVerifyMappingRootsDigest(lease, digest, 7L)).isTrue();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(sql.capture(), any(SqlParameterSource.class));
        assertThat(sql.getValue())
            .contains("mapping_roots_digest = COALESCE(mapping_roots_digest, :mappingRootsDigest)")
            .contains("OR BINARY mapping_roots_digest = BINARY :mappingRootsDigest")
            .contains("projection_generation = :generation")
            .contains("lease_owner = :workerId")
            .contains("lease_until > CURRENT_TIMESTAMP");
    }

    @Test
    void mappingRootDriftMarksTheCurrentGenerationStaleAndReleasesItsLease() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1, 1);
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 4L, 20L, 200L, "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );

        assertThat(repository.guardPublishMappingRootsDigest(
            lease, "b".repeat(64), 7L
        )).isEqualTo(LegacyDirectoryProjectionRepository.PublishGuardResult.STALE);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.times(2))
            .update(sql.capture(), any(SqlParameterSource.class));
        assertThat(sql.getAllValues())
            .anySatisfy(statement -> assertThat(statement)
                .contains("projection_status = 'STALE'")
                .contains("BINARY job.mapping_roots_digest <> BINARY :mappingRootsDigest")
                .contains("lease_owner = NULL")
                .contains("lease_until = NULL")
                .contains("projection_generation = :generation")
                .contains("lease_owner = :workerId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE data_project_storage_workspaces")
                .contains("directory_projection_state = 'STALE'")
                .contains("directory_projection_generation = :generation"));
    }

    @Test
    void rejectsAnOldPublishLeaseAfterMappingRootDriftWasAlreadyMarkedStale() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(0);
        when(jdbc.queryForObject(
            anyString(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<Class<Integer>>any()
        )).thenReturn(0);
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 4L, 20L, 200L, "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );

        assertThat(repository.guardPublishMappingRootsDigest(
            lease, "b".repeat(64), 7L
        )).isEqualTo(LegacyDirectoryProjectionRepository.PublishGuardResult.LEASE_REJECTED);
    }

    @Test
    void repairsAnExistingLegacyPathParentWithoutMutatingItsAssignedIdentity() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.eq(Long.class))).thenReturn(73L);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.eq(Integer.class))).thenReturn(1);
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);

        repository.upsertLegacyDirectory(
            lease(), "namespace", 11L, "A/B", "B", "A", 7L
        );

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeastOnce()).update(sql.capture(), any(SqlParameterSource.class));
        assertThat(sql.getAllValues())
            .anySatisfy(statement -> assertThat(statement)
                .contains("parent_id = CASE")
                .contains("THEN VALUES(parent_id) ELSE parent_id END")
                .contains("parent_relative_path = CASE")
                .contains("THEN VALUES(parent_relative_path) ELSE parent_relative_path END"))
            .noneSatisfy(statement -> assertThat(statement)
                .contains("directory_identity_digest = VALUES"));
    }

    @Test
    void treatsAnUnchangedCorrectBindingAsSuccessWithoutIncrementingItsVersion() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(0);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<Class<Integer>>any())).thenReturn(1);
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);

        assertThat(repository.bindFileIfUnchanged(
            lease(), 100L, null, 6L, 1L, 7L)).isTrue();

        ArgumentCaptor<String> updateSql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(updateSql.capture(), any(SqlParameterSource.class));
        assertThat(updateSql.getValue())
            .contains("BINARY file.logical_path <=> BINARY :logicalPath")
            .contains("file.logical_directory_id IS NULL OR file.logical_directory_id <> directory.id");
        ArgumentCaptor<String> verifySql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.times(2)).queryForObject(
            verifySql.capture(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<Class<Integer>>any());
        assertThat(verifySql.getAllValues())
            .anySatisfy(statement -> assertThat(statement)
                .contains("lease_until > CURRENT_TIMESTAMP")
                .contains("FOR UPDATE"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("file.logical_directory_id = :directoryId")
                .contains("file.row_version = :expectedRowVersion"));
    }

    @Test
    void startsOneNewGenerationForFallbackOrReadyDriftAndSynchronizesTheWorkspace() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        LegacyDirectoryProjectionRepository.ProjectionLease leased =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 5L, 0L, 500L, "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );
        LegacyDirectoryProjectionRepository.WorkspaceClaimSnapshot workspace =
            new LegacyDirectoryProjectionRepository.WorkspaceClaimSnapshot(
                9L, 4L, "STALE", 21L
            );
        when(jdbc.query(
            anyString(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<RowMapper<LegacyDirectoryProjectionRepository.ProjectionLease>>any()
        )).thenAnswer(invocation -> {
            String statement = invocation.getArgument(0);
            return statement.contains("FROM data_project_storage_workspaces")
                ? List.of(workspace)
                : List.of(leased);
        });
        when(jdbc.queryForObject(
            anyString(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.eq(Long.class)
        )).thenReturn(500L);
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);

        assertThat(repository.claimProject(
            9L, "worker-a", Duration.ofMinutes(5), 7L)).contains(leased);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.atLeast(3))
            .update(sql.capture(), any(SqlParameterSource.class));
        assertThat(sql.getAllValues())
            .anySatisfy(statement -> assertThat(statement)
                .contains("projection_generation = CASE")
                .contains("projection_generation + 1")
                .contains("mapping_roots_digest = CASE")
                .contains(":workspaceProjectionState = 'STALE'")
                .contains(":scanUpperFileId")
                .doesNotContain("JOIN data_project_storage_workspaces")
                .doesNotContain("MAX(file.id)")
                .doesNotContain("invalid_directory.id IS NULL")
                .doesNotContain("directory_identity_digest IS NULL"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE data_project_storage_workspaces")
                .contains("directory_projection_generation = :generation")
                .contains("directory_projection_state = 'RUNNING'")
                .contains("row_version = :workspaceRowVersion"));
    }

    @Test
    void heartbeatsOnlyTheStillCurrentUnexpiredLeaseGeneration() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 4L, 20L, 200L, "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );

        assertThat(repository.heartbeat(lease, Duration.ofMinutes(5))).isTrue();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(sql.capture(), any(SqlParameterSource.class));
        assertThat(sql.getValue())
            .contains("projection_generation = :generation")
            .contains("projection_status = 'RUNNING'")
            .contains("lease_owner = :workerId")
            .contains("lease_until > CURRENT_TIMESTAMP");
    }

    @Test
    void marksOnlyTheCurrentLeaseRetryableAndSynchronizesWorkspaceStale() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 4L, 20L, 200L, "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );

        repository.markRetry(
            lease, "PATH_CHANGED", "file snapshot changed", Duration.ofSeconds(30), 7L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.times(2))
            .update(sql.capture(), any(SqlParameterSource.class));
        assertThat(sql.getAllValues())
            .anySatisfy(statement -> assertThat(statement)
                .contains("projection_status = 'RETRYABLE_FAILED'")
                .contains("projection_generation = :generation")
                .contains("lease_owner = :workerId")
                .contains("lease_until > CURRENT_TIMESTAMP")
                .contains("retry_count = retry_count + 1"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("UPDATE data_project_storage_workspaces")
                .contains("directory_projection_state = 'STALE'")
                .contains("directory_projection_generation = :generation"));
    }

    @Test
    void publishesReadyOnlyAfterIdentityTreeLeaseAndWorkspaceSnapshotCas() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        when(jdbc.queryForObject(
            anyString(),
            any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<Class<Integer>>any()
        )).thenAnswer(invocation -> {
            String statement = invocation.getArgument(0);
            return statement.contains("lease_until > CURRENT_TIMESTAMP") ? 1 : 0;
        });
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 4L, 5001L, 5001L, "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );
        LegacyDirectoryProjectionRepository.WorkspaceSnapshot snapshot =
            new LegacyDirectoryProjectionRepository.WorkspaceSnapshot(
                9L, "namespace", 1L, 4L, "RUNNING", 17L);
        LegacyDirectoryProjectionRepository.Coverage coverage =
            new LegacyDirectoryProjectionRepository.Coverage(5001L, 5001L, 0L);

        LegacyDirectoryProjectionRepository.PublishResult result =
            repository.repairDigestsAndPublishReady(
                lease, "a".repeat(64), snapshot, coverage, 3, 7L);

        assertThat(result.status()).isEqualTo("READY");
        assertThat(result.eligibleFileCount()).isEqualTo(5001L);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.times(3))
            .update(sql.capture(), any(SqlParameterSource.class));
        assertThat(sql.getAllValues())
            .anySatisfy(statement -> assertThat(statement)
                .contains("projection_status = 'READY'")
                .contains("BINARY job.mapping_roots_digest = BINARY :mappingRootsDigest")
                .doesNotContain("data_file_resources"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("directory_projection_state = 'READY'")
                .contains("directory_projection_generation = :generation")
                .contains("row_version = :workspaceRowVersion"));
        ArgumentCaptor<String> validationSql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.times(3)).queryForObject(
            validationSql.capture(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<Class<Integer>>any());
        assertThat(validationSql.getAllValues())
            .anySatisfy(statement -> assertThat(statement)
                .contains("directory.directory_identity_digest <>")
                .contains("SHA2(CONCAT(:namespaceKey, ':D:', directory.id), 256)")
                .doesNotContain("directory.legacy_alias_digest <>"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("child.parent_id IS NULL")
                .contains("BINARY COALESCE(child.parent_relative_path, '')")
                .contains("<=> BINARY parent.relative_path")
                .contains("root.id = :rootDirectoryId"))
            .anySatisfy(statement -> assertThat(statement)
                .contains("lease_until > CURRENT_TIMESTAMP")
                .contains("FOR UPDATE"));
    }

    @Test
    void checkpointsOnlyAgainstTheMappingDigestPinnedToTheLeaseGeneration() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 4L, 20L, 200L, "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );

        assertThat(repository.checkpointAndRelease(
            lease, 100L, "a".repeat(64), 7L)).isTrue();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(sql.capture(), any(SqlParameterSource.class));
        assertThat(sql.getValue())
            .contains("BINARY mapping_roots_digest = BINARY :mappingRootsDigest")
            .contains("projection_generation = :generation")
            .doesNotContain("data_project_storage_workspaces")
            .contains("lease_until > CURRENT_TIMESTAMP");
    }

    @Test
    void filtersHealthyReadyProjectsBeforeLimitSoTheSixthDriftedReadyCanRun() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(
            anyString(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<Class<Long>>any()
        )).thenReturn(List.of(6L));
        LegacyDirectoryProjectionRepository repository =
            new LegacyDirectoryProjectionRepository(jdbc);

        assertThat(repository.findClaimableProjectIds(5)).containsExactly(6L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForList(
            sql.capture(), any(SqlParameterSource.class),
            org.mockito.ArgumentMatchers.<Class<Long>>any());
        assertThat(sql.getValue())
            .contains("job.projection_status <> 'READY'")
            .contains("job.projection_status = 'READY'")
            .contains("workspace.directory_projection_state = 'STALE'")
            .doesNotContain("invalid_directory.id IS NULL")
            .doesNotContain("directory_identity_digest IS NULL")
            .contains("LIMIT :limit");
        assertThat(sql.getValue().indexOf("workspace.directory_projection_state = 'STALE'"))
            .isLessThan(sql.getValue().indexOf("LIMIT :limit"));
    }

    private static LegacyDirectoryProjectionRepository.ProjectionLease lease() {
        return new LegacyDirectoryProjectionRepository.ProjectionLease(
            41L, 9L, 4L, 20L, 200L,
            "worker-a", Instant.parse("2026-08-03T12:05:00Z")
        );
    }
}
