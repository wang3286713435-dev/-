package com.zhuoyu.delivery.datasteward.asset.application;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

@Component
public class ProcessNasMountCommandRunner implements NasMountCommandRunner {

    @Override
    public RunOutcome run(Path helper, Duration timeout) {
        Process process = null;
        try {
            process = new ProcessBuilder(helper.toString())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
            long timeoutMillis = Math.max(1L, timeout.toMillis());
            if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                process.destroy();
                if (!process.waitFor(1L, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
                return RunOutcome.TIMED_OUT;
            }
            return process.exitValue() == 0 ? RunOutcome.SUCCESS : RunOutcome.FAILED;
        } catch (IOException | SecurityException exception) {
            return RunOutcome.FAILED;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            return RunOutcome.FAILED;
        }
    }
}
