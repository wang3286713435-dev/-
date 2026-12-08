package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceBinding;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceExecutionScope;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantRequest;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantTestSupport;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.SetBucketVersioningArgs;
import io.minio.messages.VersioningConfiguration;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class MacLegacyIfcPinnedPrefixIntegrationTest {
    @Test
    void usesRealMysqlAndExactMinioVersionsWithoutChangingAnyOriginal() throws Exception {
        String mysql = System.getenv("MAC_LEGACY_IFC_TEST_MYSQL");
        String endpoint = System.getenv("MAC_LEGACY_IFC_TEST_MINIO");
        assumeTrue(mysql != null && endpoint != null, "private integration endpoints only");
        assertThat(mysql).matches("jdbc:mysql://127\\.0\\.0\\.1:[1-9][0-9]*/mac_legacy_ifc_fixture");
        assertThat(endpoint).matches("http://127\\.0\\.0\\.1:[1-9][0-9]*");
        String password = "local-only-fixture-031";
        var ds = new DriverManagerDataSource(mysql, "fixture", password);
        var jdbc = new JdbcTemplate(ds);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()", Integer.class))
            .as("never seed an existing database").isZero();
        createSchema(jdbc);
        var settings = new StorageProperties();
        var minio = new StorageProperties.ObjectStorageProvider();
        minio.setEnabled(true);
        minio.setEndpoint(endpoint);
        minio.setAccessKey("fixture");
        minio.setSecretKey(password);
        minio.setDefaultBucket("mac-legacy-ifc-fixture");
        settings.setMinio(minio);
        var client = MinioClient.builder().endpoint(endpoint).credentials("fixture", password).build();
        String versionedBucket = "mac-legacy-ifc-fixture";
        String unversionedBucket = "mac-legacy-ifc-unversioned";
        String key = "\u6a21\u578b/\u5730\u4e0b\u5ba4 + sample.ifc";
        client.makeBucket(MakeBucketArgs.builder().bucket(versionedBucket).build());
        client.makeBucket(MakeBucketArgs.builder().bucket(unversionedBucket).build());
        client.setBucketVersioning(SetBucketVersioningArgs.builder().bucket(versionedBucket)
            .config(new VersioningConfiguration(VersioningConfiguration.Status.ENABLED, null)).build());
        byte[] content = new byte[20_000];
        Arrays.fill(content, (byte) ' ');
        byte[] start = "ISO-10303-21;HEADER;".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(start, 0, content, 0, start.length);
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        String version = put(client, versionedBucket, key, content).versionId();
        assertThat(version).isNotBlank();
        content[0] = 'X';
        assertThat(put(client, versionedBucket, key, content).versionId()).isNotEqualTo(version);
        content[0] = 'I';
        String etag = "etag:" + put(client, unversionedBucket, key, content).etag().replace("\"", "");
        var storage = new StorageService(settings, new NamedParameterJdbcTemplate(ds));
        seed(jdbc, versionedBucket, key, version, sha, content.length);
        var binding = binding(version, sha, content.length);
        assertThat(storage.readPinnedLegacyIfcPrefix(binding).bytes()).containsExactly(Arrays.copyOf(content, 16384));
        assertThat(storage.readPinnedLegacyIfcPrefix(binding).physicalMime()).isEqualTo("text/plain");
        jdbc.update("UPDATE data_file_object_versions SET content_type='application/octet-stream' WHERE id=50");
        assertThatThrownBy(() -> storage.readPinnedLegacyIfcPrefix(binding)).isInstanceOf(BusinessException.class);
        jdbc.update("UPDATE data_file_object_versions SET content_type='text/plain' WHERE id=50");
        jdbc.update("INSERT INTO data_file_object_versions SELECT 51,file_id,storage_object_id,0,storage_state,migration_status,0,0,checksum,size_bytes,content_type,last_verified_at FROM data_file_object_versions WHERE id=50");
        assertThatThrownBy(() -> storage.readPinnedLegacyIfcPrefix(binding)).isInstanceOf(BusinessException.class);
        jdbc.update("DELETE FROM data_file_object_versions WHERE id=51");
        jdbc.update("UPDATE data_storage_objects SET bucket=?,exact_source_pin=? WHERE id=60", unversionedBucket, etag);
        var etagBinding = binding(etag, sha, content.length);
        assertThat(storage.readPinnedLegacyIfcPrefix(etagBinding).bytes()).containsExactly(Arrays.copyOf(content, 16384));
        content[0] = 'X';
        put(client, unversionedBucket, key, content);
        assertThatThrownBy(() -> storage.readPinnedLegacyIfcPrefix(etagBinding)).isInstanceOf(BusinessException.class);
        assertThat(jdbc.queryForObject("SELECT mime_type FROM data_file_resources WHERE id=20", String.class)).isEqualTo("text/plain");
        content[0] = 'I';
        jdbc.update("UPDATE data_storage_objects SET bucket=?,exact_source_pin=?,content_type='application/ifc' WHERE id=60", versionedBucket, version);
        jdbc.update("UPDATE data_file_object_versions SET content_type='application/ifc' WHERE id=50");
        jdbc.update("UPDATE data_file_revisions SET mime_type='application/ifc' WHERE id=30");
        jdbc.update("UPDATE data_file_resources SET mime_type='application/ifc' WHERE id=20");
        assertWorkerRange(jdbc, ds, settings, version, sha, content);
    }

    private static void assertWorkerRange(JdbcTemplate jdbc, DriverManagerDataSource ds, StorageProperties settings,
        String version, String sha, byte[] expected) throws Exception {
        for (String sql : List.of(
            "CREATE TABLE visualization_bim_lw_mac_legacy_ifc_evidence (revision_object_id BIGINT PRIMARY KEY, project_id BIGINT, file_id BIGINT, revision_id BIGINT, object_version_id BIGINT, storage_object_id BIGINT, source_checksum VARCHAR(64), source_size BIGINT, physical_pin_digest VARCHAR(64), physical_mime VARCHAR(64))",
            "CREATE TABLE visualization_bim_lw_jobs (id BIGINT PRIMARY KEY,project_id BIGINT,file_id BIGINT,revision_id BIGINT,source_revision_object_id BIGINT, source_object_version_id BIGINT,source_storage_object_id BIGINT,source_checksum VARCHAR(64), source_size_bytes BIGINT,source_physical_object_version_id VARCHAR(255),status VARCHAR(32),request_origin VARCHAR(32),priority_class VARCHAR(32))",
            "CREATE TABLE visualization_bim_lw_attempts (id BIGINT PRIMARY KEY,job_id BIGINT,active_job_id BIGINT,lease_epoch BIGINT,fencing_token VARCHAR(64),lease_expires_at TIMESTAMP(6))",
            "CREATE TABLE visualization_bim_worker_attempt_bindings (attempt_id BIGINT)"
        )) jdbc.execute(sql);
        String rawFence = "e".repeat(64);
        String fence = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(rawFence.getBytes(StandardCharsets.US_ASCII)));
        jdbc.update("INSERT INTO visualization_bim_lw_jobs VALUES(70,10,20,30,40,50,60,?,?,?,'RUNNING','MANUAL','MANUAL_HIGH')",
            sha, expected.length, version);
        jdbc.update("INSERT INTO visualization_bim_lw_attempts VALUES(71,70,70,2,?,DATE_ADD(UTC_TIMESTAMP(6),INTERVAL 5 MINUTE))", rawFence);
        var pair = ExactSourceGrantTestSupport.create(java.time.Duration.ofMinutes(1));
        var storage = new StorageService(settings, new NamedParameterJdbcTemplate(ds), null, pair.validator());
        var scope = new ExactSourceExecutionScope(71, 70, 2, fence, "bim-lw-v2-source-materialization");
        var pin = new ExactSourceBinding(10,20,30,40,50,60,version,sha,expected.length,"application/ifc","IFC");
        assertThatThrownBy(() -> storage.describe(pair.issuer().issue(new ExactSourceGrantRequest(pin, scope))))
            .isInstanceOf(BusinessException.class);
        jdbc.update("INSERT INTO visualization_bim_lw_mac_legacy_ifc_evidence VALUES (40,10,20,30,50,60,?,?,SHA2(?,256),'text/plain')",
            sha, expected.length, version);
        var grant = pair.issuer().issue(new ExactSourceGrantRequest(pin, scope));
        assertThat(storage.describe(grant).contentType()).isEqualTo("application/ifc");
        try (var range = storage.openRange(grant, 0, expected.length)) {
            assertThat(range.inputStream().readAllBytes()).containsExactly(expected);
        }
        jdbc.update("INSERT INTO visualization_bim_worker_attempt_bindings VALUES(71)");
        assertThatThrownBy(() -> storage.describe(pair.issuer().issue(new ExactSourceGrantRequest(pin, scope))))
            .isInstanceOf(BusinessException.class);
        jdbc.update("DELETE FROM visualization_bim_worker_attempt_bindings");
        jdbc.update("UPDATE visualization_bim_lw_attempts SET lease_epoch=3 WHERE id=71");
        assertThatThrownBy(() -> storage.describe(pair.issuer().issue(new ExactSourceGrantRequest(pin, scope))))
            .isInstanceOf(BusinessException.class);
    }

    private static io.minio.ObjectWriteResponse put(MinioClient client, String bucket, String key, byte[] data) throws Exception {
        return client.putObject(PutObjectArgs.builder().bucket(bucket).object(key).contentType("text/plain")
            .stream(new ByteArrayInputStream(data), data.length, -1).build());
    }

    private static ExactSourceBinding binding(String pin, String sha, long size) {
        return new ExactSourceBinding(10, 20, 30, 40, 50, 60, pin, sha, size, "text/plain", "IFC");
    }

    private static void createSchema(JdbcTemplate jdbc) {
        for (String sql : List.of(
            "CREATE TABLE core_projects(id BIGINT PRIMARY KEY, deleted BOOLEAN, asset_source VARCHAR(32), status VARCHAR(32), asset_status VARCHAR(32))",
            "CREATE TABLE data_file_resources(id BIGINT PRIMARY KEY, project_id BIGINT, original_name VARCHAR(255), current_revision_id BIGINT, deleted BOOLEAN, delete_token BIGINT, file_kind VARCHAR(32), process_status VARCHAR(32), source_state VARCHAR(32), logical_quarantine_record_id BIGINT, mime_type VARCHAR(128))",
            "CREATE TABLE data_file_revisions(id BIGINT PRIMARY KEY, project_id BIGINT, file_id BIGINT, status VARCHAR(32), checksum VARCHAR(128), size_bytes BIGINT, mime_type VARCHAR(128))",
            "CREATE TABLE data_file_revision_objects(id BIGINT PRIMARY KEY, project_id BIGINT, file_id BIGINT, revision_id BIGINT, object_version_id BIGINT, current_read BOOLEAN, retired_at TIMESTAMP NULL)",
            "CREATE TABLE data_file_object_versions(id BIGINT PRIMARY KEY, file_id BIGINT, storage_object_id BIGINT, active BOOLEAN, storage_state VARCHAR(32), migration_status VARCHAR(32), deleted BOOLEAN, delete_token BIGINT, checksum VARCHAR(128), size_bytes BIGINT, content_type VARCHAR(128), last_verified_at TIMESTAMP NULL)",
            "CREATE TABLE data_storage_objects(id BIGINT PRIMARY KEY, provider VARCHAR(32), bucket VARCHAR(128), object_key VARCHAR(255), exact_source_pin VARCHAR(255), storage_state VARCHAR(32), migration_status VARCHAR(32), deleted BOOLEAN, delete_token BIGINT, checksum VARCHAR(128), size_bytes BIGINT, content_type VARCHAR(128), last_verified_at TIMESTAMP NULL)"
        )) jdbc.execute(sql);
    }

    private static void seed(JdbcTemplate jdbc, String bucket, String key, String pin, String sha, int size) {
        jdbc.update("INSERT INTO core_projects VALUES (10,0,'NAS_INITIALIZATION','ACTIVE','ACTIVE')");
        jdbc.update("INSERT INTO data_file_resources VALUES (20,10,?,30,0,0,'MODEL','PROCESSED','SOURCE_ACTIVE',NULL,'text/plain')", key);
        jdbc.update("INSERT INTO data_file_revisions VALUES (30,10,20,'READY',?,?,'text/plain')", sha, size);
        jdbc.update("INSERT INTO data_file_revision_objects VALUES (40,10,20,30,50,1,NULL)");
        jdbc.update("INSERT INTO data_file_object_versions VALUES (50,20,60,1,'OBJECT_STORED','COMPLETED',0,0,?,?,'text/plain',NULL)", sha, size);
        jdbc.update("INSERT INTO data_storage_objects VALUES (60,'MINIO',?,?,?,'OBJECT_STORED','COMPLETED',0,0,?,?,'text/plain',NULL)", bucket, key, pin, sha, size);
    }
}
