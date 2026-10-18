package com.zhuoyu.delivery.datasteward.revision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.dto.DataStewardDtos.FileResourceResponse;
import com.zhuoyu.delivery.datasteward.file.FileResourceRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RevisionContentAccessServiceTest {

    private static final String CHECKSUM = "e".repeat(64);

    private FileRevisionRepository revisions;
    private RevisionObjectBindingService bindings;
    private FileResourceRepository files;
    private StorageService storage;
    private RevisionContentAccessService service;

    @BeforeEach
    void setUp() {
        revisions = mock(FileRevisionRepository.class);
        bindings = mock(RevisionObjectBindingService.class);
        files = mock(FileResourceRepository.class);
        storage = mock(StorageService.class);
        service = new RevisionContentAccessService(revisions, bindings, files, storage);
    }

    @Test
    void revisionTicketMustMatchImmutableRevisionChecksum() {
        when(revisions.findById(503L, 900L, 31L)).thenReturn(Optional.of(revision()));

        assertThatThrownBy(() -> service.openRevision(503L, 900L, 31L, "f".repeat(64)))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo("REVISION_TICKET_CHECKSUM_MISMATCH"));

        verify(bindings, never()).resolveCurrent(503L, 900L, 31L);
    }

    @Test
    void revisionReadUsesExactBoundObjectVersion() {
        when(revisions.findById(503L, 900L, 31L)).thenReturn(Optional.of(revision()));
        when(bindings.resolveCurrent(503L, 900L, 31L)).thenReturn(
            new RevisionObjectBindingService.ResolvedRevisionObject(
                503L, 900L, 31L, CHECKSUM, 701L, "application/x-rvt", 1024L));
        StorageService.StoredResource resource = mock(StorageService.StoredResource.class);
        when(storage.openExactObjectVersion(900L, 701L, CHECKSUM, "application/x-rvt"))
            .thenReturn(resource);

        RevisionContentAccessService.FixedContent result =
            service.openRevision(503L, 900L, 31L, CHECKSUM);

        assertThat(result.objectVersionId()).isEqualTo(701L);
        assertThat(result.resource()).isSameAs(resource);
    }

    @Test
    void legacyTicketRemainsFixedToTicketObjectVersion() {
        when(files.findByProjectAndId(503L, 900L)).thenReturn(Optional.of(new FileResourceResponse(
            900L, "asset-uuid", 503L, "model.rvt", "MODEL", "application/x-rvt",
            1024L, null, CHECKSUM, null, "V1", "PROCESSED", Instant.now())));
        StorageService.StoredResource resource = mock(StorageService.StoredResource.class);
        when(storage.openExactObjectVersion(900L, 701L, CHECKSUM, "application/x-rvt"))
            .thenReturn(resource);

        RevisionContentAccessService.FixedContent result =
            service.openLegacy(503L, 900L, 701L, CHECKSUM);

        assertThat(result.revisionId()).isNull();
        assertThat(result.objectVersionId()).isEqualTo(701L);
        verify(storage).openExactObjectVersion(900L, 701L, CHECKSUM, "application/x-rvt");
    }

    private static FileRevisionRepository.RevisionRecord revision() {
        return new FileRevisionRepository.RevisionRecord(
            31L, 503L, 900L, 2, "V2", 20L, "session-1", "model.rvt",
            "application/x-rvt", 1024L, CHECKSUM, null, "READY", null, null,
            1L, Instant.parse("2026-07-21T00:00:00Z"), Instant.parse("2026-07-21T00:01:00Z"));
    }
}
