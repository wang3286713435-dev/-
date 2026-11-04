package com.zhuoyu.delivery.datasteward.officepreview;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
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
}
