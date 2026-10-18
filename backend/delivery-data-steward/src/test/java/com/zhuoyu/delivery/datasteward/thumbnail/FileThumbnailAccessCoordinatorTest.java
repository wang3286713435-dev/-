package com.zhuoyu.delivery.datasteward.thumbnail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.file.FileThumbnailSource;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;

class FileThumbnailAccessCoordinatorTest {

    private static final Instant NOW = Instant.parse("2026-08-17T12:00:00Z");
    private final AuthoritativeFileThumbnailResolver resolver =
        mock(AuthoritativeFileThumbnailResolver.class);
    private final FileThumbnailBindingRepository bindings =
        mock(FileThumbnailBindingRepository.class);
    private final FileThumbnailAccessTicketRepository tickets =
        mock(FileThumbnailAccessTicketRepository.class);
    private final FileThumbnailTokenCodec tokens = mock(FileThumbnailTokenCodec.class);
    private final StorageService storage = mock(StorageService.class);
    private FileThumbnailAccessCoordinator coordinator;

    @BeforeEach
    void setUp() {
        coordinator = new FileThumbnailAccessCoordinator(
            resolver, bindings, tickets, tokens, storage,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        when(tokens.issue()).thenReturn("opaque-thumbnail-token");
        when(tokens.digest("opaque-thumbnail-token")).thenReturn("a".repeat(64));
    }

    @Test
    void issuesATicketOnlyForTheExactCurrentRevisionThumbnail() {
        FileThumbnailTarget target = target();
        when(resolver.findCurrent(503L, 41L, 71L)).thenReturn(Optional.of(target));
        when(bindings.replaceCurrent(target)).thenReturn(binding());

        var issued = coordinator.issue(issueRequest());

        assertThat(issued.token()).isEqualTo("opaque-thumbnail-token");
        assertThat(issued.target()).isEqualTo(target);
        assertThat(issued.expiresAt()).isEqualTo(NOW.plusSeconds(300));
        verify(tickets).insert(any(FileThumbnailAccessTicketRepository.IssueRow.class));
    }

    @Test
    void opensOnlyWhileThePrincipalBindingAndCurrentThumbnailStillMatch() {
        FileThumbnailTarget target = target();
        when(tickets.findForUpdate("a".repeat(64))).thenReturn(Optional.of(ticket()));
        when(resolver.findCurrent(503L, 41L, 71L)).thenReturn(Optional.of(target));
        when(bindings.findReady(91L)).thenReturn(Optional.of(binding()));
        when(storage.openStoredObject(101L, "image/png")).thenReturn(
            new StorageService.StoredResource(
                new ByteArrayResource(new byte[] {1, 2, 3}),
                "image/png", 3L, "MINIO", "OBJECT_STORED", "OBJECT_STORAGE",
                false, "fallback_disabled", "OBJECT_READABLE", true, "ok"
            )
        );

        var opened = coordinator.open(openRequest());

        assertThat(opened.contentType()).isEqualTo("image/png");
        assertThat(opened.contentLength()).isEqualTo(3L);
        verify(tickets).markUsed(81L, NOW);
    }

    @Test
    void rejectsAnOldTicketAfterTheFileCurrentRevisionChanges() {
        when(tickets.findForUpdate("a".repeat(64))).thenReturn(Optional.of(ticket()));
        when(resolver.findCurrent(503L, 41L, 71L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> coordinator.open(openRequest()))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getCode()).isEqualTo("FILE_THUMBNAIL_VERSION_CHANGED")
            );
        verify(storage, never()).openStoredObject(any(), any());
    }

    @Test
    void rejectsCrossProjectOrDifferentSessionUseBeforeOpeningStorage() {
        when(tickets.findForUpdate("a".repeat(64))).thenReturn(Optional.of(ticket()));
        var wrongScope = new FileThumbnailAccessCoordinator.OpenRequest(
            FileThumbnailAccessCoordinator.Surface.MOBILE,
            "opaque-thumbnail-token", 42L, 8L, 9L, 3L, 505L, "lfh_file"
        );

        assertThatThrownBy(() -> coordinator.open(wrongScope))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getCode()).isEqualTo("FILE_THUMBNAIL_TICKET_INVALID")
            );
        verify(resolver, never()).findCurrent(any(), any(), any());
        verify(storage, never()).openStoredObject(any(), any());
    }

    @Test
    void rejectsAReplayedTicketBeforeResolvingOrOpeningStorage() {
        when(tickets.findForUpdate("a".repeat(64)))
            .thenReturn(Optional.of(ticket(NOW.minusSeconds(1))));

        assertThatThrownBy(() -> coordinator.open(openRequest()))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getCode()).isEqualTo("FILE_THUMBNAIL_TICKET_INVALID")
            );
        verify(resolver, never()).findCurrent(any(), any(), any());
        verify(storage, never()).openStoredObject(any(), any());
        verify(tickets, never()).markUsed(any(), any());
    }

    private static FileThumbnailAccessCoordinator.IssueRequest issueRequest() {
        return new FileThumbnailAccessCoordinator.IssueRequest(
            FileThumbnailAccessCoordinator.Surface.MOBILE,
            42L, 8L, 9L, 3L, 503L, 41L, "lfh_file", 71L, "lrh_revision",
            FileThumbnailSource.BIM_LIGHTWEIGHT
        );
    }

    private static FileThumbnailAccessCoordinator.OpenRequest openRequest() {
        return new FileThumbnailAccessCoordinator.OpenRequest(
            FileThumbnailAccessCoordinator.Surface.MOBILE,
            "opaque-thumbnail-token", 42L, 8L, 9L, 3L, 503L, "lfh_file"
        );
    }

    private static FileThumbnailTarget target() {
        return new FileThumbnailTarget(
            503L, 41L, 71L, 88L, 101L, FileThumbnailSource.BIM_LIGHTWEIGHT,
            201L, "image/png", "b".repeat(64), 3L, 320, 180, NOW
        );
    }

    private static FileThumbnailBindingRepository.BindingRow binding() {
        return new FileThumbnailBindingRepository.BindingRow(
            91L, 503L, 41L, 71L, 88L, 101L, "BIM_LIGHTWEIGHT", 201L,
            "image/png", "b".repeat(64), 3L, 320, 180, 0L, 0L, NOW
        );
    }

    private static FileThumbnailAccessTicketRepository.TicketRow ticket() {
        return ticket(null);
    }

    private static FileThumbnailAccessTicketRepository.TicketRow ticket(
        Instant lastUsedAt
    ) {
        return new FileThumbnailAccessTicketRepository.TicketRow(
            81L, "a".repeat(64), "MOBILE", 42L, 8L, 9L, 3L,
            503L, 41L, "lfh_file", 71L, "lrh_revision", 88L, 91L, 0L,
            101L, "BIM_LIGHTWEIGHT", 201L, "image/png", "b".repeat(64),
            3L, "ACTIVE", NOW.plusSeconds(300), lastUsedAt
        );
    }
}
