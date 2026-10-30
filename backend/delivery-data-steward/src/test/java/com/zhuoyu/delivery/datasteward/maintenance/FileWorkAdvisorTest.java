package com.zhuoyu.delivery.datasteward.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;

class FileWorkAdvisorTest {
    @Test
    void aReturnedStreamRemainsActiveUntilActuallyClosed() throws Exception {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var factory = new ProxyFactory(new Source());
        factory.addAdvisor(new FileWorkAdvisor(gate));
        var source = (Source) factory.getProxy();
        var stream = source.open();
        assertThat(gate.drain().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
        assertThat(stream.read()).isEqualTo(1);
        stream.close();
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
        assertThatThrownBy(source::open).isInstanceOf(
            com.zhuoyu.delivery.shared.exception.BusinessException.class);
    }

    public static class Source {
        @FileWork(FileWorkGate.Kind.SOURCE_IO)
        public InputStream open() { return new ByteArrayInputStream(new byte[]{1}); }
    }
}
