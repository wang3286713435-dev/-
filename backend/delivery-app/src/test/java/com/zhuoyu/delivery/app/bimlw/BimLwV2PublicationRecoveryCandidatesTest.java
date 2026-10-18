package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class BimLwV2PublicationRecoveryCandidatesTest {

    @Test
    void readsOnlyExactExpiredPublicationStatesWithABound() {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        when(
            jdbc.query(
                any(String.class),
                any(MapSqlParameterSource.class),
                any(RowMapper.class)
            )
        ).thenReturn(
            List.of(
                new BimLwV2CompletedPublicationRecoveryLoop.Candidate(7L, 9L)
            )
        );
        BimLwV2PublicationRecoveryCandidates candidates =
            new BimLwV2PublicationRecoveryCandidates(jdbc);

        assertThat(candidates.find(4)).containsExactly(
            new BimLwV2CompletedPublicationRecoveryLoop.Candidate(7L, 9L)
        );

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<MapSqlParameterSource> parameters =
            ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbc).query(
            sql.capture(),
            parameters.capture(),
            any(RowMapper.class)
        );
        assertThat(sql.getValue())
            .contains(
                "job.status = 'RUNNING'",
                "attempt.status = 'PUBLISHING'",
                "job.status = 'OUTCOME_UNKNOWN'",
                "attempt.status = 'OUTCOME_UNKNOWN'",
                "attempt.lease_expires_at <= NOW()",
                "artifact.status = 'VALIDATING'",
                "LIMIT :maxAttempts"
            )
            .doesNotContain("UPDATE ", "status = 'PENDING'");
        assertThat(parameters.getValue().getValue("maxAttempts"))
            .isEqualTo(4);
    }
}
