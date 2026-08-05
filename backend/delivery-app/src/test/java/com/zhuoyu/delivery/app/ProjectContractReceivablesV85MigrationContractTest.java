package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ProjectContractReceivablesV85MigrationContractTest {

    private static final Path V85 = Path.of(
        "src/main/resources/db/migration/V85__project_contract_receivables.sql"
    );

    @Test
    void v85AddsTheReceivablesLedgerAndNarrowPermissions() throws Exception {
        assertThat(V85).exists();
        String sql = Files.readString(V85);

        assertThat(sql)
            .contains("payment_reminder_lead_days")
            .contains("CREATE TABLE core_project_payment_stages")
            .contains("planned_percent DECIMAL(5, 2)")
            .contains("received_percent DECIMAL(5, 2)")
            .contains("PROJECT_CONTRACT:VIEW")
            .contains("PROJECT_CONTRACT:MANAGE")
            .contains("'PROJECT_OWNER', 'PROJECT_ADMIN'")
            .doesNotContain("BIM_LW")
            .doesNotContain("data_file_resources")
            .doesNotContain("data_storage_objects");
    }
}
