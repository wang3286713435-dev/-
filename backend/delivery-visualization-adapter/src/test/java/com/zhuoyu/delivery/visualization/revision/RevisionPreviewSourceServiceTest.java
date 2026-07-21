package com.zhuoyu.delivery.visualization.revision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RevisionPreviewSourceServiceTest {

    private static final String CHECKSUM = "a".repeat(64);

    private RevisionPreviewSourceRepository repository;
    private RevisionPreviewSourceService service;

    @BeforeEach
    void setUp() {
        repository = mock(RevisionPreviewSourceRepository.class);
        service = new RevisionPreviewSourceService(repository);
    }

    @Test
    void currentRevisionResolvesItsFixedObjectVersion() {
        when(repository.findCurrentState(503L, 900L)).thenReturn(Optional.of(state(
            31L, "READY", 701L, 801L, "OBJECT_STORED", false, false, CHECKSUM, CHECKSUM)));

        var source = service.resolveCurrent(503L, 900L).orElseThrow();

        assertThat(source.revisionId()).isEqualTo(31L);
        assertThat(source.objectVersionId()).isEqualTo(701L);
        assertThat(source.storageObjectId()).isEqualTo(801L);
        assertThat(source.checksum()).isEqualTo(CHECKSUM);
    }

    @Test
    void legacyFileWithoutCurrentRevisionRemainsCompatible() {
        when(repository.findCurrentState(503L, 900L)).thenReturn(Optional.of(state(
            null, null, null, null, null, false, false, null, null)));

        assertThat(service.resolveCurrent(503L, 900L)).isEmpty();
    }

    @Test
    void revisionAwareFileNeverFallsBackWhenBindingIsMissing() {
        when(repository.findCurrentState(503L, 900L)).thenReturn(Optional.of(state(
            31L, "READY", null, null, null, false, false, CHECKSUM, null)));

        assertThatThrownBy(() -> service.resolveCurrent(503L, 900L))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo("VIEWER_REVISION_OBJECT_NOT_READY"));
    }

    @Test
    void fixedViewerSourceAcceptsTheBoundHistoricalRevision() {
        when(repository.findFixedState(503L, 900L, 31L, 701L)).thenReturn(Optional.of(state(
            31L, "READY", 701L, 801L, "OBJECT_STORED", false, false, CHECKSUM, CHECKSUM)));

        var source = service.requireFixed(503L, 900L, 31L, 701L);

        assertThat(source.revisionId()).isEqualTo(31L);
        assertThat(source.objectVersionId()).isEqualTo(701L);
    }

    private static RevisionPreviewSourceRepository.RevisionSourceState state(
        Long revisionId,
        String revisionStatus,
        Long objectVersionId,
        Long storageObjectId,
        String storageState,
        boolean objectVersionDeleted,
        boolean storageObjectDeleted,
        String revisionChecksum,
        String objectChecksum
    ) {
        return new RevisionPreviewSourceRepository.RevisionSourceState(
            503L, 900L, revisionId, revisionStatus, revisionChecksum,
            objectVersionId, storageObjectId, storageState, objectVersionDeleted,
            storageObjectDeleted, objectChecksum, "model/gltf-binary", 1024L,
            Instant.parse("2026-07-21T00:00:00Z"));
    }
}
