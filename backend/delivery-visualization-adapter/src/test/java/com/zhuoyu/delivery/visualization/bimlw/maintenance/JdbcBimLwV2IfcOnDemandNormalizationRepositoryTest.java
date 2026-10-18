package com.zhuoyu.delivery.visualization.bimlw.maintenance;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.Map;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class JdbcBimLwV2IfcOnDemandNormalizationRepositoryTest {

    @Test
    void remainsPublicAndSubclassableForSpringRepositoryProxying() {
        int modifiers = JdbcBimLwV2IfcOnDemandNormalizationRepository.class
            .getModifiers();

        org.assertj.core.api.Assertions.assertThat(Modifier.isPublic(modifiers)).isTrue();
        org.assertj.core.api.Assertions.assertThat(Modifier.isFinal(modifiers)).isFalse();
    }

    @Test
    void normalizesFourLegacyLayersForTheExactUniquelyBoundIfc() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForMap(anyString(), any(MapSqlParameterSource.class)))
            .thenReturn(legacySnapshot(1));
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class))).thenReturn(1);
        JdbcBimLwV2IfcOnDemandNormalizationRepository repository =
            new JdbcBimLwV2IfcOnDemandNormalizationRepository(jdbc);

        assertThatCode(() -> repository.normalize(command())).doesNotThrowAnyException();

        verify(jdbc, times(4)).update(anyString(), any(MapSqlParameterSource.class));
    }

    @Test
    void rejectsAnIfcWhosePhysicalObjectHasMultipleReferences() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForMap(anyString(), any(MapSqlParameterSource.class)))
            .thenReturn(legacySnapshot(2));
        JdbcBimLwV2IfcOnDemandNormalizationRepository repository =
            new JdbcBimLwV2IfcOnDemandNormalizationRepository(jdbc);

        assertThatThrownBy(() -> repository.normalize(command()))
            .hasMessageContaining("共享")
            .extracting("code")
            .isEqualTo("BIM_LW_MIME_GOVERNANCE_REQUIRED");

        verify(jdbc, never()).update(anyString(), any(MapSqlParameterSource.class));
    }

    @Test
    void rejectsPartiallyNormalizedMetadataInsteadOfGuessingTheMissingLayers() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        Map<String, Object> partial = legacySnapshot(1);
        partial.put("file_mime", "application/ifc");
        when(jdbc.queryForMap(anyString(), any(MapSqlParameterSource.class)))
            .thenReturn(partial);
        JdbcBimLwV2IfcOnDemandNormalizationRepository repository =
            new JdbcBimLwV2IfcOnDemandNormalizationRepository(jdbc);

        assertThatThrownBy(() -> repository.normalize(command()))
            .hasMessageContaining("不一致")
            .extracting("code")
            .isEqualTo("BIM_LW_MIME_GOVERNANCE_REQUIRED");

        verify(jdbc, never()).update(anyString(), any(MapSqlParameterSource.class));
    }

    @Test
    void preservesAlreadyClaimableIfcMimeVariantsWithoutRewritingThem() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        Map<String, Object> canonical = legacySnapshot(1);
        canonical.put("file_mime", "application/x-step");
        canonical.put("revision_mime", "application/ifc");
        canonical.put("object_version_mime", "model/ifc");
        canonical.put("storage_object_mime", "application/ifc");
        when(jdbc.queryForMap(anyString(), any(MapSqlParameterSource.class)))
            .thenReturn(canonical);
        JdbcBimLwV2IfcOnDemandNormalizationRepository repository =
            new JdbcBimLwV2IfcOnDemandNormalizationRepository(jdbc);

        assertThatCode(() -> repository.normalize(command())).doesNotThrowAnyException();

        verify(jdbc, never()).update(anyString(), any(MapSqlParameterSource.class));
    }

    private static BimLwV2IfcOnDemandNormalizationRepository.Command command() {
        return new BimLwV2IfcOnDemandNormalizationRepository.Command(
            505L, 74L, 18497L, 73341L, 61964L, 11458L,
            "a".repeat(64), 34_639_036L
        );
    }

    private static Map<String, Object> legacySnapshot(int physicalReferences) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("project_id", 505L);
        row.put("model_id", 74L);
        row.put("file_id", 18497L);
        row.put("revision_id", 73341L);
        row.put("revision_object_id", 61964L);
        row.put("object_version_id", 11458L);
        row.put("storage_object_id", 90001L);
        row.put("file_kind", "MODEL");
        row.put("file_name", "CTXM-CD-ZJAZ-1#-MEP-11F.ifc");
        row.put("checksum", "a".repeat(64));
        row.put("size_bytes", 34_639_036L);
        row.put("file_mime", "application/octet-stream");
        row.put("revision_mime", "application/octet-stream");
        row.put("object_version_mime", "application/octet-stream");
        row.put("storage_object_mime", "application/octet-stream");
        row.put("physical_references", physicalReferences);
        row.put("canonical_active", 1);
        return row;
    }
}
