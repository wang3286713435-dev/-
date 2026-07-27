package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class StorageReconciliationOverviewQueryPolicyTest {

    @Test
    void aggregatesActiveObjectVersionsOnceInsteadOfRunningPerFileSubqueries() throws Exception {
        String serviceSource = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/datasteward/storage/reconciliation/"
                + "StorageReconciliationApplicationService.java"));

        assertThat(serviceSource)
            .doesNotContain("EXISTS (")
            .contains("SELECT file_id")
            .contains("GROUP BY file_id")
            .contains("active_object_version.file_id IS NOT NULL");
    }
}
