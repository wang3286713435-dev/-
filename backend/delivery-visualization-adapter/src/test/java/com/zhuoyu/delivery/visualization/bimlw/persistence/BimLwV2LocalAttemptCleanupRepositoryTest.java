package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptCleanupPort;
import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2LocalAttemptCleanupRecoveryPort;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

class BimLwV2LocalAttemptCleanupRepositoryTest {

    private static final String NODE_A = "a".repeat(64);
    private static final String NODE_B = "c".repeat(64);

    @Test
    void reclaimsAnExpiredLeaseOnlyForItsConfiguredNodeWithANewEpoch()
        throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        PlatformTransactionManager transactions = transactionManager();
        AtomicReference<Map<String, ?>> selectParameters =
            new AtomicReference<>();
        AtomicReference<String> updateSql = new AtomicReference<>();
        AtomicReference<MapSqlParameterSource> updateParameters =
            new AtomicReference<>();
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                selectParameters.set(invocation.getArgument(1));
                @SuppressWarnings("unchecked")
                RowMapper<Object> mapper = invocation.getArgument(2);
                ResultSet row = cleanupRow("LEASED", 7L);
                return List.of(mapper.mapRow(row, 0));
            });
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                updateSql.set(invocation.getArgument(0));
                updateParameters.set(invocation.getArgument(1));
                return 1;
            });
        BimLwV2LocalAttemptCleanupRepository repository =
            new BimLwV2LocalAttemptCleanupRepository(
                jdbc,
                transactions,
                NODE_A
            );

        var claimed = repository.claimReady(5, 60L);

        assertThat(claimed).singleElement().satisfies(cleanup -> {
            assertThat(cleanup.claimEpoch()).isEqualTo(8L);
            assertThat(cleanup.attemptId()).isEqualTo(701L);
        });
        assertThat(selectParameters.get().get("cleanupNodeIdHash"))
            .isEqualTo(NODE_A);
        assertThat(updateParameters.get().getValue("cleanupNodeIdHash"))
            .isEqualTo(NODE_A);
        assertThat(updateParameters.get().getValue("claimEpoch"))
            .isEqualTo(7L);
        assertThat(updateParameters.get().getValue("nextClaimEpoch"))
            .isEqualTo(8L);
        assertThat(updateSql.get())
            .contains("state IN ('PENDING', 'LEASED')")
            .contains("OR lease_until <= UTC_TIMESTAMP()")
            .doesNotContain("AND (\n                  AND (");
    }

    @Test
    void anOldClaimantCannotTransitionAfterTheLeaseEpochWasReclaimed() {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenReturn(0);
        BimLwV2LocalAttemptCleanupRepository repository =
            new BimLwV2LocalAttemptCleanupRepository(
                jdbc,
                transactionManager(),
                NODE_A
            );
        var stale = new BimLwV2LocalAttemptCleanupRecoveryPort.ClaimedCleanup(
            501L,
            701L,
            3L,
            7L,
            "b".repeat(64)
        );

        assertThatThrownBy(() -> repository.complete(stale))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("lost its lease");
    }

    @Test
    void runtimeRegistrationCannotOverwriteARecoveryLease() {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        AtomicReference<String> completeSql = new AtomicReference<>();
        AtomicReference<String> deferSql = new AtomicReference<>();
        when(jdbc.update(anyString(), any(MapSqlParameterSource.class)))
            .thenAnswer(invocation -> {
                String sql = invocation.getArgument(0);
                if (sql.contains("state = 'COMPLETED'")) {
                    completeSql.set(sql);
                } else if (sql.contains("state = 'PENDING'")) {
                    deferSql.set(sql);
                }
                return 1;
            });
        BimLwV2LocalAttemptCleanupRepository repository =
            new BimLwV2LocalAttemptCleanupRepository(
                jdbc,
                transactionManager(),
                NODE_A
            );
        var registration = new BimLwV2LocalAttemptCleanupPort.Registration(
            501L,
            701L,
            3L,
            "d".repeat(64)
        );

        repository.complete(registration);
        repository.defer(registration, "LOCAL_CLEANUP_DEFERRED");

        assertThat(completeSql.get())
            .contains("state = 'PENDING'")
            .contains("claim_epoch = 0")
            .doesNotContain("state IN ('PENDING', 'LEASED')");
        assertThat(deferSql.get())
            .contains("state = 'PENDING'")
            .contains("claim_epoch = 0")
            .doesNotContain("state IN ('PENDING', 'LEASED')");
    }

    @Test
    void nodeBCannotClaimNodeAObligations() {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        AtomicReference<Map<String, ?>> selectParameters =
            new AtomicReference<>();
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                selectParameters.set(invocation.getArgument(1));
                return List.of();
            });
        BimLwV2LocalAttemptCleanupRepository nodeB =
            new BimLwV2LocalAttemptCleanupRepository(
                jdbc,
                transactionManager(),
                NODE_B
            );

        assertThat(nodeB.claimReady(5, 60L)).isEmpty();

        assertThat(selectParameters.get().get("cleanupNodeIdHash"))
            .isEqualTo(NODE_B)
            .isNotEqualTo(NODE_A);
        verify(jdbc, never()).update(
            anyString(),
            any(MapSqlParameterSource.class)
        );
    }

    private static PlatformTransactionManager transactionManager() {
        PlatformTransactionManager transactions = mock(
            PlatformTransactionManager.class
        );
        when(transactions.getTransaction(any(TransactionDefinition.class)))
            .thenReturn(new SimpleTransactionStatus());
        return transactions;
    }

    private static ResultSet cleanupRow(String state, long claimEpoch)
        throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getLong("job_id")).thenReturn(501L);
        when(row.getLong("attempt_id")).thenReturn(701L);
        when(row.getLong("attempt_lease_epoch")).thenReturn(3L);
        when(row.getLong("claim_epoch")).thenReturn(claimEpoch);
        when(row.getString("cleanup_node_id_hash")).thenReturn(NODE_A);
        when(row.getString("cleanup_nonce_hash"))
            .thenReturn("b".repeat(64));
        when(row.getString("state")).thenReturn(state);
        return row;
    }
}
