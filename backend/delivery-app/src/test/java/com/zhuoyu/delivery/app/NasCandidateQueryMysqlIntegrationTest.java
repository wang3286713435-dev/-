package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.revision.ObjectifiedFileRevisionProjector;
import com.zhuoyu.delivery.datasteward.storage.StorageMigrationApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.dao.QueryTimeoutException;

@EnabledIfEnvironmentVariable(named = "NAS_CANDIDATE_MYSQL_URL", matches = ".+")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class NasCandidateQueryMysqlIntegrationTest {
    private static NasCandidateQueryFixture fixture;
    private static final Map<String, Object> evidence = new LinkedHashMap<>();
    private static List<Map<String, Object>> history;
    private static final long SQL_ACTOR = 9_000_000_000L;
    private static long nextCaseId = 8_000_000_000L;

    @BeforeAll
    static void setup() throws Exception {
        fixture = new NasCandidateQueryFixture();
        history = fixture.jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank");
        assertThat(fixture.jdbc.queryForObject("SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history", Integer.class)).isEqualTo(106);
        evidence.put("snapshotSha256", fixture.snapshotSha);
        evidence.put("snapshotRows", fixture.counts);
        evidence.put("mysql", fixture.jdbc.queryForObject("SELECT VERSION()", String.class));
    }

    @Test
    @Order(2)
    void deidentifiedFormalSnapshotHasExactlyTheSameCandidatesCountsAndPriorities() throws Exception {
        Queries queries = captureQueries();
        var params = parameters(1L);
        String oldStats = resource("v106-stats.sql");
        String oldPreflight = resource("v106-preflight.sql");
        long started = System.nanoTime();
        fixture.jdbc.setQueryTimeout(3);
        try {
            fixture.named.queryForList(oldStats, params);
            evidence.put("snapshotOldStatsTimedOut", false);
        } catch (QueryTimeoutException expected) {
            evidence.put("snapshotOldStatsTimedOut", true);
        } finally {
            evidence.put("snapshotOldProbeMs", elapsed(started));
            fixture.jdbc.setQueryTimeout(60);
        }
        Reference reference = reference(oldStats, params);
        started = System.nanoTime();
        var newRows = fixture.named.queryForList(queries.stats(), params);
        evidence.put("snapshotNewStatsMs", elapsed(started));
        assertThat(stats(newRows)).isEqualTo(reference.stats());
        var newFiles = fixture.named.queryForList(membership(queries.stats()), params, Long.class);
        assertThat(newFiles).containsExactlyInAnyOrderElementsOf(reference.files());
        assertThat(fixture.named.queryForObject(queries.preflight(), params, Boolean.class))
            .isEqualTo(fixture.named.queryForObject(oldPreflight, params, Boolean.class));
        assertThat(fixture.named.queryForList(queries.stats(), parameters(-1L))).isEmpty();
        evidence.put("snapshotCandidateFiles", newFiles.size());
        evidence.put("snapshotCandidateProjects", newRows.size());
        evidence.put("snapshotSetEquality", true);
        String plan = fixture.named.queryForObject("EXPLAIN FORMAT=JSON " + queries.stats(), params, String.class);
        evidence.put("newExplain", NasCandidateQueryFixture.JSON.readTree(plan));
        List<String> bindingAccess = new ArrayList<>();
        findBindingAccess(NasCandidateQueryFixture.JSON.readTree(plan), bindingAccess);
        assertThat(bindingAccess).isNotEmpty().doesNotContain("ALL");
    }

    @Test
    @Order(3)
    void independentReferenceMatchesNativeOldSqlForPositiveAndFailClosedCases() throws Exception {
        fixture.jdbc.update("""
            INSERT INTO core_users(id,username,password_hash,display_name,status)
            VALUES (?,'p1-isolated-query-actor','disabled-fixture','SQL fixture','DISABLED')
            """, SQL_ACTOR);
        var expected = new TreeMap<Long, Stat>();
        Case plain = accepted(expected, "bin", 5);
        fixture.jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id) VALUES (?,?,2)", SQL_ACTOR, plain.id());
        accepted(expected, "ifc", 2);
        accepted(expected, "pdf", 3);
        Case recent = accepted(expected, "bin", 4);
        fixture.jdbc.update("UPDATE data_file_resources SET updated_at=CURRENT_TIMESTAMP WHERE id=?", recent.id());
        Case hot = accepted(expected, "bin", 1);
        fixture.jdbc.update("""
            INSERT INTO data_file_access_tickets(ticket,file_id,project_id,user_id,action,expires_at)
            VALUES ('p1-priority-fixture',?,?,?,'DOWNLOAD',TIMESTAMPADD(HOUR,1,CURRENT_TIMESTAMP))
            """, hot.id(), hot.id(), SQL_ACTOR);
        Case changed = accepted(expected, "bin", 5);
        objectVersion(changed, "OBJECT_STORED");
        fixture.jdbc.update("UPDATE data_file_source_bindings SET content_state='CONTENT_CHANGE_READY' WHERE id=?", changed.id());
        Case repair = accepted(expected, "bin", 5);
        objectVersion(repair, "OBJECT_REPAIR_REQUIRED");
        fixture.jdbc.update("UPDATE data_file_source_bindings SET content_state='IN_SYNC' WHERE id=?", repair.id());
        Case deletedGovernance = accepted(expected, "bin", 5);
        governance(deletedGovernance, null, "AMBIGUOUS", true);
        Case unambiguous = accepted(expected, "bin", 5);
        governance(unambiguous, null, "NO_MATCH", false);

        Case ambiguitySource = seedCase("bin");
        Case ambiguityCandidate = seedCase("bin");
        governance(ambiguitySource, ambiguityCandidate, "AMBIGUOUS", false);
        for (String column : List.of("readable", "stable", "complete_mapping_scan", "source_state_gate_applied")) {
            Case c = seedCase("bin");
            fixture.jdbc.update("UPDATE data_objectification_scan_observations SET " + column + "=0 WHERE file_id=?", c.id());
        }
        Case badSize = seedCase("bin");
        fixture.jdbc.update("UPDATE data_objectification_scan_observations SET observed_size_bytes=65 WHERE file_id=?", badSize.id());
        Case partialScan = seedCase("bin");
        fixture.jdbc.update("UPDATE data_asset_scan_tasks SET status='FAILED',failed_count=1 WHERE id=?", partialScan.id());
        Case gate = seedCase("bin");
        fixture.jdbc.update("UPDATE data_asset_scan_tasks SET scan_report_json=JSON_OBJECT('sourceStateGateApplied',CAST('false' AS JSON)) WHERE id=?", gate.id());
        Case unstable = seedCase("bin");
        fixture.jdbc.update("UPDATE data_file_source_bindings SET stable_observation_count=1 WHERE id=?", unstable.id());
        Case retired = seedCase("bin");
        fixture.jdbc.update("UPDATE data_file_source_bindings SET source_state='SOURCE_RETIRED' WHERE id=?", retired.id());
        Case disabledMapping = seedCase("bin");
        fixture.jdbc.update("UPDATE data_asset_project_path_mappings SET enabled=0 WHERE id=?", disabledMapping.id());
        Case deleted = seedCase("bin");
        fixture.jdbc.update("UPDATE data_file_resources SET deleted=1,delete_token=id WHERE id=?", deleted.id());
        Case archived = seedCase("bin");
        fixture.jdbc.update("UPDATE core_projects SET status='ARCHIVED' WHERE id=?", archived.id());
        Case archivedAsset = seedCase("bin");
        fixture.jdbc.update("UPDATE core_projects SET asset_status='ARCHIVED' WHERE id=?", archivedAsset.id());
        Case unauthorized = seedCase("bin");
        fixture.jdbc.update("DELETE FROM core_user_project_roles WHERE user_id=? AND project_id=?", SQL_ACTOR, unauthorized.id());
        Case busy = seedCase("bin");
        fixture.jdbc.update("INSERT INTO data_objectification_job_items(job_id,project_id,file_id,item_status) VALUES (?,?,?,'FAILED')", NasCandidateQueryFixture.OFFSET, busy.id(), busy.id());
        Case migrating = seedCase("bin");
        fixture.jdbc.update("INSERT INTO data_object_migration_tasks(project_id,file_id,migration_status) VALUES (?,?,'FAILED')", migrating.id(), migrating.id());
        Case stored = seedCase("bin");
        objectVersion(stored, "OBJECT_STORED");
        Case oversized = seedCase("bin");
        long tooLarge = ((Number) parameters(SQL_ACTOR).getValue("maxFileSizeBytes")).longValue() + 1;
        fixture.jdbc.update("UPDATE data_file_source_bindings SET size_bytes=? WHERE id=?", tooLarge, oversized.id());
        fixture.jdbc.update("UPDATE data_objectification_scan_observations SET observed_size_bytes=? WHERE file_id=?", tooLarge, oversized.id());

        var params = parameters(SQL_ACTOR);
        String old = resource("v106-stats.sql");
        var nativeRows = fixture.named.queryForList(old, params);
        assertThat(stats(nativeRows)).isEqualTo(expected);
        assertThat(reference(old, params).stats()).isEqualTo(expected);
        assertThat(stats(fixture.named.queryForList(captureQueries().stats(), params))).isEqualTo(expected);
        assertThat(fixture.named.queryForList(membership(captureQueries().stats()), params, Long.class))
            .containsExactlyInAnyOrderElementsOf(expected.keySet());
        evidence.put("controlledPositiveCases", expected.size());
        evidence.put("controlledTotalCases", nextCaseId - 8_000_000_000L);
        evidence.put("nativeOldSqlAndIndependentReferenceAgree", true);
    }

    @Test
    @Order(4)
    void thousandNewFilesOnFormalScaleRemainExactAndWithinQueryBudget() throws Exception {
        Case group = seedCase("bin");
        fixture.jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id) VALUES (1,?,1)", group.id());
        List<Object[]> files = new ArrayList<>();
        List<Object[]> bindings = new ArrayList<>();
        List<Object[]> observations = new ArrayList<>();
        for (int i = 1; i < 1000; i++) {
            long id = ++nextCaseId;
            files.add(new Object[] { id, group.id(), NasCandidateQueryFixture.asset(id), "fixture://workload/" + id });
            bindings.add(new Object[] { id, id, NasCandidateQueryFixture.asset(id), group.id(), group.id(), "/fixture/workload/" + id, "workload-" + id });
            observations.add(new Object[] { id, group.id(), group.id() });
        }
        fixture.jdbc.batchUpdate("""
            INSERT INTO data_file_resources(id,project_id,asset_uuid,original_name,file_kind,size_bytes,storage_uri,updated_at)
            VALUES (?,?,?,'workload.bin','DOCUMENT',64,?,TIMESTAMPADD(DAY,-8,CURRENT_TIMESTAMP))
            """, files);
        fixture.jdbc.batchUpdate("""
            INSERT INTO data_file_source_bindings(id,file_id,asset_uuid,project_id,mapping_id,source_locator,
                source_path_digest,size_bytes,content_state,stable_observation_count)
            VALUES (?,?,?,?,?,?,SHA2(?,256),64,'NEW_CONTENT_READY',2)
            """, bindings);
        fixture.jdbc.batchUpdate("""
            INSERT INTO data_objectification_scan_observations(file_id,project_id,scan_task_id,observed_size_bytes,
                readable,stable,complete_mapping_scan,source_state_gate_applied) VALUES (?,?,?,64,1,1,1,1)
            """, observations);
        fixture.jdbc.execute("ANALYZE TABLE core_user_project_roles,data_file_source_bindings,data_file_resources,data_objectification_scan_observations");
        var params = parameters(1L);
        var queries = captureQueries();
        var old = resource("v106-stats.sql");
        Reference reference = reference(old, params);
        List<Long> durations = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            long started = System.nanoTime();
            var result = stats(fixture.named.queryForList(queries.stats(), params));
            durations.add(elapsed(started));
            assertThat(result).isEqualTo(reference.stats());
            assertThat(result.get(group.id())).isEqualTo(new Stat(1000, 5));
        }
        assertThat(fixture.named.queryForList(membership(queries.stats()), params, Long.class))
            .containsExactlyInAnyOrderElementsOf(reference.files());
        evidence.put("newWorkloadFiles", 1000);
        evidence.put("workloadQueryMs", durations);
        evidence.put("workloadSetEquality", true);
        assertThat(durations.stream().sorted().toList().get(1)).isLessThan(2000L);
        assertThat(durations).allMatch(duration -> duration < 5000L);
        assertThat(fixture.named.queryForObject(queries.preflight(), params, Boolean.class)).isTrue();
    }

    private static Case accepted(Map<Long, Stat> expected, String extension, int priority) {
        Case result = seedCase(extension);
        expected.put(result.id(), new Stat(1, priority));
        return result;
    }

    private static Case seedCase(String extension) {
        long id = ++nextCaseId;
        fixture.jdbc.update("INSERT INTO core_projects(id,code,name,industry_type) VALUES (?,?,'Isolated case','TEST')", id, "P1-case-" + id);
        fixture.jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id) VALUES (?,?,1)", SQL_ACTOR, id);
        fixture.jdbc.update("INSERT INTO data_asset_project_path_mappings(id,project_id,nas_path) VALUES (?,?,?)", id, id, "/fixture/case/" + id);
        fixture.jdbc.update("""
            INSERT INTO data_file_resources(id,project_id,asset_uuid,original_name,file_kind,size_bytes,storage_uri,updated_at)
            VALUES (?,?,?,?,'DOCUMENT',64,?,TIMESTAMPADD(DAY,-8,CURRENT_TIMESTAMP))
            """, id, id, NasCandidateQueryFixture.asset(id), "case." + extension, "fixture://case/" + id);
        fixture.jdbc.update("""
            INSERT INTO data_file_source_bindings(id,file_id,asset_uuid,project_id,mapping_id,source_locator,
                source_path_digest,size_bytes,source_state,content_state,stable_observation_count)
            VALUES (?,?,?,?,?,?,SHA2(?,256),64,'SOURCE_ACTIVE','NEW_CONTENT_READY',2)
            """, id, id, NasCandidateQueryFixture.asset(id), id, id, "/fixture/case/" + id, "case-" + id);
        fixture.jdbc.update("""
            INSERT INTO data_asset_scan_tasks(id,root_code,root_path,project_id,status,`recursive`,completed_at,scan_report_json)
            VALUES (?,'P1',?,?,'SUCCEEDED',1,CURRENT_TIMESTAMP,JSON_OBJECT('sourceStateGateApplied',CAST('true' AS JSON)))
            """, id, "/fixture/case/" + id, id);
        fixture.jdbc.update("""
            INSERT INTO data_objectification_scan_observations(file_id,project_id,scan_task_id,
                observed_size_bytes,readable,stable,complete_mapping_scan,source_state_gate_applied)
            VALUES (?,?,?,64,1,1,1,1)
            """, id, id, id);
        return new Case(id);
    }

    private static void objectVersion(Case c, String state) {
        fixture.jdbc.update("""
            INSERT INTO data_storage_objects(id,provider,bucket,object_key,storage_state,size_bytes)
            VALUES (?,'MINIO','isolated-no-objects',?,'OBJECT_STORED',64)
            """, c.id(), "case/" + c.id());
        fixture.jdbc.update("""
            INSERT INTO data_file_object_versions(file_id,storage_object_id,version_no,active,storage_state,size_bytes)
            VALUES (?,?,'V1',1,?,64)
            """, c.id(), c.id(), state);
    }

    private static void governance(Case source, Case candidate, String state, boolean deleted) {
        fixture.jdbc.update("""
            INSERT INTO data_storage_reconciliation_batches(id,project_id,scan_gate_version,evidence_hash)
            VALUES (?,?,'P1',SHA2(?,256))
            """, source.id(), source.id(), "case-" + source.id());
        fixture.jdbc.update("""
            INSERT INTO data_storage_reconciliation_items(batch_id,project_id,source_file_id,candidate_file_id,
                source_asset_uuid,source_file_name,source_path_digest,match_status,source_state_before,evidence_hash,deleted)
            VALUES (?,?,?,?,?,'isolated.bin',SHA2(?,256),?,'SOURCE_MISSING_CONFIRMED',SHA2(?,256),?)
            """, source.id(), source.id(), source.id(), candidate == null ? null : candidate.id(),
            NasCandidateQueryFixture.asset(source.id()), "case-" + source.id(), state, "evidence-" + source.id(), deleted ? 1 : 0);
    }

    private record Case(long id) {}

    // Evaluate only the old correlated OR independently; all other old SQL gates stay intact.
    static String referenceSql(String oldSql) {
        int from = oldSql.indexOf("FROM data_file_source_bindings binding");
        String relation = oldSql.substring(from, oldSql.lastIndexOf("GROUP BY f.project_id"));
        int lastExclusion = relation.lastIndexOf("AND NOT EXISTS (");
        assertThat(relation.substring(lastExclusion).replaceAll("\\s+", " ").trim()).isEqualTo(
            "AND NOT EXISTS ( SELECT 1 FROM data_storage_reconciliation_items governance "
                + "WHERE governance.deleted = 0 AND governance.match_status = 'AMBIGUOUS' "
                + "AND (governance.source_file_id = f.id OR governance.candidate_file_id = f.id) )");
        int caseStart = oldSql.indexOf("CASE");
        String priority = oldSql.substring(caseStart, oldSql.indexOf("END", caseStart) + 3);
        return "SELECT STRAIGHT_JOIN f.id, f.project_id, " + priority + " AS priority_rank " + relation.substring(0, lastExclusion);
    }

    private static Reference reference(String oldSql, MapSqlParameterSource params) {
        var rows = fixture.named.queryForList(referenceSql(oldSql), params);
        var blocked = new HashSet<Long>();
        fixture.jdbc.query("""
            SELECT source_file_id,candidate_file_id FROM data_storage_reconciliation_items
            WHERE deleted=0 AND match_status='AMBIGUOUS'
            """, result -> {
                blocked.add(result.getLong("source_file_id"));
                long candidate = result.getLong("candidate_file_id");
                if (!result.wasNull()) blocked.add(candidate);
            });
        var files = new HashSet<Long>();
        var grouped = new TreeMap<Long, Stat>();
        for (var row : rows) {
            long file = ((Number) row.get("id")).longValue();
            if (blocked.contains(file)) continue;
            files.add(file);
            long project = ((Number) row.get("project_id")).longValue();
            int rank = ((Number) row.get("priority_rank")).intValue();
            grouped.compute(project, (ignored, previous) -> previous == null
                ? new Stat(1, rank) : new Stat(previous.count() + 1, Math.min(previous.priority(), rank)));
        }
        return new Reference(files.stream().sorted().toList(), grouped);
    }

    private static Map<Long, Stat> stats(List<Map<String, Object>> rows) {
        var result = new TreeMap<Long, Stat>();
        rows.forEach(row -> result.put(((Number) row.get("project_id")).longValue(),
            new Stat(((Number) row.get("row_count")).longValue(), ((Number) row.get("priority_rank")).intValue())));
        return result;
    }

    private record Stat(long count, int priority) {}
    private record Reference(List<Long> files, Map<Long, Stat> stats) {}

    private static void findBindingAccess(com.fasterxml.jackson.databind.JsonNode node, List<String> result) {
        if (node.isObject() && node.path("table_name").asText().equals("binding")) result.add(node.path("access_type").asText());
        node.elements().forEachRemaining(child -> findBindingAccess(child, result));
    }

    private static MapSqlParameterSource parameters(long userId) {
        return new MapSqlParameterSource("userId", userId)
            .addValue("maxFileSizeBytes", ReflectionTestUtils.getField(
                StorageMigrationApplicationService.class, "QUEUE_MAX_FILE_SIZE_BYTES"));
    }

    private static String resource(String name) throws Exception {
        try (var input = new ClassPathResource("nas-candidates/" + name).getInputStream()) {
            return new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    static String membership(String sql) {
        int start = sql.indexOf("FROM (\n");
        if (start < 0) start = sql.indexOf("FROM data_file_source_bindings binding");
        if (start < 0) throw new IllegalStateException("Missing candidate relation");
        return "SELECT DISTINCT STRAIGHT_JOIN f.id " + sql.substring(start, sql.lastIndexOf("GROUP BY f.project_id"));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Queries captureQueries() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(any(String.class), any(MapSqlParameterSource.class), eq(Boolean.class))).thenReturn(true);
        when(jdbc.query(any(String.class), any(MapSqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());
        var service = new StorageMigrationApplicationService(jdbc, mock(AssetApplicationService.class),
            mock(StorageService.class), mock(AuditLogApplicationService.class),
            mock(PlatformTransactionManager.class), mock(SystemRoleApplicationService.class),
            mock(ObjectifiedFileRevisionProjector.class));
        ReflectionTestUtils.invokeMethod(service, "autopilotCandidateStats", 1L);
        ArgumentCaptor<String> stats = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> preflight = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(stats.capture(), any(MapSqlParameterSource.class), any(RowMapper.class));
        verify(jdbc).queryForObject(preflight.capture(), any(MapSqlParameterSource.class), eq(Boolean.class));
        return new Queries(stats.getValue(), preflight.getValue());
    }

    private record Queries(String stats, String preflight) {}

    private static long elapsed(long started) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started); }

    @AfterAll
    static void cleanup() throws Exception {
        try {
            if (fixture != null && history != null) {
                assertThat(fixture.migrate("106")).isZero();
                assertThat(fixture.jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank")).isEqualTo(history);
                evidence.put("v106MigrationHistoryUnchanged", true);
            }
            String directory = System.getenv("NAS_CANDIDATE_EVIDENCE_DIR");
            if (directory != null && fixture != null) {
                String version = String.valueOf(evidence.get("mysql")).replaceAll("[^a-zA-Z0-9.-]", "_");
                Files.writeString(Path.of(directory).resolve("mysql-" + version + "-candidate-evidence.json"),
                    NasCandidateQueryFixture.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
            }
        } finally {
            if (fixture != null) fixture.close();
        }
    }
}
