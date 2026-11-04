package com.zhuoyu.delivery.datasteward.asset.application;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.nas.initialization.NasLegacyExecutionFence;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DynamicNasSourceBindingService {

    private static final int QUICK_FINGERPRINT_BYTES = 64 * 1024;
    private static final String GOVERNANCE_RULE_VERSION = "M3Y5A2-D1-R1";

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final NasLegacyExecutionFence executionFence;
    private final DynamicNasSourceBindingPolicy policy = new DynamicNasSourceBindingPolicy();

    public DynamicNasSourceBindingService(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.executionFence = new NasLegacyExecutionFence(jdbcTemplate);
    }

    @Transactional
    public void withLegacyScan(long project, Runnable operation) {
        executionFence.requireLegacyAdmission(project);
        operation.run();
    }

    /** Internal bridge from a completed, pinned two-pass inventory. No content/safety claim is made here. */
    @Transactional
    public Observation bindInventory(PathMappingResponse mapping, Path source, long size, long mtime,
                                     String identity, java.util.function.Supplier<InventoryFile> create, long actor) {
        Path root=Path.of(mapping.nasPath()).toAbsolutePath().normalize();
        Path path=source.toAbsolutePath().normalize();
        if(!path.startsWith(root) || path.equals(root) || size<0 || identity==null || !identity.matches("[a-f0-9]{64}"))
            throw new BusinessException("NAS_INTAKE_SOURCE_INVALID","来源清单无效",HttpStatus.CONFLICT);
        String locator=path.toString(), digest=sha256Text(locator);
        var existing=findExact(mapping.projectId(),mapping.id(),digest);
        if(existing==null) {
            var file=create.get();
            jdbcTemplate.update("""
                INSERT INTO data_file_source_bindings(file_id,asset_uuid,project_id,mapping_id,source_provider,source_locator,
                  source_path_digest,source_file_key_digest,size_bytes,source_mtime_millis,quick_fingerprint,checksum,
                  source_state,authority_mode,content_state,stable_observation_count,first_seen_at,last_seen_at,missing_count,created_by,updated_by)
                VALUES(:fileId,:assetUuid,:projectId,:mappingId,'NAS',:sourceLocator,:pathDigest,:fileKeyDigest,:sizeBytes,:sourceMtimeMillis,
                  NULL,NULL,'SOURCE_ACTIVE','NAS_SOURCE','NEW_CONTENT_READY',2,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,0,:operatorId,:operatorId)
                """,parameters(file.fileId(),file.assetUuid(),mapping,locator,digest,identity,size,mtime,null,null,"NEW_CONTENT_READY",2,actor));
            return new Observation("NEW_BOUND",file.fileId(),file.assetUuid(),digest,identity,null,null,2,"NEW_CONTENT_READY");
        }
        if(!"NAS_SOURCE".equals(existing.authorityMode()))
            throw new BusinessException("NAS_INTAKE_AUTHORITY_CONFLICT","文件来源需复核",HttpStatus.CONFLICT);
        String state=policy.contentState("NAS_SOURCE",2,size,mtime,existing.objectifiedSizeBytes(),existing.objectifiedSourceMtimeMillis());
        boolean same=existing.sizeBytes()==size && existing.sourceMtimeMillis()==mtime;
        String checksum=same?existing.checksum():null;
        int changed=jdbcTemplate.update("""
            UPDATE data_file_source_bindings SET source_file_key_digest=:identity,size_bytes=:size,source_mtime_millis=:mtime,
                checksum=:checksum,content_state=:state,stable_observation_count=GREATEST(stable_observation_count,2),
                source_state='SOURCE_ACTIVE',missing_count=0,last_seen_at=CURRENT_TIMESTAMP,row_version=row_version+1,updated_by=:actor
            WHERE id=:id AND row_version=:version AND source_state<>'SOURCE_RETIRED' AND deleted=0
            """,new MapSqlParameterSource("id",existing.id()).addValue("version",existing.rowVersion()).addValue("identity",identity)
                .addValue("size",size).addValue("mtime",mtime).addValue("checksum",checksum).addValue("state",state).addValue("actor",actor));
        if(changed!=1) throw new BusinessException("NAS_SOURCE_BINDING_CONCURRENT_UPDATE","来源绑定已变化",HttpStatus.CONFLICT);
        syncLegacySourceState(existing.fileId(), "SOURCE_ACTIVE", 0, actor);
        // The old current revision remains readable until the newly verified object is published.
        return new Observation("EXISTING",existing.fileId(),existing.assetUuid(),digest,identity,null,checksum,2,state);
    }

    public void recordInventoryIdentityAmbiguity(PathMappingResponse mapping,String identity,String pathDigest,
        long size,long mtime,long actor) {
        createGovernance(mapping,null,pathDigest,"AMBIGUOUS_INVENTORY_IDENTITY",
            findByFileKey(mapping.projectId(),mapping.id(),identity),size,mtime,null,null,actor);
    }

    public record InventoryFile(long fileId,String assetUuid) {}

    @Transactional
    public Observation observe(
        PathMappingResponse mapping,
        Path sourcePath,
        long sizeBytes,
        long sourceMtimeMillis,
        Long operatorId
    ) {
        if (mapping == null || mapping.id() == null || mapping.projectId() == null) {
            return Observation.newSource(null, null, null, null, 0);
        }
        executionFence.requireLegacyAdmission(mapping.projectId());
        Path normalizedPath = sourcePath.toAbsolutePath().normalize();
        String sourceLocator = normalizedPath.toString();
        String pathDigest = sha256Text(sourceLocator);
        String fileKeyDigest = sourceFileKeyDigest(normalizedPath);
        String quickFingerprint = quickFingerprint(normalizedPath, sizeBytes);

        BindingRow exact = findExact(mapping.projectId(), mapping.id(), pathDigest);
        if (exact != null) {
            return updateExactObservedBinding(
                exact, mapping.id(), sourceLocator, pathDigest, fileKeyDigest, quickFingerprint,
                null, sizeBytes, sourceMtimeMillis, operatorId);
        }

        List<BindingRow> fileKeyMatches = missingLocatorMatches(
            findByFileKey(mapping.projectId(), mapping.id(), fileKeyDigest));
        if (!fileKeyMatches.isEmpty()) {
            createGovernance(
                mapping, null, pathDigest,
                fileKeyMatches.size() == 1
                    ? "UNIQUE_FILE_KEY_RELOCATION_CANDIDATE" : "AMBIGUOUS_FILE_KEY",
                fileKeyMatches, sizeBytes, sourceMtimeMillis,
                quickFingerprint, null, operatorId);
            return Observation.governance(pathDigest, quickFingerprint, null);
        }

        List<BindingRow> checksumCandidates = missingLocatorMatches(
            findChecksumCandidates(mapping.projectId(), sizeBytes));
        if (!checksumCandidates.isEmpty()) {
            createGovernance(
                mapping, null, pathDigest, "CHECKSUM_RELOCATION_HASH_PENDING",
                checksumCandidates, sizeBytes, sourceMtimeMillis,
                quickFingerprint, null, operatorId);
            return Observation.governance(pathDigest, quickFingerprint, null);
        }

        List<BindingRow> fingerprintMatches = missingLocatorMatches(
            findByQuickFingerprint(
                mapping.projectId(), mapping.id(), quickFingerprint, sizeBytes));
        if (!fingerprintMatches.isEmpty()) {
            createGovernance(
                mapping, null, pathDigest, "QUICK_FINGERPRINT_CANDIDATE",
                fingerprintMatches, sizeBytes, sourceMtimeMillis,
                quickFingerprint, null, operatorId);
            return Observation.governance(pathDigest, quickFingerprint, null);
        }
        return Observation.newSource(
            pathDigest, fileKeyDigest, quickFingerprint, null, 1);
    }

    @Transactional
    public Observation bindNew(
        Long fileId,
        String assetUuid,
        PathMappingResponse mapping,
        Path sourcePath,
        long sizeBytes,
        long sourceMtimeMillis,
        Observation observed,
        Long operatorId
    ) {
        executionFence.requireLegacyAdmission(mapping.projectId());
        String sourceLocator = sourcePath.toAbsolutePath().normalize().toString();
        String pathDigest = observed.pathDigest() == null
            ? sha256Text(sourceLocator) : observed.pathDigest();
        String fileKeyDigest = observed.fileKeyDigest() == null
            ? sourceFileKeyDigest(sourcePath) : observed.fileKeyDigest();
        String quickFingerprint = observed.quickFingerprint() == null
            ? quickFingerprint(sourcePath, sizeBytes) : observed.quickFingerprint();
        int stableCount = Math.max(1, observed.stableObservationCount());
        String contentState = policy.contentState(
            "NAS_SOURCE", stableCount, sizeBytes, sourceMtimeMillis, null, null);
        jdbcTemplate.update("""
            INSERT INTO data_file_source_bindings (
                file_id, asset_uuid, project_id, mapping_id,
                source_provider, source_locator, source_path_digest, source_file_key_digest,
                size_bytes, source_mtime_millis, quick_fingerprint, checksum,
                source_state, authority_mode, content_state, stable_observation_count,
                first_seen_at, last_seen_at, missing_count, created_by, updated_by
            ) VALUES (
                :fileId, :assetUuid, :projectId, :mappingId,
                'NAS', :sourceLocator, :pathDigest, :fileKeyDigest,
                :sizeBytes, :sourceMtimeMillis, :quickFingerprint, :checksum,
                'SOURCE_ACTIVE', 'NAS_SOURCE', :contentState, :stableCount,
                CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0, :operatorId, :operatorId
            )
            """, parameters(
                fileId, assetUuid, mapping, sourceLocator, pathDigest, fileKeyDigest,
                sizeBytes, sourceMtimeMillis, quickFingerprint, observed.checksum(),
                contentState, stableCount, operatorId));
        return new Observation(
            "NEW_BOUND", fileId, assetUuid, pathDigest, fileKeyDigest,
            quickFingerprint, observed.checksum(), stableCount, contentState);
    }

    @Transactional
    public Long recordUnreadable(
        PathMappingResponse mapping,
        Path sourcePath,
        Long operatorId
    ) {
        if (mapping == null || mapping.id() == null || mapping.projectId() == null) {
            return null;
        }
        executionFence.requireLegacyAdmission(mapping.projectId());
        BindingRow binding = findExact(
            mapping.projectId(), mapping.id(),
            sha256Text(sourcePath.toAbsolutePath().normalize().toString()));
        if (binding == null) {
            return null;
        }
        jdbcTemplate.update("""
            UPDATE data_file_source_bindings
            SET source_state = 'SOURCE_UNREADABLE',
                missing_count = 0,
                content_state = 'SOURCE_BLOCKED',
                last_seen_at = CURRENT_TIMESTAMP,
                row_version = row_version + 1,
                updated_by = :operatorId
            WHERE id = :bindingId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("bindingId", binding.id())
            .addValue("operatorId", operatorId));
        syncLegacySourceState(binding.fileId(), "SOURCE_UNREADABLE", 0, operatorId);
        return binding.fileId();
    }

    private Observation updateExactObservedBinding(
        BindingRow binding,
        Long observedMappingId,
        String sourceLocator,
        String pathDigest,
        String fileKeyDigest,
        String quickFingerprint,
        String observedChecksum,
        long sizeBytes,
        long sourceMtimeMillis,
        Long operatorId
    ) {
        int stableCount = policy.nextStableObservationCount(
            binding.sizeBytes(), binding.sourceMtimeMillis(),
            binding.stableObservationCount(), sizeBytes, sourceMtimeMillis);
        String contentState = policy.contentState(
            binding.authorityMode(), stableCount, sizeBytes, sourceMtimeMillis,
            binding.objectifiedSizeBytes(), binding.objectifiedSourceMtimeMillis());
        boolean sameObservedSnapshot =
            binding.sizeBytes() == sizeBytes && binding.sourceMtimeMillis() == sourceMtimeMillis;
        String checksum = observedChecksum != null
            ? observedChecksum : sameObservedSnapshot ? binding.checksum() : null;
        int updated = jdbcTemplate.update("""
            UPDATE data_file_source_bindings
            SET mapping_id = :mappingId,
                source_locator = :sourceLocator,
                source_path_digest = :pathDigest,
                source_file_key_digest = :fileKeyDigest,
                size_bytes = :sizeBytes,
                source_mtime_millis = :sourceMtimeMillis,
                quick_fingerprint = :quickFingerprint,
                checksum = :checksum,
                source_state = 'SOURCE_ACTIVE',
                content_state = :contentState,
                stable_observation_count = :stableCount,
                last_seen_at = CURRENT_TIMESTAMP,
                missing_count = 0,
                row_version = row_version + 1,
                updated_by = :operatorId
            WHERE id = :bindingId
              AND row_version = :rowVersion
              AND source_state <> 'SOURCE_RETIRED'
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("bindingId", binding.id())
            .addValue("rowVersion", binding.rowVersion())
            .addValue("mappingId", observedMappingId)
            .addValue("sourceLocator", sourceLocator)
            .addValue("pathDigest", pathDigest)
            .addValue("fileKeyDigest", fileKeyDigest)
            .addValue("sizeBytes", sizeBytes)
            .addValue("sourceMtimeMillis", sourceMtimeMillis)
            .addValue("quickFingerprint", quickFingerprint)
            .addValue("checksum", checksum)
            .addValue("contentState", contentState)
            .addValue("stableCount", stableCount)
            .addValue("operatorId", operatorId));
        if (updated != 1) {
            throw new BusinessException(
                "NAS_SOURCE_BINDING_CONCURRENT_UPDATE",
                "NAS 来源绑定已被并发更新，请在下一轮扫描重试。",
                HttpStatus.CONFLICT);
        }
        jdbcTemplate.update("""
            UPDATE data_file_resources
            SET size_bytes = :sizeBytes,
                storage_provider = 'NAS',
                storage_uri = :storageUri,
                storage_key = :sourceLocator,
                source_path_digest = :pathDigest,
                last_verified_at = CURRENT_TIMESTAMP,
                source_state = 'SOURCE_ACTIVE',
                source_missing_count = 0,
                source_state_updated_at = CURRENT_TIMESTAMP,
                updated_by = :operatorId
            WHERE id = :fileId
              AND project_id = :projectId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("fileId", binding.fileId())
            .addValue("projectId", binding.projectId())
            .addValue("sizeBytes", sizeBytes)
            .addValue("storageUri", "nas://" + sourceLocator)
            .addValue("sourceLocator", sourceLocator)
            .addValue("pathDigest", pathDigest)
            .addValue("operatorId", operatorId));
        if ("EXTERNAL_VERSION_CANDIDATE".equals(contentState)) {
            createGovernance(
                new PathMappingResponse(
                    observedMappingId, binding.projectId(), null, null,
                    "NAS", "", "PREFIX", true, 0, null, null),
                binding, pathDigest, "PLATFORM_PRIMARY_EXTERNAL_VERSION",
                List.of(binding), sizeBytes, sourceMtimeMillis,
                quickFingerprint, checksum, operatorId);
        }
        return new Observation(
            "EXISTING",
            binding.fileId(),
            binding.assetUuid(),
            pathDigest,
            fileKeyDigest,
            quickFingerprint,
            checksum,
            stableCount,
            contentState);
    }

    private BindingRow findExact(Long projectId, Long mappingId, String pathDigest) {
        return queryBindings("""
            SELECT binding.*
            FROM data_file_source_bindings binding
            JOIN data_file_resources file
              ON file.id = binding.file_id
             AND file.project_id = binding.project_id
             AND file.deleted = 0
            WHERE binding.project_id = :projectId
              AND binding.mapping_id = :mappingId
              AND binding.source_path_digest = :pathDigest
              AND binding.source_state <> 'SOURCE_RETIRED'
              AND binding.deleted = 0
            ORDER BY binding.id
            LIMIT 1
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("mappingId", mappingId)
            .addValue("pathDigest", pathDigest)).stream().findFirst().orElse(null);
    }

    private List<BindingRow> findByFileKey(Long projectId, Long mappingId, String fileKeyDigest) {
        if (fileKeyDigest == null) {
            return List.of();
        }
        return queryBindings("""
            SELECT binding.*
            FROM data_file_source_bindings binding
            JOIN data_file_resources file
              ON file.id = binding.file_id
             AND file.project_id = binding.project_id
             AND file.deleted = 0
            WHERE binding.project_id = :projectId
              AND binding.mapping_id = :mappingId
              AND binding.source_file_key_digest = :fileKeyDigest
              AND binding.source_state <> 'SOURCE_RETIRED'
              AND binding.deleted = 0
            ORDER BY binding.id
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("mappingId", mappingId)
            .addValue("fileKeyDigest", fileKeyDigest));
    }

    private List<BindingRow> findChecksumCandidates(Long projectId, long sizeBytes) {
        return queryBindings("""
            SELECT binding.*
            FROM data_file_source_bindings binding
            JOIN data_file_resources file
              ON file.id = binding.file_id
             AND file.project_id = binding.project_id
             AND file.deleted = 0
            WHERE binding.project_id = :projectId
              AND binding.size_bytes = :sizeBytes
              AND binding.checksum IS NOT NULL
              AND binding.checksum <> ''
              AND binding.source_state <> 'SOURCE_RETIRED'
              AND binding.deleted = 0
            ORDER BY binding.id
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("sizeBytes", sizeBytes));
    }

    private List<BindingRow> findByQuickFingerprint(
        Long projectId,
        Long mappingId,
        String quickFingerprint,
        long sizeBytes
    ) {
        if (quickFingerprint == null) {
            return List.of();
        }
        return queryBindings("""
            SELECT binding.*
            FROM data_file_source_bindings binding
            JOIN data_file_resources file
              ON file.id = binding.file_id
             AND file.project_id = binding.project_id
             AND file.deleted = 0
            WHERE binding.project_id = :projectId
              AND binding.mapping_id = :mappingId
              AND binding.quick_fingerprint = :quickFingerprint
              AND binding.size_bytes = :sizeBytes
              AND binding.source_state <> 'SOURCE_RETIRED'
              AND binding.deleted = 0
            ORDER BY binding.id
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("mappingId", mappingId)
            .addValue("quickFingerprint", quickFingerprint)
            .addValue("sizeBytes", sizeBytes));
    }

    private List<BindingRow> queryBindings(String sql, MapSqlParameterSource parameters) {
        return jdbcTemplate.query(sql, parameters, (rs, rowNum) -> new BindingRow(
            rs.getLong("id"),
            rs.getLong("file_id"),
            rs.getString("asset_uuid"),
            rs.getLong("project_id"),
            rs.getObject("mapping_id", Long.class),
            rs.getString("source_locator"),
            rs.getString("source_path_digest"),
            rs.getString("source_file_key_digest"),
            rs.getLong("size_bytes"),
            rs.getLong("source_mtime_millis"),
            rs.getString("quick_fingerprint"),
            rs.getString("checksum"),
            rs.getString("authority_mode"),
            rs.getInt("stable_observation_count"),
            rs.getObject("objectified_size_bytes", Long.class),
            rs.getObject("objectified_source_mtime_millis", Long.class),
            rs.getLong("row_version")
        ));
    }

    private List<BindingRow> missingLocatorMatches(List<BindingRow> candidates) {
        List<BindingRow> matches = new ArrayList<>();
        for (BindingRow candidate : candidates) {
            try {
                Path oldPath = Path.of(candidate.sourceLocator()).toAbsolutePath().normalize();
                if (!Files.exists(oldPath, LinkOption.NOFOLLOW_LINKS)) {
                    matches.add(candidate);
                }
            } catch (RuntimeException ignored) {
                matches.add(candidate);
            }
        }
        return matches;
    }

    private void createGovernance(
        PathMappingResponse mapping,
        BindingRow binding,
        String observedPathDigest,
        String evidenceKind,
        List<BindingRow> candidates,
        long sizeBytes,
        long sourceMtimeMillis,
        String quickFingerprint,
        String checksum,
        Long operatorId
    ) {
        String candidateIds = candidates.stream()
            .map(candidate -> String.valueOf(candidate.id()))
            .reduce((left, right) -> left + "," + right)
            .map(value -> "[" + value + "]")
            .orElse("[]");
        String evidenceHash = sha256Text(
            mapping.projectId() + ":" + mapping.id() + ":" + observedPathDigest + ":"
                + evidenceKind + ":" + candidateIds + ":" + sizeBytes + ":"
                + Objects.toString(quickFingerprint, ""));
        String candidateIdentityHash = sha256Text(
            mapping.projectId() + ":" + mapping.id() + ":" + observedPathDigest + ":"
                + candidateIds);
        String aggregationKey = sha256Text(
            mapping.projectId() + ":" + evidenceKind + ":" + candidateIdentityHash + ":"
                + GOVERNANCE_RULE_VERSION);
        String disposition = evidenceKind.startsWith("UNIQUE_")
            ? "WAIT_SOURCE_STABILITY" : "GOVERNANCE_REQUIRED";
        jdbcTemplate.update("""
            INSERT INTO data_file_source_governance_items (
                project_id, mapping_id, binding_id, observed_path_digest,
                candidate_identity_hash,
                evidence_kind, candidate_binding_ids_json, observed_size_bytes,
                observed_mtime_millis, observed_quick_fingerprint, observed_checksum,
                governance_status, evidence_hash, rule_version, aggregation_key,
                disposition, confidence, last_evidence_at, created_by, updated_by
            ) VALUES (
                :projectId, :mappingId, :bindingId, :observedPathDigest,
                :candidateIdentityHash,
                :evidenceKind, CAST(:candidateIds AS JSON), :sizeBytes,
                :sourceMtimeMillis, :quickFingerprint, :checksum,
                'PENDING', :evidenceHash, :ruleVersion, :aggregationKey,
                :disposition, 'UNVERIFIED', CURRENT_TIMESTAMP, :operatorId, :operatorId
            )
            ON DUPLICATE KEY UPDATE
                candidate_identity_hash = VALUES(candidate_identity_hash),
                candidate_binding_ids_json = VALUES(candidate_binding_ids_json),
                observed_checksum = VALUES(observed_checksum),
                observed_size_bytes = VALUES(observed_size_bytes),
                observed_mtime_millis = VALUES(observed_mtime_millis),
                observed_quick_fingerprint = VALUES(observed_quick_fingerprint),
                rule_version = VALUES(rule_version),
                aggregation_key = VALUES(aggregation_key),
                disposition = VALUES(disposition),
                last_evidence_at = CURRENT_TIMESTAMP,
                updated_by = VALUES(updated_by)
            """, new MapSqlParameterSource()
            .addValue("projectId", mapping.projectId())
            .addValue("mappingId", mapping.id())
            .addValue("bindingId", binding == null ? null : binding.id())
            .addValue("observedPathDigest", observedPathDigest)
            .addValue("candidateIdentityHash", candidateIdentityHash)
            .addValue("evidenceKind", evidenceKind)
            .addValue("candidateIds", candidateIds)
            .addValue("sizeBytes", sizeBytes)
            .addValue("sourceMtimeMillis", sourceMtimeMillis)
            .addValue("quickFingerprint", quickFingerprint)
            .addValue("checksum", checksum)
            .addValue("evidenceHash", evidenceHash)
            .addValue("ruleVersion", GOVERNANCE_RULE_VERSION)
            .addValue("aggregationKey", aggregationKey)
            .addValue("disposition", disposition)
            .addValue("operatorId", operatorId));
    }

    private void syncLegacySourceState(
        Long fileId,
        String sourceState,
        int missingCount,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            UPDATE data_file_resources
            SET source_state = :sourceState,
                source_missing_count = :missingCount,
                source_state_updated_at = CURRENT_TIMESTAMP,
                updated_by = :operatorId
            WHERE id = :fileId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("sourceState", sourceState)
            .addValue("missingCount", missingCount)
            .addValue("operatorId", operatorId));
    }

    private MapSqlParameterSource parameters(
        Long fileId,
        String assetUuid,
        PathMappingResponse mapping,
        String sourceLocator,
        String pathDigest,
        String fileKeyDigest,
        long sizeBytes,
        long sourceMtimeMillis,
        String quickFingerprint,
        String checksum,
        String contentState,
        int stableCount,
        Long operatorId
    ) {
        return new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("assetUuid", assetUuid)
            .addValue("projectId", mapping.projectId())
            .addValue("mappingId", mapping.id())
            .addValue("sourceLocator", sourceLocator)
            .addValue("pathDigest", pathDigest)
            .addValue("fileKeyDigest", fileKeyDigest)
            .addValue("sizeBytes", sizeBytes)
            .addValue("sourceMtimeMillis", sourceMtimeMillis)
            .addValue("quickFingerprint", quickFingerprint)
            .addValue("checksum", checksum)
            .addValue("contentState", contentState)
            .addValue("stableCount", stableCount)
            .addValue("operatorId", operatorId);
    }

    private String sourceFileKeyDigest(Path path) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attributes.fileKey() == null) {
                return null;
            }
            return sha256Text(Files.getFileStore(path).name() + ":" + attributes.fileKey());
        } catch (IOException exception) {
            return null;
        }
    }

    private String quickFingerprint(Path path, long sizeBytes) {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(Long.toString(sizeBytes).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            updateDigest(channel, digest, 0L, Math.min(sizeBytes, QUICK_FINGERPRINT_BYTES));
            if (sizeBytes > QUICK_FINGERPRINT_BYTES) {
                updateDigest(
                    channel, digest,
                    Math.max(0L, sizeBytes - QUICK_FINGERPRINT_BYTES),
                    Math.min(sizeBytes, QUICK_FINGERPRINT_BYTES));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new BusinessException(
                "ASSET_FILE_NOT_READABLE",
                "NAS 文件快速指纹读取失败。",
                HttpStatus.PRECONDITION_FAILED);
        }
    }

    private void updateDigest(
        FileChannel channel,
        MessageDigest digest,
        long offset,
        long length
    ) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(8192);
        long position = offset;
        long remaining = length;
        while (remaining > 0) {
            buffer.clear();
            buffer.limit((int) Math.min(buffer.capacity(), remaining));
            int read = channel.read(buffer, position);
            if (read <= 0) {
                break;
            }
            buffer.flip();
            digest.update(buffer);
            position += read;
            remaining -= read;
        }
    }

    private String sha256Text(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public record Observation(
        String outcome,
        Long fileId,
        String assetUuid,
        String pathDigest,
        String fileKeyDigest,
        String quickFingerprint,
        String checksum,
        int stableObservationCount,
        String contentState
    ) {
        static Observation newSource(
            String pathDigest,
            String fileKeyDigest,
            String quickFingerprint,
            String checksum,
            int stableObservationCount
        ) {
            return new Observation(
                "NEW", null, null, pathDigest, fileKeyDigest,
                quickFingerprint, checksum, stableObservationCount, "AWAITING_STABILITY");
        }

        static Observation governance(
            String pathDigest,
            String quickFingerprint,
            String checksum
        ) {
            return new Observation(
                "GOVERNANCE_REQUIRED", null, null, pathDigest, null,
                quickFingerprint, checksum, 0, "GOVERNANCE_REQUIRED");
        }

        public boolean existingAsset() {
            return fileId != null;
        }

        public boolean governanceRequired() {
            return "GOVERNANCE_REQUIRED".equals(outcome);
        }

        public boolean stable() {
            return stableObservationCount >= 2;
        }
    }

    private record BindingRow(
        Long id,
        Long fileId,
        String assetUuid,
        Long projectId,
        Long mappingId,
        String sourceLocator,
        String sourcePathDigest,
        String sourceFileKeyDigest,
        long sizeBytes,
        long sourceMtimeMillis,
        String quickFingerprint,
        String checksum,
        String authorityMode,
        int stableObservationCount,
        Long objectifiedSizeBytes,
        Long objectifiedSourceMtimeMillis,
        long rowVersion
    ) {
    }
}
