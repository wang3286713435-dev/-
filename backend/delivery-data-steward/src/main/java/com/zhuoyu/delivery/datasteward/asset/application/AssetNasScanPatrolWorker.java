package com.zhuoyu.delivery.datasteward.asset.application;

import com.zhuoyu.delivery.datasteward.maintenance.FileWork;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;

import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetScanTaskRepository;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("!main-directory-v82-candidate")
@FileWork(FileWorkGate.Kind.NAS_SCAN)
public class AssetNasScanPatrolWorker {

    private static final Logger log = LoggerFactory.getLogger(AssetNasScanPatrolWorker.class);
    private static final String NAS_MOUNT_NOTIFICATION_CODE = "NAS_MOUNT_UNAVAILABLE";

    private final AssetPathMappingRepository pathMappingRepository;
    private final AssetScanTaskRepository scanTaskRepository;
    private final AssetApplicationService assetApplicationService;
    private final NotificationApplicationService notificationApplicationService;
    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final NasAutoMountCoordinator nasAutoMountCoordinator;
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Value("${delivery.asset.nas-scan-patrol.enabled:true}")
    private boolean enabled;

    @Value("${delivery.asset.nas-scan-patrol.interval-ms:900000}")
    private long intervalMs;

    @Value("${delivery.asset.nas-scan-patrol.stale-task-timeout-ms:1800000}")
    private long staleTaskTimeoutMs;

    @Value("${delivery.asset.nas-scan-patrol.max-mappings-per-run:10}")
    private int maxMappingsPerRun;

    @Value("${delivery.asset.nas-scan-patrol.stability-follow-up-delay-ms:300000}")
    private long stabilityFollowUpDelayMs;

    @Value("${delivery.asset.nas-scan-patrol.max-stability-follow-ups-per-run:1}")
    private int maxStabilityFollowUpsPerRun;

    public AssetNasScanPatrolWorker(
        AssetPathMappingRepository pathMappingRepository,
        AssetScanTaskRepository scanTaskRepository,
        AssetApplicationService assetApplicationService,
        NotificationApplicationService notificationApplicationService,
        NamedParameterJdbcTemplate jdbcTemplate,
        NasAutoMountCoordinator nasAutoMountCoordinator
    ) {
        this.pathMappingRepository = pathMappingRepository;
        this.scanTaskRepository = scanTaskRepository;
        this.assetApplicationService = assetApplicationService;
        this.notificationApplicationService = notificationApplicationService;
        this.jdbcTemplate = jdbcTemplate;
        this.nasAutoMountCoordinator = nasAutoMountCoordinator;
    }

    @Scheduled(
        initialDelayString = "${delivery.asset.nas-scan-patrol.initial-delay-ms:300000}",
        fixedDelayString = "${delivery.asset.nas-scan-patrol.interval-ms:900000}"
    )
    public void patrol() {
        if (!enabled) {
            return;
        }
        if (!running.compareAndSet(false, true)) {
            log.info("NAS scan patrol is still running; skip this tick");
            return;
        }
        try {
            List<PathMappingResponse> enabledMappings = pathMappingRepository.list(null, true);
            NasAutoMountCoordinator.MountResult mountResult = nasAutoMountCoordinator.ensureMounted(enabledMappings);
            if (!mountResult.reachable()) {
                log.warn("NAS scan patrol blocked because mount recovery outcome={}", mountResult.outcomeCode());
                notifyNasUnavailable();
                return;
            }

            Optional<Long> systemUserId = findSystemUserId();
            if (systemUserId.isEmpty()) {
                log.warn("NAS scan patrol skipped because no active admin system user was found");
                return;
            }

            int hardLimit = Math.max(1, Math.min(maxMappingsPerRun, 50));
            int stabilityLimit = Math.max(1, Math.min(maxStabilityFollowUpsPerRun, 10));
            int candidateLimit = Math.min(200, Math.max(hardLimit * 4, hardLimit));
            Instant now = Instant.now();
            Instant cutoff = now.minusMillis(Math.max(intervalMs, 60_000L));
            Instant stabilityCutoff = now.minusMillis(Math.max(stabilityFollowUpDelayMs, 60_000L));
            Instant staleCutoff = now.minusMillis(Math.max(staleTaskTimeoutMs, 60_000L));
            int recovered = scanTaskRepository.recoverStaleActiveScans(staleCutoff);
            if (recovered > 0) {
                log.warn("NAS scan patrol recovered {} stale scan task(s)", recovered);
            }
            Set<Long> attemptedMappingIds = new HashSet<>();
            List<PathMappingResponse> stabilityCandidates = pathMappingRepository.listStabilityFollowUpMappings(
                stabilityLimit * 4, stabilityCutoff, stabilityCutoff, staleCutoff);
            PatrolRunResult stabilityResult = runCandidates(
                stabilityCandidates, stabilityLimit, systemUserId.get(), stabilityCutoff, staleCutoff,
                attemptedMappingIds);
            List<PathMappingResponse> candidates = pathMappingRepository.listEnabledPatrolMappings(
                candidateLimit, cutoff, staleCutoff);
            PatrolRunResult regularResult = runCandidates(
                candidates, hardLimit, systemUserId.get(), cutoff, staleCutoff, attemptedMappingIds);

            int started = stabilityResult.started() + regularResult.started();
            int unreachable = stabilityResult.unreachable() + regularResult.unreachable();
            if (started > 0) {
                log.info("NAS scan patrol started {} scan task(s), including {} stability follow-up(s)",
                    started, stabilityResult.started());
            }
            if (unreachable > 0) {
                notifyNasUnavailable();
            } else {
                notificationApplicationService.resolveSuperAdminNotifications(NAS_MOUNT_NOTIFICATION_CODE);
            }
        } finally {
            running.set(false);
        }
    }

