package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadScannerProperties;
import com.zhuoyu.delivery.datasteward.nas.intake.content.NasIntakeClamAvScanner;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.Kind;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader.Entry;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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

    @ParameterizedTest
    @ValueSource(strings={"NAS_INTAKE_CONTENT_ENCRYPTED","FIELD_UPLOAD_SCAN_COVERAGE_EXCEEDED","NAS_INTAKE_SCANNER_UNAVAILABLE","PARTIAL"})
    void nonMaliciousIncompleteNasScansPublishOnlyNotScanned(String reason) throws Exception {
        var verifier=verifier();var scanner=mock(NasIntakeClamAvScanner.class);
        when(scanner.qualifiedMaxBytes()).thenReturn(1000L);
        when(scanner.scan(any(),any(),any(),any())).thenAnswer(invocation->{
            if(!"PARTIAL".equals(reason))((InputStream)invocation.getArgument(0)).transferTo(OutputStream.nullOutputStream());
            return "PARTIAL".equals(reason)?FieldContentSafetyScanner.ScanResult.safe():
                new FieldContentSafetyScanner.ScanResult(FieldContentSafetyScanner.Decision.UNAVAILABLE,reason,"isolated incomplete scan");
        });
        verifier.configureIntakeScanner(scanner);
        try(var content=verifier.prepareForIntake(512,103588)) {
            assertThat(content.scanState()).isEqualTo("NOT_SCANNED");assertThat(content.scannedAt()).isNull();
            assertThat(content.proof().checksum()).isEqualTo(sha(Files.readAllBytes(file)));
            content.requireCurrentSource();
            assertThat(content.openUploadStream().readAllBytes()).isEqualTo(Files.readAllBytes(file));
        }
    }

    @Test void missingQualificationCannotClaimSafeButDoesNotBlockVerifiedInternalNasIntake() throws Exception {
        for(var verifier:List.of(verifier(),intakeVerifier(0))) {
            try(var content=verifier.prepareForIntake(512,103588)) {
                assertThat(content.scanState()).isEqualTo("NOT_SCANNED");assertThat(content.scannedAt()).isNull();
                assertThat(content.proof().checksum()).isEqualTo(sha(Files.readAllBytes(file)));
                assertThat(content.openUploadStream().readAllBytes()).isEqualTo(Files.readAllBytes(file));
            }
        }
        verifyNoInteractions(legacyScanner);
    }

    @Test void oversizedIntakeHasExactBytesWithoutCreatingAWholeFileReplay() throws Exception {
        byte[] expected=Files.readAllBytes(file);
        try(var content=intakeVerifier(8).prepareForIntake(512,103588)) {
            assertThat(content.proof().checksum()).isEqualTo(sha(expected));
            assertThat(content.scanState()).isEqualTo("NOT_SCANNED");
            assertThat(content.scannedAt()).isNull();
            assertThat(Files.exists(properties.getTemporaryDirectory())).isFalse();
            try(var input=content.openUploadStream()) {assertThat(input.readAllBytes()).isEqualTo(expected);}
            content.requireCurrentSource();
        }
        verifyNoInteractions(legacyScanner);
    }

    @Test void oversizedUploadCannotSilentlySkipBytes() throws Exception {
        try(var content=intakeVerifier(8).prepareForIntake(512,103588)) {
            var input=content.openUploadStream();
            assertThat(input.skip(1)).isZero();
            assertThat(input.readAllBytes()).isEqualTo(Files.readAllBytes(file));
            input.close();
        }
    }

    @Test void changedLargeBytesAreRejectedBeforeTheLastUploadChunkIsReturned() throws Exception {
        try(var content=intakeVerifier(8).prepareForIntake(512,103588)) {
            byte[] changed=Files.readAllBytes(file);changed[changed.length-1]^=1;
            var stamp=Files.getLastModifiedTime(file);
            Files.write(file,changed);Files.setLastModifiedTime(file,stamp);
            var input=content.openUploadStream();
            assertThatThrownBy(()->input.readNBytes(changed.length)).isInstanceOf(java.io.IOException.class);
            assertThatThrownBy(input::close).isInstanceOf(java.io.IOException.class);
        }
    }

    @Test void partialLargeUploadFailsAndReleasesItsSingleLargeFileSlot() throws Exception {
        try(var content=intakeVerifier(8).prepareForIntake(512,103588)) {
            var input=content.openUploadStream();assertThat(input.read()).isGreaterThanOrEqualTo(0);
            assertThatThrownBy(input::close).isInstanceOf(java.io.IOException.class)
                .hasMessage("NAS_CONTENT_UPLOAD_INCOMPLETE");
        }
        try(var next=intakeVerifier(8).prepareForIntake(512,103588)) {
            assertThat(next.scanState()).isEqualTo("NOT_SCANNED");
        }
    }

    @Test void onlyOneLargePayloadIsAdmittedAndCapacityDoesNotChangeLegacyRepair() throws Exception {
        try(var content=intakeVerifier(8).prepareForIntake(512,103588)) {
            assertCode(()->intakeVerifier(8).prepareForIntake(512,103588),"NAS_INTAKE_LARGE_FILE_BUSY");
        }
        var bounded=intakeVerifier(8);bounded.setIntakeMaximumBytes(8);
        assertCode(()->bounded.prepareForIntake(512,103588),"STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED");
        assertThatThrownBy(()->bounded.setIntakeMaximumBytes(0)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(legacyScanner);
    }

    @Test void aCoveredMalwareVerdictStillBlocksPublicationInsteadOfBecomingNotScanned() throws Exception {
        var verifier=verifier();var scanner=mock(NasIntakeClamAvScanner.class);
        when(scanner.qualifiedMaxBytes()).thenReturn(1000L);
        when(scanner.scan(any(),any(),any(),any())).thenAnswer(invocation->{
            ((InputStream)invocation.getArgument(0)).transferTo(OutputStream.nullOutputStream());
            return FieldContentSafetyScanner.ScanResult.rejected("MALWARE","isolated known malicious verdict");
        });
        verifier.configureIntakeScanner(scanner);
        assertCode(()->verifier.prepareForIntake(512,103588),"STORAGE_CONTENT_SAFETY_REJECTED");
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

    @Test void intakeSupportsAboveLegacyLimitWithoutMislabelingAnUncoveredFileAsScanned() throws Exception {
        Path large=root.resolve("large.binary");
        try(var channel=java.nio.channels.FileChannel.open(large,java.nio.file.StandardOpenOption.CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE)) {
            channel.position(NasGenerationContentSafetyVerifier.MAX_BYTES);
            channel.write(java.nio.ByteBuffer.wrap(new byte[]{7}));
        }
        updateSourceFile(large);long size=Files.size(file);
        try(var content=intakeVerifier(size).prepareForIntake(512,103588)) {
            assertThat(content.scanState()).isEqualTo("SAFE");
            assertThat(content.scannedAt()).isNotNull();
            assertThat(content.proof().sizeBytes()).isEqualTo(size);content.requireCurrentSource();
            assertThat(content.openUploadStream().transferTo(OutputStream.nullOutputStream())).isEqualTo(size);
        }
        assertCode(()->verifier().prepare(512,103588),"STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED");
        assertCode(()->verifier().prepareForRepair(512,103588),"STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED");
        try(var content=intakeVerifier(size-1).prepareForIntake(512,103588)) {
            assertThat(content.scanState()).isEqualTo("NOT_SCANNED");
            assertThat(content.scannedAt()).isNull();
        }
    }

    private record FrozenSample(AdmittedRoot admission,Entry entry) { }

    private FrozenSample frozenSample(boolean empty) throws Exception {
        Path authority=root.resolve("authority");Path project=authority.resolve("A");Files.createDirectories(project);
        Path sourceFile=project.resolve("business-data");Files.write(sourceFile,empty?new byte[0]:"stable-source".getBytes(StandardCharsets.UTF_8));
        updateSourceFile(sourceFile);source.put("nas_path",project.toString());
        var store=Files.getFileStore(authority);
        String authorityId=directoryIdentity(store.name()+"\0"+store.type(),authority);
        String rootId=directoryIdentity(authorityId,project);
        var admission=new AdmittedRoot("isolated-admission",authority,project,authorityId,rootId,store.name(),store.type());
        var attrs=Files.readAttributes(file,BasicFileAttributes.class,java.nio.file.LinkOption.NOFOLLOW_LINKS);
        String node=sha(("nas-intake-node-v1\0"+rootId+"\0"+Files.getAttribute(file,"unix:dev")+"\0"
            +Files.getAttribute(file,"unix:ino")).getBytes(StandardCharsets.UTF_8));
        return new FrozenSample(admission,new Entry("business-data",Kind.FILE,attrs.size(),attrs.lastModifiedTime().toInstant(),node,null));
    }

    private static String directoryIdentity(String parent,Path path) throws Exception {
        var attrs=Files.readAttributes(path,BasicFileAttributes.class,java.nio.file.LinkOption.NOFOLLOW_LINKS);
        return sha(("nas-root-v1\0"+parent+"\0"+attrs.fileKey()+"\0"+attrs.creationTime().toInstant()).getBytes(StandardCharsets.UTF_8));
    }

    @Test void frozenEmptySourceRetainsAdmissionThroughProofAndSourceGuard() throws Exception {
        var frozen=frozenSample(true);
        try(var content=intakeVerifier(1000).prepareForIntake(512,103588,frozen.admission(),frozen.entry())) {
            assertThat(content.proof().checksum()).isEqualTo(sha(new byte[0]));
            content.requireCurrentSource();assertThat(content.openUploadStream().read()).isEqualTo(-1);
        }
    }

    @Test void frozenFileReplacementWithSameBytesSizeAndMtimeIsRejected() throws Exception {
        var frozen=frozenSample(false);var stamp=Files.getLastModifiedTime(file);byte[] bytes=Files.readAllBytes(file);
        Files.move(file,file.resolveSibling("original"));Files.write(file,bytes);Files.setLastModifiedTime(file,stamp);
        assertCode(()->intakeVerifier(1000).prepareForIntake(512,103588,frozen.admission(),frozen.entry()),
            "STORAGE_CONTENT_SOURCE_CHANGED");
    }

    @Test void frozenProjectRootReplacementCannotPublishASecondDirectory() throws Exception {
        var frozen=frozenSample(false);var stamp=Files.getLastModifiedTime(file);byte[] bytes=Files.readAllBytes(file);
        Files.move(frozen.admission().root(),root.resolve("original-project"));
        Files.createDirectory(frozen.admission().root());Files.write(file,bytes);Files.setLastModifiedTime(file,stamp);
        assertCode(()->intakeVerifier(1000).prepareForIntake(512,103588,frozen.admission(),frozen.entry()),
            "STORAGE_CONTENT_SOURCE_CHANGED");
    }

    @Test void frozenAuthorityReplacementAfterScanIsRejectedByTheRetainedSourceGuard() throws Exception {
        var frozen=frozenSample(false);var stamp=Files.getLastModifiedTime(file);byte[] bytes=Files.readAllBytes(file);
        try(var content=intakeVerifier(1000).prepareForIntake(512,103588,frozen.admission(),frozen.entry())) {
            content.requireCurrentSource();
            Files.move(frozen.admission().authority(),root.resolve("original-authority"));
            Files.createDirectories(frozen.admission().root());Files.write(file,bytes);Files.setLastModifiedTime(file,stamp);
            assertCode(content::requireCurrentSource,"STORAGE_CONTENT_SOURCE_CHANGED");
            assertThat(content.openUploadStream().readAllBytes()).isEqualTo(bytes);
        }
    }

    @Test void frozenNanosecondChangeWithinSameMillisecondCannotPassTheInventoryBinding() throws Exception {
        var frozen=frozenSample(false);var original=Files.getLastModifiedTime(file);
        var instant=original.toInstant();long delta=instant.getNano()%1000000==999999?-1:1;
        Files.setLastModifiedTime(file,FileTime.from(instant.plusNanos(delta)));
        assertThat(Files.getLastModifiedTime(file).toMillis()).isEqualTo(original.toMillis());
        assertThat(Files.getLastModifiedTime(file).toInstant()).isNotEqualTo(instant);
        assertCode(()->intakeVerifier(1000).prepareForIntake(512,103588,frozen.admission(),frozen.entry()),
            "STORAGE_CONTENT_SOURCE_CHANGED");
    }

    @Test void frozenEntryPathMustMatchTheSourceBindingExactly() throws Exception {
        var frozen=frozenSample(false);var entry=frozen.entry();
        var wrong=new Entry("other",entry.kind(),entry.sizeBytes(),entry.modifiedAt(),entry.identity(),null);
        assertCode(()->intakeVerifier(1000).prepareForIntake(512,103588,frozen.admission(),wrong),
            "STORAGE_CONTENT_SOURCE_CHANGED");
    }

    @Test void encryptedNasContentIsNotScannedRatherThanMalwareAndKeepsItsExactBytes() throws Exception {
        var frozen=frozenSample(false);var verifier=verifier();var scanner=mock(NasIntakeClamAvScanner.class);
        when(scanner.qualifiedMaxBytes()).thenReturn(1000L);
        when(scanner.scan(any(),any(),any(),any())).thenAnswer(invocation->{
            ((InputStream)invocation.getArgument(0)).transferTo(OutputStream.nullOutputStream());
            return new FieldContentSafetyScanner.ScanResult(FieldContentSafetyScanner.Decision.UNAVAILABLE,
                "NAS_INTAKE_CONTENT_ENCRYPTED","文件已加密，无法完成内容检查");
        });
        verifier.configureIntakeScanner(scanner);
        try(var content=verifier.prepareForIntake(512,103588,frozen.admission(),frozen.entry())) {
            assertThat(content.scanState()).isEqualTo("NOT_SCANNED");assertThat(content.scannedAt()).isNull();
            content.requireCurrentSource();assertThat(content.openUploadStream().readAllBytes()).isEqualTo(Files.readAllBytes(file));
        }
        try(var files=Files.list(properties.getTemporaryDirectory())) {assertThat(files.toList()).isEmpty();}
        assertThat(Files.readString(file)).isEqualTo("stable-source");
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call,String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,failure->
            assertThat(failure.getCode()).isEqualTo(code));
    }
    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
