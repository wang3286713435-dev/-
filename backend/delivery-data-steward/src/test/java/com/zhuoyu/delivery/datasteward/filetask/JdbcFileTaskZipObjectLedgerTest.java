package com.zhuoyu.delivery.datasteward.filetask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.filetask.FileTaskExecutionControl.Fence;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskType;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.KeyHolder;

class JdbcFileTaskZipObjectLedgerTest {

    private static final Instant NOW = Instant.parse("2026-08-16T08:00:00Z");
    private static final Fence FENCE = new Fence(
        503L, UUID.fromString("00000000-0000-0000-0000-000000000091"),
        TaskType.ZIP, "worker-1", 2L, "lease-token"
    );

    @Test
    void registersZipInStorageObjectLedgerWithoutFileOrDirectorySql() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(
            any(String.class), any(MapSqlParameterSource.class), any(KeyHolder.class)
        )).thenAnswer(invocation -> {
            KeyHolder keyHolder = invocation.getArgument(2);
            keyHolder.getKeyList().add(Map.of("id", 990L));
            return 1;
        });
        JdbcFileTaskZipObjectLedger ledger = new JdbcFileTaskZipObjectLedger(jdbc);
        StorageService.ObjectWriteResult object = object();

        long id = ledger.register(FENCE, 41L, object, NOW);

        assertThat(id).isEqualTo(990L);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<MapSqlParameterSource> parameters =
            ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbc).update(sql.capture(), parameters.capture(), any(KeyHolder.class));
        assertThat(sql.getValue()).contains("INSERT INTO data_storage_objects")
            .contains("object_version")
            .doesNotContain("data_file_resources", "data_nas_directory_records");
        assertThat(parameters.getValue().getValue("sourceProvider"))
            .isEqualTo("FILE_TASK_ZIP");
        assertThat(parameters.getValue().getValue("taskDigest"))
            .isEqualTo(JdbcFileTaskZipObjectLedger.taskDigest(FENCE));
        assertThat(parameters.getValue().getValue("objectVersionId"))
            .isEqualTo("version-exact-1");
    }

    @Test
    void registersZipFromNonVersionedObjectStorageWithoutInventingVersionId() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.update(
            any(String.class), any(MapSqlParameterSource.class), any(KeyHolder.class)
        )).thenAnswer(invocation -> {
            KeyHolder keyHolder = invocation.getArgument(2);
            keyHolder.getKeyList().add(Map.of("id", 991L));
            return 1;
        });
        JdbcFileTaskZipObjectLedger ledger = new JdbcFileTaskZipObjectLedger(jdbc);
        StorageService.ObjectWriteResult object = new StorageService.ObjectWriteResult(
            "MINIO", "internal", "derivatives/non-versioned.zip", "etag",
            "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
            "application/zip", 128L, "b".repeat(64), NOW, null
        );

        long id = ledger.register(FENCE, 41L, object, NOW);

        assertThat(id).isEqualTo(991L);
        ArgumentCaptor<MapSqlParameterSource> parameters =
            ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbc).update(
            any(String.class), parameters.capture(), any(KeyHolder.class)
        );
        assertThat(parameters.getValue().getValue("objectVersionId")).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void claimsOnlyTaskScopedZipObjectsAndMarksLedgerCleaned() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        FileTaskZipObjectLedger.CleanupObject cleanup =
            new FileTaskZipObjectLedger.CleanupObject(990L, object());
        when(jdbc.query(
            any(String.class), any(MapSqlParameterSource.class), any(RowMapper.class)
        )).thenReturn(List.of(cleanup));
        when(jdbc.update(any(String.class), any(MapSqlParameterSource.class))).thenReturn(1);
        JdbcFileTaskZipObjectLedger ledger = new JdbcFileTaskZipObjectLedger(jdbc);

        List<FileTaskZipObjectLedger.CleanupObject> claimed =
            ledger.claimCleanup(FENCE, NOW);
        ledger.markCleaned(claimed.getFirst(), NOW.plusSeconds(1));

        assertThat(claimed).containsExactly(cleanup);
        ArgumentCaptor<String> updates = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.times(2)).update(
            updates.capture(), any(MapSqlParameterSource.class)
        );
        assertThat(updates.getAllValues().get(0)).contains("CLEANUP_PENDING");
        assertThat(updates.getAllValues().get(1))
            .contains("storage_state = 'DELETED'", "migration_status = 'CLEANED'");
    }

    @Test
    void taskDigestIsIsolatedByLeaseEpochAndToken() {
        Fence retriedLease = new Fence(
            FENCE.projectId(), FENCE.taskUuid(), TaskType.ZIP, FENCE.leaseOwner(),
            FENCE.leaseEpoch() + 1, "new-lease-token"
        );

        assertThat(JdbcFileTaskZipObjectLedger.taskDigest(retriedLease))
            .isNotEqualTo(JdbcFileTaskZipObjectLedger.taskDigest(FENCE));
    }

    private static StorageService.ObjectWriteResult object() {
        return new StorageService.ObjectWriteResult(
            "MINIO", "internal", "derivatives/internal.zip", "etag",
            "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
            "application/zip", 128L, "b".repeat(64), NOW, "version-exact-1"
        );
    }
}
