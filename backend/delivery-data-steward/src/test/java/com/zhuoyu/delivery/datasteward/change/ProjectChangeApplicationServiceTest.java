package com.zhuoyu.delivery.datasteward.change;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProjectChangeApplicationServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-23T05:00:00Z");
    private static final String SECRET =
        "a-test-project-change-secret-that-is-long-enough-for-hmac";
    private final ProjectAccessApplicationService projectAccess =
        mock(ProjectAccessApplicationService.class);
    private final ProjectChangeRepository repository = mock(ProjectChangeRepository.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final ProjectChangeCursorCodec cursorCodec =
        new ProjectChangeCursorCodec(SECRET, clock);
    private final ProjectChangeApplicationService service =
        new ProjectChangeApplicationService(
            projectAccess,
            repository,
            cursorCodec,
            clock
        );

    @Test
    void firstPollReturnsEmptyBaselineAfterRecheckingProjectAccess() {
        when(repository.latestEventId(503L)).thenReturn(44L);

        var response = service.poll(7L, 503L, null, 50);

        verify(projectAccess).requireAccessibleProject(7L, 503L);
        assertThat(response.items()).isEmpty();
        assertThat(response.hasMore()).isFalse();
        assertThat(response.requiresFullRefresh()).isFalse();
        assertThat(response.cursorExpiresAt())
            .isEqualTo(NOW.plusSeconds(7 * 24 * 60 * 60));
        assertThat(cursorCodec.decode(503L, response.nextCursor()))
            .get()
            .extracting(ProjectChangeCursorCodec.DecodedCursor::eventId)
            .isEqualTo(44L);
    }

    @Test
    void incrementalPollMapsSafeEventsAndAdvancesPastInternalEvents() {
        String afterCursor = cursorCodec.issue(503L, 10L);
        when(repository.findAfter(503L, 10L, 3)).thenReturn(List.of(
            new ProjectChangeRepository.RawProjectEvent(
                11L,
                503L,
                "FILE",
                "FILE_RESOURCE",
                "77",
                "field_upload.available",
                NOW.plusSeconds(1)
            ),
            new ProjectChangeRepository.RawProjectEvent(
                12L,
                503L,
                "AUDIT",
                "DATABASE_SECRET",
                "internal-1",
                "database.credentials.inspected",
                NOW.plusSeconds(2)
            ),
            new ProjectChangeRepository.RawProjectEvent(
                13L,
                503L,
                "MODEL",
                "LIGHTWEIGHT_JOB",
                "job-8",
                "lightweight.ready",
                NOW.plusSeconds(3)
            )
        ));

        var response = service.poll(7L, 503L, afterCursor, 2);

        assertThat(response.items()).singleElement().satisfies(change -> {
            assertThat(change.eventId()).isEqualTo("11");
            assertThat(change.eventType().name()).isEqualTo("FILE_AVAILABLE");
            assertThat(change.resourceType().name()).isEqualTo("FILE");
            assertThat(change.resourceId()).isEqualTo("77");
        });
        assertThat(response.hasMore()).isTrue();
        assertThat(cursorCodec.decode(503L, response.nextCursor()))
            .get()
            .extracting(ProjectChangeCursorCodec.DecodedCursor::eventId)
            .isEqualTo(12L);
    }

    @Test
    void restoredCanonicalFileAvailableMapsToAvailableResource() {
        String afterCursor = cursorCodec.issue(503L, 20L);
        when(repository.findAfter(503L, 20L, 51)).thenReturn(List.of(
            new ProjectChangeRepository.RawProjectEvent(
                21L,
                503L,
                "FILE",
                "FILE_RESOURCE",
                "77",
                "file.available",
                NOW.plusSeconds(1)
            )
        ));

        var response = service.poll(7L, 503L, afterCursor, 50);

        assertThat(response.items()).singleElement().satisfies(change -> {
            assertThat(change.eventType().name()).isEqualTo("FILE_AVAILABLE");
            assertThat(change.resourceType().name()).isEqualTo("FILE");
            assertThat(change.resourceId()).isEqualTo("77");
        });
    }

    @Test
    void mapsCanonicalDirectoryPermissionModelAndRemovalFamilies() {
        String afterCursor = cursorCodec.issue(503L, 20L);
        when(repository.findAfter(503L, 20L, 51)).thenReturn(List.of(
            event(21L, "DIRECTORY", "LOGICAL_DIRECTORY", "88", "directory.changed"),
            event(22L, "MEMBERSHIP", "PROJECT_MEMBERSHIP", "81",
                "project.permission.changed"),
            event(23L, "MODEL", "MODEL_INTEGRATION", "901",
                "model.state.changed"),
            event(24L, "FILE", "FILE_RESOURCE", "77", "file.removed")
        ));

        var response = service.poll(7L, 503L, afterCursor, 50);

        assertThat(response.items())
            .extracting(
                change -> change.eventType().name(),
                change -> change.resourceType().name(),
                ProjectChangeDtos.ProjectChangeDto::resourceId
            )
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple(
                    "DIRECTORY_CHANGED",
                    "DIRECTORY",
                    "88"
                ),
                org.assertj.core.groups.Tuple.tuple(
                    "PERMISSION_CHANGED",
                    "MEMBERSHIP",
                    "81"
                ),
                org.assertj.core.groups.Tuple.tuple(
                    "MODEL_STATE_CHANGED",
                    "MODEL",
                    "901"
                ),
                org.assertj.core.groups.Tuple.tuple(
                    "FILE_REMOVED",
                    "FILE",
                    "77"
                )
            );
    }

    @Test
    void expiredCursorRequestsFullRefreshAndMovesToLatestBaseline() {
        String oldCursor = cursorCodec.issue(503L, 10L);
        Clock later = Clock.fixed(
            NOW.plusSeconds(7 * 24 * 60 * 60 + 1),
            ZoneOffset.UTC
        );
        var laterCodec = new ProjectChangeCursorCodec(SECRET, later);
        var laterService = new ProjectChangeApplicationService(
            projectAccess,
            repository,
            laterCodec,
            later
        );
        when(repository.latestEventId(503L)).thenReturn(99L);

        var response = laterService.poll(7L, 503L, oldCursor, 50);

        assertThat(response.items()).isEmpty();
        assertThat(response.requiresFullRefresh()).isTrue();
        assertThat(laterCodec.decode(503L, response.nextCursor()))
            .get()
            .extracting(ProjectChangeCursorCodec.DecodedCursor::eventId)
            .isEqualTo(99L);
        verify(repository, never()).findAfter(503L, 10L, 51);
    }

    @Test
    void cursorAtPurgedRetentionWatermarkRequestsFullRefresh() {
        String cursor = cursorCodec.issue(503L, 40L);
        when(repository.purgedThroughEventId(503L)).thenReturn(40L);
        when(repository.latestEventId(503L)).thenReturn(99L);

        var response = service.poll(7L, 503L, cursor, 50);

        assertThat(response.items()).isEmpty();
        assertThat(response.requiresFullRefresh()).isTrue();
        verify(repository, never()).findAfter(503L, 40L, 51);
        assertThat(cursorCodec.decode(503L, response.nextCursor()))
            .get()
            .extracting(ProjectChangeCursorCodec.DecodedCursor::eventId)
            .isEqualTo(99L);
    }

    @Test
    void recordsExactOnceSafeFileManagerEventAfterRecheckingProject() {
        service.recordCommandChange(
            7L, 503L, "FILE", 18497L, "file.renamed", "rename:18497:7"
        );

        verify(projectAccess).requireAccessibleProject(7L, 503L);
        verify(repository).appendCommandEvent(
            503L, "FILE", "FILE_RESOURCE", "18497", "file.renamed", 7L,
            "rename:18497:7"
        );
    }

    @Test
    void invalidOrCrossProjectCursorRebaselinesOnlyAfterAccessCheck() {
        String otherProjectCursor = cursorCodec.issue(504L, 10L);
        when(repository.latestEventId(503L)).thenReturn(99L);

        var response = service.poll(7L, 503L, otherProjectCursor, 50);

        verify(projectAccess).requireAccessibleProject(7L, 503L);
        verify(repository, never()).findAfter(503L, 10L, 51);
        assertThat(response.items()).isEmpty();
        assertThat(response.requiresFullRefresh()).isTrue();
        assertThat(cursorCodec.decode(503L, response.nextCursor()))
            .get()
            .extracting(ProjectChangeCursorCodec.DecodedCursor::eventId)
            .isEqualTo(99L);
    }

    @Test
    void deniedProjectStopsBeforeAnyCursorOrEventRepositoryRead() {
        RuntimeException denied = new RuntimeException("project denied");
        when(projectAccess.requireAccessibleProject(7L, 503L))
            .thenThrow(denied);

        assertThatThrownBy(
            () -> service.poll(7L, 503L, "untrusted-cursor", 50)
        ).isSameAs(denied);

        verifyNoInteractions(repository);
    }

    private ProjectChangeRepository.RawProjectEvent event(
        long id,
        String eventType,
        String aggregateType,
        String aggregateId,
        String action
    ) {
        return new ProjectChangeRepository.RawProjectEvent(
            id,
            503L,
            eventType,
            aggregateType,
            aggregateId,
            action,
            NOW.plusSeconds(id)
        );
    }
}
