package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationDtos.MappingScanStatus;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationDtos.OverviewResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationDtos.ProjectResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationDtos.ProjectSummary;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationDtos.ReferenceCounts;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationDtos.RelocationCandidate;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class StorageReconciliationApplicationService {

    private static final String REPORT_CODE = "M3Y-1";
    private static final String SOURCE_STATE_GATE_VERSION = "M3Y1_F1";
    private static final String SUPER_ADMIN_USERNAME = "admin";
    private static final int CANDIDATE_SAMPLE_LIMIT = 100;
    private static final List<String> SOURCE_STATES = List.of(
        "SOURCE_ACTIVE",
        "SOURCE_UNREADABLE",
        "SOURCE_MISSING_PENDING",
        "SOURCE_MISSING_CONFIRMED",
        "SOURCE_RELOCATED_CANDIDATE",
        "SOURCE_RETIRED"
    );

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final AssetPathMappingRepository pathMappingRepository;

    public StorageReconciliationApplicationService(
        NamedParameterJdbcTemplate jdbcTemplate,
        AssetPathMappingRepository pathMappingRepository
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.pathMappingRepository = pathMappingRepository;
    }

    public OverviewResponse overview(Long userId) {
        requireSuperAdmin(userId);
        List<LedgerSummary> rows = jdbcTemplate.query("""
            SELECT p.id AS project_id,
                   p.code AS project_code,
                   p.name AS project_name,
                   COUNT(f.id) AS total_count,
                   SUM(CASE WHEN f.id IS NOT NULL
                       AND UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       THEN 1 ELSE 0 END) AS nas_source_count,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'OBJECT_STORAGE'
                       THEN 1 ELSE 0 END) AS object_storage_native_count,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'METADATA'
                       OR UPPER(COALESCE(f.source_type, '')) = 'METADATA'
                       THEN 1 ELSE 0 END) AS metadata_only_count,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       AND f.source_state = 'SOURCE_ACTIVE' THEN 1 ELSE 0 END) AS source_active,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       AND f.source_state = 'SOURCE_UNREADABLE' THEN 1 ELSE 0 END) AS source_unreadable,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       AND f.source_state = 'SOURCE_MISSING_PENDING' THEN 1 ELSE 0 END) AS source_missing_pending,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       AND f.source_state = 'SOURCE_MISSING_CONFIRMED' THEN 1 ELSE 0 END) AS source_missing_confirmed,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       AND f.source_state = 'SOURCE_RELOCATED_CANDIDATE' THEN 1 ELSE 0 END) AS source_relocated_candidate,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       AND f.source_state = 'SOURCE_RETIRED' THEN 1 ELSE 0 END) AS source_retired,
                   SUM(CASE WHEN f.id IS NOT NULL AND EXISTS (
                       SELECT 1
                       FROM data_file_object_versions version
                       WHERE version.file_id = f.id
                         AND version.active = 1
                         AND version.deleted = 0
                         AND version.storage_state = 'OBJECT_STORED'
                   ) THEN 1 ELSE 0 END) AS objectified_count,
                   SUM(CASE WHEN f.id IS NOT NULL
                       AND UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       AND EXISTS (
                           SELECT 1
                           FROM data_file_object_versions version
                           WHERE version.file_id = f.id
                             AND version.active = 1
                             AND version.deleted = 0
                             AND version.storage_state = 'OBJECT_STORED'
                       ) THEN 1 ELSE 0 END) AS nas_objectified_count
            FROM core_projects p
            LEFT JOIN data_file_resources f ON f.project_id = p.id AND f.deleted = 0
            WHERE p.deleted = 0
            GROUP BY p.id, p.code, p.name
            ORDER BY p.id
            """, new MapSqlParameterSource(), StorageReconciliationApplicationService::mapLedgerSummary);

        long total = rows.stream().mapToLong(LedgerSummary::totalCount).sum();
        long nasSource = rows.stream().mapToLong(LedgerSummary::nasSourceCount).sum();
        long nonNasExcluded = rows.stream().mapToLong(LedgerSummary::nonNasExcludedCount).sum();
        long objectStorageNative = rows.stream().mapToLong(LedgerSummary::objectStorageNativeCount).sum();
        long metadataOnly = rows.stream().mapToLong(LedgerSummary::metadataOnlyCount).sum();
        long readable = rows.stream().mapToLong(row -> row.sourceStates().get("SOURCE_ACTIVE")).sum();
        long objectified = rows.stream().mapToLong(LedgerSummary::objectifiedCount).sum();
        Map<String, Long> stateTotals = emptySourceStateCounts();
        for (LedgerSummary row : rows) {
            SOURCE_STATES.forEach(state -> stateTotals.merge(state, row.sourceStates().get(state), Long::sum));
        }
        List<ProjectSummary> projects = rows.stream()
            .map(row -> new ProjectSummary(
                row.projectId(), row.projectCode(), row.projectName(), row.totalCount(),
                row.nasSourceCount(), row.nonNasExcludedCount(), row.objectStorageNativeCount(),
                row.metadataOnlyCount(),
                row.sourceStates().get("SOURCE_ACTIVE"), row.objectifiedCount(),
                Math.max(0, row.nasSourceCount() - row.nasObjectifiedCount()), row.sourceStates(),
                missingCount(row.sourceStates()), row.sourceStates().get("SOURCE_RELOCATED_CANDIDATE")
            ))
            .toList();
        return new OverviewResponse(
            true, REPORT_CODE, projects.size(), total, nasSource, nonNasExcluded,
            objectStorageNative, metadataOnly, readable, objectified,
            Math.max(0, nasSource - rows.stream().mapToLong(LedgerSummary::nasObjectifiedCount).sum()),
            stateTotals, missingCount(stateTotals),
            stateTotals.get("SOURCE_RELOCATED_CANDIDATE"), Instant.now(), projects
        );
    }

    public ProjectResponse project(Long userId, Long projectId) {
        requireSuperAdmin(userId);
        LedgerSummary summary = requireLedgerSummary(projectId);
        ReferenceCounts references = referenceCounts(projectId);
        MappingScanStatus scan = mappingScanStatus(projectId);
        Map<String, Long> states = summary.sourceStates();
        return new ProjectResponse(
            true, false, false, REPORT_CODE,
            summary.projectId(), summary.projectCode(), summary.projectName(),
            summary.totalCount(), summary.nasSourceCount(), summary.nonNasExcludedCount(),
            summary.objectStorageNativeCount(), summary.metadataOnlyCount(),
            states.get("SOURCE_ACTIVE"), summary.objectifiedCount(),
            Math.max(0, summary.nasSourceCount() - summary.nasObjectifiedCount()),
            states, emptySourceStateCounts(),
            missingCount(states), states.get("SOURCE_RELOCATED_CANDIDATE"), 0, 0,
            references, scan, false, Instant.now(), List.of()
        );
    }

    public ProjectResponse dryRun(Long userId, Long projectId) {
        requireSuperAdmin(userId);
        GovernanceEvidence evidence = governanceEvidence(projectId);
        List<RelocationCandidate> candidates = evidence.items().stream()
            .limit(CANDIDATE_SAMPLE_LIMIT)
            .map(item -> new RelocationCandidate(
                item.sourceFileId(), item.sourceAssetUuid(), item.sourceFileName(), item.sourceSizeBytes(),
                item.observedSourceState(), relocationStatus(item.matchStatus()), item.candidateFileIds(),
                item.sourcePathHint(), item.sourcePathDigest()
            ))
            .toList();
        return new ProjectResponse(
            true, true, false, REPORT_CODE,
            evidence.projectId(), evidence.projectCode(), evidence.projectName(),
            evidence.totalCount(), evidence.nasSourceCount(), evidence.nonNasExcludedCount(),
            evidence.objectStorageNativeCount(), evidence.metadataOnlyCount(),
            evidence.currentReadableCount(), evidence.objectifiedCount(), evidence.nasOnlyCount(),
            evidence.sourceStateCounts(), evidence.observedSourceStateCounts(),
            evidence.missingCandidateCount(), evidence.uniqueCandidateCount(),
            evidence.ambiguousCandidateCount(), evidence.noMatchCount(), evidence.references(),
            evidence.scan(), evidence.m3y2Eligible(), Instant.now(), candidates
        );
    }

    GovernanceEvidence governanceEvidence(Long projectId) {
        LedgerSummary summary = requireLedgerSummary(projectId);
        List<PathMappingResponse> mappings = pathMappingRepository.list(projectId, true);
        List<LedgerFile> files = loadLedgerFiles(projectId);
        List<LedgerFile> nasFiles = files.stream().filter(this::isNasSource).toList();
        long nonNasExcludedCount = files.size() - nasFiles.size();
        long objectStorageNativeCount = files.stream().filter(this::isObjectStorageNative).count();
        long metadataOnlyCount = files.stream().filter(this::isMetadataOnly).count();

        List<LedgerFile> readableFiles = new ArrayList<>();
        List<ObservedFile> unavailableFiles = new ArrayList<>();
        Map<String, Long> observedStates = emptySourceStateCounts();
        for (LedgerFile file : nasFiles) {
            SourceObservation observation = observe(file);
            observedStates.merge(observation.state(), 1L, Long::sum);
            if (observation.readable()) {
                readableFiles.add(file);
            } else {
                unavailableFiles.add(new ObservedFile(file, observation.state()));
            }
        }

        Map<String, List<LedgerFile>> readableByIdentity = readableFiles.stream()
            .collect(Collectors.groupingBy(this::identityKey));
        Map<Long, ReferenceCounts> referencesByFile = referenceCountsByFile(projectId);
        long unique = 0;
        long ambiguous = 0;
        long noMatch = 0;
        long blocked = 0;
        List<GovernanceCandidateEvidence> candidates = new ArrayList<>();
        for (ObservedFile unavailable : unavailableFiles) {
            List<LedgerFile> matches = readableByIdentity.getOrDefault(identityKey(unavailable.file()), List.of())
                .stream()
                .filter(candidate -> !candidate.id().equals(unavailable.file().id()))
                .filter(candidate -> "SOURCE_ACTIVE".equals(candidate.sourceState()))
                .filter(candidate -> checksumCompatible(unavailable.file(), candidate))
                .sorted(Comparator.comparing(LedgerFile::id))
                .toList();
            String matchStatus;
            if (matches.size() == 1) {
                unique++;
                matchStatus = "UNIQUE";
            } else if (matches.size() > 1) {
                ambiguous++;
                matchStatus = "AMBIGUOUS";
            } else {
                noMatch++;
                matchStatus = "NO_MATCH";
            }
            ReferenceCounts sourceReferences = referencesByFile.getOrDefault(
                unavailable.file().id(), new ReferenceCounts(0, 0, 0, 0, 0));
            if ("SOURCE_UNREADABLE".equals(unavailable.file().sourceState())
                || sourceReferences.anyReferenceCount() > 0) {
                blocked++;
            }
            candidates.add(toGovernanceCandidate(
                unavailable, matches, mappings, matchStatus, sourceReferences));
        }

        MappingScanStatus scan = mappingScanStatus(projectId);
        boolean eligible = "COMPLETE_SUCCESS".equals(scan.status())
            && scan.enabledMappingCount() > 0
            && scan.enabledMappingCount() == scan.sourceStateGateVerifiedMappingCount();
        String evidenceHash = batchEvidenceHash(projectId, scan, candidates);
        return new GovernanceEvidence(
            summary.projectId(), summary.projectCode(), summary.projectName(),
            files.size(), nasFiles.size(), nonNasExcludedCount, objectStorageNativeCount,
            metadataOnlyCount, readableFiles.size(), summary.objectifiedCount(),
            Math.max(0, nasFiles.size() - summary.nasObjectifiedCount()), summary.sourceStates(),
            observedStates, unavailableFiles.size(), unique, ambiguous, noMatch, blocked,
            referenceCounts(projectId), scan, eligible, evidenceHash, List.copyOf(candidates)
        );
    }

    private LedgerSummary requireLedgerSummary(Long projectId) {
        List<LedgerSummary> rows = jdbcTemplate.query("""
            SELECT p.id AS project_id,
                   p.code AS project_code,
                   p.name AS project_name,
                   COUNT(f.id) AS total_count,
                   SUM(CASE WHEN f.id IS NOT NULL
                       AND UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       THEN 1 ELSE 0 END) AS nas_source_count,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'OBJECT_STORAGE'
                       THEN 1 ELSE 0 END) AS object_storage_native_count,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'METADATA'
                       OR UPPER(COALESCE(f.source_type, '')) = 'METADATA'
                       THEN 1 ELSE 0 END) AS metadata_only_count,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       AND f.source_state = 'SOURCE_ACTIVE' THEN 1 ELSE 0 END) AS source_active,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       AND f.source_state = 'SOURCE_UNREADABLE' THEN 1 ELSE 0 END) AS source_unreadable,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       AND f.source_state = 'SOURCE_MISSING_PENDING' THEN 1 ELSE 0 END) AS source_missing_pending,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       AND f.source_state = 'SOURCE_MISSING_CONFIRMED' THEN 1 ELSE 0 END) AS source_missing_confirmed,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       AND f.source_state = 'SOURCE_RELOCATED_CANDIDATE' THEN 1 ELSE 0 END) AS source_relocated_candidate,
                   SUM(CASE WHEN UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       AND f.source_state = 'SOURCE_RETIRED' THEN 1 ELSE 0 END) AS source_retired,
                   SUM(CASE WHEN f.id IS NOT NULL AND EXISTS (
                       SELECT 1
                       FROM data_file_object_versions version
                       WHERE version.file_id = f.id
                         AND version.active = 1
                         AND version.deleted = 0
                         AND version.storage_state = 'OBJECT_STORED'
                   ) THEN 1 ELSE 0 END) AS objectified_count,
                   SUM(CASE WHEN f.id IS NOT NULL
                       AND UPPER(COALESCE(f.storage_provider, '')) = 'NAS'
                       AND UPPER(COALESCE(f.source_type, '')) <> 'METADATA'
                       AND EXISTS (
                           SELECT 1
                           FROM data_file_object_versions version
                           WHERE version.file_id = f.id
                             AND version.active = 1
                             AND version.deleted = 0
                             AND version.storage_state = 'OBJECT_STORED'
                       ) THEN 1 ELSE 0 END) AS nas_objectified_count
            FROM core_projects p
            LEFT JOIN data_file_resources f ON f.project_id = p.id AND f.deleted = 0
            WHERE p.id = :projectId AND p.deleted = 0
            GROUP BY p.id, p.code, p.name
            """, new MapSqlParameterSource("projectId", projectId),
            StorageReconciliationApplicationService::mapLedgerSummary);
        if (rows.isEmpty()) {
            throw new BusinessException("STORAGE_RECONCILIATION_PROJECT_NOT_FOUND", "项目不存在", HttpStatus.NOT_FOUND);
        }
        return rows.getFirst();
    }

    private List<LedgerFile> loadLedgerFiles(Long projectId) {
        return jdbcTemplate.query("""
            SELECT f.id, f.asset_uuid, f.original_name, f.size_bytes, f.checksum,
                   f.storage_provider, f.storage_key, f.storage_uri,
                   f.logical_path, f.source_path_digest, f.source_state, f.source_type
            FROM data_file_resources f
            WHERE f.project_id = :projectId
              AND f.deleted = 0
            ORDER BY f.id
            """, new MapSqlParameterSource("projectId", projectId),
            (rs, rowNum) -> new LedgerFile(
                rs.getLong("id"), rs.getString("asset_uuid"), rs.getString("original_name"),
                rs.getLong("size_bytes"), rs.getString("checksum"), rs.getString("storage_provider"),
                rs.getString("storage_key"), rs.getString("storage_uri"),
                rs.getString("logical_path"), rs.getString("source_path_digest"),
                rs.getString("source_state"), rs.getString("source_type")
            ));
    }

    private ReferenceCounts referenceCounts(Long projectId) {
        MapSqlParameterSource params = new MapSqlParameterSource("projectId", projectId);
        long ownership = count("""
            SELECT COUNT(DISTINCT assignment.file_id)
            FROM data_file_ownership_assignments assignment
            JOIN data_file_resources file ON file.id = assignment.file_id AND file.deleted = 0
            WHERE file.project_id = :projectId AND assignment.deleted = 0
            """, params);
        long delivery = count("""
            SELECT COUNT(DISTINCT binding.file_resource_id)
            FROM work_delivery_bindings binding
            JOIN data_file_resources file ON file.id = binding.file_resource_id AND file.deleted = 0
            WHERE file.project_id = :projectId AND binding.deleted = 0
            """, params);
        long models = count("""
            SELECT COUNT(DISTINCT model.model_file_id)
            FROM data_model_integrations model
            JOIN data_file_resources file ON file.id = model.model_file_id AND file.deleted = 0
            WHERE file.project_id = :projectId AND model.deleted = 0
            """, params);
        long versions = count("""
            SELECT COUNT(DISTINCT version.file_id)
            FROM data_file_object_versions version
            JOIN data_file_resources file ON file.id = version.file_id AND file.deleted = 0
            WHERE file.project_id = :projectId
              AND version.active = 1
              AND version.deleted = 0
            """, params);
        long any = count("""
            SELECT COUNT(DISTINCT referenced.file_id)
            FROM (
                SELECT assignment.file_id
                FROM data_file_ownership_assignments assignment
                WHERE assignment.project_id = :projectId AND assignment.deleted = 0
                UNION ALL
                SELECT binding.file_resource_id
                FROM work_delivery_bindings binding
                WHERE binding.project_id = :projectId AND binding.deleted = 0
                UNION ALL
                SELECT model.model_file_id
                FROM data_model_integrations model
                WHERE model.project_id = :projectId AND model.deleted = 0
                UNION ALL
                SELECT version.file_id
                FROM data_file_object_versions version
                JOIN data_file_resources file ON file.id = version.file_id AND file.deleted = 0
                WHERE file.project_id = :projectId AND version.active = 1 AND version.deleted = 0
            ) referenced
            """, params);
        return new ReferenceCounts(ownership, delivery, models, versions, any);
    }

    private Map<Long, ReferenceCounts> referenceCountsByFile(Long projectId) {
        Map<Long, ReferenceCounts> result = new HashMap<>();
        jdbcTemplate.query("""
            SELECT file.id AS file_id,
                   COALESCE(ownership.reference_count, 0) AS ownership_count,
                   COALESCE(delivery.reference_count, 0) AS delivery_count,
                   COALESCE(model.reference_count, 0) AS model_count,
                   COALESCE(version.reference_count, 0) AS version_count
            FROM data_file_resources file
            LEFT JOIN (
                SELECT file_id, COUNT(1) AS reference_count
                FROM data_file_ownership_assignments
                WHERE project_id = :projectId AND deleted = 0
                GROUP BY file_id
            ) ownership ON ownership.file_id = file.id
            LEFT JOIN (
                SELECT file_resource_id, COUNT(1) AS reference_count
                FROM work_delivery_bindings
                WHERE project_id = :projectId AND deleted = 0
                GROUP BY file_resource_id
            ) delivery ON delivery.file_resource_id = file.id
            LEFT JOIN (
                SELECT model_file_id, COUNT(1) AS reference_count
                FROM data_model_integrations
                WHERE project_id = :projectId AND deleted = 0
                GROUP BY model_file_id
            ) model ON model.model_file_id = file.id
            LEFT JOIN (
                SELECT object_version.file_id, COUNT(1) AS reference_count
                FROM data_file_object_versions object_version
                JOIN data_file_resources version_file ON version_file.id = object_version.file_id
                WHERE version_file.project_id = :projectId
                  AND object_version.active = 1
                  AND object_version.deleted = 0
                GROUP BY object_version.file_id
            ) version ON version.file_id = file.id
            WHERE file.project_id = :projectId AND file.deleted = 0
            """, new MapSqlParameterSource("projectId", projectId), rs -> {
                long ownership = rs.getLong("ownership_count");
                long delivery = rs.getLong("delivery_count");
                long model = rs.getLong("model_count");
                long version = rs.getLong("version_count");
                long any = ownership + delivery + model + version > 0 ? 1 : 0;
                result.put(rs.getLong("file_id"), new ReferenceCounts(
                    ownership, delivery, model, version, any));
            });
        return result;
    }

    private MappingScanStatus mappingScanStatus(Long projectId) {
        List<PathMappingResponse> mappings = pathMappingRepository.list(projectId, true);
        int reachable = 0;
        int complete = 0;
        int gateVerified = 0;
        Instant latestCompletedAt = null;
        for (PathMappingResponse mapping : mappings) {
            if (isReachableDirectory(mapping.nasPath())) {
                reachable++;
            }
            ScanEvidence evidence = latestScanEvidence(projectId, mapping.nasPath());
            if (evidence.completeSuccessful()) {
                complete++;
            }
            if (evidence.sourceStateGateVerified()) {
                gateVerified++;
            }
            if (evidence.completedAt() != null
                && (latestCompletedAt == null || evidence.completedAt().isAfter(latestCompletedAt))) {
                latestCompletedAt = evidence.completedAt();
            }
        }
        int unreachable = mappings.size() - reachable;
        String status;
        if (mappings.isEmpty()) {
            status = "NO_ENABLED_MAPPING";
        } else if (unreachable > 0) {
            status = "MAPPING_UNREACHABLE";
        } else if (complete == mappings.size() && gateVerified == mappings.size()) {
            status = "COMPLETE_SUCCESS";
        } else if (complete == mappings.size()) {
            status = "SOURCE_STATE_GATE_PENDING";
        } else {
            status = "PARTIAL_OR_FAILED";
        }
        return new MappingScanStatus(
            mappings.size(), reachable, unreachable, complete, gateVerified,
            SOURCE_STATE_GATE_VERSION, status, latestCompletedAt);
    }

    private ScanEvidence latestScanEvidence(Long projectId, String rootPath) {
        List<ScanEvidence> rows = jdbcTemplate.query("""
            SELECT status, `recursive`, skip_low_value_directories, failed_count,
                   skipped_directories, cancel_requested, completed_at,
                   JSON_UNQUOTE(JSON_EXTRACT(scan_report_json, '$.sourceStateGateVersion'))
                       AS source_state_gate_version,
                   JSON_UNQUOTE(JSON_EXTRACT(scan_report_json, '$.sourceStateGateApplied'))
                       AS source_state_gate_applied
            FROM data_asset_scan_tasks
            WHERE project_id = :projectId
              AND root_path = :rootPath
              AND deleted = 0
            ORDER BY id DESC
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("rootPath", rootPath), (rs, rowNum) -> {
                Timestamp completedAt = rs.getTimestamp("completed_at");
                boolean completeSuccessful = "SUCCEEDED".equals(rs.getString("status"))
                    && rs.getInt("recursive") == 1
                    && rs.getInt("skip_low_value_directories") == 0
                    && rs.getInt("failed_count") == 0
                    && rs.getInt("skipped_directories") == 0
                    && rs.getInt("cancel_requested") == 0;
                boolean gateVerified = completeSuccessful
                    && SOURCE_STATE_GATE_VERSION.equals(rs.getString("source_state_gate_version"))
                    && "true".equalsIgnoreCase(rs.getString("source_state_gate_applied"));
                return new ScanEvidence(
                    completeSuccessful,
                    gateVerified,
                    completedAt == null ? null : completedAt.toInstant()
                );
            });
        return rows.isEmpty() ? new ScanEvidence(false, false, null) : rows.getFirst();
    }

    private GovernanceCandidateEvidence toGovernanceCandidate(
        ObservedFile unavailable,
        List<LedgerFile> matches,
        List<PathMappingResponse> mappings,
        String matchStatus,
        ReferenceCounts references
    ) {
        LedgerFile file = unavailable.file();
        String internalPath = sourcePath(file);
        List<Long> candidateIds = matches.stream().map(LedgerFile::id).toList();
        String pathDigest = pathDigest(file, internalPath);
        String candidateFingerprint = matches.stream()
            .map(candidate -> candidate.id() + ":" + normalizedChecksum(candidate.checksum()))
            .collect(Collectors.joining(","));
        String itemEvidenceHash = sha256(String.join("|",
            String.valueOf(file.id()), file.assetUuid(), file.originalName(), String.valueOf(file.sizeBytes()),
            normalizedChecksum(file.checksum()), file.sourceState(), unavailable.observedState(), matchStatus,
            candidateFingerprint, pathDigest,
            String.valueOf(references.ownershipCount()), String.valueOf(references.deliveryBindingCount()),
            String.valueOf(references.modelIntegrationCount()),
            String.valueOf(references.activeObjectVersionCount())
        ));
        return new GovernanceCandidateEvidence(
            file.id(), file.assetUuid(), file.originalName(), file.sizeBytes(), file.sourceState(),
            unavailable.observedState(), matchStatus, candidateIds,
            safePathHint(file, internalPath, mappings), pathDigest, references, itemEvidenceHash
        );
    }

    private String batchEvidenceHash(
        Long projectId,
        MappingScanStatus scan,
        List<GovernanceCandidateEvidence> items
    ) {
        String itemHashes = items.stream()
            .sorted(Comparator.comparing(GovernanceCandidateEvidence::sourceFileId))
            .map(GovernanceCandidateEvidence::evidenceHash)
            .collect(Collectors.joining("|"));
        return sha256(String.join("|",
            String.valueOf(projectId), scan.sourceStateGateVersion(), String.valueOf(scan.latestCompletedAt()),
            String.valueOf(scan.enabledMappingCount()),
            String.valueOf(scan.sourceStateGateVerifiedMappingCount()), itemHashes
        ));
    }

    private String relocationStatus(String matchStatus) {
        return switch (matchStatus) {
            case "UNIQUE" -> "UNIQUE_RELOCATION_CANDIDATE";
            case "AMBIGUOUS" -> "AMBIGUOUS_RELOCATION_CANDIDATE";
            default -> "NO_MATCH";
        };
    }

    private boolean checksumCompatible(LedgerFile source, LedgerFile candidate) {
        String sourceChecksum = normalizedChecksum(source.checksum());
        String candidateChecksum = normalizedChecksum(candidate.checksum());
        return sourceChecksum.isEmpty() || candidateChecksum.isEmpty() || sourceChecksum.equals(candidateChecksum);
    }

    private String normalizedChecksum(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private SourceObservation observe(LedgerFile file) {
        String sourcePath = sourcePath(file);
        if (sourcePath == null) {
            return new SourceObservation(false, "SOURCE_MISSING_PENDING");
        }
        try {
            Path path = Path.of(sourcePath);
            if (Files.isRegularFile(path) && Files.isReadable(path)) {
                return new SourceObservation(true, "SOURCE_ACTIVE");
            }
            if (Files.exists(path)) {
                return new SourceObservation(false, "SOURCE_UNREADABLE");
            }
        } catch (InvalidPathException | SecurityException ignored) {
            return new SourceObservation(false, "SOURCE_UNREADABLE");
        }
        return new SourceObservation(false, "SOURCE_MISSING_PENDING");
    }

    private String sourcePath(LedgerFile file) {
        if (file.storageKey() != null && !file.storageKey().isBlank()) {
            return file.storageKey();
        }
        if (file.storageUri() != null && file.storageUri().startsWith("nas://")) {
            return file.storageUri().substring("nas://".length());
        }
        return null;
    }

    private boolean isNasSource(LedgerFile file) {
        return "NAS".equalsIgnoreCase(file.storageProvider())
            && !"METADATA".equalsIgnoreCase(file.sourceType());
    }

    private boolean isObjectStorageNative(LedgerFile file) {
        return "OBJECT_STORAGE".equalsIgnoreCase(file.storageProvider());
    }

    private boolean isMetadataOnly(LedgerFile file) {
        return "METADATA".equalsIgnoreCase(file.storageProvider())
            || "METADATA".equalsIgnoreCase(file.sourceType());
    }

    private String safePathHint(
        LedgerFile file,
        String internalPath,
        List<PathMappingResponse> mappings
    ) {
        if (internalPath == null) {
            return file.originalName();
        }
        String normalized = internalPath.replace('\\', '/');
        String relative = mappings.stream()
            .map(PathMappingResponse::nasPath)
            .filter(root -> root != null && !root.isBlank())
            .map(root -> root.replace('\\', '/').replaceAll("/+$", ""))
            .filter(root -> normalized.equals(root) || normalized.startsWith(root + "/"))
            .max(Comparator.comparingInt(String::length))
            .map(root -> normalized.substring(Math.min(normalized.length(), root.length())))
            .orElse(file.originalName());
        String[] parts = relative.replaceAll("^/+", "").split("/");
        if (parts.length >= 2) {
            return parts[parts.length - 2] + "/" + parts[parts.length - 1];
        }
        return file.originalName();
    }

    private String pathDigest(LedgerFile file, String internalPath) {
        if (file.sourcePathDigest() != null && !file.sourcePathDigest().isBlank()) {
            return file.sourcePathDigest();
        }
        String value = internalPath == null ? file.id() + ":" + file.originalName() : internalPath;
        return sha256(value);
    }

    private boolean isReachableDirectory(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            Path path = Path.of(value);
            return Files.isDirectory(path) && Files.isReadable(path);
        } catch (InvalidPathException | SecurityException ignored) {
            return false;
        }
    }

    private String identityKey(LedgerFile file) {
        return file.originalName().trim().toLowerCase(Locale.ROOT) + "\u0000" + file.sizeBytes();
    }

    private long count(String sql, MapSqlParameterSource params) {
        Long value = jdbcTemplate.queryForObject(sql, params, Long.class);
        return value == null ? 0 : value;
    }

    void requireSuperAdmin(Long userId) {
        List<String> usernames = jdbcTemplate.query("""
            SELECT username
            FROM core_users
            WHERE id = :userId
              AND status = 'ACTIVE'
              AND deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource("userId", userId),
            (rs, rowNum) -> rs.getString("username"));
        if (usernames.isEmpty() || !SUPER_ADMIN_USERNAME.equalsIgnoreCase(usernames.getFirst())) {
            throw new BusinessException(
                "STORAGE_RECONCILIATION_FORBIDDEN",
                "仅超级管理员可以查看 NAS 台账对账结果。",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private static LedgerSummary mapLedgerSummary(ResultSet rs, int rowNum) throws SQLException {
        Map<String, Long> states = emptySourceStateCounts();
        states.put("SOURCE_ACTIVE", rs.getLong("source_active"));
        states.put("SOURCE_UNREADABLE", rs.getLong("source_unreadable"));
        states.put("SOURCE_MISSING_PENDING", rs.getLong("source_missing_pending"));
        states.put("SOURCE_MISSING_CONFIRMED", rs.getLong("source_missing_confirmed"));
        states.put("SOURCE_RELOCATED_CANDIDATE", rs.getLong("source_relocated_candidate"));
        states.put("SOURCE_RETIRED", rs.getLong("source_retired"));
        long totalCount = rs.getLong("total_count");
        long nasSourceCount = rs.getLong("nas_source_count");
        return new LedgerSummary(
            rs.getLong("project_id"), rs.getString("project_code"), rs.getString("project_name"),
            totalCount, nasSourceCount, Math.max(0, totalCount - nasSourceCount),
            rs.getLong("object_storage_native_count"), rs.getLong("metadata_only_count"),
            rs.getLong("objectified_count"), rs.getLong("nas_objectified_count"), states
        );
    }

    private static Map<String, Long> emptySourceStateCounts() {
        Map<String, Long> states = new LinkedHashMap<>();
        SOURCE_STATES.forEach(state -> states.put(state, 0L));
        return states;
    }

    private static long missingCount(Map<String, Long> states) {
        return states.get("SOURCE_MISSING_PENDING")
            + states.get("SOURCE_MISSING_CONFIRMED")
            + states.get("SOURCE_UNREADABLE");
    }

    private record LedgerSummary(
        Long projectId,
        String projectCode,
        String projectName,
        long totalCount,
        long nasSourceCount,
        long nonNasExcludedCount,
        long objectStorageNativeCount,
        long metadataOnlyCount,
        long objectifiedCount,
        long nasObjectifiedCount,
        Map<String, Long> sourceStates
    ) {
    }

    private record LedgerFile(
        Long id,
        String assetUuid,
        String originalName,
        long sizeBytes,
        String checksum,
        String storageProvider,
        String storageKey,
        String storageUri,
        String logicalPath,
        String sourcePathDigest,
        String sourceState,
        String sourceType
    ) {
    }

    private record SourceObservation(boolean readable, String state) {
    }

    private record ObservedFile(LedgerFile file, String observedState) {
    }

    private record ScanEvidence(
        boolean completeSuccessful,
        boolean sourceStateGateVerified,
        Instant completedAt
    ) {
    }

    record GovernanceCandidateEvidence(
        Long sourceFileId,
        String sourceAssetUuid,
        String sourceFileName,
        long sourceSizeBytes,
        String sourceStateBefore,
        String observedSourceState,
        String matchStatus,
        List<Long> candidateFileIds,
        String sourcePathHint,
        String sourcePathDigest,
        ReferenceCounts references,
        String evidenceHash
    ) {
    }

    record GovernanceEvidence(
        Long projectId,
        String projectCode,
        String projectName,
        long totalCount,
        long nasSourceCount,
        long nonNasExcludedCount,
        long objectStorageNativeCount,
        long metadataOnlyCount,
        long currentReadableCount,
        long objectifiedCount,
        long nasOnlyCount,
        Map<String, Long> sourceStateCounts,
        Map<String, Long> observedSourceStateCounts,
        long missingCandidateCount,
        long uniqueCandidateCount,
        long ambiguousCandidateCount,
        long noMatchCount,
        long blockedCount,
        ReferenceCounts references,
        MappingScanStatus scan,
        boolean m3y2Eligible,
        String evidenceHash,
        List<GovernanceCandidateEvidence> items
    ) {
    }
}
