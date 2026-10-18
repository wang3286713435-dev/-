package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantClaim;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BimLwV2LegacyIfcContentProbeTest {

    private final ObjectificationReadPort reads = mock(ObjectificationReadPort.class);
    private final ExactSourceGrant grant = mock(ExactSourceGrant.class);
    private final AtomicReference<ExactSourceGrantClaim> issued = new AtomicReference<>();
    private final AtomicBoolean invalidated = new AtomicBoolean();
    private final BimLwV2LegacyIfcContentProbe probe =
        new BimLwV2LegacyIfcContentProbe(
            claim -> {
                issued.set(claim);
                return grant;
            },
            ignored -> invalidated.set(true),
            reads
        );

    @BeforeEach
    void setUp() {
        when(reads.describe(grant)).thenReturn(new ObjectificationReadPort.ObjectifiedSource(
            505L, 18_497L, 73_341L, 61_964L, 11_458L, 22_001L,
            "etag:abc", "a".repeat(64), 4096L,
            "application/octet-stream", "IFC", Instant.parse("2026-08-28T00:00:00Z")
        ));
    }

    @Test
    void acceptsUtf8BomAndWhitespaceBeforeIsoStepHeader() {
        byte[] header = ("\uFEFF  \r\nISO-10303-21;\nHEADER;").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(reads.openRange(grant, 0L, 4096L)).thenReturn(range(header));

        assertThatCode(() -> probe.requireIfc("f".repeat(64), source(header.length)))
            .doesNotThrowAnyException();

        org.assertj.core.api.Assertions.assertThat(issued.get()).isEqualTo(new ExactSourceGrantClaim(
            81L, 18_497L, 1L, "f".repeat(64),
            com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantPurpose.BIM_LW_DISCOVERY
        ));
        org.assertj.core.api.Assertions.assertThat(invalidated).isTrue();
    }

    @Test
    void rejectsAnIfcExtensionWhoseBytesAreNotStepExchangeData() {
        byte[] header = "PK\\003\\004not-an-ifc".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        when(reads.openRange(grant, 0L, 4096L)).thenReturn(range(header));

        assertThatThrownBy(() -> probe.requireIfc("f".repeat(64), source(header.length)))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                org.assertj.core.api.Assertions.assertThat(error.getCode())
                    .isEqualTo("BIM_LW_SOURCE_CONTENT_MISMATCH")
            );

        org.assertj.core.api.Assertions.assertThat(invalidated).isTrue();
    }

    private BimLwV2LegacyIfcContentProbe.ProbeSource source(long ignoredSize) {
        return new BimLwV2LegacyIfcContentProbe.ProbeSource(
            81L, 505L, 18_497L, 73_341L, 61_964L, 11_458L,
            "a".repeat(64), 4096L
        );
    }

    private ObjectificationReadPort.ObjectRange range(byte[] bytes) {
        byte[] padded = java.util.Arrays.copyOf(bytes, 4096);
        return new ObjectificationReadPort.ObjectRange(
            new ByteArrayInputStream(padded),
            505L, 18_497L, 73_341L, 61_964L, 11_458L, 22_001L,
            "etag:abc", 4096L, 0L, 4096L,
            "application/octet-stream", "IFC", "a".repeat(64)
        );
    }
}
