package com.zhuoyu.delivery.visualization.bimlw.transfer.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerRequestReplayPort;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class JdbcBimWorkerRequestReplayAdapterTest {

    @Test
    void consumesOneGloballyUniqueRequestOnlyWhenTheNodeIsActive() {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        when(jdbc.update(anyString(), anyMap())).thenReturn(1, 0);
        JdbcBimWorkerRequestReplayAdapter adapter =
            new JdbcBimWorkerRequestReplayAdapter(
                jdbc,
                Duration.ofHours(24)
            );
        var request = new BimWorkerRequestReplayPort.Request(
            "bimnode_" + "a".repeat(64),
            "bimrequest_" + "b".repeat(64),
            BimWorkerRequestReplayPort.Operation.SOURCE_EXPORT_TICKET,
            Instant.parse("2026-08-07T10:00:00Z"),
            Instant.parse("2026-08-07T10:00:01Z")
        );

        assertThat(adapter.consume(request)).isTrue();
        assertThat(adapter.consume(request)).isFalse();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, ?>> parameters =
            ArgumentCaptor.forClass(Map.class);
        verify(jdbc, org.mockito.Mockito.times(2)).update(
            sql.capture(),
            parameters.capture()
        );
        assertThat(sql.getValue())
            .contains("INSERT IGNORE INTO visualization_bim_worker_request_replays")
            .contains("node.status = 'ACTIVE'")
            .contains("node.node_handle = :nodeHandle");
        Map<String, ?> values = parameters.getValue();
        assertThat(values.get("requestId")).isEqualTo(request.requestId());
        assertThat(values.get("operation")).isEqualTo("SOURCE_EXPORT_TICKET");
        assertThat(values.get("expiresAt"))
            .isEqualTo(Instant.parse("2026-08-08T10:00:01Z"));
    }
}
