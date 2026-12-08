package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.app.bimlw.BimLwV2SubmissionProperties;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwItemState;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwSourceFormat;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class DataHubBimLwV2ProjectDashboardReaderTest {

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void inventoryAndDashboardExcludeContentAwaitingVerificationBeforeLoadingFileEntries(boolean inventory) {
        var source = new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:h2:mem:model_visibility_" + java.util.UUID.randomUUID(), "sa", "");
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(source);
        // Keep the connection alive for this in-memory fixture only.
        source.setUrl(source.getUrl() + ";DB_CLOSE_DELAY=-1");
        jdbc.execute("""
            CREATE TABLE files (id BIGINT, project_id BIGINT, deleted INT, delete_token BIGINT,
                logical_quarantine_record_id BIGINT, file_kind VARCHAR(32), process_status VARCHAR(64),
                scan_status VARCHAR(32), original_name VARCHAR(100))
            """);
        jdbc.execute("""
            INSERT INTO files VALUES
              (1,505,0,0,NULL,'MODEL','ACTIVE','NOT_SCANNED','available.ifc'),
              (2,505,0,0,NULL,'MODEL','CONTENT_VERIFICATION_PENDING','NOT_SCANNED','pending.ifc'),
              (3,505,0,0,10,'MODEL','ACTIVE','INFECTED','quarantined.ifc'),
              (4,506,0,0,NULL,'MODEL','ACTIVE','NOT_SCANNED','other-project.ifc')
            """);
        String sql = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
            DataHubBimLwV2ProjectDashboardReader.class, "dashboardSql", inventory, false);
        String visibility = sql.substring(sql.indexOf("WHERE file.project_id"), sql.lastIndexOf("ORDER BY"));
        var ids = new NamedParameterJdbcTemplate(jdbc).queryForList(
            "SELECT file.id FROM files file LEFT JOIN files revision ON 1=0 " + visibility,
            new MapSqlParameterSource("projectId", 505L), Long.class);

        assertThat(ids).containsExactly(1L);
        jdbc.execute("SHUTDOWN");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "true,true,false,PENDING,READY,VIEW_MODEL",
        "true,true,true,PENDING,READY,VIEW_MODEL",
        "true,false,false,PENDING,READY,VIEW_MODEL",
        "false,true,true,FINAL_FAILED,FAILED,NONE",
        "false,true,false,RETRYABLE_FAILED,FAILED,NONE",
        "false,false,true,FINAL_FAILED,FAILED,RETRY_LIGHTWEIGHT",
        "false,true,false,PENDING,QUEUE_PAUSED,NONE"
    })
    void dashboardAndInventoryPreserveReadyAndDoNotAdvertiseTemporaryRetry(boolean ready,
        boolean isTemporary, boolean intake, String jobStatus, String expectedState, String expectedAction) throws Exception {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var codec = new UnifiedFileOpaqueCodec();
        var values = queuedRowWithoutFirstQueuedAt();
        values.put("job_status",jobStatus);
        if (ready) values.put("ready_id",1L);
        when(jdbc.queryForList(anyString(),any(MapSqlParameterSource.class))).thenAnswer(call ->
            call.getArgument(0,String.class).startsWith("SELECT inventory.*") ? List.of(values)
                : List.of(Map.of("namespace_key","0123456789abcdef0123456789abcdef","storage_mode","OBJECT_PRIMARY")));
        var row = mock(ResultSet.class);
        when(row.getObject(anyString())).thenAnswer(call -> values.get(call.getArgument(0,String.class)));
        when(jdbc.query(anyString(),any(MapSqlParameterSource.class),any(RowMapper.class))).thenAnswer(call ->
            List.of(call.getArgument(2,RowMapper.class).mapRow(row,0)));
        var temporary = mock(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.class);
        when(temporary.isTemporaryProject(505L)).thenReturn(isTemporary);
        when(temporary.assess(org.mockito.ArgumentMatchers.eq(700L),any(),org.mockito.ArgumentMatchers.eq(false)))
            .thenReturn(intake ? com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED
                : com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.PAUSED);
        when(temporary.intakeScope()).thenReturn(java.util.Optional.of(
            new com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewProperties.Scope(
                505L,"bimnode_"+"a".repeat(64),"sha256:"+"b".repeat(64),"fixture","c".repeat(64),
                18496L,73342L,61965L,11459L,"a".repeat(64),128L)));
        when(temporary.assessJob(org.mockito.ArgumentMatchers.anyLong(),anyString(),org.mockito.ArgumentMatchers.eq(true),org.mockito.ArgumentMatchers.eq(false)))
            .thenReturn(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
        var submission = new BimLwV2SubmissionProperties(); submission.setEnabled(intake);
        var reader = new DataHubBimLwV2ProjectDashboardReader(jdbc,codec,submission); reader.setTemporaryPreview(temporary);
        var files = mock(DataHubUnifiedFileQueryGatewayAdapter.class);
        var entry = mock(com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.BrowserEntry.class);
        var access = mock(com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.ResourceAccess.class);
        var identity = mock(com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.ResourceIdentity.class);
        when(entry.access()).thenReturn(access); when(access.identity()).thenReturn(identity);
        String file = codec.fileHandle((String)values.get("asset_uuid"),com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode.CANONICAL);
        when(identity.fileId()).thenReturn(file);
        when(files.modelFileEntries(505L,List.of(file))).thenReturn(List.of(entry)); reader.setInventoryFiles(files);
        Set<ModelPreviewAction> expected = expectedAction.equals("NONE") ? Set.of() : Set.of(ModelPreviewAction.valueOf(expectedAction));

        var dashboard = reader.readForActor(700L,505L,null,20,Set.of(ModelPreviewAction.values()));
        assertThat(dashboard.items().getFirst().state().name()).isEqualTo(expectedState);
        assertThat(dashboard.items().getFirst().allowedActions()).isEqualTo(expected);
        var inventory = reader.readInventoryForActor(700L,505L,null,20,"","",Set.of(ModelPreviewAction.values()));
        assertThat(inventory.items().getFirst().conversion().state().name()).isEqualTo(expectedState);
        assertThat(inventory.items().getFirst().conversion().allowedActions()).isEqualTo(expected);
        if (isTemporary && expectedState.equals("FAILED")) {
            String guidance = "模型轻量化失败，请打开原模型文件查看可用操作。";
            assertThat(dashboard.items().getFirst().failureSummary()).isEqualTo(guidance);
            assertThat(inventory.items().getFirst().conversion().failureSummary()).isEqualTo(guidance);
        }
        if (ready) {
            assertThat(dashboard.summary().ready()).isEqualTo(1L);
            assertThat(inventory.items().getFirst().state().name()).isEqualTo("READY");
        }
    }

    @Test
    void legacyMacDocumentRowsUseTheSelectedRevisionAndAuthorizationOnTheDisplayedPage() throws Exception {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class))).thenReturn(List.of(Map.of(
            "namespace_key", "0123456789abcdef0123456789abcdef", "storage_mode", "LEGACY_HYBRID")));
        var values = queuedRowWithoutFirstQueuedAt();
        values.put("file_id", 145_123L);
        values.put("revision_id", 125_107L);
        values.put("revision_object_id", 113_736L);
        values.put("object_version_id", 112_820L);
        values.remove("job_id");
        values.remove("job_status");
        values.put("file_kind", "DOCUMENT");
        for (String key : List.of("file_mime_type", "revision_mime_type", "version_mime", "object_mime")) {
            values.put(key, "text/plain");
        }
        var row = mock(ResultSet.class);
        when(row.getObject(anyString())).thenAnswer(call -> values.get(call.getArgument(0, String.class)));
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class))).thenAnswer(call -> {
            RowMapper<?> mapper = call.getArgument(2, RowMapper.class);
            return List.of(mapper.mapRow(row, 0), mapper.mapRow(row, 1));
        });
        var mac = mock(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute.class);
        when(mac.assignedTo(842L)).thenReturn(true);
        when(mac.legacyCandidate(org.mockito.ArgumentMatchers.eq(700L), any(), org.mockito.ArgumentMatchers.eq(false)))
            .thenReturn(java.util.Optional.of(
                new com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute.LegacyCandidate(11_459L, "etag:fixture", 1, 2)));
        var reader = new DataHubBimLwV2ProjectDashboardReader(jdbc, new UnifiedFileOpaqueCodec(), new BimLwV2SubmissionProperties());
        reader.setMacRoute(mac);
        org.springframework.test.util.ReflectionTestUtils.setField(reader, "legacyPlainIfcEnabled", true);
        var actions = Set.of(ModelPreviewAction.VIEW_MODEL, ModelPreviewAction.SUBMIT_LIGHTWEIGHT);
        assertThat(reader.readForActor(700L, 842L, null, 1, actions).items().getFirst().allowedActions())
            .containsExactly(ModelPreviewAction.SUBMIT_LIGHTWEIGHT);
        org.mockito.Mockito.verify(mac, org.mockito.Mockito.times(1))
            .legacyCandidate(org.mockito.ArgumentMatchers.eq(700L), any(), org.mockito.ArgumentMatchers.eq(false));
        values.put("object_mime", "application/octet-stream");
        assertThat(reader.readForActor(700L, 842L, null, 1, actions).items().getFirst().allowedActions()).isEmpty();
        for (String key : List.of("file_mime_type", "revision_mime_type", "version_mime", "object_mime")) {
            values.put(key, "application/ifc");
        }
        values.put("revision_id", 125_108L);
        assertThat(reader.readForActor(700L, 842L, null, 1, actions).items().getFirst().allowedActions())
            .containsExactly(ModelPreviewAction.SUBMIT_LIGHTWEIGHT);
        var selection = org.mockito.ArgumentCaptor.forClass(
            com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Source.class);
        org.mockito.Mockito.verify(mac, org.mockito.Mockito.times(2))
            .legacyCandidate(org.mockito.ArgumentMatchers.eq(700L), selection.capture(), org.mockito.ArgumentMatchers.eq(false));
        assertThat(selection.getValue().revisionId()).isEqualTo(125_108L);
        values.put("revision_mime_type", "application/x-step");
        assertThat(reader.readForActor(700L, 842L, null, 1, actions).items().getFirst().allowedActions()).isEmpty();
        org.mockito.Mockito.verify(mac, org.mockito.Mockito.never())
            .assess(org.mockito.ArgumentMatchers.eq(700L), any(), org.mockito.ArgumentMatchers.eq(false));
    }

    @Test
    void projectTypeIsReadOncePerPageRatherThanOncePerModel() throws Exception {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class))).thenReturn(List.of(Map.of(
            "namespace_key", "0123456789abcdef0123456789abcdef", "storage_mode", "OBJECT_PRIMARY")));
        var values = queuedRowWithoutFirstQueuedAt();
        var row = mock(ResultSet.class);
        when(row.getObject(anyString())).thenAnswer(call -> values.get(call.getArgument(0, String.class)));
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class))).thenAnswer(call -> {
            RowMapper<?> mapper = call.getArgument(2, RowMapper.class);
            return List.of(mapper.mapRow(row, 0), mapper.mapRow(row, 1));
        });
        var temporary = mock(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.class);
        var reader = new DataHubBimLwV2ProjectDashboardReader(jdbc, new UnifiedFileOpaqueCodec(), new BimLwV2SubmissionProperties());
        reader.setTemporaryPreview(temporary);

        assertThat(reader.readForActor(700L, 505L, null, 20, Set.of(ModelPreviewAction.values())).items()).hasSize(2);
        org.mockito.Mockito.verify(temporary, org.mockito.Mockito.times(1)).isTemporaryProject(505L);
    }

    @Test
    void temporaryInventoryActionsUseTheCurrentActorAndExactSourceRatherThanGlobalSubmission() throws Exception {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class))).thenReturn(List.of(Map.of(
            "namespace_key", "0123456789abcdef0123456789abcdef", "storage_mode", "OBJECT_PRIMARY")));
        var values = queuedRowWithoutFirstQueuedAt();
        values.remove("job_id"); values.remove("job_status");
        var row = mock(ResultSet.class);
        when(row.getObject(anyString())).thenAnswer(call -> values.get(call.getArgument(0, String.class)));
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class))).thenAnswer(call -> {
            RowMapper<?> mapper = call.getArgument(2, RowMapper.class);
            return List.of(mapper.mapRow(row, 0));
        });
        var temporary = mock(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.class);
        when(temporary.isTemporaryProject(505L)).thenReturn(true);
        when(temporary.assess(org.mockito.ArgumentMatchers.eq(700L), any(), org.mockito.ArgumentMatchers.eq(false)))
            .thenReturn(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
        var reader = new DataHubBimLwV2ProjectDashboardReader(jdbc, new UnifiedFileOpaqueCodec(), new BimLwV2SubmissionProperties());
        reader.setTemporaryPreview(temporary);

        var item = reader.readForActor(700L, 505L, null, 20, Set.of(ModelPreviewAction.values())).items().getFirst();

        assertThat(item.state()).isEqualTo(ProjectBimLwItemState.NOT_LIGHTWEIGHTED);
        assertThat(item.allowedActions()).containsExactly(ModelPreviewAction.SUBMIT_LIGHTWEIGHT);
    }

    @Test
    void readsAnEmptyProjectWithoutInventingCountsOrProgress() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
            .thenReturn(List.of(Map.of(
                "namespace_key", "0123456789abcdef0123456789abcdef",
                "storage_mode", "OBJECT_PRIMARY"
            )));
        when(jdbc.query(
            anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)
        )).thenReturn(List.of());
        BimLwV2SubmissionProperties properties = new BimLwV2SubmissionProperties();
        DataHubBimLwV2ProjectDashboardReader reader =
            new DataHubBimLwV2ProjectDashboardReader(
                jdbc, new UnifiedFileOpaqueCodec(), properties
            );

        var result = reader.read(
            505L, null, 50, Set.of(ModelPreviewAction.values())
        );

        assertThat(result.projectId()).isEqualTo("505");
        assertThat(result.items()).isEmpty();
        assertThat(result.summary().ifcTotal()).isZero();
        assertThat(result.hasMore()).isFalse();
    }

    @Test
    void queuedHistoricalJobWithoutFirstQueuedTimeKeepsQueueMetadataUnknown() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class)))
            .thenReturn(List.of(Map.of(
                "namespace_key", "0123456789abcdef0123456789abcdef",
                "storage_mode", "OBJECT_PRIMARY"
            )));
        Map<String, Object> values = queuedRowWithoutFirstQueuedAt();
        ResultSet row = mock(ResultSet.class);
        when(row.getObject(anyString()))
            .thenAnswer(call -> values.get(call.getArgument(0, String.class)));
        when(row.getTimestamp(anyString())).thenReturn(null);
        when(jdbc.query(
            anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)
        )).thenAnswer(call -> {
            RowMapper<?> mapper = call.getArgument(2, RowMapper.class);
            return List.of(mapper.mapRow(row, 0));
        });
        BimLwV2SubmissionProperties properties = new BimLwV2SubmissionProperties();
        properties.setEnabled(true);
        DataHubBimLwV2ProjectDashboardReader reader =
            new DataHubBimLwV2ProjectDashboardReader(
                jdbc, new UnifiedFileOpaqueCodec(), properties
            );

        var item = reader.read(
            505L, null, 50, Set.of(ModelPreviewAction.values())
        ).items().getFirst();

        assertThat(item.state()).isEqualTo(ProjectBimLwItemState.QUEUED);
        assertThat(item.queuePosition()).isNull();
        assertThat(item.priorityClass()).isNull();
        assertThat(item.requestOrigin()).isNull();
        assertThat(item.firstQueuedAt()).isNull();
        assertThat(item.queuedForSeconds()).isNull();
    }

    @Test
    void classifiesOnlyPersistedAndAdmittedExecutionStatesAsActive() {
        assertThat(state(ProjectBimLwSourceFormat.RVT, true, false, null, false, true))
            .isEqualTo(ProjectBimLwItemState.UNSUPPORTED);
        assertThat(state(ProjectBimLwSourceFormat.IFC, false, false, null, false, true))
            .isEqualTo(ProjectBimLwItemState.SOURCE_NOT_READY);
        assertThat(state(ProjectBimLwSourceFormat.IFC, true, true, null, false, false))
            .isEqualTo(ProjectBimLwItemState.READY);
        assertThat(state(ProjectBimLwSourceFormat.IFC, true, false, null, false, true))
            .isEqualTo(ProjectBimLwItemState.NOT_LIGHTWEIGHTED);
        assertThat(state(ProjectBimLwSourceFormat.IFC, true, false, "PENDING", false, true))
            .isEqualTo(ProjectBimLwItemState.QUEUE_PAUSED);
        assertThat(state(ProjectBimLwSourceFormat.IFC, true, false, "PENDING", true, true))
            .isEqualTo(ProjectBimLwItemState.QUEUED);
        assertThat(state(ProjectBimLwSourceFormat.IFC, true, false, "RUNNING", true, true))
            .isEqualTo(ProjectBimLwItemState.RUNNING);
        assertThat(state(ProjectBimLwSourceFormat.IFC, true, false, "FINAL_FAILED", true, true))
            .isEqualTo(ProjectBimLwItemState.FAILED);
    }

    @Test
    void dashboardReadsPersistedAttemptTelemetryWithoutStatusInference() {
        String source = readSource(DataHubBimLwV2ProjectDashboardReader.class);

        assertThat(source).contains(
            "attempt.detail_phase",
            "attempt.progress_basis_points",
            "attempt.progress_completed_units",
            "attempt.progress_total_units",
            "attempt.progress_loaded_bytes",
            "attempt.progress_total_bytes",
            "attempt.progress_updated_at"
        ).doesNotContain("active ? phase(effectiveJobStatus)")
            .doesNotContain("private static String phase(String status)");
    }

    private static ProjectBimLwItemState state(
        ProjectBimLwSourceFormat format,
        boolean exact,
        boolean ready,
        String jobStatus,
        boolean admitted,
        boolean submissionEnabled
    ) {
        return DataHubBimLwV2ProjectDashboardReader.state(
            format, exact, ready, jobStatus, admitted, submissionEnabled
        );
    }

    private static Map<String, Object> queuedRowWithoutFirstQueuedAt() {
        String checksum = "a".repeat(64);
        Map<String, Object> row = new HashMap<>();
        row.put("file_id", 18_496L);
        row.put("asset_uuid", "11111111-1111-4111-8111-111111111111");
        row.put("file_name", "legacy-requeued.ifc");
        row.put("file_kind", "MODEL");
        row.put("file_mime_type", "application/ifc");
        row.put("process_status", "PROCESSED");
        row.put("source_state", "SOURCE_ACTIVE");
        row.put("revision_id", 73_342L);
        row.put("revision_name", "legacy-requeued.ifc");
        row.put("revision_mime_type", "application/ifc");
        row.put("revision_status", "READY");
        row.put("revision_checksum", checksum);
        row.put("revision_size_bytes", 128L);
        row.put("revision_object_id", 61_965L);
        row.put("object_version_id", 11_459L);
        row.put("version_checksum", checksum);
        row.put("version_size_bytes", 128L);
        row.put("version_storage_state", "OBJECT_STORED");
        row.put("version_active", 1);
        row.put("storage_object_id", 11_459L);
        row.put("object_provider", "MINIO");
        row.put("object_checksum", checksum);
        row.put("object_size_bytes", 128L);
        row.put("object_storage_state", "OBJECT_STORED");
        row.put("model_id", 77L);
        row.put("job_id", 4L);
        row.put("job_status", "PENDING");
        row.put("priority_class", "AUTO_NORMAL");
        row.put("request_origin", "AUTO");
        row.put("queue_position", 1);
        row.put("admission_status", "APPROVED");
        row.put("cohort_status", "APPROVED");
        row.put("project_rollout_status", "ALLOWED");
        return row;
    }

    private static String readSource(Class<?> type) {
        try {
            return java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/",
                type.getName().replace('.', '/') + ".java"
            ));
        } catch (java.io.IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
