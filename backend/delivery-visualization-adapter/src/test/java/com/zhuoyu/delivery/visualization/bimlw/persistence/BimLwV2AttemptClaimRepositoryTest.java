package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort.ClaimRequest;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionFence;
import java.lang.reflect.Modifier;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

class BimLwV2AttemptClaimRepositoryTest {

    @Test
    void missingAuthenticatedNodeDisablesOnlyTheTemporaryCandidateBranch() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var publications = mock(BimLwV2PublicationRepository.class);
        var temporary = mock(BimLwV2TemporaryPreviewPolicy.class);
        when(temporary.intakeScope()).thenReturn(Optional.empty());
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenReturn(List.of());
        var repository = new BimLwV2AttemptClaimRepository(jdbc, publications, temporary);

        repository.claimPending(request(1));

        var sql = ArgumentCaptor.forClass(String.class);
        var parameters = ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbc).query(sql.capture(), parameters.capture(), any(RowMapper.class));
        assertThat(sql.getValue()).contains("project.asset_source = 'TEMPORARY'", "cohort.cohort_key = :temporaryCohortKey");
        assertThat(parameters.getValue().getValue("temporaryAllowed")).isEqualTo(false);
    }

    @Test
    void preservesTheAuthenticatedFullNodeHandleSeparatelyFromTheLeaseLabel() {
        ClaimRequest legacy = request(1);
        assertThat(legacy.authenticatedNodeHandle()).isNull();
        String node = "bimnode_" + "a".repeat(64);
        ClaimRequest authenticated = new ClaimRequest(
            legacy.maxJobs(), legacy.providerId(), legacy.workerBuildId(), legacy.converterVersion(),
            legacy.providerVersion(), legacy.configDigest(), "unrelated-lease-label", legacy.leaseSeconds(), node
        );
        var commands = new ArrayList<BimLwV2PublicationRepository.StartAttemptCommand>();
        var repository = new BimLwV2AttemptClaimRepository(
            ignored -> List.of(candidate(11L)),
            (command, fence) -> { commands.add(command); return Optional.empty(); },
            new SecureRandom()
        );

        assertThat(repository.claimPending(authenticated)).isEmpty();
        assertThat(commands).singleElement().satisfies(command -> {
            assertThat(command.authenticatedNodeHandle()).isEqualTo(node);
            assertThat(command.leaseOwner()).startsWith("unrelated-lease-label-");
        });
    }

    @Test
    void remainsProxyableAsASpringRepository() {
        assertThat(
            BimLwV2AttemptClaimRepository.class.isAnnotationPresent(
                Repository.class
            )
        ).isTrue();
        assertThat(
            Modifier.isFinal(BimLwV2AttemptClaimRepository.class.getModifiers())
        ).isFalse();
    }

    @Test
    void concurrentClaimantsExposeOnlyTheStrictPendingWinner() throws Exception {
        AtomicBoolean won = new AtomicBoolean();
        BimLwV2AttemptClaimRepository.PendingJobFinder jobs =
            request -> List.of(candidate(11L));
        BimLwV2AttemptClaimRepository.PendingAttemptStarter starter = (
            command,
            fence
        ) ->
            won.compareAndSet(false, true)
                ? Optional.of(
                    new BimLwV2PublicationRepository.StartedAttempt(111L, 1, 1L)
                )
                : Optional.empty();
        var first = new BimLwV2AttemptClaimRepository(
            jobs,
            starter,
            new SecureRandom()
        );
        var second = new BimLwV2AttemptClaimRepository(
            jobs,
            starter,
            new SecureRandom()
        );

        try (var executor = Executors.newFixedThreadPool(2)) {
            var one = executor.submit(() -> first.claimPending(request(1)));
            var two = executor.submit(() -> second.claimPending(request(1)));
            int totalClaims = one.get(5, TimeUnit.SECONDS).size()
                + two.get(5, TimeUnit.SECONDS).size();

            assertThat(totalClaims).isEqualTo(1);
        }
    }

    @Test
    void claimsMatchingPendingCandidatesInOldestFirstOrder() {
        List<Long> startedJobIds = new ArrayList<>();
        var repository = new BimLwV2AttemptClaimRepository(
            request -> List.of(candidate(11L), candidate(12L)),
            (command, fence) -> {
                startedJobIds.add(command.jobId());
                return Optional.of(
                    new BimLwV2PublicationRepository.StartedAttempt(
                        command.jobId() + 100L,
                        1,
                        1L
                    )
                );
            },
            new SecureRandom(new byte[] {1, 2, 3, 4})
        );

        var claimed = repository.claimPending(request(2));

        assertThat(startedJobIds).containsExactly(11L, 12L);
        assertThat(claimed).extracting(item -> item.claim().jobId())
            .containsExactly(11L, 12L);
        assertThat(claimed).allSatisfy(item -> {
            assertThat(item.claim().fencingToken()).matches("[0-9a-f]{64}");
            assertThat(item.leaseOwner())
                .startsWith("bim-worker-")
                .hasSizeLessThanOrEqualTo(128);
        });
    }

    @Test
    void jdbcSelectionFiltersExactPendingTargetAndOrdersManualBeforeAutomatic() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        BimLwV2PublicationRepository publications = mock(
            BimLwV2PublicationRepository.class
        );
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenReturn(List.of());
        var repository = new BimLwV2AttemptClaimRepository(jdbc, publications);

        repository.claimPending(request(7));

        var sql = ArgumentCaptor.forClass(String.class);
        var parameters = ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbc).query(
            sql.capture(),
            parameters.capture(),
            any(RowMapper.class)
        );
        assertThat(sql.getValue())
            .contains("status = 'PENDING'")
            .contains("JOIN visualization_bim_lw_rollout_admissions admission")
            .contains("JOIN visualization_bim_lw_rollout_cohorts cohort")
            .contains("JOIN visualization_bim_lw_rollout_cohort_projects rollout_project")
            .contains("cohort.status = 'APPROVED'")
            .contains("rollout_project.status = 'ALLOWED'")
            .contains("admission.status = 'APPROVED'")
            .contains("JOIN core_projects project")
            .contains("JOIN data_model_integrations model")
            .contains("JOIN data_file_resources file")
            .contains("desired_worker_build_id = :workerBuildId")
            .contains("desired_converter_version = :converterVersion")
            .contains("desired_config_hash = :configDigest")
            .contains("desired_profile = 'BIM_VIEW'")
            .contains("package_schema_version = :packageSchemaVersion")
            .contains("source_mime_type")
            .contains("revision.mime_type")
            .contains("source_version.content_type")
            .contains("source_object.content_type")
            .contains("application/ifc", "application/x-step", "model/ifc")
            .contains("project.deleted = 0")
            .contains("project.status = 'ACTIVE'")
            .contains("project.asset_status = 'ACTIVE'")
            .contains("model.published_revision_id = job.revision_id")
            .contains("file.current_revision_id = job.revision_id")
            .contains("revision.status = 'READY'")
            .contains("source_binding.current_read = 1")
            .contains("source_binding.retired_at IS NULL")
            .contains("source_version.active = 1")
            .contains("source_version.storage_state = 'OBJECT_STORED'")
            .contains("source_version.migration_status IN ('COMPLETED', 'NOT_REQUIRED')")
            .contains("source_object.provider = 'MINIO'")
            .contains("source_object.storage_state = 'OBJECT_STORED'")
            .contains("source_object.migration_status IN ('COMPLETED', 'NOT_REQUIRED')")
            .contains("source_object.id = job.source_storage_object_id")
            .contains(
                "source_object.exact_source_pin =",
                "job.source_physical_object_version_id"
            )
            .contains("LOWER(TRIM(revision.checksum)) = job.source_checksum")
            .contains("LOWER(TRIM(source_version.checksum)) = job.source_checksum")
            .contains("LOWER(TRIM(source_object.checksum)) = job.source_checksum")
            .contains("revision.size_bytes = job.source_size_bytes")
            .contains("source_version.size_bytes = job.source_size_bytes")
            .contains("source_object.size_bytes = job.source_size_bytes")
            .contains("job.priority_class = 'AUTO_NORMAL'")
            .contains("job.request_origin = 'AUTO'")
            .contains("global_policy.enabled = 1")
            .contains("project_policy.enabled = 1")
            .contains("job.priority_class = 'MANUAL_HIGH'")
            .contains("job.request_origin = 'MANUAL'")
            .contains("permission.code = 'VISUALIZATION_LIGHTWEIGHT_REQUEST'")
            .doesNotContain("job.priority_class = 'LEGACY'")
            .containsSubsequence(
                "ORDER BY job.priority_rank, job.first_queued_at, job.id",
                "LIMIT :maxJobs"
            )
            .doesNotContain("job.status = 'READY'", "RETRYABLE_FAILED");
        assertThat(parameters.getValue().getValue("maxJobs")).isEqualTo(7);
        assertThat(parameters.getValue().getValue("workerBuildId"))
            .isEqualTo("worker-build-1");
    }

    private static ClaimRequest request(int maxJobs) {
        return new ClaimRequest(
            maxJobs,
            "IFC_OPEN_SOURCE",
            "worker-build-1",
            "converter-1",
            "sha256:pinned-provider-image",
            "a".repeat(64),
            "bim-worker",
            300
        );
    }

    private static BimLwV2AttemptClaimRepository.PendingJobCandidate candidate(
        long jobId
    ) {
        return new BimLwV2AttemptClaimRepository.PendingJobCandidate(
            jobId,
            new AdmissionFence(1L, 1L, 0L, 0L, jobId + 1000L, 0L)
        );
    }
}
