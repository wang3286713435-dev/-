package com.zhuoyu.delivery.datasteward.asset.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class DynamicNasSourceBindingServiceSafetyTest {

    @TempDir
    Path tempDir;

    @Test
    void uniqueRelocationEvidenceNeverRebindsDuringObservation() throws Exception {
        byte[] content = "stable-content".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Path observedPath = tempDir.resolve("observed.bin");
        Files.write(observedPath, content);
        String checksum = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(content));

        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("source_path_digest = :pathDigest")) {
                return List.of();
            }
            if (sql.contains("source_file_key_digest = :fileKeyDigest")
                || sql.contains("binding.size_bytes = :sizeBytes")) {
                RowMapper<?> rowMapper = invocation.getArgument(2);
                return List.of(rowMapper.mapRow(
                    bindingRow(tempDir.resolve("missing-old-location.bin"), checksum),
                    0));
            }
            return List.of();
        });
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);

        DynamicNasSourceBindingService service =
            new DynamicNasSourceBindingService(jdbcTemplate);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "executionFence",
            mock(com.zhuoyu.delivery.datasteward.nas.initialization.NasLegacyExecutionFence.class));
        PathMappingResponse mapping = new PathMappingResponse(
            21L, 11L, "P-11", "Project 11", "NAS", tempDir.toString(),
            "PREFIX", true, 0, null, Instant.now());

        DynamicNasSourceBindingService.Observation result = service.observe(
            mapping,
            observedPath,
            content.length,
            Files.getLastModifiedTime(observedPath).toMillis(),
            7L);

        assertThat(result.governanceRequired()).isTrue();
        assertThat(result.fileId()).isNull();
        assertThat(result.checksum()).isNull();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(1))
            .update(sqlCaptor.capture(), any(SqlParameterSource.class));
        assertThat(sqlCaptor.getAllValues())
            .allMatch(sql -> sql.contains("INSERT INTO data_file_source_governance_items"))
            .noneMatch(sql -> sql.contains("UPDATE data_file_source_bindings"))
            .noneMatch(sql -> sql.contains("UPDATE data_file_resources"));
        verify(jdbcTemplate, atLeastOnce()).query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class));
    }

    @Test
    void largeRelocationCandidateIsNotFullyHashedOnScanHotPath() throws Exception {
        long sparseSize = 8L * 1024L * 1024L * 1024L;
        Path observedPath = tempDir.resolve("large-model.rvt");
        try (var channel = java.nio.channels.FileChannel.open(
            observedPath,
            java.nio.file.StandardOpenOption.CREATE_NEW,
            java.nio.file.StandardOpenOption.WRITE)) {
            channel.position(sparseSize - 1);
            channel.write(java.nio.ByteBuffer.wrap(new byte[] {0}));
        }

        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("source_path_digest = :pathDigest")) {
                return List.of();
            }
            if (sql.contains("source_file_key_digest = :fileKeyDigest")) {
                RowMapper<?> rowMapper = invocation.getArgument(2);
                return List.of(rowMapper.mapRow(
                    bindingRow(
                        tempDir.resolve("missing-large-old-location.rvt"),
                        "d".repeat(64)),
                    0));
            }
            return List.of();
        });
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        DynamicNasSourceBindingService service =
            new DynamicNasSourceBindingService(jdbcTemplate);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "executionFence",
            mock(com.zhuoyu.delivery.datasteward.nas.initialization.NasLegacyExecutionFence.class));
        PathMappingResponse mapping = new PathMappingResponse(
            21L, 11L, "P-11", "Project 11", "NAS", tempDir.toString(),
            "PREFIX", true, 0, null, Instant.now());

        DynamicNasSourceBindingService.Observation result =
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> service.observe(
                mapping,
                observedPath,
                sparseSize,
                Files.getLastModifiedTime(observedPath).toMillis(),
                7L));

        assertThat(result.governanceRequired()).isTrue();
        assertThat(result.checksum()).isNull();
        verify(jdbcTemplate, times(1))
            .update(anyString(), any(SqlParameterSource.class));
    }

    @Test
    void differentObservedPathsNeverShareRelocationAggregationKey() throws Exception {
        Path firstPath = tempDir.resolve("moved-a.rvt");
        Path secondPath = tempDir.resolve("moved-b.rvt");
        Files.writeString(firstPath, "same-content");
        Files.writeString(secondPath, "same-content");

        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("source_path_digest = :pathDigest")) {
                return List.of();
            }
            if (sql.contains("source_file_key_digest = :fileKeyDigest")) {
                RowMapper<?> rowMapper = invocation.getArgument(2);
                return List.of(rowMapper.mapRow(
                    bindingRow(tempDir.resolve("missing-old-location.rvt"), "d".repeat(64)),
                    0));
            }
            return List.of();
        });
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class))).thenReturn(1);
        DynamicNasSourceBindingService service =
            new DynamicNasSourceBindingService(jdbcTemplate);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "executionFence",
            mock(com.zhuoyu.delivery.datasteward.nas.initialization.NasLegacyExecutionFence.class));
        PathMappingResponse mapping = new PathMappingResponse(
            21L, 11L, "P-11", "Project 11", "NAS", tempDir.toString(),
            "PREFIX", true, 0, null, Instant.now());

        service.observe(
            mapping,
            firstPath,
            Files.size(firstPath),
            Files.getLastModifiedTime(firstPath).toMillis(),
            7L);
        service.observe(
            mapping,
            secondPath,
            Files.size(secondPath),
            Files.getLastModifiedTime(secondPath).toMillis(),
            7L);

        ArgumentCaptor<SqlParameterSource> parameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate, times(2)).update(anyString(), parameters.capture());
        assertThat(parameters.getAllValues())
            .extracting(value -> value.getValue("candidateIdentityHash"))
            .doesNotHaveDuplicates();
        assertThat(parameters.getAllValues())
            .extracting(value -> value.getValue("aggregationKey"))
            .doesNotHaveDuplicates();
    }

    private ResultSet bindingRow(Path missingPath, String checksum) throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(31L);
        when(resultSet.getLong("file_id")).thenReturn(41L);
        when(resultSet.getString("asset_uuid"))
            .thenReturn("00000000-0000-0000-0000-000000000041");
        when(resultSet.getLong("project_id")).thenReturn(11L);
        when(resultSet.getObject("mapping_id", Long.class)).thenReturn(21L);
        when(resultSet.getString("source_locator")).thenReturn(missingPath.toString());
        when(resultSet.getString("source_path_digest")).thenReturn("a".repeat(64));
        when(resultSet.getString("source_file_key_digest")).thenReturn("b".repeat(64));
        when(resultSet.getLong("size_bytes")).thenReturn(14L);
        when(resultSet.getLong("source_mtime_millis")).thenReturn(1L);
        when(resultSet.getString("quick_fingerprint")).thenReturn("c".repeat(64));
        when(resultSet.getString("checksum")).thenReturn(checksum);
        when(resultSet.getString("authority_mode")).thenReturn("NAS_SOURCE");
        when(resultSet.getInt("stable_observation_count")).thenReturn(1);
        when(resultSet.getObject("objectified_size_bytes", Long.class)).thenReturn(null);
        when(resultSet.getObject("objectified_source_mtime_millis", Long.class)).thenReturn(null);
        when(resultSet.getLong("row_version")).thenReturn(3L);
        return resultSet;
    }
}
