package com.zhuoyu.delivery.shared.trace;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class TraceIdFilterTest {

    @Test
    void neverPersistsOrReflectsOneClientSuppliedTraceId() throws Exception {
        assertClientTraceIsReplaced("trace-client-request-503");
    }

    @Test
    void neverLetsOnePhoneNumberBecomeTheServerAuditTraceId() throws Exception {
        assertClientTraceIsReplaced("13800138000");
    }

    @Test
    void neverLetsOneOpaqueSessionTokenBecomeTheServerAuditTraceId() throws Exception {
        assertClientTraceIsReplaced("wss_0123456789abcdef0123456789abcdef0123456");
    }

    @Test
    void replacesAnOverlongClientTraceWithOneSafeServerTraceEverywhere() throws Exception {
        var request = new MockHttpServletRequest();
        request.addHeader(TraceIdHolder.TRACE_ID_HEADER, "x".repeat(65));
        var response = new MockHttpServletResponse();
        var downstreamTrace = new String[1];

        new TraceIdFilter().doFilterInternal(
            request,
            response,
            (ignoredRequest, ignoredResponse) ->
                downstreamTrace[0] = TraceIdHolder.getTraceId()
        );

        assertThat(downstreamTrace[0]).matches("[0-9a-f]{32}");
        assertThat(response.getHeader(TraceIdHolder.TRACE_ID_HEADER))
            .isEqualTo(downstreamTrace[0]);
        assertThat(TraceIdHolder.getTraceId()).isNull();
    }

    @Test
    void replacesUnsafeClientTraceCharactersInsteadOfReflectingThem() throws Exception {
        var request = new MockHttpServletRequest();
        request.addHeader(TraceIdHolder.TRACE_ID_HEADER, "trace value/with unsafe chars");
        var response = new MockHttpServletResponse();
        var downstreamTrace = new String[1];

        new TraceIdFilter().doFilterInternal(
            request,
            response,
            (ignoredRequest, ignoredResponse) ->
                downstreamTrace[0] = TraceIdHolder.getTraceId()
        );

        assertThat(downstreamTrace[0]).matches("[0-9a-f]{32}");
        assertThat(response.getHeader(TraceIdHolder.TRACE_ID_HEADER))
            .isEqualTo(downstreamTrace[0]);
        assertThat(TraceIdHolder.getTraceId()).isNull();
    }

    private static void assertClientTraceIsReplaced(String supplied) throws Exception {
        var request = new MockHttpServletRequest();
        request.addHeader(TraceIdHolder.TRACE_ID_HEADER, supplied);
        var response = new MockHttpServletResponse();
        var downstreamTrace = new String[1];

        new TraceIdFilter().doFilterInternal(
            request,
            response,
            (ignoredRequest, ignoredResponse) ->
                downstreamTrace[0] = TraceIdHolder.getTraceId()
        );

        assertThat(downstreamTrace[0])
            .matches("[0-9a-f]{32}")
            .isNotEqualTo(supplied);
        assertThat(response.getHeader(TraceIdHolder.TRACE_ID_HEADER))
            .isEqualTo(downstreamTrace[0]);
        assertThat(TraceIdHolder.getTraceId()).isNull();
    }
}
