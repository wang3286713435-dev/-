package com.zhuoyu.delivery.visualization.bimlw.transfer.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class JdbcBimWorkerPublicationCleanupStoreAdapterTest {

    @Test
    void cleanupReplayComparesCompletionAtMysqlMicrosecondPrecision() {
        assertThat(JdbcBimWorkerPublicationCleanupStoreAdapter
            .sameMysqlTimestamp(
                Instant.parse("2026-08-11T19:05:00.332387600Z"),
                Instant.parse("2026-08-11T19:05:00.332388000Z")
            )).isTrue();
        assertThat(JdbcBimWorkerPublicationCleanupStoreAdapter
            .sameMysqlTimestamp(
                Instant.parse("2026-08-11T19:05:00.332387600Z"),
                Instant.parse("2026-08-11T19:05:00.332389000Z")
            )).isFalse();
        assertThat(JdbcBimWorkerPublicationCleanupStoreAdapter
            .sameMysqlTimestamp(
                Instant.parse("2026-08-11T19:05:00.999999600Z"),
                Instant.parse("2026-08-11T19:05:01.000000000Z")
            )).isTrue();
    }
}