    private PatrolRunResult runCandidates(
        List<PathMappingResponse> candidates,
        int limit,
        Long systemUserId,
        Instant recentCutoff,
        Instant staleCutoff,
        Set<Long> attemptedMappingIds
    ) {
        int started = 0;
        int unreachable = 0;
        for (PathMappingResponse mapping : candidates == null ? List.<PathMappingResponse>of() : candidates) {
            if (started >= limit) {
                break;
            }
            if (mapping.id() == null || !attemptedMappingIds.add(mapping.id())) {
                continue;
            }
            if (mapping.projectId() == null || mapping.nasPath() == null || mapping.nasPath().isBlank()) {
                continue;
            }
            pathMappingRepository.markPatrolAttempted(mapping.id());
            if (!isReachableDirectory(mapping.nasPath())) {
                unreachable++;
                log.warn("NAS scan patrol skipped unreachable mapping for projectId={} mappingId={}",
                    mapping.projectId(), mapping.id());
                continue;
            }
            if (scanTaskRepository.hasActiveOrRecentMappingScan(
                mapping.projectId(), mapping.nasPath(), recentCutoff, staleCutoff)) {
                continue;
            }
            try {
                assetApplicationService.createAndRunPatrolScan(systemUserId, mapping);
                pathMappingRepository.markPatrolCompleted(mapping.id());
                started++;
            } catch (Exception exception) {
                log.warn("NAS scan patrol failed for projectId={} mappingId={}: {}",
                    mapping.projectId(), mapping.id(), exception.getMessage());
            }
        }
        return new PatrolRunResult(started, unreachable);
    }

    private Optional<Long> findSystemUserId() {
        List<Long> ids = jdbcTemplate.query("""
            SELECT DISTINCT employee.id
            FROM core_users employee
            JOIN core_user_system_roles assignment
              ON assignment.user_id = employee.id
             AND assignment.deleted = 0
            JOIN core_system_roles role
              ON role.id = assignment.system_role_id
             AND role.code = 'SUPER_ADMIN'
             AND role.deleted = 0
            WHERE employee.deleted = 0
              AND employee.status = 'ACTIVE'
            ORDER BY employee.id
            LIMIT 1
            """, new MapSqlParameterSource(), (rs, rowNum) -> rs.getLong("id"));
        return ids.stream().findFirst();
    }

    private void notifyNasUnavailable() {
        notificationApplicationService.notifySuperAdmins(
            NAS_MOUNT_NOTIFICATION_CODE,
            "NAS_MOUNT_UNAVAILABLE",
            "CRITICAL",
            "NAS 无法连接",
            "平台未能自动恢复 NAS 连接，对象化和巡检已安全阻断。请检查共享盘凭据、网络或路径映射。",
            "data-steward",
            "NAS_LEDGER",
            "mount",
            "查看对象存储",
            "/data-steward/file-service"
        );
    }

    private boolean isReachableDirectory(String rawPath) {
        try {
            return Files.isDirectory(Path.of(rawPath));
        } catch (InvalidPathException | SecurityException exception) {
            return false;
        }
    }

    private record PatrolRunResult(int started, int unreachable) {
    }
}
