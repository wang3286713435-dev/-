package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class BimLwV2CanonicalSourceFenceTest {

    private static final String CHECKSUM = "a".repeat(64);

    @Test
    void acceptsOnlyTheSameCurrentReadyPhysicalMinioSource() {
        assertThatCode(() -> BimLwV2CanonicalSourceFence.verify(
            target(),
            snapshot("physical-v1", 1, 41L, CHECKSUM, 1024L, "model/ifc")
        )).doesNotThrowAnyException();
    }

    @Test
    void rejectsLifecycleBindingPhysicalAndMetadataDrift() {
        assertRejected(snapshot(
            "physical-v1", 1, 99L, CHECKSUM, 1024L, "model/ifc"
        ));
        assertRejected(snapshot(
            "physical-v1", 0, 41L, CHECKSUM, 1024L, "model/ifc"
        ));
        assertRejected(snapshot(
            "physical-v2", 1, 41L, CHECKSUM, 1024L, "model/ifc"
        ));
        assertRejected(snapshot(
            "physical-v1", 1, 41L, "b".repeat(64), 1024L, "model/ifc"
        ));
        assertRejected(snapshot(
            "physical-v1", 1, 41L, CHECKSUM, 2048L, "model/ifc"
        ));
        assertRejected(snapshot(
            "physical-v1", 1, 41L, CHECKSUM, 1024L, "application/octet-stream"
        ));
    }

    private static void assertRejected(
        BimLwV2CanonicalSourceFence.Snapshot snapshot
    ) {
        assertThatThrownBy(() -> BimLwV2CanonicalSourceFence.verify(
            target(),
            snapshot
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("canonical source rejected");
    }

    private static BimLwV2CanonicalSourceFence.Target target() {
        return new BimLwV2CanonicalSourceFence.Target(
            11L,
            21L,
            31L,
            41L,
            51L,
            61L,
            71L,
            "physical-v1",
            CHECKSUM,
            1024L,
            "model/ifc; charset=utf-8"
        );
    }

    private static BimLwV2CanonicalSourceFence.Snapshot snapshot(
        String physicalVersion,
        int currentRead,
        Long currentRevision,
        String checksum,
        Long size,
        String mimeType
    ) {
        return new BimLwV2CanonicalSourceFence.Snapshot(
            "ACTIVE",
            "ACTIVE",
            0,
            "PUBLISHED",
            0,
            0L,
            0,
            41L,
            0,
            0L,
            0,
            "AVAILABLE",
            "SOURCE_ACTIVE",
            currentRevision,
            "READY",
            checksum,
            size,
            mimeType,
            currentRead,
            0,
            1,
            0,
            0L,
            "OBJECT_STORED",
            "COMPLETED",
            checksum,
            size,
            mimeType,
            71L,
            "MINIO",
            physicalVersion,
            0,
            0L,
            "OBJECT_STORED",
            "NOT_REQUIRED",
            checksum,
            size,
            mimeType
        );
    }
}
