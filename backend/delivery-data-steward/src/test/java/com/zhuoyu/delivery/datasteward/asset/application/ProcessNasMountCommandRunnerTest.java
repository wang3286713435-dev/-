package com.zhuoyu.delivery.datasteward.asset.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProcessNasMountCommandRunnerTest {

    @TempDir
    Path tempDir;

    private final ProcessNasMountCommandRunner runner = new ProcessNasMountCommandRunner();

    @Test
    void mapsSuccessfulAndFailedExitCodesWithoutReadingProcessOutput() throws Exception {
        Path success = helper("success.sh", "printf 'sensitive-output'\nexit 0");
        Path failure = helper("failure.sh", "printf 'sensitive-error' >&2\nexit 7");

        assertThat(runner.run(success, Duration.ofSeconds(10)))
            .isEqualTo(NasMountCommandRunner.RunOutcome.SUCCESS);
        assertThat(runner.run(failure, Duration.ofSeconds(10)))
            .isEqualTo(NasMountCommandRunner.RunOutcome.FAILED);
    }

    @Test
    void terminatesHelperAfterTimeout() throws Exception {
        Path slow = helper("slow.sh", "sleep 5\nexit 0");

        assertThat(runner.run(slow, Duration.ofMillis(50)))
            .isEqualTo(NasMountCommandRunner.RunOutcome.TIMED_OUT);
    }

    private Path helper(String name, String body) throws Exception {
        Path helper = Files.writeString(tempDir.resolve(name), "#!/bin/sh\n" + body + "\n");
        Files.setPosixFilePermissions(helper, Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE));
        return helper;
    }
}
