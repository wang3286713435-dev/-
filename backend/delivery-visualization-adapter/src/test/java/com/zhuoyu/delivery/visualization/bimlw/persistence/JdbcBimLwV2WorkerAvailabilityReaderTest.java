package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class JdbcBimLwV2WorkerAvailabilityReaderTest {

    @Test
    void remainsPublicAndSubclassableForSpringRepositoryProxying() {
        int modifiers = JdbcBimLwV2WorkerAvailabilityReader.class.getModifiers();

        assertThat(Modifier.isPublic(modifiers)).isTrue();
        assertThat(Modifier.isFinal(modifiers)).isFalse();
    }

    @Test
    void requiresOneActiveWindowsNodeWithAnActiveCertificateAndFreshHeartbeat() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Map.of("freshnessSeconds", 30)), eq(Integer.class)))
            .thenReturn(1);

        boolean healthy = new JdbcBimLwV2WorkerAvailabilityReader(jdbc)
            .hasHealthyIfcWorker();

        assertThat(healthy).isTrue();
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(
            sql.capture(), eq(Map.of("freshnessSeconds", 30)), eq(Integer.class)
        );
        assertThat(sql.getValue())
            .contains("node.node_kind = 'WINDOWS_ONE_STOP'")
            .contains("node.status = 'ACTIVE'")
            .contains("certificate.state = 'ACTIVE'")
            .contains("node.last_seen_at >= TIMESTAMPADD");
    }

    @Test
    void failsClosedWhenNoFreshWorkerExists() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Map.of("freshnessSeconds", 30)), eq(Integer.class)))
            .thenReturn(0);

        assertThat(new JdbcBimLwV2WorkerAvailabilityReader(jdbc)
            .hasHealthyIfcWorker()).isFalse();
    }
}
