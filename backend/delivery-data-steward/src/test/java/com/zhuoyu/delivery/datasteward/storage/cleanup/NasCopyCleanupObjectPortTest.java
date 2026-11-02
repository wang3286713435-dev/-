package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class NasCopyCleanupObjectPortTest {
    @Test
    void aLiveAdmissionFailureDoesNotExposeItsPrivateLocatorOrCause() {
        var target = new NasCopyCleanupObjectPort.Target(1,"MINIO","cleanup-fixture","private/key",
            "version-one","fixture-etag","a".repeat(64),3);
        Instant now = Instant.parse("2026-11-02T00:00:00Z");
        var permit = new NasCopyCleanupObjectPort.DeletePermit(target,now.plusSeconds(30),
            Clock.fixed(now,ZoneOffset.UTC),() -> {
                throw new IllegalStateException("private/key?credential=secret",
                    new IllegalArgumentException("private-source-path"));
            });
        assertThatThrownBy(() -> permit.begin(target))
            .hasFieldOrPropertyWithValue("code","NAS_COPY_DELETE_ADMISSION_REJECTED")
            .hasNoCause()
            .satisfies(failure -> assertThat(failure.getMessage()).doesNotContain("private", "secret"));
    }

    @Test
    void deletionCapabilityIsExactSingleUseAndDoesNotSerializeItsLocator() throws Exception {
        var target = new NasCopyCleanupObjectPort.Target(1,"MINIO","cleanup-fixture","private/key",
            "version-one","fixture-etag","a".repeat(64),3);
        Instant now = Instant.parse("2026-11-02T00:00:00Z");
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var permit = new NasCopyCleanupObjectPort.DeletePermit(target,now.plusSeconds(30),
            Clock.fixed(now,ZoneOffset.UTC),calls::incrementAndGet);
        assertThat(new ObjectMapper().writeValueAsString(permit)).isEqualTo("{}");
        permit.begin(target);
        assertThat(calls.get()).isEqualTo(1);
        assertThatThrownBy(() -> permit.begin(target)).hasFieldOrPropertyWithValue("code","NAS_COPY_DELETE_PERMIT_USED");
        assertThat(permit.toString()).doesNotContain("private/key","version-one");
    }
}
