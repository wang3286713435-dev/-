package com.zhuoyu.delivery.datasteward.filetask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskLease;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskType;
import com.zhuoyu.delivery.datasteward.filetask.ZipTaskArtifactStore.ArtifactInput;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class ZipTaskArtifactRepositoryTest {

    @Test
    void artifactCreatedLaterInheritsTheTasksOriginalExpiry() {
        assertThatCode(() -> new ArtifactInput(
            UUID.fromString("c1f14cc5-d36a-48a9-b967-bbb22def4c86"),
            301L,
            null,
            "a".repeat(64),
            8192L,
            Instant.parse("2026-08-16T02:30:00Z"),
            Instant.parse("2026-08-17T02:00:00Z")
        )).doesNotThrowAnyException();
    }

    @Test
    void readyArtifactLookupRechecksProjectTaskStateAndExpiryWithoutLocators() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            return List.of();
        });
        ZipTaskArtifactRepository repository = new ZipTaskArtifactRepository(jdbc);

        assertThat(repository.findReadyArtifact(
            17L,
            UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1"),
            UUID.fromString("c1f14cc5-d36a-48a9-b967-bbb22def4c86"),
            Instant.parse("2026-08-16T02:05:00Z")
        )).isEmpty();

        assertThat(sqlSeen.getFirst())
            .contains("task.project_id = :projectId")
            .contains("task.task_uuid = :taskUuid")
            .contains("task.state = 'SUCCEEDED'")
            .contains("task.expires_at > :now")
            .contains("artifact.artifact_uuid = :artifactUuid")
            .contains("artifact.state = 'READY'")
            .contains("artifact.expires_at > :now")
            .doesNotContain("bucket")
            .doesNotContain("object_key")
            .doesNotContain("storage_uri")
            .doesNotContain("provider_path");
    }

    @Test
    void uniqueReadyArtifactLookupNeedsOnlyProjectAndTask() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        List<MapSqlParameterSource> parametersSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            parametersSeen.add(invocation.getArgument(1));
            return List.of();
        });
        ZipTaskArtifactRepository repository = new ZipTaskArtifactRepository(jdbc);

        assertThat(repository.findReadyArtifact(
            17L,
            UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1"),
            Instant.parse("2026-08-16T02:05:00Z")
        )).isEmpty();

        assertThat(sqlSeen.getFirst())
            .contains("task.project_id = :projectId")
            .contains("task.task_uuid = :taskUuid")
            .contains("task.state = 'SUCCEEDED'")
            .contains("artifact.state = 'READY'")
            .contains("LIMIT 2")
            .doesNotContain("artifact.artifact_uuid = :artifactUuid");
        assertThat(parametersSeen.getFirst().hasValue("artifactUuid")).isFalse();
    }

    @Test
    void ticketIssuanceRequiresTheExactReadyUnexpiredArtifact() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return 0;
            });
        ZipTaskArtifactRepository repository = new ZipTaskArtifactRepository(jdbc);

        assertThatThrownBy(() -> repository.issueDownloadTicket(
            17L,
            UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1"),
            UUID.fromString("c1f14cc5-d36a-48a9-b967-bbb22def4c86"),
            "f".repeat(64),
            29L,
            Instant.parse("2026-08-16T02:05:00Z"),
            Instant.parse("2026-08-16T02:10:00Z")
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_TASK_ARTIFACT_NOT_READY"));

        assertThat(sqlSeen.getFirst())
            .contains("task.project_id = :projectId")
            .contains("task.task_uuid = :taskUuid")
            .contains("artifact.artifact_uuid = :artifactUuid")
            .contains("task.state = 'SUCCEEDED'")
            .contains("artifact.state = 'READY'")
            .contains(":expiresAt <= artifact.expires_at")
            .doesNotContain("bucket")
            .doesNotContain("object_key");
    }

    @Test
    void reusableRangeTicketRechecksOwnerTaskArtifactAndExpiryWithoutConsumingIt() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            return List.of();
        });
        ZipTaskArtifactRepository repository = new ZipTaskArtifactRepository(jdbc);

        assertThat(repository.consumeDownloadTicket(
            "f".repeat(64),
            29L,
            Instant.parse("2026-08-16T02:05:00Z")
        )).isEmpty();

        assertThat(sqlSeen.getFirst())
            .contains("ticket.issued_to = :issuedTo")
            .contains("ticket.state = 'ACTIVE'")
            .contains("ticket.expires_at > :now")
            .contains("task.state = 'SUCCEEDED'")
            .contains("task.expires_at > :now")
            .contains("artifact.state = 'READY'")
            .contains("artifact.expires_at > :now")
            .doesNotContain("FOR UPDATE");
        verify(jdbc, never()).update(anyString(), any(MapSqlParameterSource.class));
    }

    @Test
    void ticketRevocationIsProjectAndTaskScopedAndOnlyTouchesActiveTickets() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return 2;
            });
        ZipTaskArtifactRepository repository = new ZipTaskArtifactRepository(jdbc);

        assertThat(repository.revokeDownloadTickets(
            17L,
            UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1"),
            Instant.parse("2026-08-16T02:05:00Z")
        )).isEqualTo(2);

        assertThat(sqlSeen.getFirst())
            .contains("task.project_id = :projectId")
            .contains("task.task_uuid = :taskUuid")
            .contains("ticket.state = 'ACTIVE'")
            .contains("ticket.state = 'REVOKED'")
            .contains("ticket.revoked_at = :now")
            .contains("ticket.row_version = ticket.row_version + 1");
    }

    @Test
    void ticketExpiryLocksOnlyDueActiveTicketsBeforeChangingState() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            return List.of();
        });
        ZipTaskArtifactRepository repository = new ZipTaskArtifactRepository(jdbc);

        assertThat(repository.expireDownloadTickets(
            Instant.parse("2026-08-16T02:05:00Z"),
            25
        )).isZero();

        assertThat(sqlSeen.getFirst())
            .contains("state = 'ACTIVE'")
            .contains("expires_at <= :now")
            .contains("ORDER BY expires_at, id")
            .contains("LIMIT :limit")
            .contains("FOR UPDATE SKIP LOCKED");
    }

    @Test
    void readyArtifactRegistrationIsFencedAndStoresNoProviderLocator() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return 0;
            });
        ZipTaskArtifactRepository repository = new ZipTaskArtifactRepository(jdbc);

        assertThatThrownBy(() -> repository.registerReadyArtifact(
            lease(),
            new ArtifactInput(
                UUID.fromString("c1f14cc5-d36a-48a9-b967-bbb22def4c86"),
                301L,
                401L,
                "a".repeat(64),
                8192L,
                Instant.parse("2026-08-16T02:00:00Z"),
                Instant.parse("2026-08-17T02:00:00Z")
            )
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_TASK_STALE_LEASE"));

        assertThat(sqlSeen.getFirst())
            .contains("artifact_uuid")
            .contains("storage_object_id")
            .contains("object_version_id")
            .contains("task.lease_epoch = :leaseEpoch")
            .contains("task.lease_token = :leaseToken")
            .contains("task.expires_at = :expiresAt")
            .doesNotContain("bucket")
            .doesNotContain("object_key")
            .doesNotContain("storage_uri");
    }

    @Test
    void cleanupCandidatesExposeOnlyOpaqueInternalObjectIds() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            return List.of();
        });
        ZipTaskArtifactRepository repository = new ZipTaskArtifactRepository(jdbc);

        assertThat(repository.listExpiredCleanupCandidates(
            Instant.parse("2026-08-17T02:00:00Z"),
            25
        )).isEmpty();

        assertThat(sqlSeen.getFirst())
            .contains("artifact.storage_object_id")
            .contains("artifact.object_version_id")
            .contains("task.state = 'EXPIRED'")
            .contains("artifact.state IN ('READY', 'CLEANUP_PENDING')")
            .contains("ORDER BY artifact.expires_at, artifact.id")
            .doesNotContain("bucket")
            .doesNotContain("object_key")
            .doesNotContain("storage_uri")
            .doesNotContain("path");
    }

    @Test
    void cleanupPendingTransitionIsProjectScopedExpiredAndVersionFenced() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return 0;
            });
        ZipTaskArtifactRepository repository = new ZipTaskArtifactRepository(jdbc);

        assertThatThrownBy(() -> repository.markCleanupPending(
            17L,
            UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1"),
            UUID.fromString("c1f14cc5-d36a-48a9-b967-bbb22def4c86"),
            3L,
            Instant.parse("2026-08-17T02:05:00Z")
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_TASK_ARTIFACT_VERSION_CONFLICT"));

        assertThat(sqlSeen.getFirst())
            .contains("task.project_id = :projectId")
            .contains("task.task_uuid = :taskUuid")
            .contains("task.state = 'EXPIRED'")
            .contains("artifact.artifact_uuid = :artifactUuid")
            .contains("artifact.state = 'READY'")
            .contains("artifact.row_version = :rowVersion")
            .contains("artifact.expires_at <= :now")
            .contains("artifact.state = 'CLEANUP_PENDING'")
            .contains("artifact.cleanup_started_at = :now");
    }

    @Test
    void cleanedTransitionRequiresTheExactPendingArtifactVersion() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return 0;
            });
        ZipTaskArtifactRepository repository = new ZipTaskArtifactRepository(jdbc);

        assertThatThrownBy(() -> repository.markCleaned(
            17L,
            UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1"),
            UUID.fromString("c1f14cc5-d36a-48a9-b967-bbb22def4c86"),
            4L,
            Instant.parse("2026-08-17T02:06:00Z")
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_TASK_ARTIFACT_VERSION_CONFLICT"));

        assertThat(sqlSeen.getFirst())
            .contains("task.project_id = :projectId")
            .contains("task.task_uuid = :taskUuid")
            .contains("artifact.artifact_uuid = :artifactUuid")
            .contains("artifact.state = 'CLEANUP_PENDING'")
            .contains("artifact.row_version = :rowVersion")
            .contains("artifact.state = 'CLEANED'")
            .contains("artifact.cleaned_at = :now");
    }

    private static TaskLease lease() {
        return new TaskLease(
            91L,
            UUID.fromString("50c4bd65-e251-4421-bac8-d357567266a1"),
            17L,
            TaskType.ZIP,
            "zip-worker-1",
            4L,
            "e".repeat(64),
            8L,
            Instant.parse("2026-08-16T02:02:00Z")
        );
    }
}
