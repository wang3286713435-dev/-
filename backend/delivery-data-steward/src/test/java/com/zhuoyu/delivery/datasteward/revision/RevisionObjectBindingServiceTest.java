package com.zhuoyu.delivery.datasteward.revision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RevisionObjectBindingServiceTest {

    private static final String CHECKSUM = "c".repeat(64);

    private FileRevisionRepository revisions;
    private RevisionObjectRepository objects;
    private RevisionObjectBindingService service;

    @BeforeEach
    void setUp() {
        revisions = mock(FileRevisionRepository.class);
        objects = mock(RevisionObjectRepository.class);
        service = new RevisionObjectBindingService(revisions, objects);
        when(revisions.findById(503L, 900L, 31L)).thenReturn(Optional.of(revision()));
    }

    @Test
    void checksumMismatchFailsBeforeCurrentBindingIsRetired() {
        when(objects.findObjectVersion(900L, 701L)).thenReturn(Optional.of(object("d".repeat(64))));

        assertThatThrownBy(() -> bind(701L))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo("REVISION_OBJECT_CHECKSUM_MISMATCH"));

        verify(objects, never()).retireCurrent(any(), any(), any());
        verify(objects, never()).insert(any(), any(), any(), any(), any(), any(Boolean.class), any());
    }

    @Test
    void objectVersionCannotBelongToTwoBusinessRevisions() {
        when(objects.findObjectVersion(900L, 701L)).thenReturn(Optional.of(object(CHECKSUM)));
        when(objects.findByObjectVersion(701L)).thenReturn(Optional.of(
            binding(40L, 30L, 701L, true)));

        assertThatThrownBy(() -> bind(701L))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo("REVISION_OBJECT_ALREADY_BOUND"));

        verify(objects, never()).retireCurrent(any(), any(), any());
    }

    @Test
    void rebindingSameCurrentObjectIsIdempotent() {
        RevisionObjectRepository.BindingRecord current = binding(40L, 31L, 701L, true);
        when(objects.findObjectVersion(900L, 701L)).thenReturn(Optional.of(object(CHECKSUM)));
        when(objects.findByObjectVersion(701L)).thenReturn(Optional.of(current));
        when(objects.findCurrent(503L, 900L, 31L)).thenReturn(Optional.of(current));

        RevisionObjectRepository.BindingRecord result = bind(701L);

        assertThat(result).isSameAs(current);
        verify(objects, never()).retireCurrent(any(), any(), any());
    }

    @Test
    void verifiedMigrationAtomicallySwitchesCurrentReadCopy() {
        RevisionObjectRepository.BindingRecord oldCurrent = binding(40L, 31L, 700L, true);
        when(objects.findObjectVersion(900L, 701L)).thenReturn(Optional.of(object(CHECKSUM)));
        when(objects.findByObjectVersion(701L)).thenReturn(Optional.empty());
        when(objects.findCurrent(503L, 900L, 31L)).thenReturn(Optional.of(oldCurrent));
        when(objects.findForRevisionAndObject(503L, 900L, 31L, 701L))
            .thenReturn(Optional.empty(), Optional.of(binding(41L, 31L, 701L, true)));
        when(objects.insert(503L, 900L, 31L, 701L, "MIGRATED_COPY", true, 1L)).thenReturn(41L);

        RevisionObjectRepository.BindingRecord result = service.bindCurrent(
            503L, 900L, 31L, 701L, CHECKSUM, "MIGRATED_COPY", 1L);

        assertThat(result.objectVersionId()).isEqualTo(701L);
        verify(objects).retireCurrent(503L, 900L, 31L);
        verify(objects).insert(503L, 900L, 31L, 701L, "MIGRATED_COPY", true, 1L);
    }

    private RevisionObjectRepository.BindingRecord bind(Long objectVersionId) {
        return service.bindCurrent(503L, 900L, 31L, objectVersionId, CHECKSUM, "UPLOAD_SOURCE", 1L);
    }

    private static FileRevisionRepository.RevisionRecord revision() {
        return new FileRevisionRepository.RevisionRecord(
            31L, 503L, 900L, 2, "V2", 20L, "session-1", "model.rvt",
            "application/x-rvt", 1024L, CHECKSUM, null, "PROCESSING", null, null,
            1L, Instant.parse("2026-07-21T00:00:00Z"), null);
    }

    private static RevisionObjectRepository.ObjectVersionRecord object(String checksum) {
        return new RevisionObjectRepository.ObjectVersionRecord(
            701L, 900L, checksum, "application/x-rvt", 1024L,
            "OBJECT_STORED", true, false, Instant.parse("2026-07-21T00:00:00Z"));
    }

    private static RevisionObjectRepository.BindingRecord binding(
        Long id,
        Long revisionId,
        Long objectVersionId,
        boolean current
    ) {
        return new RevisionObjectRepository.BindingRecord(
            id, 503L, 900L, revisionId, objectVersionId, "UPLOAD_SOURCE", current,
            Instant.parse("2026-07-21T00:00:00Z"), null);
    }
}
