package com.zhuoyu.delivery.datasteward.fieldupload;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;

/**
 * Replays one quarantined payload through independent scanners without retaining the whole upload
 * in JVM heap memory.
 */
public final class SequentialFieldContentSafetyScanner implements FieldContentSafetyScanner {

    private final FieldContentSafetyScanner first;
    private final FieldContentSafetyScanner second;
    private final Path temporaryDirectory;

    public SequentialFieldContentSafetyScanner(
        FieldContentSafetyScanner first,
        FieldContentSafetyScanner second
    ) {
        this(
            first,
            second,
            Path.of(System.getProperty("java.io.tmpdir"), "delivery-field-upload-scans")
        );
    }

    SequentialFieldContentSafetyScanner(
        FieldContentSafetyScanner first,
        FieldContentSafetyScanner second,
        Path temporaryDirectory
    ) {
        this.first = Objects.requireNonNull(first, "first");
        this.second = Objects.requireNonNull(second, "second");
        this.temporaryDirectory = Objects.requireNonNull(temporaryDirectory, "temporaryDirectory")
            .toAbsolutePath()
            .normalize();
    }

    @Override
    public ScanResult scan(InputStream input, String fileName, String contentType, Long sizeBytes)
        throws IOException {
        Files.createDirectories(temporaryDirectory);
        Path replayFile = Files.createTempFile(temporaryDirectory, "scan-", ".bin");
        try {
            Files.copy(input, replayFile, StandardCopyOption.REPLACE_EXISTING);
            ScanResult firstResult;
            try (InputStream firstInput = Files.newInputStream(replayFile)) {
                firstResult = first.scan(firstInput, fileName, contentType, sizeBytes);
            }
            if (firstResult.decision() != Decision.SAFE) {
                return firstResult;
            }
            try (InputStream secondInput = Files.newInputStream(replayFile)) {
                return second.scan(secondInput, fileName, contentType, sizeBytes);
            }
        } finally {
            Files.deleteIfExists(replayFile);
        }
    }
}
