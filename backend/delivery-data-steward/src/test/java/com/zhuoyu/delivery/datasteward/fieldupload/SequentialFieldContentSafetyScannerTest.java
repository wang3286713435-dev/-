package com.zhuoyu.delivery.datasteward.fieldupload;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SequentialFieldContentSafetyScannerTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void replaysTheCompletePayloadThroughBothStreamingScannersAndCleansItsFile() throws Exception {
        byte[] payload = "%PDF-1.7\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        AtomicInteger firstBytes = new AtomicInteger();
        AtomicInteger secondBytes = new AtomicInteger();
        FieldContentSafetyScanner first = countingScanner(firstBytes);
        FieldContentSafetyScanner second = countingScanner(secondBytes);

        FieldContentSafetyScanner.ScanResult result =
            new SequentialFieldContentSafetyScanner(first, second, temporaryDirectory).scan(
                new ByteArrayInputStream(payload),
                "safe.pdf",
                "application/pdf",
                (long) payload.length
            );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.SAFE);
        assertThat(firstBytes).hasValue(payload.length);
        assertThat(secondBytes).hasValue(payload.length);
        try (var files = Files.list(temporaryDirectory)) {
            assertThat(files).isEmpty();
        }
    }

    @Test
    void stopsAfterTheFirstRejectionAndStillCleansItsReplayFile() throws Exception {
        AtomicInteger secondCalls = new AtomicInteger();
        FieldContentSafetyScanner first = (input, name, type, size) ->
            FieldContentSafetyScanner.ScanResult.rejected("REJECTED", "rejected");
        FieldContentSafetyScanner second = (input, name, type, size) -> {
            secondCalls.incrementAndGet();
            return FieldContentSafetyScanner.ScanResult.safe();
        };

        FieldContentSafetyScanner.ScanResult result =
            new SequentialFieldContentSafetyScanner(first, second, temporaryDirectory).scan(
                new ByteArrayInputStream(new byte[]{1, 2, 3}),
                "rejected.jpg",
                "image/jpeg",
                3L
            );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.REJECTED);
        assertThat(secondCalls).hasValue(0);
        try (var files = Files.list(temporaryDirectory)) {
            assertThat(files).isEmpty();
        }
    }

    private FieldContentSafetyScanner countingScanner(AtomicInteger counter) {
        return (input, fileName, contentType, sizeBytes) -> {
            counter.set(countBytes(input));
            return FieldContentSafetyScanner.ScanResult.safe();
        };
    }

    private int countBytes(InputStream input) throws IOException {
        byte[] buffer = new byte[7];
        int count = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            count += read;
        }
        return count;
    }
}
