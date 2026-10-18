package com.zhuoyu.delivery.visualization.bimlw.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantClaim;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ObjectificationBimWorkerExactSourceAdapterTest {

    @Test
    void keepsTheCanonicalGrantInProcessAndMapsDescribeAndRange() throws Exception {
        Instant expiry = Instant.parse("2026-08-08T00:05:00Z");
        ExactSourceGrant grant = mock(ExactSourceGrant.class);
        when(grant.attemptId()).thenReturn(41L);
        when(grant.jobId()).thenReturn(43L);
        when(grant.leaseEpoch()).thenReturn(7L);
        when(grant.fencingTokenDigest()).thenReturn("9".repeat(64));
        when(grant.expiresAt()).thenReturn(expiry);
        ObjectificationReadPort readPort = mock(ObjectificationReadPort.class);
        when(readPort.describe(grant)).thenReturn(
            new ObjectificationReadPort.ObjectifiedSource(
                101L,
                201L,
                301L,
                401L,
                501L,
                601L,
                "minio-version-1",
                "8".repeat(64),
                4L,
                "application/ifc",
                "IFC",
                Instant.parse("2026-08-07T23:59:00Z")
            )
        );
        when(readPort.openRange(grant, 0L, 4L)).thenReturn(
            new ObjectificationReadPort.ObjectRange(
                new ByteArrayInputStream(new byte[] {1, 2, 3, 4}),
                101L,
                201L,
                301L,
                401L,
                501L,
                601L,
                "minio-version-1",
                4L,
                0L,
                4L,
                "application/ifc",
                "IFC",
                "8".repeat(64)
            )
        );
        ExactSourceGrantClaim claim = new ExactSourceGrantClaim(
            41L,
            43L,
            7L,
            "a".repeat(64)
        );
        AtomicInteger invalidations = new AtomicInteger();
        ObjectificationBimWorkerExactSourceAdapter adapter =
            new ObjectificationBimWorkerExactSourceAdapter(
                requested -> {
                    assertThat(requested).isEqualTo(claim);
                    return grant;
                },
                invalidated -> {
                    assertThat(invalidated).isSameAs(grant);
                    invalidations.incrementAndGet();
                },
                readPort
            );

        try (BimWorkerExactSourcePort.SourceAccess access = adapter.open(claim)) {
            assertThat(access.describe()).isEqualTo(
                new BimWorkerExactSourcePort.SourceDescription(
                    41L,
                    43L,
                    7L,
                    "9".repeat(64),
                    4L,
                    "8".repeat(64),
                    "application/ifc",
                    "IFC",
                    expiry
                )
            );
            try (BimWorkerExactSourcePort.SourceRange range =
                    access.openRange(0L, 4)) {
                assertThat(range.inputStream().readAllBytes())
                    .containsExactly(1, 2, 3, 4);
            }
        }

        verify(readPort).describe(grant);
        verify(readPort).openRange(grant, 0L, 4L);
        assertThat(invalidations).hasValue(1);
    }
}
