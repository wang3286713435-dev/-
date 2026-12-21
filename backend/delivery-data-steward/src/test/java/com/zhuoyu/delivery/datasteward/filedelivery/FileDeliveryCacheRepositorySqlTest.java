package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class FileDeliveryCacheRepositorySqlTest {

    @Test
    void resolvesOnlyTheRequestedCurrentRevisionWithMatchingStorageIdentity() {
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
        FileDeliveryCacheRepository repository = new FileDeliveryCacheRepository(jdbc);

        assertThatThrownBy(() -> repository.resolveCurrentSource(503L, 6001L, 7001L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("SOURCE_NOT_OBJECTIFIED"));

        assertThat(sqlSeen.getFirst())
            .contains("file.id = :fileId")
            .contains("revision.id = :revisionId")
            .contains("file.current_revision_id")
            .contains("storage_object.checksum = object_version.checksum")
            .contains("storage_object.size_bytes = object_version.size_bytes")
            .contains("storage_object.provider = 'MINIO'")
            .contains("storage_object.storage_state = 'OBJECT_STORED'")
            .contains("object_version.migration_status IN ('COMPLETED', 'NOT_REQUIRED')")
            .contains("storage_object.migration_status = 'STAGED'")
            .contains("storage_object.source_provider = 'RESUMABLE_UPLOAD'")
            .contains("storage_object.exact_source_pin IS NOT NULL")
            .contains("storage_object.exact_source_pin <> ''")
            .doesNotContain("storage_object.object_version IS NOT NULL")
            .doesNotContain("storage_object.object_version <> ''");
    }

    @Test
    void resolvesAnExactHistoricalRevisionWithoutFollowingTheCurrentPointer() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            return List.of();
        });
        FileDeliveryCacheRepository repository = new FileDeliveryCacheRepository(jdbc);

        assertThatThrownBy(() -> repository.resolveRevisionSource(503L, 6001L, 6999L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("SOURCE_NOT_OBJECTIFIED"));

        assertThat(sqlSeen.getFirst())
            .contains("file.id = :fileId")
            .contains("revision.id = :revisionId")
            .doesNotContain("revision.id = file.current_revision_id")
            .doesNotContain("object_version.active = 1")
            .contains("binding.current_read = 1")
            .contains("storage_object.checksum = object_version.checksum");
    }

    @Test
    void expiredUploadingOrVerifyingAttemptsRemainClaimableUnderANewFence() {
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
        FileDeliveryCacheRepository repository = new FileDeliveryCacheRepository(jdbc);

        assertThat(repository.claimNext(
            "worker-1",
            Instant.parse("2026-08-11T00:00:00Z"),
            Instant.parse("2026-08-11T00:02:00Z"),
            "f".repeat(64)
        )).isEmpty();

        assertThat(sqlSeen.getFirst())
            .contains("attempt.state IN ('PENDING', 'RETRYING', 'UPLOADING', 'VERIFYING')")
            .contains("cache.state IN ('QUEUED', 'UPLOADING', 'VERIFYING')")
            .contains("attempt.lease_until IS NULL OR attempt.lease_until < :now")
            .contains("FOR UPDATE SKIP LOCKED");
    }
}
