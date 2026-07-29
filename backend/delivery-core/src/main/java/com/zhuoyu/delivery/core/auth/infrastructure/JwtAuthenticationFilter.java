package com.zhuoyu.delivery.core.auth.infrastructure;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.auth.domain.WebSession;
import com.zhuoyu.delivery.core.auth.repository.WebSessionStore;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtTokenProvider jwtTokenProvider;
    private final WebSessionStore webSessionStore;
    private final UserAccountRepository userAccountRepository;

    public JwtAuthenticationFilter(
        JwtTokenProvider jwtTokenProvider,
        WebSessionStore webSessionStore,
        UserAccountRepository userAccountRepository
    ) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.webSessionStore = webSessionStore;
        this.userAccountRepository = userAccountRepository;
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain filterChain
    ) throws ServletException, IOException {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.startsWith("Bearer ")) {
            String token = authorization.substring(7);
            try {
                var claims = jwtTokenProvider.parseAccessToken(token);
                WebSession session = requireActiveSession(claims.sessionId());
                if (
                    !session.userId().equals(claims.userId())
                    || !session.accountAuthVersion().equals(claims.authVersion())
                    || !session.expiresAt().isAfter(Instant.now())
                ) {
                    throw new IllegalArgumentException("access token session mismatch");
                }
                var user = userAccountRepository.findById(claims.userId())
                    .orElseThrow(() -> new IllegalArgumentException("access token account missing"));
                if (
                    !"ACTIVE".equalsIgnoreCase(user.status())
                    || user.accountType() != UserAccountType.COMPANY
                    || !user.authVersion().equals(claims.authVersion())
                    || !user.authVersion().equals(session.accountAuthVersion())
                ) {
                    throw new IllegalArgumentException("access token account state mismatch");
                }
                var principal = new AuthenticatedPrincipal(
                    claims.userId(),
                    claims.username(),
                    claims.currentProjectId(),
                    claims.authVersion(),
                    claims.sessionId()
                );
                var authentication = new UsernamePasswordAuthenticationToken(
                    principal,
                    token,
                    List.of(new SimpleGrantedAuthority("ROLE_USER"))
                );
                SecurityContextHolder.getContext().setAuthentication(authentication);
            } catch (JwtException | IllegalArgumentException exception) {
                SecurityContextHolder.clearContext();
            }
        }
        filterChain.doFilter(request, response);
    }

    private WebSession requireActiveSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("missing access token session");
        }
        return webSessionStore.findActive(sessionId)
            .orElseThrow(() -> new IllegalArgumentException("inactive access token session"));
    }
}
