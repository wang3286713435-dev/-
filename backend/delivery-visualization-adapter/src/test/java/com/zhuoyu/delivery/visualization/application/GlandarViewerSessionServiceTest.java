package com.zhuoyu.delivery.visualization.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class GlandarViewerSessionServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-13T12:00:00Z");

    @Test
    void issuesOpaqueRandomTicketsBoundToUserProjectAndJob() {
        GlandarViewerSessionService service = new GlandarViewerSessionService(
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        var first = service.issue(7L, 21L, 31L, "ready-model");
        var second = service.issue(7L, 21L, 31L, "ready-model");

        assertThat(first.ticket()).matches("[A-Za-z0-9_-]{43}");
        assertThat(second.ticket()).isNotEqualTo(first.ticket());
        assertThat(service.requireActive(second.ticket()))
            .extracting(
                GlandarViewerSessionService.ViewerSession::userId,
                GlandarViewerSessionService.ViewerSession::projectId,
                GlandarViewerSessionService.ViewerSession::jobId,
                GlandarViewerSessionService.ViewerSession::lightweightName
            )
            .containsExactly(7L, 21L, 31L, "ready-model");
        assertThat(first.expiresAt()).isEqualTo(NOW.plusSeconds(900));
    }

    @Test
    void rejectsExpiredTickets() {
        MutableClock clock = new MutableClock(NOW);
        GlandarViewerSessionService service = new GlandarViewerSessionService(clock);
        var issued = service.issue(7L, 21L, 31L, "ready-model");
        clock.set(NOW.plusSeconds(901));

        BusinessException exception = catchThrowableOfType(
            () -> service.requireActive(issued.ticket()),
            BusinessException.class
        );

        assertThat(exception.getCode()).isEqualTo("GLANDAR_VIEWER_TICKET_EXPIRED");
    }

    @Test
    void keepsOnlyTheNewestTicketForTheSameUserProjectAndJob() {
        GlandarViewerSessionService service = new GlandarViewerSessionService(
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        var first = service.issue(7L, 21L, 31L, "ready-model");
        var second = service.issue(7L, 21L, 31L, "ready-model");

        BusinessException exception = catchThrowableOfType(
            () -> service.requireActive(first.ticket()),
            BusinessException.class
        );

        assertThat(exception.getCode()).isEqualTo("GLANDAR_VIEWER_TICKET_INVALID");
        assertThat(service.requireActive(second.ticket()).jobId()).isEqualTo(31L);
    }

    @Test
    void issuingATicketPurgesExpiredBindingsFromTheInMemoryStore() {
        MutableClock clock = new MutableClock(NOW);
        GlandarViewerSessionService service = new GlandarViewerSessionService(clock);
        var expired = service.issue(7L, 21L, 31L, "ready-model");
        clock.set(NOW.plusSeconds(901));

        service.issue(8L, 22L, 32L, "another-model");

        BusinessException exception = catchThrowableOfType(
            () -> service.requireActive(expired.ticket()),
            BusinessException.class
        );
        assertThat(exception.getCode()).isEqualTo("GLANDAR_VIEWER_TICKET_INVALID");
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        private void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
