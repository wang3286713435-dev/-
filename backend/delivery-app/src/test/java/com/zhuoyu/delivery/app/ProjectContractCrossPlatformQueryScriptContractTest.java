package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ProjectContractCrossPlatformQueryScriptContractTest {

    private static final Path SCRIPT = Path.of(
        "../../scripts/dev/check-project-contract-cross-platform-query-isolated.sh"
    ).normalize();

    @Test
    void historicalV85GateCannotInstallLaterFeatureMigrations()
        throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("spring.flyway.target=85")
            .contains("== '85:0'")
            .doesNotContain("spring.flyway.out-of-order=true");
    }
}
