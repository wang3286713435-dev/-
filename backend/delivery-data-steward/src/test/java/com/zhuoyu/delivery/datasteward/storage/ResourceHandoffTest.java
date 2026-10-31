package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import java.io.ByteArrayInputStream;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.InputStreamResource;

class ResourceHandoffTest {
    @Test
    void aFailedHandoffClosesExactlyOnceAndPreservesTheOriginalFailure() throws Exception {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var closes = new AtomicInteger();
        var input = gate.openStream(() -> new ByteArrayInputStream(new byte[]{1}) {
            @Override public void close() { closes.incrementAndGet(); }
        });
        var original = new IllegalStateException("isolated handoff failure");
        assertThatThrownBy(() -> ResourceHandoff.complete(new InputStreamResource(input), () -> {
            throw original;
        })).isSameAs(original);
        assertThat(closes.get()).isEqualTo(1);
        assertThat(gate.drain().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
    }
}
