package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class NasCopyCleanupCacheFilterTest {
    @Test void aDownstreamMaintenanceRejectionCannotDropPrivateFromTheCachePolicy() throws Exception {
        var response = new MockHttpServletResponse();
        new NasCopyCleanupCacheFilter().doFilter(
            new MockHttpServletRequest("POST", "/api/data-steward/storage-copy-cleanup/plans"), response,
            (req, res) -> {
                var http = (jakarta.servlet.http.HttpServletResponse) res;
                http.setHeader("Cache-Control", "no-store");
                http.setStatus(503);
            });
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store, private");
    }

    @Test void securityAndValidationRejectionsArePrivateNoStoreOnlyInsideTheCleanupBoundary() throws Exception {
        var filter = new NasCopyCleanupCacheFilter();
        for (int status : new int[] {200, 400, 401, 403, 409, 503}) {
            var request = new MockHttpServletRequest("POST", "/api/data-steward/storage-copy-cleanup/plans");
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response, (req, res) -> {
                assertThat(((jakarta.servlet.http.HttpServletResponse) res).getHeader("Cache-Control"))
                    .isEqualTo("no-store, private");
                ((jakarta.servlet.http.HttpServletResponse) res).setStatus(status);
            });
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store, private");
            assertThat(response.getStatus()).isEqualTo(status);
        }
        var response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/api/data-steward/storage-copy-cleanup-other/plans"),
            response, (req, res) -> { });
        assertThat(response.getHeader("Cache-Control")).isNull();
    }
}
