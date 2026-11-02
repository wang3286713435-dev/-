package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.DynamicNasSourceBindingService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanCandidateRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.NasSourceStateRepository;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.support.TransactionTemplate;

class StorageHighConfidenceSourceGovernanceApplicationServiceTest {

    private static final Long PROJECT_ID = 11L;
    private static final Long MAPPING_ID = 21L;
    private static final Long ITEM_ID = 41L;
    private static final long ITEM_VERSION = 7L;
    private static final String CANDIDATE_IDENTITY = "c".repeat(64);

    @TempDir
    Path mappingRoot;

    private NamedParameterJdbcTemplate jdbcTemplate;
    private AuditLogApplicationService auditLogApplicationService;
    private BimAssetRepository bimAssetRepository;
    private AssetScanCandidateRepository scanCandidateRepository;
    private DynamicNasSourceBindingService dynamicNasSourceBindingService;
    private NasSourceStateRepository nasSourceStateRepository;
    private StorageHighConfidenceSourceGovernanceApplicationService service;
    private Path observedPath;
    private long observedSize;
    private long observedMtime;
    private String observedChecksum;
    private String observedPathDigest;
    private final List<SqlParameterSource> updateParameters = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        mappingRoot = mappingRoot.toRealPath();
        observedPath = mappingRoot.resolve("moved-model.rvt");
        Files.writeString(observedPath, "full-sha-evidence", StandardCharsets.UTF_8);
        observedSize = Files.size(observedPath);
        observedMtime = Files.getLastModifiedTime(observedPath).toMillis();
        observedChecksum = sha256(Files.readAllBytes(observedPath));
        observedPathDigest = sha256(
            observedPath.toAbsolutePath().normalize().toString()
                .getBytes(StandardCharsets.UTF_8));

        jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        auditLogApplicationService = mock(AuditLogApplicationService.class);
        bimAssetRepository = mock(BimAssetRepository.class);
        scanCandidateRepository = mock(AssetScanCandidateRepository.class);
        dynamicNasSourceBindingService = mock(DynamicNasSourceBindingService.class);
        nasSourceStateRepository = mock(NasSourceStateRepository.class);
        when(nasSourceStateRepository.recordObjectificationScanObservation(
            anyLong(), anyLong(), anyLong(), anyLong(), anyLong(), eq(true), eq(true)
        )).thenReturn(1);
        when(nasSourceStateRepository.confirmObjectificationScanEvidence(anyLong()))
            .thenReturn(1);
        stubQueries();
        when(jdbcTemplate.update(anyString(), any(SqlParameterSource.class)))
            .thenAnswer(invocation -> {
                updateParameters.add(invocation.getArgument(1));
                return 1;
            });
        when(jdbcTemplate.update(
            anyString(),
            any(SqlParameterSource.class),
            any(KeyHolder.class)
        )).thenAnswer(invocation -> {
            KeyHolder keyHolder = invocation.getArgument(2);
            keyHolder.getKeyList().add(Map.of("id", 81L));
            return 1;
        });
        service = new StorageHighConfidenceSourceGovernanceApplicationService(
            jdbcTemplate,
            auditLogApplicationService,
            new ObjectMapper(),
            mock(TransactionTemplate.class),
            bimAssetRepository,
            scanCandidateRepository,
            dynamicNasSourceBindingService,
            nasSourceStateRepository,
            false,
            1024L,
            2048L,
            1024L,
            2048L,
            "");
        org.springframework.test.util.ReflectionTestUtils.setField(service, "executionFence",
            mock(com.zhuoyu.delivery.datasteward.nas.initialization.NasLegacyExecutionFence.class));
        when(jdbcTemplate.queryForList(anyString(), any(Map.class), eq(Long.class))).thenReturn(List.of(PROJECT_ID));
    }

    @Test
    void manualAmbiguousRelocationAppliesSelectedCandidateWithStrictEvidence() {
        String selectedCandidateId = service.opaqueCandidateId(PROJECT_ID, 52L);

        var result = service.applyRelocation(
            ITEM_ID,
            ITEM_VERSION,
            selectedCandidateId,
            7L,
            "项目管理员选择业务候选",
            false);

        assertThat(result.action()).isEqualTo("CONFIRM_RELOCATION");
        assertThat(updateParameters.stream()
            .filter(parameters -> parameters.hasValue("bindingId"))
            .map(parameters -> parameters.getValue("bindingId")))
            .contains(52L);
        assertExecutionSnapshotsDoNotContainRawPath();
        assertThat(updateParameters.stream()
            .filter(parameters -> parameters.hasValue("storageUri"))
            .map(parameters -> parameters.getValue("storageUri")))
            .contains("nas-source://" + observedPathDigest);
        assertThat(updateParameters.stream()
            .filter(parameters -> parameters.hasValue("fileId"))
            .map(parameters -> parameters.getValue("fileId")))
            .contains(152L);
        verify(bimAssetRepository, never()).insertIndependentFileAssetIfAbsent(
            anyLong(), anyString(), anyString(), anyLong(), anyString(),
            anyString(), anyString(), anyString(), any(), anyString(),
            anyString(), anyString(), anyLong());
        verify(auditLogApplicationService).record(
            eq(PROJECT_ID),
            eq("data-steward"),
            eq("storage.file-source-governance.relocation.confirm"),
            eq("FILE_SOURCE_GOVERNANCE_ITEM"),
            anyString(),
            eq(7L),
            any());
    }

    @Test
    void independentCopyCreatesDistinctLedgerAndBindingBeforeResolving() {
        FileAssetResponse file = mock(FileAssetResponse.class);
        String assetUuid = "00000000-0000-0000-0000-000000000091";
        when(file.assetUuid()).thenReturn(assetUuid);
        when(bimAssetRepository.insertIndependentFileAssetIfAbsent(
            anyLong(), anyString(), anyString(), anyLong(), anyString(),
            anyString(), anyString(), anyString(), any(), anyString(),
            anyString(), anyString(), anyLong()
        )).thenReturn(Optional.of(91L));
        when(bimAssetRepository.getFileByIdPlain(91L)).thenReturn(Optional.of(file));
        when(dynamicNasSourceBindingService.bindNew(
            anyLong(), anyString(), any(), any(), anyLong(), anyLong(), any(), anyLong()
        )).thenReturn(new DynamicNasSourceBindingService.Observation(
            "NEW_BOUND",
            91L,
            assetUuid,
            observedPathDigest,
            "f".repeat(64),
            "q".repeat(64),
            observedChecksum,
            2,
            "NEW_CONTENT_READY"));

        var result = service.applyIndependentCopy(
            ITEM_ID,
            ITEM_VERSION,
            null,
            7L,
            "确认是独立业务副本");

        assertThat(result.action()).isEqualTo("MARK_INDEPENDENT_COPY");
        ArgumentCaptor<String> storageUri = ArgumentCaptor.forClass(String.class);
        verify(bimAssetRepository).insertIndependentFileAssetIfAbsent(
            eq(PROJECT_ID),
            eq("moved-model.rvt"),
            eq("MODEL"),
            eq(observedSize),
            storageUri.capture(),
            eq("NAS"),
            eq(observedPathDigest),
            eq(observedPathDigest),
            eq("BIM"),
            eq("V2"),
            eq("NAS_SCAN_INDEPENDENT_COPY"),
            eq("HIGH"),
            eq(7L));
        assertThat(storageUri.getValue())
            .isEqualTo("nas-source://" + observedPathDigest);
        verify(dynamicNasSourceBindingService).bindNew(
            eq(91L),
            eq(assetUuid),
            any(),
            eq(observedPath),
            eq(observedSize),
            eq(observedMtime),
            any(),
            eq(7L));
        verify(nasSourceStateRepository).recordObjectificationScanObservation(
            eq(32L),
            eq(91L),
            eq(PROJECT_ID),
            eq(observedSize),
            eq(observedMtime),
            eq(true),
            eq(true));
        assertThat(updateParameters.stream()
            .filter(parameters -> parameters.hasValue("disposition")))
            .anySatisfy(parameters -> {
                assertThat(parameters.getValue("disposition"))
                    .isEqualTo("INDEPENDENT_COPY_ESTABLISHED");
                assertThat(parameters.getValue("status")).isEqualTo("RESOLVED");
            });
        assertThat(updateParameters).allSatisfy(parameters -> {
            for (String parameterName : parameters.getParameterNames()) {
                Object value = parameters.getValue(parameterName);
                if (value instanceof String text) {
                    assertThat(text).doesNotContain(observedPath.toString());
                }
            }
        });
        assertExecutionSnapshotsDoNotContainRawPath();
    }

    private void assertExecutionSnapshotsDoNotContainRawPath() {
        assertThat(updateParameters).allSatisfy(parameters -> {
            for (String parameterName : parameters.getParameterNames()) {
                if (!parameterName.toLowerCase().contains("snapshot")) {
                    continue;
                }
                Object value = parameters.getValue(parameterName);
                if (value instanceof String text) {
                    assertThat(text)
                        .doesNotContain(observedPath.toString())
                        .doesNotContain(mappingRoot.toString());
                }
            }
        });
    }

    private void stubQueries() throws Exception {
        ResultSet item = governanceItem();
        ResultSet firstObservation = stableObservation(32L, 72L);
        ResultSet secondObservation = stableObservation(31L, 71L);
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            SqlParameterSource parameters = invocation.getArgument(1);
            RowMapper<?> mapper = invocation.getArgument(2);
            if (sql.contains("FROM data_file_source_governance_items")
                && sql.contains("FOR UPDATE")) {
                return List.of(mapper.mapRow(item, 0));
            }
            if (sql.contains("FROM data_file_source_bindings binding")
                && sql.contains("file.process_status")) {
                Long bindingId = (Long) parameters.getValue("bindingId");
                return List.of(mapper.mapRow(sourceBinding(bindingId), 0));
            }
            if (sql.contains("FROM data_asset_project_path_mappings")) {
                ResultSet root = mock(ResultSet.class);
                when(root.getString("nas_path")).thenReturn(mappingRoot.toString());
                return List.of(mapper.mapRow(root, 0));
            }
            if (sql.contains("FROM data_file_source_governance_observations")) {
                return List.of(
                    mapper.mapRow(firstObservation, 0),
                    mapper.mapRow(secondObservation, 1));
            }
            return List.of();
        });
        when(jdbcTemplate.queryForObject(
            anyString(),
            any(SqlParameterSource.class),
            eq(Integer.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            return sql.contains("SELECT (") ? 0 : 1;
        });
    }

    private ResultSet governanceItem() throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(ITEM_ID);
        when(resultSet.getLong("project_id")).thenReturn(PROJECT_ID);
        when(resultSet.getObject("mapping_id", Long.class)).thenReturn(MAPPING_ID);
        when(resultSet.getObject("binding_id", Long.class)).thenReturn(null);
        when(resultSet.getString("observed_path_digest")).thenReturn(observedPathDigest);
        when(resultSet.getString("candidate_identity_hash"))
            .thenReturn(CANDIDATE_IDENTITY);
        when(resultSet.getString("evidence_kind")).thenReturn("AMBIGUOUS_CHECKSUM");
        when(resultSet.getString("candidate_binding_ids_json")).thenReturn("[51,52]");
        when(resultSet.getLong("observed_size_bytes")).thenReturn(observedSize);
        when(resultSet.getLong("observed_mtime_millis")).thenReturn(observedMtime);
        when(resultSet.getString("observed_quick_fingerprint")).thenReturn("q".repeat(64));
        when(resultSet.getString("observed_checksum")).thenReturn(observedChecksum);
        when(resultSet.getString("governance_status")).thenReturn("PENDING");
        when(resultSet.getString("evidence_hash")).thenReturn("e".repeat(64));
        when(resultSet.getString("rule_version")).thenReturn("M3Y5A2-D1-R1");
        when(resultSet.getString("aggregation_key")).thenReturn("a".repeat(64));
        when(resultSet.getString("disposition")).thenReturn("MANUAL_APPLY_ELIGIBLE");
        when(resultSet.getString("confidence")).thenReturn("HIGH");
        when(resultSet.getInt("stable_observation_count")).thenReturn(2);
        when(resultSet.getLong("row_version")).thenReturn(ITEM_VERSION);
        return resultSet;
    }

    private ResultSet stableObservation(Long scanTaskId, Long scanCandidateId)
        throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("project_id")).thenReturn(PROJECT_ID);
        when(resultSet.getLong("scan_task_id")).thenReturn(scanTaskId);
        when(resultSet.getString("candidate_identity_hash"))
            .thenReturn(CANDIDATE_IDENTITY);
        when(resultSet.getString("observed_path_digest")).thenReturn(observedPathDigest);
        when(resultSet.getLong("observed_size_bytes")).thenReturn(observedSize);
        when(resultSet.getLong("observed_mtime_millis")).thenReturn(observedMtime);
        when(resultSet.getString("full_checksum")).thenReturn(observedChecksum);
        when(resultSet.getTimestamp("observed_at")).thenReturn(Timestamp.from(
            Instant.parse("2026-07-25T03:00:00Z").plusSeconds(scanTaskId)));
        when(resultSet.getLong("scan_candidate_id")).thenReturn(scanCandidateId);
        when(resultSet.getString("raw_path")).thenReturn(observedPath.toString());
        when(resultSet.getString("file_name")).thenReturn("moved-model.rvt");
        when(resultSet.getString("detected_file_kind")).thenReturn("MODEL");
        when(resultSet.getString("detected_discipline")).thenReturn("BIM");
        when(resultSet.getString("detected_version_no")).thenReturn("V2");
        when(resultSet.getString("scan_status")).thenReturn("SUCCEEDED");
        when(resultSet.getInt("recursive")).thenReturn(1);
        when(resultSet.getInt("cancel_requested")).thenReturn(0);
        when(resultSet.getInt("failed_count")).thenReturn(0);
        when(resultSet.getString("source_state_gate_applied")).thenReturn("true");
        return resultSet;
    }

    private ResultSet sourceBinding(Long bindingId) throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(bindingId);
        when(resultSet.getLong("file_id")).thenReturn(bindingId + 100L);
        when(resultSet.getString("asset_uuid"))
            .thenReturn("00000000-0000-0000-0000-" + String.format("%012d", bindingId));
        when(resultSet.getLong("project_id")).thenReturn(PROJECT_ID);
        when(resultSet.getObject("mapping_id", Long.class)).thenReturn(MAPPING_ID);
        Path missing = mappingRoot.resolve("missing-" + bindingId + ".rvt");
        when(resultSet.getString("source_locator")).thenReturn(missing.toString());
        when(resultSet.getString("source_path_digest"))
            .thenReturn(sha256(missing.toString().getBytes(StandardCharsets.UTF_8)));
        when(resultSet.getLong("size_bytes")).thenReturn(observedSize);
        when(resultSet.getLong("source_mtime_millis")).thenReturn(1L);
        when(resultSet.getString("checksum")).thenReturn(observedChecksum);
        when(resultSet.getString("source_state")).thenReturn("SOURCE_MISSING_CONFIRMED");
        when(resultSet.getLong("row_version")).thenReturn(3L);
        when(resultSet.getString("process_status")).thenReturn("PROCESSED");
        when(resultSet.getString("mapping_root")).thenReturn(mappingRoot.toString());
        return resultSet;
    }

    private String sha256(byte[] value) throws Exception {
        return HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(value));
    }
}
