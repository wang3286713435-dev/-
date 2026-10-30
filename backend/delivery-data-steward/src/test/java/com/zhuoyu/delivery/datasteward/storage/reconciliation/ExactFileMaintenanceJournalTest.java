package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.Map;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class ExactFileMaintenanceJournalTest {

    @Test
    void aSingleConnectionPoolCanReadADurableReceiptWithoutNestedBorrowing() {
        var config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:single-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        config.setMaximumPoolSize(1);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(500);
        try (var dataSource = new HikariDataSource(config)) {
            var jdbc = new NamedParameterJdbcTemplate(dataSource);
            createTables(jdbc);
            var mapper = new ObjectMapper();
            var journal = new ExactFileMaintenanceJournal(jdbc, mapper);
            String requestId = UUID.randomUUID().toString();
            journal.record(505L, 7L, 100L, "READ_REPAIR_PREVIEW", requestId, "a".repeat(64),
                mapper.valueToTree(Map.of("before", Map.of("bindingId", 41L))));

            assertThat(journal.find(505L, 7L, "READ_REPAIR_PREVIEW", requestId, false)).isPresent();
        }
    }

    @Test
    void durableReceiptUsesTheExistingUniqueCommandLedgerAndPrivateAuditSnapshot() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:maintenance-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        var jdbc = new NamedParameterJdbcTemplate(dataSource);
        createTables(jdbc);
        var mapper = new ObjectMapper();
        var journal = new ExactFileMaintenanceJournal(jdbc, mapper);
        String requestId = UUID.randomUUID().toString();
        journal.record(505L, 7L, 100L, "READ_REPAIR_PREVIEW", requestId, "a".repeat(64),
            mapper.valueToTree(Map.of("before", Map.of("bindingId", 41L))));

        var found = journal.find(505L, 7L, "READ_REPAIR_PREVIEW", requestId, false).orElseThrow();

        assertThat(found.requestHash()).isEqualTo("a".repeat(64));
        assertThat(found.details().path("before").path("bindingId").asLong()).isEqualTo(41L);
        assertThat(found.fileId()).isEqualTo(100L);
    }

    private static void createTables(NamedParameterJdbcTemplate jdbc) {
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE core_audit_logs(id BIGINT AUTO_INCREMENT PRIMARY KEY, project_id BIGINT,
              module_code VARCHAR(64),action_code VARCHAR(128),target_type VARCHAR(64),
              target_id VARCHAR(128),operator_id BIGINT,trace_id VARCHAR(64),details_json CLOB)
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE data_nas_operation_records(id BIGINT AUTO_INCREMENT PRIMARY KEY,project_id BIGINT,
              operation_type VARCHAR(48),target_type VARCHAR(32),target_id BIGINT,file_id BIGINT,
              status VARCHAR(32),message VARCHAR(512),trace_id VARCHAR(64),created_by BIGINT,
              command_idempotency_key VARCHAR(128),command_request_hash CHAR(64),
              UNIQUE(project_id,created_by,operation_type,command_idempotency_key))
            """);
    }
}
