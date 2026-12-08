package com.zhuoyu.delivery.datasteward.officepreview;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;

class BoundedOfficeConverterTest {
    @TempDir Path temp;
    @Test void sourceMismatchNeverStartsConverterAndLeavesNoWorkspace() throws Exception {
        var engine = temp.resolve("fake-engine");
        Files.writeString(engine, "#!/bin/sh\ntouch '" + temp.resolve("started") + "'\n");
        engine.toFile().setExecutable(true);
        var converter = new BoundedOfficeConverter(engine, temp.resolve("jobs"),
            new BoundedOfficeConverter.Limits(1024, 4096, 16384, Duration.ofSeconds(2)));
        assertThatThrownBy(() -> converter.convert(
            new OfficePreviewSource(1, 2, 3, "a".repeat(64), 3, "docx"),
            new ByteArrayInputStream(new byte[]{1,2,3}), () -> {}))
            .isInstanceOf(OfficePreviewException.class)
            .hasMessage("OFFICE_SOURCE_CHANGED");
        assertThat(temp.resolve("started")).doesNotExist();
        try (var jobs = Files.list(temp.resolve("jobs"))) { assertThat(jobs).isEmpty(); }
    }
    @Test void snapshotRequiresExactBytesAndAnOfficeExtensionWithoutARevision() {
        var converter = new BoundedOfficeConverter(temp.resolve("unused"), temp.resolve("jobs"),
            new BoundedOfficeConverter.Limits(1024, 4096, 16384, Duration.ofSeconds(5)));
        assertThatThrownBy(() -> converter.tryConvertSnapshot("../docx", "a".repeat(64), 1,
            new ByteArrayInputStream(new byte[]{1}), () -> {}))
            .hasMessage("OFFICE_PREVIEW_UNSUPPORTED");
        assertThatThrownBy(() -> converter.tryConvertSnapshot("docx", "a".repeat(64), 1,
            new ByteArrayInputStream(new byte[]{1}), () -> {}))
            .hasMessage("OFFICE_SOURCE_CHANGED");
    }

    @Test void interactivePreviewClosesInputAndReturnsBusyWhileWorkerUsesConverter() throws Exception {
        var converter = new BoundedOfficeConverter(temp.resolve("unused"), temp.resolve("jobs"),
            new BoundedOfficeConverter.Limits(1024, 4096, 16384, Duration.ofSeconds(5)));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closed = new AtomicBoolean();
        try (var pool = Executors.newSingleThreadExecutor()) {
            var worker = pool.submit(() -> converter.convert(new OfficePreviewSource(1, 2, 3,
                "a".repeat(64), 1, "docx"), new ByteArrayInputStream(new byte[]{1}), () -> {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("test worker timed out");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
            }));
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> converter.tryConvertSnapshot("docx", "a".repeat(64), 1,
                    new ByteArrayInputStream(new byte[]{1}) {
                        @Override public void close() { closed.set(true); }
                    }, () -> {})).hasMessage("OFFICE_PREVIEW_BUSY");
                assertThat(closed.get()).isTrue();
            } finally {
                release.countDown();
            }
            assertThatThrownBy(() -> worker.get(5, TimeUnit.SECONDS))
                .hasCauseInstanceOf(OfficePreviewException.class);
        }
    }

}
