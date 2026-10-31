package com.zhuoyu.delivery.datasteward.maintenance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Profile("!bim-worker-gateway")
@ConditionalOnProperty(name = "delivery.file-maintenance.enabled", havingValue = "true")
@Order(Ordered.LOWEST_PRECEDENCE - 100)
public class FileMaintenanceFilter extends OncePerRequestFilter {
    private static final Set<String> EXEMPT = Set.of(
        "/api/core/auth/login", "/api/core/auth/refresh", "/api/core/auth/logout", "/api/core/system/health",
        "/api/collaboration/auth/password-login", "/api/collaboration/auth/csrf:bootstrap",
        "/api/collaboration/auth/logout", "/api/data-steward/file-maintenance",
        "/api/data-steward/file-maintenance:drain", "/api/data-steward/file-maintenance:resume");
    private final FileWorkGate gate;
    private final ObjectMapper mapper;

    public FileMaintenanceFilter(FileWorkGate gate, ObjectMapper mapper) { this.gate = gate; this.mapper = mapper; }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.startsWith("/api/") || EXEMPT.contains(path)
            || ("GET".equals(request.getMethod()) && "/api/core/users/me".equals(path));
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                             FilterChain chain) throws IOException, ServletException {
        FileWorkGate.Permit permit;
        try { permit = gate.enter(FileWorkGate.Kind.HTTP_CONTENT); }
        catch (BusinessException unavailable) {
            response.setStatus(503);
            response.setContentType("application/json;charset=UTF-8");
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("Retry-After", "30");
            mapper.writeValue(response.getOutputStream(), ApiResponse.error(unavailable.getCode(), unavailable.getMessage()));
            return;
        }
        try (var binding = gate.bind(permit)) { chain.doFilter(request, response); }
        finally {
            if (!request.isAsyncStarted()) permit.close();
            else {
                var listener = new Completion(permit);
                try { request.getAsyncContext().addListener(listener); }
                catch (IllegalStateException completed) { listener.finish(); }
            }
        }
    }

    private static final class Completion implements AsyncListener {
        private final FileWorkGate.Permit permit;
        private final AtomicBoolean complete = new AtomicBoolean();
        private Completion(FileWorkGate.Permit permit) { this.permit = permit; }
        private void finish() { if (complete.compareAndSet(false, true)) permit.close(); }
        @Override public void onComplete(AsyncEvent event) { finish(); }
        @Override public void onTimeout(AsyncEvent event) { }
        @Override public void onError(AsyncEvent event) { }
        @Override public void onStartAsync(AsyncEvent event) { event.getAsyncContext().addListener(this); }
    }
}
