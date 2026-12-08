package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.app.bimlw.BimLwV2FileSubmissionService.ExpectedSubmissionSource;
import com.zhuoyu.delivery.datasteward.storage.StorageProperties;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class MacLegacyIfcAdmissionMysqlTest {
    @Test
    void realMysqlRollsBackAllFourLayersAndReceiptWhenSubmissionFails() throws Exception {
        String mysql = System.getenv("MAC_LEGACY_IFC_CAS_MYSQL");
        String endpoint = System.getenv("MAC_LEGACY_IFC_TEST_MINIO");
        assumeTrue(mysql != null && endpoint != null, "private integration endpoints only");
        assertThat(mysql).matches("jdbc:mysql://127\\.0\\.0\\.1:[1-9][0-9]*/mac_legacy_ifc_cas");
        assertThat(endpoint).matches("http://127\\.0\\.0\\.1:[1-9][0-9]*");
        String password = "local-only-fixture-031";
        var ds = new DriverManagerDataSource(mysql, "fixture", password);
        var jdbc = new JdbcTemplate(ds);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()", Integer.class)).isZero();
        schema(jdbc);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V121__bim_lw_mac_legacy_ifc_evidence.sql")).execute(ds);
        var provider = new StorageProperties.ObjectStorageProvider();
        provider.setEnabled(true);
        provider.setEndpoint(endpoint);
        provider.setAccessKey("fixture");
        provider.setSecretKey(password);
        provider.setDefaultBucket("mac-legacy-ifc-cas");
        var settings = new StorageProperties();
        settings.setMinio(provider);
        var client = MinioClient.builder().endpoint(endpoint).credentials("fixture", password).build();
        String bucket = provider.getDefaultBucket();
        client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        String file = "selected.ifc";
        byte[] bytes = """
            ISO-10303-21;
            HEADER;
            FILE_DESCRIPTION(('ViewDefinition'),'2;1');
            FILE_NAME('selected.ifc','',(''),(''),'','','');
            FILE_SCHEMA(('IFC4'));
            ENDSEC;
            DATA;
            #1=IFCPROJECT();
            ENDSEC;
            END-ISO-10303-21;
            """.getBytes(StandardCharsets.US_ASCII);
        String etag = client.putObject(PutObjectArgs.builder().bucket(bucket).object(file)
            .contentType("text/plain").stream(new ByteArrayInputStream(bytes), bytes.length, -1).build()).etag();
        String pin = "etag:" + etag.replace("\"", "");
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        seed(jdbc, bucket, file, pin, sha, bytes.length);
        var named = new NamedParameterJdbcTemplate(ds);
        var route = mock(BimLwMacManualRoute.class);
        var submit = mock(BimLwV2FileSubmissionService.class);
        var source = new ExpectedSubmissionSource(10,20,30,40,50,sha,bytes.length);
        var candidate = new BimLwMacManualRoute.LegacyCandidate(60, pin, 1, 2);
        when(route.legacyCandidate(81, source.policySource(), false)).thenReturn(Optional.of(candidate));
        when(route.legacyCandidate(81, source.policySource(), true)).thenReturn(Optional.of(candidate));
        var service = new MacLegacyIfcAdmission(route, new StorageService(settings, named), named, submit,
            new DataSourceTransactionManager(ds));
        when(submit.submitQualifiedMacLegacy(81L, source)).thenThrow(new IllegalStateException("simulated admission failure"));
        assertThatThrownBy(() -> service.submit(81, source, 60)).hasMessage("simulated admission failure");
        assertThat(mimes(jdbc)).containsOnly("text/plain");
        assertThat(jdbc.queryForObject("SELECT row_version FROM data_file_resources", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT file_kind FROM data_file_resources", String.class)).isEqualTo("DOCUMENT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_mac_legacy_ifc_evidence", Integer.class)).isZero();
        reset(submit);
        when(route.legacyCandidate(81, source.policySource(), true)).thenReturn(Optional.of(
            new BimLwMacManualRoute.LegacyCandidate(60, pin, 1, 3)));
        assertThatThrownBy(() -> service.submit(81, source, 60)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(submit);
        assertThat(mimes(jdbc)).containsOnly("text/plain");
        when(route.legacyCandidate(81, source.policySource(), true)).thenReturn(Optional.of(candidate));
        service.submit(81, source, 60);
        assertThat(mimes(jdbc)).containsOnly("application/ifc");
        assertThat(jdbc.queryForObject("SELECT row_version FROM data_file_resources", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_mac_legacy_ifc_evidence WHERE revision_object_id=40 AND verified_by=81 AND physical_mime='text/plain'", Integer.class)).isEqualTo(1);
        verify(submit).submitQualifiedMacLegacy(81L, source);
        var object = client.statObject(io.minio.StatObjectArgs.builder().bucket(bucket).object(file).build());
        assertThat(object.etag().replace("\"", "")).isEqualTo(etag.replace("\"", ""));
        assertThat(object.contentType()).isEqualTo("text/plain");
    }

    private static List<String> mimes(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
            SELECT mime_type FROM data_file_resources UNION ALL SELECT mime_type FROM data_file_revisions
            UNION ALL SELECT content_type FROM data_file_object_versions UNION ALL SELECT content_type FROM data_storage_objects
            """, String.class);
    }

    private static void schema(JdbcTemplate jdbc) {
        for (var sql : List.of(
            "CREATE TABLE core_projects(id BIGINT PRIMARY KEY, deleted BOOLEAN, asset_source VARCHAR(32), status VARCHAR(32), asset_status VARCHAR(32))",
            "CREATE TABLE data_file_resources(id BIGINT PRIMARY KEY, project_id BIGINT, original_name VARCHAR(255), current_revision_id BIGINT, deleted BOOLEAN, delete_token BIGINT, file_kind VARCHAR(32), process_status VARCHAR(32), source_state VARCHAR(32), logical_quarantine_record_id BIGINT, mime_type VARCHAR(128), row_version BIGINT)",
            "CREATE TABLE data_file_revisions(id BIGINT PRIMARY KEY, project_id BIGINT, file_id BIGINT, status VARCHAR(32), checksum VARCHAR(128), size_bytes BIGINT, mime_type VARCHAR(128), original_name VARCHAR(255))",
            "CREATE TABLE data_file_revision_objects(id BIGINT PRIMARY KEY, project_id BIGINT, file_id BIGINT, revision_id BIGINT, object_version_id BIGINT, current_read BOOLEAN, retired_at TIMESTAMP NULL, UNIQUE KEY uk_source(project_id,file_id,revision_id,object_version_id,id))",
            "CREATE TABLE data_storage_objects(id BIGINT PRIMARY KEY, provider VARCHAR(32), bucket VARCHAR(128), object_key VARCHAR(255), exact_source_pin VARCHAR(255), storage_state VARCHAR(32), migration_status VARCHAR(32), deleted BOOLEAN, delete_token BIGINT, checksum VARCHAR(128), size_bytes BIGINT, content_type VARCHAR(128), last_verified_at TIMESTAMP NULL)",
            "CREATE TABLE data_file_object_versions(id BIGINT PRIMARY KEY, file_id BIGINT, storage_object_id BIGINT, active BOOLEAN, storage_state VARCHAR(32), migration_status VARCHAR(32), deleted BOOLEAN, delete_token BIGINT, checksum VARCHAR(128), size_bytes BIGINT, content_type VARCHAR(128), last_verified_at TIMESTAMP NULL, FOREIGN KEY(storage_object_id) REFERENCES data_storage_objects(id))"
        )) jdbc.execute(sql);
    }

    private static void seed(JdbcTemplate jdbc, String bucket, String file, String pin, String sha, int size) {
        jdbc.update("INSERT INTO core_projects VALUES (10,0,'NAS_INITIALIZATION','ACTIVE','ACTIVE')");
        jdbc.update("INSERT INTO data_file_resources VALUES (20,10,?,30,0,0,'DOCUMENT','PROCESSED','SOURCE_ACTIVE',NULL,'text/plain',0)", file);
        jdbc.update("INSERT INTO data_file_revisions VALUES (30,10,20,'READY',?,?,'text/plain',?)", sha, size, file);
        jdbc.update("INSERT INTO data_file_revision_objects VALUES (40,10,20,30,50,1,NULL)");
        jdbc.update("INSERT INTO data_storage_objects VALUES (60,'MINIO',?,?,?,'OBJECT_STORED','COMPLETED',0,0,?,?,'text/plain',NULL)", bucket, file, pin, sha, size);
        jdbc.update("INSERT INTO data_file_object_versions VALUES (50,20,60,1,'OBJECT_STORED','COMPLETED',0,0,?,?,'text/plain',NULL)", sha, size);
    }
}
