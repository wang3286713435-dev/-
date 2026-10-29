package com.zhuoyu.delivery.datasteward.asset.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class CatalogDirectoryMappingSnapshotTest {
    private NamedParameterJdbcTemplate jdbc;
    private AssetPathMappingRepository mappings;
    private CatalogApplicationService service;

    @BeforeEach
    void setup() {
        jdbc = mock(NamedParameterJdbcTemplate.class);
        mappings = mock(AssetPathMappingRepository.class);
        when(jdbc.queryForObject(anyString(), any(MapSqlParameterSource.class), eq(Integer.class))).thenReturn(1);
        service = service(jdbc, mappings);
    }

    @Test
    void oneAuthorizedDirectoryRequestReadsProjectMappingsOnlyOnce() throws Exception {
        when(mappings.list(503L, true)).thenReturn(List.of(mapping("/Volumes/company/Project")));
        directoryRows(List.of("/Volumes/company/Project", "/Volumes/company/Project/A",
            "/Volumes/company/Project/B", "/Volumes/company/Project/nested/X"));
        assertThat(service.listCatalogDirectories(7L, 503L)).extracting(directory -> directory.directoryPath())
            .containsExactly("", "A", "B", "nested/X");
        verify(mappings, times(1)).list(503L, true);
    }

    @Test
    void unauthorizedAndUnscopedRequestsNeverReadMappings() {
        when(jdbc.queryForObject(anyString(), any(MapSqlParameterSource.class), eq(Integer.class))).thenReturn(0);
        assertThat(service.listCatalogDirectories(7L, 503L)).isEmpty();
        assertThat(service.listCatalogDirectories(7L, null)).isEmpty();
        verifyNoInteractions(mappings);
    }

    @Test
    void longestMappingRootWinsAndPhysicalParentNeverLeaks() throws Exception {
        when(mappings.list(503L, true)).thenReturn(List.of(
            mapping("/Volumes/company"), mapping("/Volumes/company/Project")));
        directoryRows(List.of("/Volumes/company/Project/A/B"));
        assertThat(service.listCatalogDirectories(7L, 503L)).extracting(directory -> directory.directoryPath())
            .containsExactly("A/B");
        verify(mappings, times(1)).list(503L, true);
    }

    @Test
    void nextRequestUsesCurrentMappingsInsteadOfCrossRequestCache() throws Exception {
        when(mappings.list(503L, true)).thenReturn(
            List.of(mapping("/Volumes/company")), List.of(mapping("/Volumes/company/Project")));
        directoryRows(List.of("/Volumes/company/Project/A"));
        assertThat(service.listCatalogDirectories(7L, 503L)).extracting(directory -> directory.directoryPath())
            .containsExactly("Project/A");
        assertThat(service.listCatalogDirectories(7L, 503L)).extracting(directory -> directory.directoryPath())
            .containsExactly("A");
        verify(mappings, times(2)).list(503L, true);
    }

    private void directoryRows(List<String> paths) throws Exception {
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), ArgumentMatchers.<RowMapper<Object>>any()))
            .thenAnswer(call -> {
                String sql = call.getArgument(0);
                if (sql.contains("data_nas_directory_records")) return List.of();
                RowMapper<Object> mapper = call.getArgument(2);
                var result = new ArrayList<>();
                for (String path : paths) {
                    var row = mock(ResultSet.class);
                    when(row.getString("directory_path")).thenReturn(path);
                    when(row.getLong("project_id")).thenReturn(503L);
                    when(row.getString("project_code")).thenReturn("P503");
                    when(row.getString("project_name")).thenReturn("Project");
                    when(row.getInt("file_count")).thenReturn(2);
                    when(row.getLong("total_size_bytes")).thenReturn(128L);
                    result.add(mapper.mapRow(row, result.size()));
                }
                return result;
            });
    }

    private static PathMappingResponse mapping(String root) {
        return new PathMappingResponse(1L, 503L, "P503", "Project", "NAS", root, "PREFIX", true, 0, null, Instant.EPOCH);
    }

    private static CatalogApplicationService service(NamedParameterJdbcTemplate jdbc, AssetPathMappingRepository mappings) {
        return new CatalogApplicationService(mock(BimAssetRepository.class), mappings, jdbc,
            mock(SecurityPrincipalAccessor.class), mock(AuditLogApplicationService.class),
            mock(ProjectAccessApplicationService.class), mock(ProjectAuthorizationApplicationService.class),
            new FileCapabilityPolicy(), mock(LogicalDirectoryRepository.class));
    }
}
