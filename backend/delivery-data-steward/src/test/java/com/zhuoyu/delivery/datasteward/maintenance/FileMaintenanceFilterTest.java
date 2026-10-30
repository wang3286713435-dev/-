package com.zhuoyu.delivery.datasteward.maintenance;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.AsyncEvent;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class FileMaintenanceFilterTest {
    @Test
    void aServletTimeoutIsNotMistakenForACompletedBody() throws Exception {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var filter = new FileMaintenanceFilter(gate, new ObjectMapper().findAndRegisterModules());
        var request = new MockHttpServletRequest("GET", "/api/data-steward/assets/file-access/fixture");
        request.setAsyncSupported(true);
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (incoming, outgoing) -> incoming.startAsync(incoming, outgoing));
        assertThat(gate.drain().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
        var context = request.getAsyncContext();
        for (var listener : ((org.springframework.mock.web.MockAsyncContext) context).getListeners()) {
            listener.onTimeout(new AsyncEvent(context));
        }
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
        context.complete();
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);

        var calls = new AtomicInteger();
        var rejected = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("POST", "/api/collaboration/projects/1/files-v2/uploads"),
            rejected, (incoming, outgoing) -> calls.incrementAndGet());
        assertThat(rejected.getStatus()).isEqualTo(503);
        assertThat(rejected.getContentAsString()).contains("PLATFORM_FILE_MAINTENANCE");
        assertThat(rejected.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(calls.get()).isZero();
    }
}
