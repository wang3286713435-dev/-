package com.zhuoyu.delivery.collaboration.modelupload.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.modelupload.domain.ModelUploadSession;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class JdbcModelUploadSessionRepositoryTest {

    @Test
    void ticketConsumptionIsOneAtomicPreparedSessionUpdate() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        JdbcModelUploadSessionRepository repository = new JdbcModelUploadSessionRepository(jdbc);
        when(jdbc.update(any(String.class), any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class)))
            .thenReturn(1);

        boolean consumed = repository.consumeTicket(session(), "submitted-hash", now());

        assertThat(consumed).isTrue();
        verify(jdbc).update(argThat(sql -> sql.contains("status = 'PREPARED'")
                && sql.contains("upload_ticket_hash = :ticketHash")
                && sql.contains("upload_ticket_expires_at > :now")
                && sql.contains("workspace_session_id = :workspaceSessionId")),
            any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class));
    }

    @Test
    void ticketRotationUsesThePreviouslyReadHashAsACompareAndSetGuard() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        JdbcModelUploadSessionRepository repository = new JdbcModelUploadSessionRepository(jdbc);
        when(jdbc.update(any(String.class), any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class)))
            .thenReturn(1);

        assertThat(repository.rotatePreparedTicket(
            session(), "replacement-hash", now().plusSeconds(300), now()
        )).isTrue();

        verify(jdbc).update(argThat(sql -> sql.contains(
                "upload_ticket_hash = :expectedTicketHash"
            ) && sql.contains(
                "upload_ticket_expires_at > :now"
            )), any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class));
    }

    private static ModelUploadSession session() {
        Instant now = now();
        return new ModelUploadSession(
            "session-1", 503L, null, 91L, 9L, 4L, 801L,
            "idem-1", "d".repeat(64), "B2 结构模型", 51L, "首次上传",
            "model.rvt", "application/x-rvt", 1024L, "a".repeat(64),
            "stored-hash", now.plusSeconds(300), null, ModelUploadSession.Status.PREPARED,
            now.plusSeconds(600), null, null, null
        );
    }

    private static Instant now() {
        return Instant.parse("2026-07-22T00:00:00Z");
    }
}
