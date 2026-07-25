package com.zhuoyu.delivery.mobile.security;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.mobile.auth.MobileSessionStore;
import com.zhuoyu.delivery.mobile.auth.MobileTokenCodec;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component("mobileAccessTokenFilter")
public class MobileAccessTokenFilter extends OncePerRequestFilter {

    private final MobileSessionStore sessions;
    private final MobileTokenCodec tokenCodec;
    private final Clock clock;

    public MobileAccessTokenFilter(MobileSessionStore sessions, MobileTokenCodec tokenCodec, Clock clock) {
        this.sessions = sessions;
        this.tokenCodec = tokenCodec;
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/mobile/v1/");
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain filterChain
    ) throws ServletException, IOException {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.startsWith("Bearer ")) {
            String rawToken = authorization.substring(7).trim();
            if (!rawToken.isEmpty()) {
                sessions.findByAccessHash(tokenCodec.digest(rawToken), clock.instant()).ifPresent(session -> {
                    var principal = new AuthenticatedPrincipal(
                        session.userId(),
                        session.username(),
                        session.currentProjectId(),
                        session.userAuthVersion()
                    );
                    var authentication = new UsernamePasswordAuthenticationToken(
                        principal,
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_MOBILE_USER"))
                    );
                    authentication.setDetails(new MobileSessionIdentity(session.id(), session.deviceId()));
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                });
            }
        }
        filterChain.doFilter(request, response);
    }
}
