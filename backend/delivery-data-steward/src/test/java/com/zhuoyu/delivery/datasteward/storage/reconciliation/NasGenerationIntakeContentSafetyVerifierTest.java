package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadScannerProperties;
import com.zhuoyu.delivery.datasteward.nas.intake.content.NasIntakeClamAvScanner;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class NasGenerationIntakeContentSafetyVerifierTest {
    @TempDir Path root;
    NamedParameterJdbcTemplate jdbc;
    FieldContentSafetyScanner legacyScanner;
    FieldUploadScannerProperties properties;
    Map<String,Object> source;
    Path file;

    @BeforeEach void setup() throws Exception {
        root=root.toRealPath();jdbc=mock(NamedParameterJdbcTemplate.class);
        legacyScanner=mock(FieldContentSafetyScanner.class);
        properties=new FieldUploadScannerProperties();properties.setScannerMode("CLAMAV");
        properties.setTemporaryDirectory(root.resolve("replay"));
        source=new LinkedHashMap<>();source.put("id",17L);source.put("row_version",3L);
        file=root.resolve("business-data");Files.writeString(file,"ordinary project content");updateSourceFile(file);
        when(jdbc.queryForList(any(String.class),any(MapSqlParameterSource.class))).thenReturn(List.of(source));
    }

    private NasGenerationContentSafetyVerifier verifier() throws Exception {
        Path helper=Path.of("../../scripts/ops/native/nas-objectification-pinned-read.py").toRealPath();
        Path python=Path.of("/usr/bin/python3").toRealPath();
        return new NasGenerationContentSafetyVerifier(jdbc,legacyScanner,properties,new ObjectMapper(),helper.toString(),
            sha(Files.readAllBytes(helper)),python.toString(),sha(Files.readAllBytes(python)),"",true);
    }

    private NasGenerationContentSafetyVerifier intakeVerifier(long maxBytes) throws Exception {
        var verifier=verifier();var scanner=mock(NasIntakeClamAvScanner.class);
        when(scanner.qualifiedMaxBytes()).thenReturn(maxBytes);
        when(scanner.scan(any(),any(),any(),any())).thenAnswer(invocation->{
            ((InputStream)invocation.getArgument(0)).transferTo(OutputStream.nullOutputStream());
            return FieldContentSafetyScanner.ScanResult.safe();
        });
        verifier.configureIntakeScanner(scanner);return verifier;
    }

    private void updateSourceFile(Path value) throws Exception {
        file=value;source.put("source_locator",file.toString());source.put("nas_path",root.toString());
        source.put("size_bytes",Files.size(file));
        source.put("source_mtime_millis",Files.getLastModifiedTime(file).toMillis());
        source.put("content_state","NEW_CONTENT_READY");
    }

    @Test void intakeRequiresQualifiedScannerBeforeReadingDatabaseOrNas() throws Exception {
        assertCode(()->verifier().prepareForIntake(512,103588),"STORAGE_CONTENT_SCANNER_UNQUALIFIED");
        assertCode(()->intakeVerifier(0).prepareForIntake(512,103588),"STORAGE_CONTENT_SCANNER_UNQUALIFIED");
        verifyNoInteractions(jdbc,legacyScanner);
    }

    @Test void emptyFileProducesExactEmptyHashAndUsableZeroByteDescriptor() throws Exception {
        Path empty=root.resolve("empty");Files.write(empty,new byte[0]);updateSourceFile(empty);
        try(var content=intakeVerifier(1000).prepareForIntake(512,103588)) {
            assertThat(content.proof().sizeBytes()).isZero();
            assertThat(content.proof().checksum()).isEqualTo(sha(new byte[0]));
            assertThat(content.projectIntake()).isTrue();assertThat(content.integrityRepair()).isFalse();
            assertThat(content.allowsInSync()).isTrue();content.requireCurrentSource();
            assertThat(content.openUploadStream().read()).isEqualTo(-1);
        }
        verifyNoInteractions(legacyScanner);
    }

    @Test void unknownNoExtensionBytesBypassOnlyTheMobileStructurePolicy() throws Exception {
        Files.write(file,new byte[]{0,(byte)0xff,2,3});updateSourceFile(file);
        try(var content=intakeVerifier(1000).prepareForIntake(512,103588)) {
            assertThat(content.contentType()).isEqualTo("application/octet-stream");
            assertThat(content.archiveOnly()).isTrue();
            assertThat(content.proof().checksum()).isEqualTo(sha(Files.readAllBytes(file)));
        }
        verifyNoInteractions(legacyScanner);
    }

    @Test void inSyncRequiresExactCurrentFileChecksumAndKeepsItsOwnPurpose() throws Exception {
        source.put("content_state","IN_SYNC");source.put("current_file_checksum",sha(Files.readAllBytes(file)));
        try(var content=intakeVerifier(1000).prepareForIntake(512,103588)) {
            assertThat(content.allowsInSync()).isTrue();assertThat(content.integrityRepair()).isFalse();
        }
        source.put("current_file_checksum","a".repeat(64));
        assertCode(()->intakeVerifier(1000).prepareForIntake(512,103588),"STORAGE_CONTENT_SOURCE_CHANGED");
        source.remove("current_file_checksum");
        assertCode(()->intakeVerifier(1000).prepareForIntake(512,103588),"STORAGE_CONTENT_SOURCE_CHANGED");
    }

    @Test void intakeSupportsAboveLegacyLimitWhileOrdinaryRepairAndQualifiedCapStayBounded() throws Exception {
        Path large=root.resolve("large.binary");
        try(var channel=java.nio.channels.FileChannel.open(large,java.nio.file.StandardOpenOption.CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE)) {
            channel.position(NasGenerationContentSafetyVerifier.MAX_BYTES);
            channel.write(java.nio.ByteBuffer.wrap(new byte[]{7}));
        }
        updateSourceFile(large);long size=Files.size(file);
        try(var content=intakeVerifier(size).prepareForIntake(512,103588)) {
            assertThat(content.proof().sizeBytes()).isEqualTo(size);content.requireCurrentSource();
            assertThat(content.openUploadStream().transferTo(OutputStream.nullOutputStream())).isEqualTo(size);
        }
        assertCode(()->verifier().prepare(512,103588),"STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED");
        assertCode(()->verifier().prepareForRepair(512,103588),"STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED");
        assertCode(()->intakeVerifier(size-1).prepareForIntake(512,103588),"STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED");
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call,String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,failure->
            assertThat(failure.getCode()).isEqualTo(code));
    }
    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
