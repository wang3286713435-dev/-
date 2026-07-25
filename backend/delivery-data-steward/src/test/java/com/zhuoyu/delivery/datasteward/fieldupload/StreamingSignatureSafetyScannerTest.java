package com.zhuoyu.delivery.datasteward.fieldupload;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class StreamingSignatureSafetyScannerTest {

    @Test
    void rejectsEicarEvenWhenItsSignatureCrossesAStreamingBufferBoundary() throws Exception {
        byte[] eicar = "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*"
            .getBytes(StandardCharsets.US_ASCII);
        byte[] payload = new byte[8 * 1024 - 20 + eicar.length];
        Arrays.fill(payload, (byte) 'a');
        System.arraycopy(eicar, 0, payload, 8 * 1024 - 20, eicar.length);

        FieldContentSafetyScanner.ScanResult result = new StreamingSignatureSafetyScanner().scan(
            new ByteArrayInputStream(payload),
            "eicar.jpg",
            "image/jpeg",
            (long) payload.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.REJECTED);
        assertThat(result.code()).isEqualTo("FIELD_UPLOAD_MALWARE_DETECTED");
    }

    @Test
    void rejectsActivePdfJavaScriptCaseInsensitively() throws Exception {
        byte[] activePdf = "%PDF-1.7\n1 0 obj << /JavaScript (alert(1)) >>\n%%EOF"
            .getBytes(StandardCharsets.US_ASCII);

        FieldContentSafetyScanner.ScanResult result = new StreamingSignatureSafetyScanner().scan(
            new ByteArrayInputStream(activePdf),
            "active.pdf",
            "application/pdf",
            (long) activePdf.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.REJECTED);
        assertThat(result.code()).isEqualTo("FIELD_UPLOAD_ACTIVE_PDF_REJECTED");
    }

    @Test
    void rejectsTruncatedPdfAndDeclaredSizeMismatch() throws Exception {
        StreamingSignatureSafetyScanner scanner = new StreamingSignatureSafetyScanner();
        byte[] truncatedPdf = "%PDF-1.7\nno ending".getBytes(StandardCharsets.US_ASCII);
        byte[] image = "image".getBytes(StandardCharsets.US_ASCII);

        assertThat(scanner.scan(
            new ByteArrayInputStream(truncatedPdf),
            "truncated.pdf",
            "application/pdf",
            (long) truncatedPdf.length
        ).code()).isEqualTo("FIELD_UPLOAD_FILE_STRUCTURE_INVALID");
        assertThat(scanner.scan(
            new ByteArrayInputStream(image),
            "photo.jpg",
            "image/jpeg",
            (long) image.length + 1
        ).code()).isEqualTo("FIELD_UPLOAD_SIZE_MISMATCH");
    }
}
