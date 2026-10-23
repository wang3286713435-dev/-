package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.datasteward.asset.application.DynamicNasSourceBindingService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "NAS_P1_MYSQL_URL", matches = ".+")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class NasSourceBindingLocatorMysqlIntegrationTest {

    private static Fixture database;
    private static final List<Fixture> DATABASES = new ArrayList<>();

    @TempDir
    Path root;

    @Test
    @Order(1)
    void retiredLocatorCanBeObservedAndBoundAgainWithoutChangingHistory() throws Exception {
        Fixture fixture = database();
        migrate(fixture, "106");
        Seed seed = seed(fixture, root);
        JdbcTemplate jdbc = fixture.jdbc();
        jdbc.update("UPDATE data_file_resources SET deleted=1, delete_token=id, source_state='SOURCE_RETIRED' WHERE id=?", seed.oldFileId());
        jdbc.update("UPDATE data_file_source_bindings SET source_state='SOURCE_RETIRED', content_state='SOURCE_BLOCKED' WHERE id=?", seed.bindingId());
        Map<String, Object> before = jdbc.queryForMap("SELECT * FROM data_file_source_bindings WHERE id=?", seed.bindingId());
        var historyBefore = jdbc.queryForList("SELECT version, checksum FROM flyway_schema_history ORDER BY installed_rank");

        assertThat(migrate(fixture, null)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT version, checksum FROM flyway_schema_history WHERE CAST(version AS UNSIGNED)<=106 ORDER BY installed_rank")).isEqualTo(historyBefore);
        long sizeBytes = Files.size(seed.path());
        long mtimeMillis = Files.getLastModifiedTime(seed.path()).toMillis();
        var observed = fixture.transaction().execute(ignored -> fixture.service().observe(
            seed.mapping(), seed.path(), sizeBytes, mtimeMillis, 1L));
        long newFileId = insertFile(jdbc, seed.projectId(), seed.path());
        var bound = fixture.transaction().execute(ignored -> fixture.service().bindNew(
            newFileId, assetUuid(jdbc, newFileId), seed.mapping(), seed.path(),
            sizeBytes, mtimeMillis, observed, 1L));

        assertThat(bound.fileId()).isEqualTo(newFileId);
        Map<String, Object> after = jdbc.queryForMap("SELECT * FROM data_file_source_bindings WHERE id=?", seed.bindingId());
        before.forEach((key, value) -> assertThat(after.get(key)).as(key).isEqualTo(value));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_source_bindings WHERE project_id=?", Integer.class, seed.projectId())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT deleted FROM data_file_resources WHERE id=?", Integer.class, seed.oldFileId())).isEqualTo(1);
    }

    @Test
    @Order(2)
    void observationNeverReactivatesARetiredBindingEvenIfLegacyFileRowIsVisible() throws Exception {
        Fixture fixture = database();
        migrate(fixture, null);
        Seed seed = seed(fixture, root);
        fixture.jdbc().update("UPDATE data_file_source_bindings SET source_state='SOURCE_RETIRED' WHERE id=?", seed.bindingId());
        long sizeBytes = Files.size(seed.path());
        long mtimeMillis = Files.getLastModifiedTime(seed.path()).toMillis();

        var observation = fixture.transaction().execute(ignored -> fixture.service().observe(
            seed.mapping(), seed.path(), sizeBytes, mtimeMillis, 1L));

        assertThat(observation.fileId()).isNull();
        assertThat(fixture.jdbc().queryForObject("SELECT source_state FROM data_file_source_bindings WHERE id=?", String.class, seed.bindingId())).isEqualTo("SOURCE_RETIRED");
    }

    @Test
    @Order(3)
    void activeLocatorStillRejectsAnotherIdentityAndRollsBackTheWholeTransaction() throws Exception {
        Fixture fixture = database();
        Seed seed = seed(fixture, root);
        long sizeBytes = Files.size(seed.path());
        long mtimeMillis = Files.getLastModifiedTime(seed.path()).toMillis();
        int filesBefore = fixture.jdbc().queryForObject("SELECT COUNT(*) FROM data_file_resources WHERE project_id=?", Integer.class, seed.projectId());
        var observation = fixture.service().observe(seed.mapping(), seed.path(), sizeBytes, mtimeMillis, 1L);

        assertThatThrownBy(() -> fixture.transaction().executeWithoutResult(ignored -> {
            long duplicateFileId = insertFile(fixture.jdbc(), seed.projectId(), root.resolve("different-file.txt"));
            fixture.service().bindNew(duplicateFileId, assetUuid(fixture.jdbc(), duplicateFileId), seed.mapping(),
                seed.path(), sizeBytes, mtimeMillis, observation, 1L);
        })).isInstanceOf(DuplicateKeyException.class);

        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM data_file_resources WHERE project_id=?", Integer.class, seed.projectId())).isEqualTo(filesBefore);
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM data_file_source_bindings WHERE project_id=?", Integer.class, seed.projectId())).isEqualTo(1);
    }

    @Test
    @Order(4)
    void concurrentNewClaimsHaveOneWinnerAndTheLoserLeavesNoPartialFile() throws Exception {
        Fixture fixture = database();
        Seed seed = seed(fixture, root);
        fixture.jdbc().update("UPDATE data_file_resources SET deleted=1, delete_token=id WHERE id=?", seed.oldFileId());
        fixture.jdbc().update("UPDATE data_file_source_bindings SET source_state='SOURCE_RETIRED' WHERE id=?", seed.bindingId());
        long sizeBytes = Files.size(seed.path());
        long mtimeMillis = Files.getLastModifiedTime(seed.path()).toMillis();
        var observation = fixture.service().observe(seed.mapping(), seed.path(), sizeBytes, mtimeMillis, 1L);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var futures = new ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i = 0; i < 2; i++) {
                Path logicalPath = root.resolve("concurrent-" + i + ".txt");
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("fixture start timed out");
                    try {
                        fixture.transaction().executeWithoutResult(ignored -> {
                            long fileId = insertFile(fixture.jdbc(), seed.projectId(), logicalPath);
                            fixture.service().bindNew(fileId, assetUuid(fixture.jdbc(), fileId), seed.mapping(),
                                seed.path(), sizeBytes, mtimeMillis, observation, 1L);
                        });
                        return true;
                    } catch (DuplicateKeyException conflict) {
                        assertThat(conflict.getMessage()).contains("uk_file_source_binding_current_locator");
                        return false;
                    }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(List.of(futures.get(0).get(10, TimeUnit.SECONDS), futures.get(1).get(10, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(true, false);
        }
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM data_file_resources WHERE project_id=?", Integer.class, seed.projectId())).isEqualTo(2);
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(*) FROM data_file_source_bindings WHERE project_id=? AND current_locator_digest IS NOT NULL", Integer.class, seed.projectId())).isEqualTo(1);
    }

    @Test
    @Order(5)
    void equalContentsAtTwoPresentPathsNeverMergeFileIdentity() throws Exception {
        Fixture fixture = database();
        Seed seed = seed(fixture, root);
        Path copy = root.resolve("independent-copy.txt");
        Files.copy(seed.path(), copy);
        long sizeBytes = Files.size(copy);
        long mtimeMillis = Files.getLastModifiedTime(copy).toMillis();
        var observed = fixture.transaction().execute(ignored -> fixture.service().observe(
            seed.mapping(), copy, sizeBytes, mtimeMillis, 1L));
        assertThat(observed.fileId()).isNull();
        assertThat(observed.governanceRequired()).isFalse();
        long copyId = insertFile(fixture.jdbc(), seed.projectId(), copy);
        fixture.transaction().executeWithoutResult(ignored -> fixture.service().bindNew(
            copyId, assetUuid(fixture.jdbc(), copyId), seed.mapping(), copy,
            sizeBytes, mtimeMillis, observed, 1L));
        assertThat(copyId).isNotEqualTo(seed.oldFileId());
        assertThat(fixture.jdbc().queryForObject("SELECT COUNT(DISTINCT file_id) FROM data_file_source_bindings WHERE project_id=?", Integer.class, seed.projectId())).isEqualTo(2);
    }

    @Test
    @Order(6)
    void restoringHistoricalBindingCannotStealCurrentLocatorOrPartiallyRestoreFile() throws Exception {
        Fixture fixture = database();
        Seed seed = seed(fixture, root);
        fixture.jdbc().update("UPDATE data_file_resources SET deleted=1, delete_token=id, source_state='SOURCE_RETIRED' WHERE id=?", seed.oldFileId());
        fixture.jdbc().update("UPDATE data_file_source_bindings SET source_state='SOURCE_RETIRED' WHERE id=?", seed.bindingId());
        long sizeBytes = Files.size(seed.path());
        long mtimeMillis = Files.getLastModifiedTime(seed.path()).toMillis();
        var observed = fixture.service().observe(seed.mapping(), seed.path(), sizeBytes, mtimeMillis, 1L);
        long newFileId = insertFile(fixture.jdbc(), seed.projectId(), seed.path());
        fixture.transaction().executeWithoutResult(ignored -> fixture.service().bindNew(
            newFileId, assetUuid(fixture.jdbc(), newFileId), seed.mapping(), seed.path(),
            sizeBytes, mtimeMillis, observed, 1L));

        assertThatThrownBy(() -> fixture.transaction().executeWithoutResult(ignored -> {
            fixture.jdbc().update("UPDATE data_file_resources SET source_state='SOURCE_MISSING_CONFIRMED', row_version=row_version+1 WHERE id=?", seed.oldFileId());
            fixture.jdbc().update("UPDATE data_file_source_bindings SET source_state='SOURCE_MISSING_CONFIRMED' WHERE id=?", seed.bindingId());
        })).isInstanceOf(DuplicateKeyException.class);
        assertThat(fixture.jdbc().queryForObject("SELECT source_state FROM data_file_resources WHERE id=?", String.class, seed.oldFileId())).isEqualTo("SOURCE_RETIRED");
        assertThat(fixture.jdbc().queryForObject("SELECT source_state FROM data_file_source_bindings WHERE id=?", String.class, seed.bindingId())).isEqualTo("SOURCE_RETIRED");
    }

    @Test
    @Order(7)
    void freshSchemaAndRepeatedStartupPreserveExecutedMigrationHistory() {
        Fixture fresh = createDatabase();
        migrate(fresh, "107");
        var before = fresh.jdbc().queryForList("SELECT version, checksum, success FROM flyway_schema_history ORDER BY installed_rank");
        assertThat(migrate(fresh, "107")).isZero();
        assertThat(fresh.jdbc().queryForList("SELECT version, checksum, success FROM flyway_schema_history ORDER BY installed_rank")).isEqualTo(before);
        assertThat(fresh.jdbc().queryForObject("SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history", Integer.class)).isEqualTo(107);
        assertThat(fresh.jdbc().queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success=0", Integer.class)).isZero();
    }

    private static synchronized Fixture database() {
        if (database != null) return database;
        database = createDatabase();
        return database;
    }

    private static Fixture createDatabase() {
        String url = System.getenv("NAS_P1_MYSQL_URL");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/mysql(?:\\?.*)?")) {
            throw new IllegalStateException("Only an isolated loopback MySQL admin URL is allowed");
        }
        int port = Integer.parseInt(url.split(":")[3].split("/")[0]);
        if (port == 3306) throw new IllegalStateException("Default production MySQL port is forbidden");
        String user = System.getenv().getOrDefault("NAS_P1_MYSQL_USER", "root");
        String password = System.getenv().getOrDefault("NAS_P1_MYSQL_PASSWORD", "");
        DriverManagerDataSource admin = new DriverManagerDataSource(url, user, password);
        JdbcTemplate adminJdbc = new JdbcTemplate(admin);
        assertThat(adminJdbc.queryForObject("SELECT VERSION()", String.class)).matches("8\\.(0\\.39|4\\.[0-9]+).*" );
        String schema = "nas_p1_" + UUID.randomUUID().toString().replace("-", "");
        adminJdbc.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        String scopedUrl = url.replace("/mysql", "/" + schema);
        DriverManagerDataSource dataSource = new DriverManagerDataSource(scopedUrl, user, password);
        Fixture fixture = new Fixture(adminJdbc, schema, dataSource, new JdbcTemplate(dataSource),
            new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
            new DynamicNasSourceBindingService(new NamedParameterJdbcTemplate(dataSource)));
        DATABASES.add(fixture);
        return fixture;
    }

    private static int migrate(Fixture fixture, String target) {
        var configuration = Flyway.configure().dataSource(fixture.dataSource())
            .locations("classpath:db/migration").cleanDisabled(true);
        configuration.target(target == null ? "107" : target);
        return configuration.load().migrate().migrationsExecuted;
    }

    private static Seed seed(Fixture fixture, Path root) throws Exception {
        JdbcTemplate jdbc = fixture.jdbc();
        String suffix = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,?, 'TEST')", "NAS-P1-" + suffix, "Isolated NAS P1");
        long projectId = jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?", Long.class, "NAS-P1-" + suffix);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS',?,'PREFIX')", projectId, root.toString());
        long mappingId = jdbc.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?", Long.class, projectId);
        Path path = root.resolve("fixture.txt");
        Files.writeString(path, "isolated file bytes");
        long fileId = insertFile(jdbc, projectId, path);
        var mapping = new PathMappingResponse(mappingId, projectId, null, null, "NAS", root.toString(), "PREFIX", true, 0, null, Instant.now());
        long sizeBytes = Files.size(path);
        long mtimeMillis = Files.getLastModifiedTime(path).toMillis();
        var observed = fixture.transaction().execute(ignored -> fixture.service().observe(
            mapping, path, sizeBytes, mtimeMillis, 1L));
        fixture.transaction().executeWithoutResult(ignored -> fixture.service().bindNew(
            fileId, assetUuid(jdbc, fileId), mapping, path, sizeBytes,
            mtimeMillis, observed, 1L));
        long bindingId = jdbc.queryForObject("SELECT id FROM data_file_source_bindings WHERE file_id=?", Long.class, fileId);
        return new Seed(projectId, fileId, bindingId, path, mapping);
    }

    private static long insertFile(JdbcTemplate jdbc, long projectId, Path path) {
        String assetUuid = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO data_file_resources(project_id,asset_uuid,original_name,file_kind,
                size_bytes,storage_uri,storage_provider,storage_key)
            VALUES (?,?,'fixture.txt','DOCUMENT',19,?,'NAS',?)
            """, projectId, assetUuid, "nas://" + path, path.toString());
        return jdbc.queryForObject("SELECT id FROM data_file_resources WHERE asset_uuid=?", Long.class, assetUuid);
    }

    private static String assetUuid(JdbcTemplate jdbc, long fileId) {
        return jdbc.queryForObject("SELECT asset_uuid FROM data_file_resources WHERE id=?", String.class, fileId);
    }

    @AfterAll
    static void cleanup() {
        for (Fixture fixture : DATABASES) fixture.admin().execute("DROP DATABASE `" + fixture.schema() + "`");
    }

    private record Fixture(JdbcTemplate admin, String schema, DriverManagerDataSource dataSource,
        JdbcTemplate jdbc, TransactionTemplate transaction, DynamicNasSourceBindingService service) {}

    private record Seed(long projectId, long oldFileId, long bindingId, Path path, PathMappingResponse mapping) {}
}
