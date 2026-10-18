package com.zhuoyu.delivery.core.rbac.application;

import com.zhuoyu.delivery.core.auth.infrastructure.WebSessionSecrets;
import com.zhuoyu.delivery.core.config.JwtProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class AuthorizationChangeTokenService {

    private static final String TOKEN_TYPE = "AUTHORIZATION_CHANGE";
    private static final Duration TOKEN_TTL = Duration.ofMinutes(5);

    private final String issuer;
    private final SecretKey secretKey;
    private final Clock clock;

    @Autowired
    public AuthorizationChangeTokenService(JwtProperties properties) {
        this(properties, Clock.systemUTC());
    }

    AuthorizationChangeTokenService(JwtProperties properties, Clock clock) {
        this.issuer = properties.getIssuer() + "/authorization-change";
        this.secretKey = Keys.hmacShaKeyFor(derivedKey(properties.getSecret()));
        this.clock = clock;
    }

    public AuthorizationChangeToken issue(
        Long operatorId,
        Long targetUserId,
        String changeType,
        String requestDigest,
        long targetAuthVersion
    ) {
        Instant issuedAt = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        Instant expiresAt = issuedAt.plus(TOKEN_TTL);
        String token = Jwts.builder()
            .issuer(issuer)
            .subject(String.valueOf(operatorId))
            .claim("tokenType", TOKEN_TYPE)
            .claim("targetUserId", targetUserId)
            .claim("changeType", changeType)
            .claim("requestDigest", requestDigest)
            .claim("targetAuthVersion", targetAuthVersion)
            .id(WebSessionSecrets.newTokenId())
            .issuedAt(Date.from(issuedAt))
            .expiration(Date.from(expiresAt))
            .signWith(secretKey)
            .compact();
        return new AuthorizationChangeToken(token, expiresAt);
    }

    public AuthorizationChangeTokenClaims parse(String token) {
        Claims claims = Jwts.parser()
            .verifyWith(secretKey)
            .requireIssuer(issuer)
            .build()
            .parseSignedClaims(token)
            .getPayload();
        if (!TOKEN_TYPE.equals(claims.get("tokenType", String.class))) {
            throw new IllegalArgumentException("invalid authorization change token type");
        }
        Number targetUserId = claims.get("targetUserId", Number.class);
        Number targetAuthVersion = claims.get("targetAuthVersion", Number.class);
        String changeType = claims.get("changeType", String.class);
        String requestDigest = claims.get("requestDigest", String.class);
        if (targetUserId == null || targetAuthVersion == null
            || changeType == null || requestDigest == null) {
            throw new IllegalArgumentException("incomplete authorization change token");
        }
        return new AuthorizationChangeTokenClaims(
            Long.parseLong(claims.getSubject()),
            targetUserId.longValue(),
            changeType,
            requestDigest,
            targetAuthVersion.longValue(),
            claims.getExpiration().toInstant()
        );
    }

    private static byte[] derivedKey(String secret) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(
                (secret + ":authorization-change:v1").getBytes(StandardCharsets.UTF_8)
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
