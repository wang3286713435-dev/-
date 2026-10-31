package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.eq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadScannerProperties;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class NasGenerationContentSafetyVerifierTest {
    @TempDir Path root;
    NamedParameterJdbcTemplate jdbc;
    FieldContentSafetyScanner scanner;
    FieldUploadScannerProperties properties;
    Map<String,Object> source;
    Path file;

    @BeforeEach
    void setup() throws Exception {
        root=root.toRealPath();
        jdbc=mock(NamedParameterJdbcTemplate.class);
        scanner=mock(FieldContentSafetyScanner.class);
        properties=new FieldUploadScannerProperties();properties.setScannerMode("CLAMAV");
        file=root.resolve("current.dwg");Files.writeString(file,"AC1027 isolated current generation");
        source=new LinkedHashMap<>();source.put("id",17L);source.put("row_version",3L);
        source.put("size_bytes",Files.size(file));source.put("source_mtime_millis",Files.getLastModifiedTime(file).toMillis());
        source.put("source_locator",file.toString());source.put("nas_path",root.toString());
        when(jdbc.queryForList(any(String.class),any(MapSqlParameterSource.class))).thenReturn(List.of(source));
        when(scanner.scan(any(),any(),any(),any())).thenAnswer(invocation->{
            ((java.io.InputStream)invocation.getArgument(0)).transferTo(OutputStream.nullOutputStream());
            return FieldContentSafetyScanner.ScanResult.safe();
        });
    }

    private NasGenerationContentSafetyVerifier verifier() throws Exception {
        Path helper=Path.of("../../scripts/ops/native/nas-objectification-pinned-read.py").toRealPath();
        Path python=Path.of("/usr/bin/python3").toRealPath();
        return new NasGenerationContentSafetyVerifier(jdbc,scanner,properties,new ObjectMapper(),helper.toString(),
            sha(Files.readAllBytes(helper)),python.toString(),sha(Files.readAllBytes(python)),"",true);
    }

    @Test void completePinnedScanProducesTheExactContentProof() throws Exception {
        var proof=verifier().verify(512,103588);
        assertThat(proof.checksum()).isEqualTo(sha(Files.readAllBytes(file)));
        assertThat(proof.sizeBytes()).isEqualTo(Files.size(file));
        proof.requireSameMirror(mirror(proof,proof.checksum(),3L));
    }

    @Test void knownContentIsScannedWithItsDetectedTypeInsteadOfGenericBinary() throws Exception {
        file=root.resolve("current.pdf");Files.writeString(file,"%PDF-1.4\nIsolated PDF\n%%EOF\n");
        source.put("source_locator",file.toString());source.put("size_bytes",Files.size(file));
        source.put("source_mtime_millis",Files.getLastModifiedTime(file).toMillis());
        verifier().verify(512,103588);
        verify(scanner).scan(any(),eq("current.pdf"),eq("application/pdf"),eq(Files.size(file)));
    }

    @Test void retainedScannedDescriptorCannotBeReplacedBySameMetadataNasBytes() throws Exception {
        byte[] scanned=Files.readAllBytes(file);
        var mtime=Files.getLastModifiedTime(file);
        try(var content=verifier().prepare(512,103588)) {
            byte[] changed=scanned.clone();changed[changed.length-1]^=1;
            Files.write(file,changed);Files.setLastModifiedTime(file,mtime);
            assertThat(Files.size(file)).isEqualTo(scanned.length);
            assertThatThrownBy(content::requireCurrentSource).hasMessageContaining("源内容安全校验未完成");
            try(var input=content.openUploadStream()) {
                assertThat(input.readAllBytes()).isEqualTo(scanned);
            }
            assertThatThrownBy(()->content.openUploadStream()).hasMessageContaining("源内容安全校验未完成");
        }
    }

    @Test void recoveryReaderSupportsMoreThanTheUnchangedTenMiBRepairLimit() throws Exception {
        byte[] bytes=new byte[11*1024*1024];
        System.arraycopy("AC1027".getBytes(java.nio.charset.StandardCharsets.US_ASCII),0,bytes,0,6);
        Files.write(file,bytes);
        source.put("size_bytes",(long)bytes.length);source.put("source_mtime_millis",Files.getLastModifiedTime(file).toMillis());
        assertThat(verifier().verify(512,103588).checksum()).isEqualTo(sha(bytes));
        assertThat(SameContentReadRepairPolicy.MAX_BYTES).isEqualTo(10L*1024*1024);
    }

    @Test void aScannerThatDoesNotConsumeAllBytesCannotApproveContent() throws Exception {
        doReturn(FieldContentSafetyScanner.ScanResult.safe()).when(scanner).scan(any(),any(),any(),any());
        assertThatThrownBy(()->verifier().verify(512,103588)).hasMessageContaining("源内容安全校验未完成");
    }

    @Test void unavailableAndMaliciousContentFailClosed() throws Exception {
        doAnswer(invocation->{
            ((java.io.InputStream)invocation.getArgument(0)).transferTo(OutputStream.nullOutputStream());
            return FieldContentSafetyScanner.ScanResult.unavailable("fixture unavailable");
        }).when(scanner).scan(any(),any(),any(),any());
        assertThatThrownBy(()->verifier().verify(512,103588)).hasMessageContaining("源内容安全校验未完成");
        doAnswer(invocation->{
            ((java.io.InputStream)invocation.getArgument(0)).transferTo(OutputStream.nullOutputStream());
            return FieldContentSafetyScanner.ScanResult.rejected("MALWARE","fixture rejection");
        }).when(scanner).scan(any(),any(),any(),any());
        assertThatThrownBy(()->verifier().verify(512,103588)).hasMessageContaining("源内容安全校验未完成");
    }

    @Test void engineCapacityFailurePreservesItsCodeAndDeletesTheUnpublishableReplay() throws Exception {
        Path scanTemp=root.resolve("scan-temp");properties.setTemporaryDirectory(scanTemp);
        doAnswer(invocation->{
            ((java.io.InputStream)invocation.getArgument(0)).transferTo(OutputStream.nullOutputStream());
            return FieldContentSafetyScanner.ScanResult.coverageExceeded();
        }).when(scanner).scan(any(),any(),any(),any());
        assertThatThrownBy(()->verifier().prepare(512,103588))
            .isInstanceOfSatisfying(BusinessException.class, failure->
                assertThat(failure.getCode()).isEqualTo("STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED"));
        try(var files=Files.list(scanTemp)) {assertThat(files.toList()).isEmpty();}
        assertThat(Files.readString(file)).isEqualTo("AC1027 isolated current generation");
    }

    @Test void wrongScannerModeDoesNotReadTheSource() throws Exception {
        properties.setScannerMode("STRUCTURAL");
        assertThatThrownBy(()->verifier().verify(512,103588)).hasMessageContaining("源内容安全校验未完成");
        verifyNoInteractions(jdbc,scanner);
    }

    @Test void sizeOrIdentityDriftAndOversizedContentAreRejected() throws Exception {
        source.put("size_bytes",Files.size(file)+1);
        assertThatThrownBy(()->verifier().verify(512,103588)).hasMessageContaining("源内容安全校验未完成");
        source.put("size_bytes",NasGenerationContentSafetyVerifier.MAX_BYTES+1);
        assertThatThrownBy(()->verifier().verify(512,103588)).hasMessageContaining("源内容安全校验未完成");
        verifyNoInteractions(scanner);
    }

    @Test void aDifferentMirrorHashOrSourceRowCannotBePublished() throws Exception {
        var proof=verifier().verify(512,103588);
        assertThatThrownBy(()->proof.requireSameMirror(mirror(proof,"b".repeat(64),3L)))
            .hasMessageContaining("源内容安全校验未完成");
        assertThatThrownBy(()->proof.requireSameMirror(mirror(proof,proof.checksum(),4L)))
            .hasMessageContaining("源内容安全校验未完成");
    }

    @Test void ancestorSymlinkIsRejectedBeforeAnyBytesCanBeApproved() throws Exception {
        Path link=root.resolve("link");Files.createSymbolicLink(link,root);
        source.put("source_locator",link.resolve("current.dwg").toString());
        assertThatThrownBy(()->verifier().verify(512,103588)).hasMessageContaining("源内容安全校验未完成");
    }

    private static StorageService.ObjectMirrorResult mirror(NasGenerationContentSafetyVerifier.Proof proof,String hash,Long row) {
        return new StorageService.ObjectMirrorResult("MINIO","isolated","fixture","fixture",hash,
            "application/octet-stream",proof.sizeBytes(),"NAS","fixture","fixture",Instant.now(),
            proof.sourceBindingId(),proof.sourceMtimeMillis(),row,null);
    }
    private static String sha(byte[] bytes) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
}
