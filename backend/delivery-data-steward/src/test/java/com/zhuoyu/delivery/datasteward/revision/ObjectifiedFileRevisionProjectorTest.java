package com.zhuoyu.delivery.datasteward.revision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ObjectifiedFileRevisionProjectorTest {

    @Test
    void createsAReadyImmutableRevisionBoundToTheExactObjectVersion() {
        Instant verifiedAt = Instant.parse("2026-08-13T01:02:03Z");

        var command = ObjectifiedFileRevisionProjector.toFinalizeCommand(
            new ObjectifiedFileRevisionProjector.ObjectifiedFile(
                505L,
                900L,
                11458L,
                "model.ifc",
                "application/x-step",
                8192L,
                "a".repeat(64),
                7L,
                verifiedAt
            )
        );

        assertThat(command.projectId()).isEqualTo(505L);
        assertThat(command.fileId()).isEqualTo(900L);
        assertThat(command.objectVersionId()).isEqualTo(11458L);
        assertThat(command.sourceUploadSessionId())
            .isEqualTo("OBJECTIFIED:PROVEN-V1:900:11458");
        assertThat(command.initialStatus()).isEqualTo("READY");
        assertThat(command.checksum()).isEqualTo("a".repeat(64));
        assertThat(command.sizeBytes()).isEqualTo(8192L);
        assertThat(command.uploadedAt()).isEqualTo(verifiedAt);
    }

    @Test
    void finalizesThroughTheObjectificationSpecificBindingPath() {
        FileRevisionApplicationService revisions = mock(FileRevisionApplicationService.class);
        ObjectifiedFileRevisionProjector projector = new ObjectifiedFileRevisionProjector(revisions);
        var file = new ObjectifiedFileRevisionProjector.ObjectifiedFile(
            505L,
            900L,
            11458L,
            "model.ifc",
            "application/x-step",
            8192L,
            "a".repeat(64),
            7L,
            Instant.parse("2026-08-13T01:02:03Z")
        );

        projector.project(file);

        verify(revisions).finalizeObjectifiedRevision(
            ObjectifiedFileRevisionProjector.toFinalizeCommand(file));
    }
}
