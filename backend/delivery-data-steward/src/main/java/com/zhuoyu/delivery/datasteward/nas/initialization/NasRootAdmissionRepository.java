package com.zhuoyu.delivery.datasteward.nas.initialization;

import static com.zhuoyu.delivery.datasteward.nas.initialization.NasInitializationRepository.conflict;

import com.zhuoyu.delivery.shared.contract.nas.NasProjectDiscovery;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectPreflight;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class NasRootAdmissionRepository {
    private final NamedParameterJdbcTemplate jdbc;
    public NasRootAdmissionRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    NasProjectDiscovery save(long actor, NasProjectRootScanner.Snapshot snapshot) {
        String scan = "nsd_" + UUID.randomUUID();
        Instant observed = jdbc.queryForObject("SELECT CURRENT_TIMESTAMP(6)", Map.of(), java.sql.Timestamp.class).toInstant();
        var candidates = new ArrayList<NasProjectDiscovery.Candidate>();
        for (var root : snapshot.roots()) {
            if (root.path().toString().length() > 2048 || root.name().length() > 255) {
                throw conflict("NAS_INITIALIZATION_SOURCE_NAME_UNSUPPORTED");
            }
            String handle = "nsc_" + UUID.randomUUID();
            jdbc.update("""
                INSERT INTO data_nas_root_discoveries(candidate_handle,scan_handle,requested_by,
                    authority_identity_digest,root_identity_digest,source_path,source_path_digest,
                    directory_name,observed_at,expires_at)
                VALUES (:handle,:scan,:actor,:authority,:identity,:path,:digest,:name,:observed,
                    TIMESTAMPADD(MINUTE,10,:observed))
                """, new MapSqlParameterSource("handle", handle).addValue("scan", scan).addValue("actor", actor)
                    .addValue("authority", snapshot.authorityIdentityDigest()).addValue("identity", root.identityDigest())
                    .addValue("path", root.path().toString()).addValue("digest", NasInitializationApplicationService.digest(root.path().toString()))
                    .addValue("name", root.name()).addValue("observed", java.sql.Timestamp.from(observed)));
            candidates.add(new NasProjectDiscovery.Candidate(handle, root.name(), root.identityDigest() != null));
        }
        return new NasProjectDiscovery(scan, observed, snapshot.excludedEntries(), candidates);
    }

    Candidate require(long actor, String handle, boolean lock) {
        var rows = jdbc.query("""
            SELECT * FROM data_nas_root_discoveries
            WHERE candidate_handle=:handle AND requested_by=:actor AND expires_at>CURRENT_TIMESTAMP(6)
            """ + (lock ? " FOR UPDATE" : ""), Map.of("handle", handle, "actor", actor), (rs, i) ->
            new Candidate(handle, rs.getString("directory_name"), Path.of(rs.getString("source_path")),
                rs.getString("authority_identity_digest"), rs.getString("root_identity_digest"), rs.getLong("row_version"),
                rs.getObject("admitted_project_id", Long.class), rs.getTimestamp("expires_at").toInstant()));
        if (rows.size() != 1) throw conflict("NAS_INITIALIZATION_PREFLIGHT_EXPIRED", HttpStatus.NOT_FOUND);
        return rows.getFirst();
    }

    Resolution resolve(Candidate candidate) {
        if (candidate.identity() == null) return result(candidate, "BLOCKED", false, null, null, "NAS_ROOT_IDENTITY_UNAVAILABLE");
        var mappings = jdbc.query("""
            SELECT mapping.id,mapping.project_id,mapping.nas_path,mapping.enabled,
                project.deleted,project.status,project.asset_status
            FROM data_asset_project_path_mappings mapping JOIN core_projects project ON project.id=mapping.project_id
            WHERE mapping.deleted=0 AND mapping.provider_code='NAS'
            """, Map.of(), (rs, i) -> new Mapping(rs.getLong("id"), rs.getLong("project_id"), rs.getString("nas_path"),
                rs.getBoolean("enabled"), !rs.getBoolean("deleted") && "ACTIVE".equals(rs.getString("status"))
                    && !"ARCHIVED".equals(rs.getString("asset_status"))));
        var exact = mappings.stream().filter(mapping -> samePath(mapping.path(), candidate.path())).toList();
        if (exact.stream().anyMatch(mapping -> !canonicalMappingPath(mapping.path()))) {
            return result(candidate, "BLOCKED", false, null, null, "NAS_ROOT_MAPPING_NOT_CANONICAL");
        }
        if (exact.size() > 1) return result(candidate, "BLOCKED", false, null, null, "NAS_ROOT_MAPPING_AMBIGUOUS");
        var physical = jdbc.queryForList("""
            SELECT project_id,project_handle,row_version,mapping_id FROM data_nas_initialization_roots
            WHERE root_identity_digest=:identity
            """, Map.of("identity", candidate.identity()));
        if (exact.isEmpty()) return result(candidate, physical.isEmpty() ? "NEW_PROJECT" : "RENAME_REVIEW", false,
            physical.isEmpty() ? null : (String) physical.getFirst().get("project_handle"),
            physical.isEmpty() ? null : ((Number) physical.getFirst().get("row_version")).longValue(),
            physical.isEmpty() ? "NAS_PROJECT_CREATION_REQUIRED" : "NAS_ROOT_REBIND_REQUIRED");
        var mapping = exact.getFirst();
        if (!mapping.enabled() || !mapping.active()) return result(candidate, "BLOCKED", false, null, null, "NAS_ROOT_PROJECT_OR_MAPPING_INACTIVE");
        if (!physical.isEmpty() && ((Number) physical.getFirst().get("project_id")).longValue() != mapping.project()) {
            return result(candidate, "BLOCKED", false, null, null, "NAS_ROOT_PROJECT_CONFLICT");
        }
        var anchors = jdbc.queryForList("SELECT project_handle,row_version,root_identity_digest,mapping_id FROM data_nas_initialization_roots WHERE project_id=:project",
            Map.of("project", mapping.project()));
        if (!anchors.isEmpty() && (!Objects.equals(candidate.identity(), anchors.getFirst().get("root_identity_digest"))
            || ((Number) anchors.getFirst().get("mapping_id")).longValue() != mapping.id())) {
            return result(candidate, "BLOCKED", false, null, null, "NAS_ROOT_SOURCE_REPLACED");
        }
        var safe = result(candidate, "EXISTING_PROJECT", true,
            anchors.isEmpty() ? null : (String) anchors.getFirst().get("project_handle"),
            anchors.isEmpty() ? null : ((Number) anchors.getFirst().get("row_version")).longValue(), null);
        return new Resolution(safe.view(), mapping.project(), mapping.id());
    }

    private static boolean samePath(String existing, Path expected) {
        try {
            Path path = Path.of(existing);
            return path.isAbsolute() && path.normalize().equals(expected);
        } catch (RuntimeException invalid) { return false; }
    }

    private static boolean canonicalMappingPath(String existing) {
        try {
            Path path = Path.of(existing);
            return path.isAbsolute() && path.normalize().equals(path);
        } catch (RuntimeException invalid) { return false; }
    }

    private static Resolution result(Candidate c, String disposition, boolean allowed, String handle, Long version, String reason) {
        return new Resolution(new NasProjectPreflight(c.handle(), c.name(), disposition, allowed, handle,
            version == null && (allowed || "NEW_PROJECT".equals(disposition)) ? Long.valueOf(0) : version, reason,
            c.version(), c.expiresAt(), "NEW_PROJECT".equals(disposition), null), null, null);
    }

    String latestRun(long projectId) {
        var handles = jdbc.queryForList("SELECT run_handle FROM data_nas_initialization_runs WHERE project_id=:project ORDER BY generation DESC LIMIT 1",
            Map.of("project", projectId), String.class);
        return handles.isEmpty() ? null : handles.getFirst();
    }

    boolean admit(Candidate candidate, long project, long expected) {
        if (candidate.admittedProject() != null) {
            if (candidate.admittedProject() != project) throw conflict("NAS_ROOT_PROJECT_CONFLICT");
            return false;
        }
        int changed = jdbc.update("""
            UPDATE data_nas_root_discoveries SET admitted_project_id=:project,row_version=row_version+1
            WHERE candidate_handle=:handle AND row_version=:expected AND admitted_project_id IS NULL
                AND expires_at>CURRENT_TIMESTAMP(6)
            """, Map.of("handle", candidate.handle(), "project", project, "expected", expected));
        if (changed != 1) throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
        return true;
    }

    String admissionRequest(Candidate candidate) {
        return jdbc.queryForObject("SELECT admission_request_digest FROM data_nas_root_discoveries WHERE candidate_handle=:handle",
            Map.of("handle", candidate.handle()), String.class);
    }

    void admitCreated(Candidate candidate, long project, long expected, String requestDigest) {
        int changed = jdbc.update("""
            UPDATE data_nas_root_discoveries SET admitted_project_id=:project,admission_request_digest=:request,
                row_version=row_version+1
            WHERE candidate_handle=:handle AND row_version=:expected AND admitted_project_id IS NULL
                AND admission_request_digest IS NULL AND expires_at>CURRENT_TIMESTAMP(6)
            """, Map.of("handle", candidate.handle(), "project", project, "expected", expected, "request", requestDigest));
        if (changed != 1) throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
    }

    Path mappingPath(String projectHandle) {
        var paths = jdbc.queryForList("""
            SELECT mapping.nas_path FROM data_nas_initialization_roots root
            JOIN data_asset_project_path_mappings mapping ON mapping.id=root.mapping_id AND mapping.project_id=root.project_id
            WHERE root.project_handle=:handle AND mapping.deleted=0 AND mapping.enabled=1 AND mapping.provider_code='NAS'
            FOR SHARE
            """, Map.of("handle", projectHandle), String.class);
        if (paths.size() != 1) throw conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
        return Path.of(paths.getFirst()).normalize();
    }

    record Candidate(String handle, String name, Path path, String authority, String identity, long version, Long admittedProject, Instant expiresAt) {
        @Override public String toString() { return "Candidate[handle=" + handle + ", version=" + version + "]"; }
    }
    record Resolution(NasProjectPreflight view, Long projectId, Long mappingId) {}
    private record Mapping(long id, long project, String path, boolean enabled, boolean active) {}
}
