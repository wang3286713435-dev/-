package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.app.bimlw.BimLwV2SubmissionProperties;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class ModelFileInventoryTest {
    @Test
    void unqueuedArchivedObjIsIncludedInTheFullInventoryAndStatistics() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var codec = mock(UnifiedFileOpaqueCodec.class);
        var files = mock(DataHubUnifiedFileQueryGatewayAdapter.class);
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class))).thenReturn(
            List.of(Map.of("namespace_key", "fixture", "storage_mode", "OBJECT_PRIMARY")),
            List.of(Map.ofEntries(Map.entry("file_id", 91L), Map.entry("asset_uuid", "fixture-uuid"),
                Map.entry("file_name", "shape.obj"), Map.entry("revision_id", 111L), Map.entry("revision_object_id", 222L),
                Map.entry("object_version_id", 333L), Map.entry("storage_object_id", 444L),
                Map.entry("revision_status", "READY"), Map.entry("process_status", "PROCESSED"),
                Map.entry("source_state", "SOURCE_ACTIVE"), Map.entry("version_storage_state", "OBJECT_STORED"),
                Map.entry("object_storage_state", "OBJECT_STORED"), Map.entry("object_provider", "MINIO"),
                Map.entry("version_active", 1), Map.entry("revision_checksum", "a".repeat(64)),
                Map.entry("version_checksum", "a".repeat(64)), Map.entry("object_checksum", "a".repeat(64)),
                Map.entry("revision_size_bytes", 10L), Map.entry("version_size_bytes", 10L), Map.entry("object_size_bytes", 10L))));
        when(codec.fileHandle(eq("fixture-uuid"), any())).thenReturn("lfh_fixture");
        var entry = mock(UnifiedFileDtos.BrowserEntry.class);
        var access = mock(UnifiedFileDtos.ResourceAccess.class);
        var identity = mock(UnifiedFileDtos.ResourceIdentity.class);
        when(entry.access()).thenReturn(access);
        when(access.identity()).thenReturn(identity);
        when(identity.fileId()).thenReturn("lfh_fixture");
        when(access.storageState()).thenReturn("OBJECT_STORED");
        when(access.lifecycleState()).thenReturn("ACTIVE");
        when(files.modelFileEntries(503L, List.of("lfh_fixture"))).thenReturn(List.of(entry));
        var reader = new DataHubBimLwV2ProjectDashboardReader(jdbc, codec, new BimLwV2SubmissionProperties());
        reader.setInventoryFiles(files);

        var result = reader.readInventory(503L, null, 20, "", "", Set.of(ModelPreviewAction.VIEW_MODEL));

        assertThat(result.summary().total()).isEqualTo(1);
        assertThat(result.summary().other()).isEqualTo(1);
        assertThat(result.items()).singleElement().satisfies(item -> {
            assertThat(item.sourceFormat()).isEqualTo("OBJ");
            assertThat(item.state().name()).isEqualTo("UNSUPPORTED");
            assertThat(item.conversion()).isNull();
        });
    }
}
