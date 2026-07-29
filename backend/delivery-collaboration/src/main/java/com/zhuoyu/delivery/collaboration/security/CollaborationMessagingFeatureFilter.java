package com.zhuoyu.delivery.collaboration.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Pattern;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Hides every messaging route before MVC attempts to parse a request body. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class CollaborationMessagingFeatureFilter extends OncePerRequestFilter {

    private static final Pattern MESSAGING_ROUTE = Pattern.compile(
        "^/api/collaboration/projects/[^/]+/"
            + "(?:conversations(?:/.*)?|direct-conversations/?|mentions/me/?"
            + "|unread-summary/?|mention-candidates/?)$"
    );

    private final CollaborationMessagingProperties properties;
    private final ObjectMapper objectMapper;

    public CollaborationMessagingFeatureFilter(
        CollaborationMessagingProperties properties,
        ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        String path = contextPath == null || contextPath.isEmpty()
            ? uri
            : uri.substring(contextPath.length());
        return !MESSAGING_ROUTE.matcher(path).matches();
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain filterChain
    ) throws ServletException, IOException {
        if (properties.isEnabled()) {
            filterChain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        response.setCharacterEncoding(java.nio.charset.StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        objectMapper.writeValue(
            response.getWriter(),
            ApiResponse.error("FEATURE_DISABLED", "协同消息功能尚未开放")
        );
    }
}
