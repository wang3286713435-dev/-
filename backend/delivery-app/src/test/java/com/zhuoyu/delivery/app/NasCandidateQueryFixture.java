package com.zhuoyu.delivery.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

final class NasCandidateQueryFixture implements AutoCloseable {
    static final long OFFSET = 1_000_000_000L;
    static final ObjectMapper JSON = new ObjectMapper();
    final DriverManagerDataSource dataSource;
    final JdbcTemplate jdbc;
    final NamedParameterJdbcTemplate named;
    final Map<String, Long> counts = new HashMap<>();
    final Map<Long, Long> fileProjects = new HashMap<>();
    final String snapshotSha;
    private final List<Object[]> storageObjects = new ArrayList<>();
    private final JdbcTemplate admin;
    private final String schema;

    NasCandidateQueryFixture() throws Exception {
        String url = required("NAS_CANDIDATE_MYSQL_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/mysql(?:\\?.*)?")
            || url.startsWith("jdbc:mysql://127.0.0.1:3306/")) {
            throw new IllegalStateException("Only a disposable loopback MySQL endpoint is allowed");
        }
        String user = System.getenv().getOrDefault("NAS_CANDIDATE_MYSQL_USER", "root");
        String password = System.getenv().getOrDefault("NAS_CANDIDATE_MYSQL_PASSWORD", "");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        String version = admin.queryForObject("SELECT VERSION()", String.class);
        if (version == null || !version.matches("8\\.(0\\.39|4\\.[0-9]+).*")) {
            throw new IllegalStateException("MySQL 8.0.39 or 8.4 is required");
        }
        Path snapshot = Path.of(required("NAS_CANDIDATE_SNAPSHOT"));
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(snapshot)) {
            byte[] buffer = new byte[65536];
            int size;
            while ((size = input.read(buffer)) >= 0) digest.update(buffer, 0, size);
        }
        snapshotSha = HexFormat.of().formatHex(digest.digest());
        if (!snapshotSha.equals(required("NAS_CANDIDATE_SNAPSHOT_SHA256"))) {
            throw new IllegalStateException("Snapshot hash mismatch");
        }
        schema = "nas_candidate_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        dataSource = new DriverManagerDataSource(url.replace("/mysql", "/" + schema), user, password);
        jdbc = new JdbcTemplate(dataSource);
        jdbc.setQueryTimeout(60);
        named = new NamedParameterJdbcTemplate(jdbc);
        try {
            migrate("106");
            load(snapshot);
            jdbc.execute("""
                ANALYZE TABLE core_user_project_roles,core_projects,data_file_resources,
                    data_file_source_bindings,data_file_object_versions,data_asset_project_path_mappings,
                    data_objectification_scan_observations,data_asset_scan_tasks,
                    data_object_migration_tasks,data_objectification_job_items,data_objectification_jobs,
                    data_storage_reconciliation_items,data_file_access_tickets
                """);
        } catch (Exception failure) {
            close();
            throw failure;
        }
    }

    int migrate(String target) {
        return Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
            .target(target).cleanDisabled(true).load().migrate().migrationsExecuted;
    }

    private void load(Path snapshot) throws Exception {
        jdbc.update("INSERT INTO data_objectification_jobs(id,job_code,job_name) VALUES (?,'P1-FIXTURE','isolated fixture')", OFFSET);
        String currentType = null;
        String currentSql = null;
        List<Object[]> batch = new ArrayList<>();
        JsonNode meta = null;
        boolean complete = false;
        try (var reader = Files.newBufferedReader(snapshot, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                JsonNode record = JSON.readTree(line);
                String type = record.path("type").asText();
                JsonNode row = record.path("r");
                counts.merge(type, 1L, Long::sum);
                if (!type.equals(currentType)) {
                    flush(currentSql, batch);
                    currentType = type;
                }
                if (type.equals("meta")) {
                    meta = row;
                    if (row.path("flyway").asInt() != 106 || row.path("failed").asInt() != 0) {
                        throw new IllegalStateException("Fixture must originate from healthy formal V106");
                    }
                    continue;
                }
                if (type.equals("end")) {
                    complete = row.path("complete").asBoolean();
                    continue;
                }
                ImportRow imported = row(type, row);
                currentSql = imported.sql();
                batch.add(imported.values());
                if (batch.size() >= 1000) flush(currentSql, batch);
            }
        }
        flush(currentSql, batch);
        if (!complete || meta == null || counts.getOrDefault("binding", 0L) != meta.path("bindings").asLong()
            || counts.getOrDefault("governance", 0L) != meta.path("governance").asLong()) {
            throw new IllegalStateException("Incomplete de-identified snapshot");
        }
    }

    private void flush(String sql, List<Object[]> rows) {
        if (!storageObjects.isEmpty()) {
            jdbc.batchUpdate("""
                INSERT INTO data_storage_objects(id,provider,bucket,object_key,storage_state,size_bytes)
                VALUES (?,'MINIO','isolated-no-objects',?,'OBJECT_STORED',1)
                """, storageObjects);
            storageObjects.clear();
        }
        if (!rows.isEmpty()) {
            jdbc.batchUpdate(sql, rows);
            rows.clear();
        }
    }

    private ImportRow row(String type, JsonNode r) {
        return switch (type) {
            case "project" -> insert("""
                INSERT INTO core_projects(id,code,name,industry_type,status,asset_status,deleted)
                VALUES (?,?,?,'TEST',?,?,?)
                """, id(r,"id"), "P1-" + id(r,"id"), "Isolated project", text(r,"status"),
                r.path("assetStatus").isNull() ? "ACTIVE" : text(r,"assetStatus"), number(r,"deleted"));
            case "mapping" -> insert("""
                INSERT INTO data_asset_project_path_mappings(id,project_id,nas_path,enabled,deleted,delete_token)
                VALUES (?,?,?,?,?,?)
                """, id(r,"id"), id(r,"projectId"), "/fixture/mapping/" + id(r,"id"),
                number(r,"enabled"), number(r,"deleted"), number(r,"deleted") == 0 ? 0 : id(r,"id"));
            case "file" -> {
                fileProjects.put(id(r,"id"), id(r,"projectId"));
                yield insert("""
                    INSERT INTO data_file_resources(id,project_id,asset_uuid,original_name,file_kind,size_bytes,
                        storage_uri,process_status,deleted,delete_token,updated_at)
                    VALUES (?,?,?,?,'DOCUMENT',?,?,'READY',?,?,TIMESTAMPADD(DAY,?,CURRENT_TIMESTAMP))
                    """, id(r,"id"), id(r,"projectId"), asset(id(r,"id")),
                    "file-" + id(r,"id") + "." + text(r,"priorityExtension"), number(r,"sizeBytes"),
                    "fixture://file/" + id(r,"id"), number(r,"deleted"),
                    number(r,"deleted") == 0 ? 0 : id(r,"id"), number(r,"recent") == 1 ? -1 : -8);
            }
            case "binding" -> insert("""
                INSERT INTO data_file_source_bindings(id,file_id,asset_uuid,project_id,mapping_id,
                    source_locator,source_path_digest,source_provider,size_bytes,source_state,
                    authority_mode,content_state,stable_observation_count,deleted,delete_token)
                VALUES (?,?,?,?,?,?,SHA2(?,256),?,?,?,?,?,?,?,?)
                """, id(r,"id"), id(r,"fileId"), asset(id(r,"fileId")), id(r,"projectId"), id(r,"mappingId"),
                number(r,"hasLocator") == 1 ? "/fixture/binding/" + id(r,"id") : "",
                "binding-" + id(r,"id"), text(r,"sourceProvider"), number(r,"sizeBytes"),
                text(r,"sourceState"), text(r,"authorityMode"), text(r,"contentState"),
                number(r,"stableCount"), number(r,"deleted"), number(r,"deleteToken") == 0 ? 0 : id(r,"id"));
            case "version" -> {
                storageObjects.add(new Object[] { id(r,"id"), "fixture/version/" + id(r,"id") });
                yield insert("""
                    INSERT INTO data_file_object_versions(id,file_id,storage_object_id,version_no,active,storage_state,size_bytes)
                    VALUES (?,?,?,?,1,?,1)
                    """, id(r,"id"), id(r,"fileId"), id(r,"id"), "fixture-" + id(r,"id"), text(r,"storageState"));
            }
            case "scan" -> insert("""
                INSERT INTO data_asset_scan_tasks(id,root_code,root_path,project_id,status,`recursive`,cancel_requested,
                    failed_count,completed_at,scan_report_json,deleted)
                VALUES (?,'P1',?,?,?,?,?,?,CASE WHEN ?=1 THEN CURRENT_TIMESTAMP ELSE NULL END,
                    JSON_OBJECT('sourceStateGateApplied',?),?)
                """, id(r,"id"), "/fixture/scan/" + id(r,"id"), id(r,"projectId"), text(r,"status"),
                number(r,"recursive"), number(r,"cancel"), number(r,"failed"), number(r,"completed"),
                text(r,"gate"), number(r,"deleted"));
            case "observation" -> insert("""
                INSERT INTO data_objectification_scan_observations(file_id,project_id,scan_task_id,observed_size_bytes,
                    readable,stable,complete_mapping_scan,source_state_gate_applied) VALUES (?,?,?,?,?,?,?,?)
                """, id(r,"fileId"), id(r,"projectId"), id(r,"scanId"), number(r,"sizeBytes"),
                number(r,"readable"), number(r,"stable"), number(r,"complete"), number(r,"gate"));
            case "migrationBlock" -> insert("""
                INSERT INTO data_object_migration_tasks(project_id,file_id,migration_status) VALUES (?,?,'FAILED')
                """, project(r), id(r,"fileId"));
            case "queueBlock" -> insert("""
                INSERT INTO data_objectification_job_items(job_id,project_id,file_id,item_status) VALUES (?,?,?,'FAILED')
                """, OFFSET, project(r), id(r,"fileId"));
            case "governanceBatch" -> insert("""
                INSERT INTO data_storage_reconciliation_batches(id,project_id,scan_gate_version,evidence_hash)
                VALUES (?,?,'P1',SHA2(?,256))
                """, id(r,"id"), id(r,"projectId"), "batch-" + id(r,"id"));
            case "governance" -> insert("""
                INSERT INTO data_storage_reconciliation_items(id,batch_id,project_id,source_file_id,candidate_file_id,
                    source_asset_uuid,source_file_name,source_path_digest,match_status,source_state_before,
                    evidence_hash,deleted,delete_token)
                VALUES (?,?,?,?,?,?,'isolated.bin',SHA2(?,256),?,'SOURCE_MISSING_CONFIRMED',SHA2(?,256),?,?)
                """, id(r,"id"), id(r,"batchId"), id(r,"projectId"), id(r,"sourceFileId"), id(r,"candidateFileId"),
                asset(id(r,"sourceFileId")), "governance-" + id(r,"id"), text(r,"matchStatus"),
                "evidence-" + id(r,"id"), number(r,"deleted"), number(r,"deleteToken") == 0 ? 0 : id(r,"id"));
            case "recentTicket" -> insert("""
                INSERT INTO data_file_access_tickets(ticket,file_id,project_id,user_id,action,expires_at)
                VALUES (?,?,?,1,'DOWNLOAD',TIMESTAMPADD(HOUR,1,CURRENT_TIMESTAMP))
                """, "fixture-" + id(r,"fileId") + "-" + id(r,"projectId"), id(r,"fileId"), id(r,"projectId"));
            case "roleProject" -> insert("""
                INSERT INTO core_user_project_roles(user_id,project_id,role_id) VALUES (1,?,1)
                """, id(r,"projectId"));
            default -> throw new IllegalStateException("Unknown fixture record type");
        };
    }

    private long project(JsonNode r) {
        Long project = fileProjects.get(id(r,"fileId"));
        if (project == null) throw new IllegalStateException("Fixture references unknown file");
        return project;
    }

    static String asset(long id) {
        return UUID.nameUUIDFromBytes(("isolated-file-" + id).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static Long id(JsonNode r, String key) {
        return r.path(key).isNull() || r.path(key).isMissingNode() ? null : OFFSET + r.path(key).asLong();
    }

    private static long number(JsonNode r, String key) { return r.path(key).asLong(); }
    private static String text(JsonNode r, String key) { return r.path(key).isNull() ? null : r.path(key).asText(); }
    private static ImportRow insert(String sql, Object... values) { return new ImportRow(sql, values); }
    private record ImportRow(String sql, Object[] values) {}
    static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }

    @Override public void close() { admin.execute("DROP DATABASE `" + schema + "`"); }
}
