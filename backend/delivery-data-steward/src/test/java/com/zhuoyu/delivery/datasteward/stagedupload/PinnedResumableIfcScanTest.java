package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.Decision;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.ScanResult;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class PinnedResumableIfcScanTest {
    private static final byte[] IFC = """
        ISO-10303-21;
        HEADER;
        FILE_DESCRIPTION(('Fixture'),'2;1');
        FILE_NAME('member.ifc','2026-12-04T00:00:00',(),(),'App','App','');
        FILE_SCHEMA(('IFC4'));
        ENDSEC;
        DATA;
        #1=IFCCARTESIANPOINT((0.,0.,0.));
        ENDSEC;
        END-ISO-10303-21;
        """.getBytes(StandardCharsets.US_ASCII);
    private final StorageService storage = mock(StorageService.class);

    @Test
    void formatAndClamUseTheSamePinnedBytes() throws Exception {
        var object = fixture(IFC);
        ResumableUploadContentSafetyScanner clam = (input, name, mime, size) -> {
            assertThat(name).isEqualTo("member.ifc");
            assertThat(mime).isEqualTo("application/ifc");
            assertThat(input.readAllBytes()).isEqualTo(IFC);
            assertThat(size).isEqualTo(IFC.length);
            return ScanResult.safe();
        };
        assertThat(PinnedResumableIfcScan.scan(storage, clam, object, "member.ifc").decision())
            .isEqualTo(Decision.SAFE);
    }

    @Test
    void aTypeClaimAndStepMagicDoNotProveIfc() throws Exception {
        byte[] impostor = "ISO-10303-21;\narbitrary content\n".getBytes(StandardCharsets.US_ASCII);
        var object = fixture(impostor);
        var clam = mock(ResumableUploadContentSafetyScanner.class);
        assertThatThrownBy(() -> PinnedResumableIfcScan.scan(storage, clam, object, "member.ifc"))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", "UPLOAD_MODEL_CONTENT_MISMATCH");
        verifyNoInteractions(clam);
    }

    @Test
    void neverAcceptsAVerdictForOtherBytesOrAFractionOfTheObject() throws Exception {
        var object = fixture(IFC);
        ResumableUploadContentSafetyScanner early = (input, name, mime, size) -> ScanResult.safe();
        assertThatThrownBy(() -> PinnedResumableIfcScan.scan(storage, early, object, "member.ifc"))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", "UPLOAD_FINAL_CHECKSUM_MISMATCH");

        byte[] changed = IFC.clone();
        changed[changed.length - 2] ^= 1;
        when(storage.openPinnedResumableUploadObject(object)).thenReturn(new ByteArrayInputStream(changed));
        assertThatThrownBy(() -> PinnedResumableIfcScan.scan(storage, (input, name, mime, size) -> {
            input.transferTo(java.io.OutputStream.nullOutputStream());
            return ScanResult.safe();
        }, object, "member.ifc")).isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", "UPLOAD_FINAL_CHECKSUM_MISMATCH");
    }

    @Test
    void unavailableScannerNeverReturnsSafe() throws Exception {
        var object = fixture(IFC);
        assertThat(PinnedResumableIfcScan.scan(storage, (input, name, mime, size) ->
            ScanResult.unavailable("unavailable"), object, "member.ifc").decision()).isEqualTo(Decision.UNAVAILABLE);
    }

    private StorageService.ObjectWriteResult fixture(byte[] bytes) throws Exception {
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        var object = new StorageService.ObjectWriteResult("MINIO", "isolated",
            "objects/ab/" + "b".repeat(32), "a".repeat(32), checksum, "application/ifc",
            (long) bytes.length, checksum, Instant.EPOCH);
        when(storage.openPinnedResumableUploadObject(object)).thenAnswer(ignored ->
            new ByteArrayInputStream(bytes));
        return object;
    }
}
