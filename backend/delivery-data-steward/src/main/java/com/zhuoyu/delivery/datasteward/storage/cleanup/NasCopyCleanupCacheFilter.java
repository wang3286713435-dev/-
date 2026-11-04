package com.zhuoyu.delivery.datasteward.storage.cleanup;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Runs before authentication/CSRF so an early rejection is not cacheable either. */
@Component
@Profile("!bim-worker-gateway")
@ConditionalOnProperty(prefix = "delivery.storage.nas-copy-cleanup", name = "enabled", havingValue = "true")
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class NasCopyCleanupCacheFilter extends OncePerRequestFilter {
    private static final String BASE = "/api/data-steward/storage-copy-cleanup";

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.equals(BASE) && !path.startsWith(BASE + "/");
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
        FilterChain chain) throws ServletException, IOException {
        response.setHeader("Cache-Control", "no-store, private");
        chain.doFilter(request, new HttpServletResponseWrapper(response) {
            @Override public void setHeader(String name, String value) {
                super.setHeader(name, "Cache-Control".equalsIgnoreCase(name) ? "no-store, private" : value);
            }
            @Override public void addHeader(String name, String value) {
                if ("Cache-Control".equalsIgnoreCase(name)) super.setHeader(name, "no-store, private");
                else super.addHeader(name, value);
            }
            @Override public void reset() {
                super.reset();
                super.setHeader("Cache-Control", "no-store, private");
            }
        });
    }
}
