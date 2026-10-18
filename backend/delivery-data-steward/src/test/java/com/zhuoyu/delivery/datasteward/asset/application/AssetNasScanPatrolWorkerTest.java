package com.zhuoyu.delivery.datasteward.asset.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanTaskRepository;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.mockito.InOrder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

class AssetNasScanPatrolWorkerTest {

    @TempDir
    Path tempDir;

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void rotatesAcrossMappingsWhenOneMappingIsAllowedPerRun() {
        AssetPathMappingRepository mappingRepository = mock(AssetPathMappingRepository.class);
        AssetScanTaskRepository scanTaskRepository = mock(AssetScanTaskRepository.class);
        AssetApplicationService assetApplicationService = mock(AssetApplicationService.class);
        NotificationApplicationService notificationService = mock(NotificationApplicationService.class);
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        doReturn(List.of(99L)).when(jdbcTemplate).query(
            any(String.class), any(MapSqlParameterSource.class), any(RowMapper.class));

        List<PathMappingResponse> mappings = List.of(
            mapping(11L, 101L, tempDir.resolve("one")),
            mapping(12L, 102L, tempDir.resolve("two")),
            mapping(13L, 103L, tempDir.resolve("three"))
        );
        mappings.forEach(mapping -> mappingPath(mapping).toFile().mkdirs());

        Map<Long, Integer> attemptOrder = new HashMap<>();
        AtomicInteger sequence = new AtomicInteger();
        when(mappingRepository.listEnabledPatrolMappings(anyInt(), any(Instant.class), any(Instant.class)))
            .thenAnswer(invocation -> {
                List<PathMappingResponse> ordered = new ArrayList<>(mappings);
                ordered.sort(Comparator
                    .comparing((PathMappingResponse mapping) -> attemptOrder.containsKey(mapping.id()))
                    .thenComparingInt(mapping -> attemptOrder.getOrDefault(mapping.id(), Integer.MIN_VALUE))
                    .thenComparing(PathMappingResponse::id));
                return ordered;
            });
        doAnswer(invocation -> {
            attemptOrder.put(invocation.getArgument(0), sequence.getAndIncrement());
            return 1;
        }).when(mappingRepository).markPatrolAttempted(anyLong());
        when(scanTaskRepository.hasActiveOrRecentMappingScan(
            anyLong(), any(String.class), any(Instant.class), any(Instant.class)))
            .thenReturn(false);

        AssetNasScanPatrolWorker worker = new AssetNasScanPatrolWorker(
            mappingRepository, scanTaskRepository, assetApplicationService, notificationService, jdbcTemplate,
            mountedCoordinator());
        ReflectionTestUtils.setField(worker, "enabled", true);
        ReflectionTestUtils.setField(worker, "intervalMs", 3_600_000L);
        ReflectionTestUtils.setField(worker, "staleTaskTimeoutMs", 1_800_000L);
        ReflectionTestUtils.setField(worker, "maxMappingsPerRun", 1);

        worker.patrol();
        worker.patrol();
        worker.patrol();

        verify(assetApplicationService).createAndRunPatrolScan(99L, mappings.get(0));
        verify(assetApplicationService).createAndRunPatrolScan(99L, mappings.get(1));
        verify(assetApplicationService).createAndRunPatrolScan(99L, mappings.get(2));
        verify(scanTaskRepository, times(3)).recoverStaleActiveScans(any(Instant.class));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void startsReplacementForStalePatrolButSkipsFreshActivePatrol() {
        AssetPathMappingRepository mappingRepository = mock(AssetPathMappingRepository.class);
        AssetScanTaskRepository scanTaskRepository = mock(AssetScanTaskRepository.class);
        AssetApplicationService assetApplicationService = mock(AssetApplicationService.class);
        NotificationApplicationService notificationService = mock(NotificationApplicationService.class);
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        doReturn(List.of(99L)).when(jdbcTemplate).query(
            any(String.class), any(MapSqlParameterSource.class), any(RowMapper.class));

        PathMappingResponse mapping = mapping(21L, 503L, tempDir.resolve("stale-fresh"));
        mappingPath(mapping).toFile().mkdirs();
        when(mappingRepository.listEnabledPatrolMappings(anyInt(), any(Instant.class), any(Instant.class)))
            .thenReturn(List.of(mapping));
        when(scanTaskRepository.recoverStaleActiveScans(any(Instant.class)))
            .thenReturn(1, 0);
        when(scanTaskRepository.hasActiveOrRecentMappingScan(
            anyLong(), any(String.class), any(Instant.class), any(Instant.class)))
            .thenReturn(false, true);

        AssetNasScanPatrolWorker worker = new AssetNasScanPatrolWorker(
            mappingRepository, scanTaskRepository, assetApplicationService, notificationService, jdbcTemplate,
            mountedCoordinator());
        ReflectionTestUtils.setField(worker, "enabled", true);
        ReflectionTestUtils.setField(worker, "intervalMs", 3_600_000L);
        ReflectionTestUtils.setField(worker, "staleTaskTimeoutMs", 1_800_000L);
        ReflectionTestUtils.setField(worker, "maxMappingsPerRun", 1);

        worker.patrol();
        worker.patrol();

        verify(assetApplicationService, times(1)).createAndRunPatrolScan(99L, mapping);
        verify(scanTaskRepository, times(2)).recoverStaleActiveScans(any(Instant.class));
        verify(scanTaskRepository, times(2)).hasActiveOrRecentMappingScan(
            anyLong(), any(String.class), any(Instant.class), any(Instant.class));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void prioritizesSecondStableObservationWithoutBlockingRegularDiscovery() {
        AssetPathMappingRepository mappingRepository = mock(AssetPathMappingRepository.class);
        AssetScanTaskRepository scanTaskRepository = mock(AssetScanTaskRepository.class);
        AssetApplicationService assetApplicationService = mock(AssetApplicationService.class);
        NotificationApplicationService notificationService = mock(NotificationApplicationService.class);
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        doReturn(List.of(99L)).when(jdbcTemplate).query(
            any(String.class), any(MapSqlParameterSource.class), any(RowMapper.class));

        PathMappingResponse regular = mapping(31L, 105L, tempDir.resolve("regular"));
        PathMappingResponse stabilityFollowUp = mapping(32L, 503L, tempDir.resolve("stability"));
        mappingPath(regular).toFile().mkdirs();
        mappingPath(stabilityFollowUp).toFile().mkdirs();
        when(mappingRepository.listStabilityFollowUpMappings(
            anyInt(), any(Instant.class), any(Instant.class), any(Instant.class)))
            .thenReturn(List.of(stabilityFollowUp));
        when(mappingRepository.listEnabledPatrolMappings(anyInt(), any(Instant.class), any(Instant.class)))
            .thenReturn(List.of(regular));
        when(scanTaskRepository.hasActiveOrRecentMappingScan(
            anyLong(), any(String.class), any(Instant.class), any(Instant.class)))
            .thenReturn(false);

        AssetNasScanPatrolWorker worker = new AssetNasScanPatrolWorker(
            mappingRepository, scanTaskRepository, assetApplicationService, notificationService, jdbcTemplate,
            mountedCoordinator());
        ReflectionTestUtils.setField(worker, "enabled", true);
        ReflectionTestUtils.setField(worker, "intervalMs", 3_600_000L);
        ReflectionTestUtils.setField(worker, "stabilityFollowUpDelayMs", 300_000L);
        ReflectionTestUtils.setField(worker, "staleTaskTimeoutMs", 1_800_000L);
        ReflectionTestUtils.setField(worker, "maxMappingsPerRun", 1);

        worker.patrol();

        InOrder order = inOrder(assetApplicationService);
        order.verify(assetApplicationService).createAndRunPatrolScan(99L, stabilityFollowUp);
        order.verify(assetApplicationService).createAndRunPatrolScan(99L, regular);
    }

    @Test
    void blocksBeforeCreatingScansWhenNasCannotBeMounted() {
        AssetPathMappingRepository mappingRepository = mock(AssetPathMappingRepository.class);
        AssetScanTaskRepository scanTaskRepository = mock(AssetScanTaskRepository.class);
        AssetApplicationService assetApplicationService = mock(AssetApplicationService.class);
        NotificationApplicationService notificationService = mock(NotificationApplicationService.class);
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        NasAutoMountCoordinator coordinator = mock(NasAutoMountCoordinator.class);
        when(coordinator.ensureMounted(any())).thenReturn(
            new NasAutoMountCoordinator.MountResult(false, true, "NAS_MOUNT_FAILED"));

        AssetNasScanPatrolWorker worker = new AssetNasScanPatrolWorker(
            mappingRepository, scanTaskRepository, assetApplicationService, notificationService, jdbcTemplate,
            coordinator);
        ReflectionTestUtils.setField(worker, "enabled", true);

        worker.patrol();

        verify(assetApplicationService, times(0)).createAndRunPatrolScan(anyLong(), any());
        verify(notificationService).notifySuperAdmins(
            org.mockito.ArgumentMatchers.eq("NAS_MOUNT_UNAVAILABLE"),
            org.mockito.ArgumentMatchers.eq("NAS_MOUNT_UNAVAILABLE"),
            org.mockito.ArgumentMatchers.eq("CRITICAL"),
            org.mockito.ArgumentMatchers.eq("NAS 无法连接"),
            any(String.class), any(String.class), any(String.class), any(String.class),
            any(String.class), any(String.class));
    }

    private NasAutoMountCoordinator mountedCoordinator() {
        NasAutoMountCoordinator coordinator = mock(NasAutoMountCoordinator.class);
        when(coordinator.ensureMounted(any())).thenReturn(
            new NasAutoMountCoordinator.MountResult(true, false, "NAS_ALREADY_MOUNTED"));
        return coordinator;
    }

    private PathMappingResponse mapping(Long id, Long projectId, Path path) {
        return new PathMappingResponse(
            id, projectId, "P" + projectId, "Project " + projectId,
            "NAS", path.toString(), "PREFIX", true, 0, null, Instant.EPOCH);
    }

    private Path mappingPath(PathMappingResponse mapping) {
        return Path.of(mapping.nasPath());
    }
}
