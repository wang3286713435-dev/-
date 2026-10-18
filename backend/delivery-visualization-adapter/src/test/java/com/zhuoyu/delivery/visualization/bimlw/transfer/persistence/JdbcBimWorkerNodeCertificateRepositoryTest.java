package com.zhuoyu.delivery.visualization.bimlw.transfer.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class JdbcBimWorkerNodeCertificateRepositoryTest {

    @Test
    void resolvesOnlyOneCurrentlyValidCertificateForAnActiveOrPausedNode()
        throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("certificate_id")).thenReturn(31L);
        when(resultSet.getLong("node_id")).thenReturn(17L);
        when(resultSet.getString("node_handle")).thenReturn(
            "bimnode_" + "a".repeat(64)
        );
        when(resultSet.getInt("max_concurrency")).thenReturn(4);
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                @SuppressWarnings("unchecked")
                RowMapper<BimWorkerNodeCertificateRepository.ActiveNodeCertificate>
                    mapper = invocation.getArgument(2);
                return List.of(mapper.mapRow(resultSet, 0));
            });
        JdbcBimWorkerNodeCertificateRepository repository =
            new JdbcBimWorkerNodeCertificateRepository(jdbc);
        String fingerprint = "B".repeat(64);
        Instant authenticatedAt = Instant.parse("2026-08-08T10:00:00Z");

        var resolved = repository.resolveActiveNodeByFingerprint(
            fingerprint,
            authenticatedAt
        );

        assertThat(resolved).contains(new
            BimWorkerNodeCertificateRepository.ActiveNodeCertificate(
                31L,
                17L,
                "bimnode_" + "a".repeat(64),
                4
            ));
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, ?>> parameters =
            ArgumentCaptor.forClass(Map.class);
        verify(jdbc).query(sql.capture(), parameters.capture(), any(
            RowMapper.class
        ));
        assertThat(sql.getValue())
            .contains("certificate.state = 'ACTIVE'")
            .contains("certificate.revoked_at IS NULL")
            .contains("certificate.valid_from <= :authenticatedAt")
            .contains("certificate.valid_until > :authenticatedAt")
            .contains("node.status IN ('ACTIVE', 'PAUSED')")
            .contains("node.revoked_at IS NULL");
        assertThat(parameters.getValue().get("fingerprint"))
            .isEqualTo("b".repeat(64));
        assertThat(parameters.getValue().get("authenticatedAt"))
            .isEqualTo(authenticatedAt);
    }

    @Test
    void returnsEmptyWhenTheCertificateOrNodeIsNotCurrentlyUsable() {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class)))
            .thenReturn(List.of());
        JdbcBimWorkerNodeCertificateRepository repository =
            new JdbcBimWorkerNodeCertificateRepository(jdbc);

        assertThat(repository.resolveActiveNodeByFingerprint(
            "c".repeat(64),
            Instant.parse("2026-08-08T10:00:00Z")
        )).isEmpty();
    }
}
