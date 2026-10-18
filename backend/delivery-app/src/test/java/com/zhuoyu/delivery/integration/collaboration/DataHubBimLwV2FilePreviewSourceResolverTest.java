package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class DataHubBimLwV2FilePreviewSourceResolverTest {

    private NamedParameterJdbcTemplate jdbc;
    private DataHubBimLwV2FilePreviewSourceResolver resolver;

    @BeforeEach
    void setUp() {
        jdbc = mock(NamedParameterJdbcTemplate.class);
        resolver = new DataHubBimLwV2FilePreviewSourceResolver(
            jdbc,
            new UnifiedFileOpaqueCodec()
        );
    }

    @Test
    void resolvesOnlyTheCurrentExactObjectifiedIfcSource() {
        givenWorkspaceAndRows(List.of(sourceRow()));

        var resolved = resolver.resolve(505L, fileHandle());

        assertThat(resolved.kind())
            .isEqualTo(DataHubBimLwV2FilePreviewSourceResolver.SourceKind.ELIGIBLE);
        assertThat(resolved.internalFileId()).isEqualTo(18_497L);
        assertThat(resolved.internalRevisionId()).isEqualTo(73_341L);
        assertThat(resolved.internalRevisionObjectId()).isEqualTo(61_964L);
        assertThat(resolved.internalObjectVersionId()).isEqualTo(11_458L);
        assertThat(resolved.checksum()).isEqualTo("a".repeat(64));
        assertThat(resolved.modelId()).startsWith("bmm_");
        assertThat(resolved.revisionId()).startsWith("bmr_");
        assertThat(resolved.sourceRevisionId()).startsWith("crh_");
    }

    @Test
    void rejectsAFileThatOnlyLooksLikeIfcByName() {
        Map<String, Object> row = sourceRow();
        row.put("file_kind", "DOCUMENT");
        givenWorkspaceAndRows(List.of(row));

        var resolved = resolver.resolve(505L, fileHandle());

        assertThat(resolved.kind())
            .isEqualTo(DataHubBimLwV2FilePreviewSourceResolver.SourceKind.UNSUPPORTED);
        assertThat(resolved.internalFileId()).isEqualTo(18_497L);
        assertThat(resolved.modelId()).isNull();
    }

    @Test
    void keepsNasOnlyOrVersionDriftOutOfTheQueue() {
        Map<String, Object> row = sourceRow();
        row.put("storage_state", "NAS_ONLY");
        row.put("object_checksum", "b".repeat(64));
        givenWorkspaceAndRows(List.of(row));

        var resolved = resolver.resolve(505L, fileHandle());

        assertThat(resolved.kind()).isEqualTo(
            DataHubBimLwV2FilePreviewSourceResolver.SourceKind.SOURCE_NOT_READY
        );
        assertThat(resolved.failureCode()).isEqualTo("BIM_LW_SOURCE_NOT_READY");
    }

    @Test
    void failsClosedWhenMoreThanOneExactModelBindingExists() {
        Map<String, Object> first = sourceRow();
        Map<String, Object> second = sourceRow();
        second.put("model_id", 75L);
        givenWorkspaceAndRows(List.of(first, second));

        var resolved = resolver.resolve(505L, fileHandle());

        assertThat(resolved.kind()).isEqualTo(
            DataHubBimLwV2FilePreviewSourceResolver.SourceKind.SOURCE_NOT_READY
        );
        assertThat(resolved.failureCode()).isEqualTo("BIM_LW_MODEL_BINDING_AMBIGUOUS");
    }

    @Test
    void hidesInvalidAndCrossProjectOpaqueHandlesAsMissing() {
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
            .thenReturn(List.of(workspaceRow()))
            .thenReturn(List.of());

        assertThatThrownBy(() -> resolver.resolve(505L, fileHandle()))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("不存在或无权访问");
    }

    private void givenWorkspaceAndRows(List<Map<String, Object>> rows) {
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
            .thenReturn(List.of(workspaceRow()))
            .thenReturn(rows);
    }

    private static Map<String, Object> workspaceRow() {
        return Map.of(
            "namespace_key", "0123456789abcdef0123456789abcdef",
            "storage_mode", "OBJECT_PRIMARY"
        );
    }

    private static Map<String, Object> sourceRow() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("file_id", 18_497L);
        row.put("original_name", "C塔.ifc");
        row.put("file_kind", "MODEL");
        row.put("file_mime_type", "application/octet-stream");
        row.put("process_status", "PROCESSED");
        row.put("source_state", "SOURCE_ACTIVE");
        row.put("revision_id", 73_341L);
        row.put("revision_original_name", "C塔.ifc");
        row.put("revision_mime_type", "application/octet-stream");
        row.put("revision_status", "READY");
        row.put("revision_checksum", "a".repeat(64));
        row.put("revision_size_bytes", 1_024L);
        row.put("revision_object_id", 61_964L);
        row.put("object_version_id", 11_458L);
        row.put("object_version_checksum", "a".repeat(64));
        row.put("object_version_size_bytes", 1_024L);
        row.put("storage_state", "OBJECT_STORED");
        row.put("object_version_active", 1);
        row.put("storage_object_id", 9_001L);
        row.put("object_provider", "MINIO");
        row.put("object_checksum", "a".repeat(64));
        row.put("object_size_bytes", 1_024L);
        row.put("object_storage_state", "OBJECT_STORED");
        row.put("model_id", 74L);
        return row;
    }

    private static String fileHandle() {
        return "cfh_123e4567-e89b-12d3-a456-426614174000";
    }
}
