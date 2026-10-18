package com.zhuoyu.delivery.datasteward.asset.application;

import java.nio.file.Path;
import java.time.Duration;

@FunctionalInterface
public interface NasMountCommandRunner {

    RunOutcome run(Path helper, Duration timeout);

    enum RunOutcome {
        SUCCESS,
        FAILED,
        TIMED_OUT
    }
}
