package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageProviderHealthResponse;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

class StorageObjectIntegritySweepServiceTest {

    private EmbeddedDatabase database;
    private JdbcTemplate jdbc;
    private StorageService storageService;

    @BeforeEach
    void setUp() {
        database = new EmbeddedDatabaseBuilder()
            .generateUniqueName(true)
            .setType(EmbeddedDatabaseType.H2)
            .build();
        jdbc = new JdbcTemplate(database);
        createSchema(database);
        storageService = Mockito.mock(StorageService.class);
        when(storageService.defaultBucketFor("MINIO")).thenReturn("objects-main");
        when(storageService.providerHealth()).thenReturn(java.util.List.of(
            new StorageProviderHealthResponse(
                "MINIO", "MinIO", true, true, true, false, null)));
    }

    @AfterEach
    void tearDown() {
        database.shutdown();
    }

    @Test
    void confirmsAMissingObjectTwiceBeforeReturningItToTheExistingQueue() {
        insertFixture("MINIO", "objects-main");
        when(storageService.probeObject("MINIO", "objects-main", "objects/fixture", 128L))
            .thenReturn(new StorageService.ObjectProbeResult(
                false, false, true, null, null, "OBJECT_MISSING"));
        StorageObjectIntegritySweepService service = service();

        StorageObjectIntegritySweepService.SweepResult first = service.runAutomaticBatch();
        assertThat(first.pendingConfirmationCount()).isEqualTo(1);
        assertThat(storageState()).isEqualTo("OBJECT_STORED");

        StorageObjectIntegritySweepService.SweepResult second = service.runAutomaticBatch();
        assertThat(second.repairRequiredCount()).isEqualTo(1);
        assertThat(storageState()).isEqualTo("OBJECT_REPAIR_REQUIRED");
    }

    @Test
    void confirmsNonCanonicalMissingObjectsTwiceBeforeReturningThemToTheQueue() {
        insertFixture("MINIO", "retired-bucket");
        when(storageService.probeObject("MINIO", "retired-bucket", "objects/fixture", 128L))
            .thenReturn(new StorageService.ObjectProbeResult(
                false, false, true, null, null, "OBJECT_MISSING"));
        StorageObjectIntegritySweepService service = service();

        StorageObjectIntegritySweepService.SweepResult first = service.runAutomaticBatch();
        StorageObjectIntegritySweepService.SweepResult second = service.runAutomaticBatch();

        assertThat(first.pendingConfirmationCount()).isEqualTo(1);
        assertThat(second.repairRequiredCount()).isEqualTo(1);
        assertThat(storageState()).isEqualTo("OBJECT_REPAIR_REQUIRED");
    }

    @Test
    void keepsReadableNonCanonicalObjectsAvailable() {
        insertFixture("MINIO", "retired-bucket");
        when(storageService.probeObject("MINIO", "retired-bucket", "objects/fixture", 128L))
            .thenReturn(new StorageService.ObjectProbeResult(
                true, true, false, 128L, "etag", null));

        StorageObjectIntegritySweepService.SweepResult result = service().runAutomaticBatch();

        assertThat(result.verifiedCount()).isEqualTo(1);
        assertThat(storageState()).isEqualTo("OBJECT_STORED");
    }

    @Test
    void rotatesVerifiedObjectsWithoutChangingTheirStorageState() {
        insertFixture("MINIO", "objects-main");
        when(storageService.probeObject("MINIO", "objects-main", "objects/fixture", 128L))
            .thenReturn(new StorageService.ObjectProbeResult(
                true, true, false, 128L, "etag", null));

        StorageObjectIntegritySweepService.SweepResult result = service().runAutomaticBatch();

        assertThat(result.verifiedCount()).isEqualTo(1);
        assertThat(storageState()).isEqualTo("OBJECT_STORED");
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(1) FROM data_file_object_versions WHERE last_verified_at IS NOT NULL",
            Integer.class)).isEqualTo(1);
    }

    private StorageObjectIntegritySweepService service() {
        return new StorageObjectIntegritySweepService(
            new NamedParameterJdbcTemplate(database), storageService, true, 100, 2);
    }

    private void insertFixture(String provider, String bucket) {
        jdbc.update("INSERT INTO data_objectification_autopilot VALUES (1, 'RUNNING', 7)");
        jdbc.update("INSERT INTO core_projects VALUES (503, 0, 'ACTIVE', 'ACTIVE')");
        jdbc.update("INSERT INTO data_file_resources VALUES (3813, 503, 128, 0)");
        jdbc.update(
            "INSERT INTO data_storage_objects "
                + "(id, provider, bucket, object_key, size_bytes, deleted, last_verified_at) "
                + "VALUES (31, ?, ?, 'objects/fixture', 128, 0, NULL)",
            provider,
            bucket);
        jdbc.update(
            "INSERT INTO data_file_object_versions "
                + "(id, file_id, storage_object_id, size_bytes, active, deleted, storage_state, "
                + "migration_status, last_verified_at, created_at, updated_by) "
                + "VALUES (32, 3813, 31, 128, 1, 0, 'OBJECT_STORED', "
                + "'COMPLETED', NULL, CURRENT_TIMESTAMP, 7)");
    }

    private String storageState() {
        return jdbc.queryForObject(
            "SELECT storage_state FROM data_file_object_versions WHERE id = 32",
            String.class);
    }

    private void createSchema(DataSource dataSource) {
        JdbcTemplate schema = new JdbcTemplate(dataSource);
        schema.execute("""
            CREATE TABLE data_objectification_autopilot (
                id BIGINT PRIMARY KEY,
                autopilot_status VARCHAR(32),
                operator_user_id BIGINT
            )
            """);
        schema.execute("""
            CREATE TABLE core_projects (
                id BIGINT PRIMARY KEY,
                deleted INT,
                status VARCHAR(32),
                asset_status VARCHAR(32)
            )
            """);
        schema.execute("""
            CREATE TABLE data_file_resources (
                id BIGINT PRIMARY KEY,
                project_id BIGINT,
                size_bytes BIGINT,
                deleted INT
            )
            """);
        schema.execute("""
            CREATE TABLE data_storage_objects (
                id BIGINT PRIMARY KEY,
                provider VARCHAR(32),
                bucket VARCHAR(255),
                object_key VARCHAR(512),
                size_bytes BIGINT,
                deleted INT,
                last_verified_at TIMESTAMP
            )
            """);
        schema.execute("""
            CREATE TABLE data_file_object_versions (
                id BIGINT PRIMARY KEY,
                file_id BIGINT,
                storage_object_id BIGINT,
                size_bytes BIGINT,
                active INT,
                deleted INT,
                storage_state VARCHAR(64),
                migration_status VARCHAR(64),
                last_verified_at TIMESTAMP,
                created_at TIMESTAMP,
                updated_by BIGINT
            )
            """);
    }
}
