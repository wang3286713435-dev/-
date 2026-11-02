package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadScannerProperties;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

class NasMirrorSourceEligibilityJdbcTest {
    @TempDir Path root;
    EmbeddedDatabase database;
    JdbcTemplate jdbc;
    NasGenerationContentSafetyVerifier verifier;
    AtomicInteger scans;

    @BeforeEach void setup() throws Exception {
        root=root.toRealPath();
        database=new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        jdbc=new JdbcTemplate(database);
        jdbc.execute("CREATE TABLE core_projects(id BIGINT PRIMARY KEY,deleted INT,status VARCHAR(32))");
        jdbc.execute("CREATE TABLE data_file_resources(id BIGINT PRIMARY KEY,project_id BIGINT,deleted INT,logical_quarantine_record_id BIGINT,checksum VARCHAR(64))");
        jdbc.execute("CREATE TABLE data_asset_project_path_mappings(id BIGINT PRIMARY KEY,project_id BIGINT,deleted INT,enabled INT,provider_code VARCHAR(32),nas_path VARCHAR(2048))");
        jdbc.execute("""
            CREATE TABLE data_file_source_bindings(id BIGINT PRIMARY KEY,file_id BIGINT,project_id BIGINT,
              mapping_id BIGINT,row_version BIGINT,source_locator VARCHAR(2048),size_bytes BIGINT,
              source_mtime_millis BIGINT,deleted INT,source_state VARCHAR(32),authority_mode VARCHAR(32),
              source_provider VARCHAR(32),stable_observation_count INT,content_state VARCHAR(32))
            """);
        Path file=root.resolve("current.pdf");Files.writeString(file,"%PDF-1.4\nisolated source\n%%EOF\n");
        jdbc.update("INSERT INTO core_projects VALUES(51,0,'ACTIVE')");
        jdbc.update("INSERT INTO data_file_resources VALUES(81,51,0,NULL,?)",sha(file));
        jdbc.update("INSERT INTO data_asset_project_path_mappings VALUES(91,51,0,1,'NAS',?)",root.toString());
        jdbc.update("""
            INSERT INTO data_file_source_bindings VALUES(71,81,51,91,3,?,?,?,0,
              'SOURCE_ACTIVE','NAS_SOURCE','NAS',2,'IN_SYNC')
            """,file.toString(),Files.size(file),Files.getLastModifiedTime(file).toMillis());
        scans=new AtomicInteger();
        FieldContentSafetyScanner scanner=(input,name,type,size)->{
            input.transferTo(OutputStream.nullOutputStream());scans.incrementAndGet();
            return FieldContentSafetyScanner.ScanResult.safe();
        };
        var properties=new FieldUploadScannerProperties();properties.setScannerMode("CLAMAV");
        properties.setTemporaryDirectory(root.resolve("scan-temp"));
        Path helper=Path.of("../../scripts/ops/native/nas-objectification-pinned-read.py").toRealPath();
        Path python=Path.of("/usr/bin/python3").toRealPath();
        verifier=new NasGenerationContentSafetyVerifier(new NamedParameterJdbcTemplate(database),scanner,properties,
            new ObjectMapper(),helper.toString(),sha(helper),python.toString(),sha(python),"",true);
    }

    @AfterEach void close() {if(database!=null)database.shutdown();}

    @Test void inSyncRequiresTheExplicitRepairPreparation() throws Exception {
        assertThatThrownBy(()->verifier.prepare(51,81))
            .isInstanceOfSatisfying(BusinessException.class,
                failure->assertThat(failure.getCode()).isEqualTo("STORAGE_CONTENT_SOURCE_NOT_READY"));
        assertThat(scans.get()).isZero();
        try(var content=verifier.prepareForRepair(51,81)) {
            assertThat(content.proof().sourceBindingId()).isEqualTo(71);
            assertThat(content.proof().checksum()).isEqualTo(sha(root.resolve("current.pdf")));
        }
        assertThat(scans.get()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings={
        "UPDATE core_projects SET status='INACTIVE'",
        "UPDATE data_asset_project_path_mappings SET enabled=0",
        "UPDATE data_asset_project_path_mappings SET provider_code='COS'",
        "UPDATE data_file_resources SET logical_quarantine_record_id=42",
        "UPDATE data_file_source_bindings SET project_id=52",
        "UPDATE data_file_source_bindings SET authority_mode='PLATFORM_FILE'",
        "UPDATE data_file_source_bindings SET stable_observation_count=1",
        "UPDATE data_file_source_bindings SET source_state='SOURCE_BLOCKED'"
    })
    void explicitRepairCannotBypassSourceOrProjectGuards(String change) {
        jdbc.update(change);
        assertThatThrownBy(()->verifier.prepareForRepair(51,81))
            .isInstanceOfSatisfying(BusinessException.class,
                failure->assertThat(failure.getCode()).isEqualTo("STORAGE_CONTENT_SOURCE_NOT_READY"));
        assertThat(scans.get()).isZero();
        assertThat(root.resolve("scan-temp")).doesNotExist();
    }

    @Test void aCrossProjectTargetIsRejectedBeforeScanning() {
        assertThatThrownBy(()->verifier.prepareForRepair(52,81)).isInstanceOf(BusinessException.class);
        assertThat(scans.get()).isZero();
    }

    private static String sha(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }
}
