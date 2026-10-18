package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.integration.collaboration.DataHubUnifiedFileAccessTargetGatewayAdapter;
import com.zhuoyu.delivery.integration.collaboration.UnifiedFileOpaqueCodec;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class DataHubUnifiedFileAccessTargetGatewayAdapterTest {

    private static final Long PROJECT_ID = 503L;
    private static final String NAMESPACE = "0123456789abcdef0123456789abcdef";
    private static final String ASSET_UUID = "6f0d5363-5487-4dd7-bf95-6d0700d78bc4";

    @Test
    void currentTargetResolvesOpaqueFileAndRevisionInsideTheSameProject() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                String sql = invocation.getArgument(0);
                sqlSeen.add(sql);
                if (sql.contains("data_project_storage_workspaces")) {
                    return List.of(Map.of(
                        "namespace_key", NAMESPACE,
                        "storage_mode", "LEGACY_HYBRID"
                    ));
                }
                return List.of(Map.of("file_id", 936L, "current_revision_id", 73L));
            });
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        var adapter = new DataHubUnifiedFileAccessTargetGatewayAdapter(jdbc, codec);

        var target = adapter.resolveCurrent(
            PROJECT_ID,
            codec.fileHandle(ASSET_UUID, FileDirectoryIdentityMode.LEGACY_HYBRID)
        );

        assertThat(target.projectId()).isEqualTo(PROJECT_ID);
        assertThat(target.fileId()).isEqualTo("lfh_" + ASSET_UUID);
        assertThat(target.revisionId()).isEqualTo(
            codec.revisionHandle(NAMESPACE, 73L, FileDirectoryIdentityMode.LEGACY_HYBRID)
        );
        assertThat(target.internalFileId()).isEqualTo(936L);
        assertThat(target.internalRevisionId()).isEqualTo(73L);
        assertThat(sqlSeen.getFirst())
            .contains("project.deleted = 0")
            .contains("workspace.delete_token = 0");
        assertThat(sqlSeen.get(1))
            .contains("f.project_id = :projectId")
            .contains("f.asset_uuid = :assetUuid")
            .contains("data_file_revision_objects")
            .contains("data_file_object_versions")
            .contains("data_storage_objects")
            .contains("binding.current_read = 1")
            .contains("version.active = 1")
            .contains("revision.status = 'READY'")
            .contains("f.logical_quarantine_record_id IS NULL")
            .contains("LIMIT 2");
    }

    @Test
    void dataHubInternalFileIdIsRecheckedAndProjectedToTheCurrentOpaqueTarget() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                String sql = invocation.getArgument(0);
                sqlSeen.add(sql);
                if (sql.contains("data_project_storage_workspaces")) {
                    return List.of(Map.of(
                        "namespace_key", NAMESPACE,
                        "storage_mode", "LEGACY_HYBRID"
                    ));
                }
                if (sql.contains("SELECT f.asset_uuid")) {
                    return List.of(Map.of("asset_uuid", ASSET_UUID));
                }
                return List.of(Map.of("file_id", 936L, "current_revision_id", 73L));
            });
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();

        var target = new DataHubUnifiedFileAccessTargetGatewayAdapter(jdbc, codec)
            .resolveCurrentInternal(PROJECT_ID, 936L);

        assertThat(target.fileId()).isEqualTo("lfh_" + ASSET_UUID);
        assertThat(target.revisionId()).startsWith("lrh_").doesNotContain("73");
        assertThat(target.internalFileId()).isEqualTo(936L);
        assertThat(target.internalRevisionId()).isEqualTo(73L);
        assertThat(sqlSeen.get(1))
            .contains("f.project_id = :projectId")
            .contains("f.id = :fileId")
            .contains("f.logical_quarantine_record_id IS NULL")
            .doesNotContain("data_file_revisions");
        assertThat(sqlSeen.get(2))
            .contains("f.asset_uuid = :assetUuid")
            .contains("revision.id = f.current_revision_id")
            .contains("binding.current_read = 1")
            .contains("version.active = 1");
    }

    @Test
    void explicitRevisionUsesNamespaceBoundDigestAndRequiresReadyRevision() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                String sql = invocation.getArgument(0);
                sqlSeen.add(sql);
                if (sql.contains("data_project_storage_workspaces")) {
                    return List.of(Map.of(
                        "namespace_key", NAMESPACE,
                        "storage_mode", "OBJECT_PRIMARY"
                    ));
                }
                return List.of(Map.of("file_id", 936L, "revision_id", 73L));
            });
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        String fileId = codec.fileHandle(ASSET_UUID, FileDirectoryIdentityMode.CANONICAL);
        String revisionId = codec.revisionHandle(
            NAMESPACE,
            73L,
            FileDirectoryIdentityMode.CANONICAL
        );

        var target = new DataHubUnifiedFileAccessTargetGatewayAdapter(jdbc, codec)
            .resolveRevision(PROJECT_ID, fileId, revisionId);

        assertThat(target.fileId()).isEqualTo(fileId);
        assertThat(target.revisionId()).isEqualTo(revisionId);
        assertThat(target.internalFileId()).isEqualTo(936L);
        assertThat(target.internalRevisionId()).isEqualTo(73L);
        assertThat(sqlSeen.get(1))
            .contains("r.status = 'READY'")
            .contains("data_file_revision_objects")
            .contains("binding.current_read = 1")
            .contains("version.storage_state = 'OBJECT_STORED'")
            .contains("object.storage_state = 'OBJECT_STORED'")
            .contains("SHA2(CONCAT(:namespaceKey, ':R:', r.id), 256) = :revisionDigest")
            .contains("f.project_id = :projectId")
            .doesNotContain("version.active = 1");
    }

    @Test
    void wrongIdentityModeFailsClosedBeforeFileLookup() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class))).thenReturn(List.of(
            Map.of("namespace_key", NAMESPACE, "storage_mode", "OBJECT_PRIMARY")
        ));
        var adapter = new DataHubUnifiedFileAccessTargetGatewayAdapter(
            jdbc,
            new UnifiedFileOpaqueCodec()
        );

        assertThatThrownBy(() -> adapter.resolveCurrent(PROJECT_ID, "lfh_" + ASSET_UUID))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_ACCESS_CONTEXT_INVALID");
    }

    @Test
    void internalIdentityIsProjectedBackToOpaqueHandlesWithoutLeakingRowIds() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                String sql = invocation.getArgument(0);
                sqlSeen.add(sql);
                if (sql.contains("data_project_storage_workspaces")) {
                    return List.of(Map.of(
                        "namespace_key", NAMESPACE,
                        "storage_mode", "LEGACY_HYBRID"
                    ));
                }
                return List.of(Map.of("asset_uuid", ASSET_UUID, "revision_id", 73L));
            });
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();

        var target = new DataHubUnifiedFileAccessTargetGatewayAdapter(jdbc, codec)
            .resolveInternal(PROJECT_ID, 936L, 73L);

        assertThat(target.fileId()).isEqualTo("lfh_" + ASSET_UUID);
        assertThat(target.revisionId()).startsWith("lrh_").doesNotContain("73");
        assertThat(target.internalFileId()).isEqualTo(936L);
        assertThat(sqlSeen.get(1))
            .contains("f.id = :fileId")
            .contains("r.id = :revisionId")
            .contains("r.status = 'READY'")
            .contains("data_file_revision_objects")
            .contains("binding.current_read = 1")
            .contains("version.storage_state = 'OBJECT_STORED'")
            .contains("object.storage_state = 'OBJECT_STORED'")
            .contains("f.logical_quarantine_record_id IS NULL")
            .doesNotContain("version.active = 1");
    }
}
