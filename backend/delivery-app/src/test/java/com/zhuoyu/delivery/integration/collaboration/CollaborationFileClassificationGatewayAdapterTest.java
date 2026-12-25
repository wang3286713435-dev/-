package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.DisciplineResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetDisciplineRepository;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class CollaborationFileClassificationGatewayAdapterTest {

    @Test
    void normalizesLegacyResumableUploadPlaceholderToNull() {
        assertThat(CollaborationFileClassificationGatewayAdapter.normalizeDisciplineCode("RESUMABLE_UPLOAD"))
            .isNull();
        assertThat(CollaborationFileClassificationGatewayAdapter.normalizeDisciplineCode(" resumable_upload "))
            .isNull();
        assertThat(CollaborationFileClassificationGatewayAdapter.normalizeDisciplineCode("structure"))
            .isEqualTo("STRUCTURE");
        assertThat(CollaborationFileClassificationGatewayAdapter.normalizeDisciplineCode("   "))
            .isNull();
    }

    @Test
    void readClassificationsHidesLegacyResumableUploadPlaceholder() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        AssetDisciplineRepository disciplines = mock(AssetDisciplineRepository.class);
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        var adapter = new CollaborationFileClassificationGatewayAdapter(jdbc, disciplines, codec);

        String uuid = "11111111-1111-1111-1111-111111111111";
        String handle = codec.fileHandle(uuid, FileDirectoryIdentityMode.CANONICAL);

        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class))).thenReturn(
            List.of(Map.of("root_directory_id", 10L, "storage_mode", "OBJECT_PRIMARY")),
            List.of(row("asset_uuid", uuid, "discipline", "RESUMABLE_UPLOAD", "storey_label", null))
        );
        when(disciplines.listByProject(844L)).thenReturn(List.of(
            new DisciplineResponse(1L, "ARCHITECTURE", "建筑", null, "BUILTIN", 1),
            new DisciplineResponse(2L, "STRUCTURE", "结构", null, "BUILTIN", 2)
        ));

        var snapshot = adapter.readClassifications(844L, List.of(handle), List.of());

        assertThat(snapshot.files()).hasSize(1);
        assertThat(snapshot.files().getFirst().disciplineCode()).isNull();
        assertThat(snapshot.files().getFirst().disciplineName()).isNull();
    }

    @Test
    void autoClassifyOverwritesLegacyResumableUploadPlaceholder() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        AssetDisciplineRepository disciplines = mock(AssetDisciplineRepository.class);
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        var adapter = new CollaborationFileClassificationGatewayAdapter(jdbc, disciplines, codec);

        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class))).thenReturn(
            List.of(row(
                "file_id", 149885L,
                "discipline", "RESUMABLE_UPLOAD",
                "storey_label", null,
                "directory_name", "福城南",
                "directory_default_discipline", null
            ))
        );

        adapter.autoClassifyUploadedFile(
            844L,
            "session-1",
            1,
            "2020-440300-73-01-014785_深圳中能高重复频率X射线自由电子激光项目_高频束流测试大厅_S(6).ifc"
        );

        ArgumentCaptor<MapSqlParameterSource> paramsCaptor = ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbc).update(anyString(), paramsCaptor.capture());
        assertThat(paramsCaptor.getValue().getValue("discipline")).isEqualTo("STRUCTURE");
        assertThat(paramsCaptor.getValue().getValue("fileId")).isEqualTo(149885L);
    }

    @Test
    void createPresetDisciplineDirectoriesInsertsLogicalObjectModeAndHealsLegacyRows() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        AssetDisciplineRepository disciplines = mock(AssetDisciplineRepository.class);
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        var adapter = new CollaborationFileClassificationGatewayAdapter(jdbc, disciplines, codec);

        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class))).thenReturn(
            List.of(Map.of("root_directory_id", 10L, "storage_mode", "OBJECT_PRIMARY"))
        );
        when(disciplines.listByProject(844L)).thenReturn(List.of(
            new DisciplineResponse(1L, "ARCHITECTURE", "建筑", null, "BUILTIN", 1),
            new DisciplineResponse(2L, "STRUCTURE", "结构", null, "BUILTIN", 2)
        ));
        when(jdbc.queryForObject(anyString(), any(MapSqlParameterSource.class), any(Class.class)))
            .thenReturn(0, 1);

        var result = adapter.createPresetDisciplineDirectories(
            42L,
            844L,
            new com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.CreatePresetDisciplineDirectoriesRequest(
                null,
                List.of("ARCHITECTURE", "STRUCTURE")
            )
        );

        assertThat(result.createdDirectoryNames()).containsExactly("01-建筑");
        assertThat(result.existingDirectoryNames()).containsExactly("02-结构");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.times(2)).update(sqlCaptor.capture(), any(MapSqlParameterSource.class));
        assertThat(sqlCaptor.getAllValues().get(0)).contains("'LOGICAL_OBJECT'").doesNotContain("'OBJECT_PRIMARY'");
        assertThat(sqlCaptor.getAllValues().get(1)).contains("WHEN directory_mode = 'OBJECT_PRIMARY' THEN 'LOGICAL_OBJECT'");
    }

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], kv[i + 1]);
        }
        return map;
    }
}
