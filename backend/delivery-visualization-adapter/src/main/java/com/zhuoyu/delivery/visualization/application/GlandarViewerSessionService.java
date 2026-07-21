package com.zhuoyu.delivery.visualization.application;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Single-instance capability store. A restart intentionally invalidates every Viewer ticket.
 * Deployments with more than one application instance must replace this with a shared ticket
 * store before routing Viewer asset traffic across instances.
 */
@Service
public class GlandarViewerSessionService {

    private static final long TICKET_TTL_SECONDS = 900L;
    private static final int TOKEN_BYTES = 32;

    private final Clock clock;
    private final SecureRandom secureRandom;
    private final Map<String, ViewerSession> sessions = new ConcurrentHashMap<>();
    private final Map<ViewerSessionBinding, String> latestTickets = new ConcurrentHashMap<>();

    public GlandarViewerSessionService() {
        this(Clock.systemUTC());
    }

    GlandarViewerSessionService(Clock clock) {
        this.clock = clock;
        this.secureRandom = new SecureRandom();
    }

    public IssuedViewerSession issue(Long userId, Long projectId, Long jobId, String lightweightName) {
        return issue(userId, projectId, jobId, lightweightName, null, null, null);
    }

    public IssuedViewerSession issue(
        Long userId,
        Long projectId,
        Long jobId,
        String lightweightName,
        Long revisionId,
        Long objectVersionId,
        String revisionChecksum
    ) {
        Instant now = clock.instant();
        purgeExpired(now);
        byte[] random = new byte[TOKEN_BYTES];
        secureRandom.nextBytes(random);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        Instant expiresAt = now.plusSeconds(TICKET_TTL_SECONDS);
        ViewerSession session = new ViewerSession(userId, projectId, jobId, lightweightName,
            revisionId, objectVersionId, revisionChecksum, expiresAt);
        String key = hash(ticket);
        sessions.put(key, session);
        ViewerSessionBinding binding = binding(session);
        String previousKey = latestTickets.put(binding, key);
        if (previousKey != null && !previousKey.equals(key)) {
            sessions.remove(previousKey);
        }
        return new IssuedViewerSession(ticket, expiresAt);
    }

    public ViewerSession requireActive(String ticket) {
        String key = hash(normalize(ticket));
        ViewerSession session = sessions.get(key);
        if (session == null) {
            throw new BusinessException("GLANDAR_VIEWER_TICKET_INVALID", "Viewer 票据无效", HttpStatus.NOT_FOUND);
        }
        if (!session.expiresAt().isAfter(clock.instant())) {
            sessions.remove(key, session);
            latestTickets.remove(binding(session), key);
            throw new BusinessException("GLANDAR_VIEWER_TICKET_EXPIRED", "Viewer 票据已过期", HttpStatus.FORBIDDEN);
        }
        return session;
    }

    private void purgeExpired(Instant now) {
        sessions.forEach((key, session) -> {
            if (!session.expiresAt().isAfter(now) && sessions.remove(key, session)) {
                latestTickets.remove(binding(session), key);
            }
        });
    }

    private ViewerSessionBinding binding(ViewerSession session) {
        return new ViewerSessionBinding(
            session.userId(), session.projectId(), session.jobId(), session.lightweightName(),
            session.revisionId(), session.objectVersionId()
        );
    }

    private String normalize(String ticket) {
        return ticket == null ? "" : ticket.trim();
    }

    private String hash(String ticket) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(ticket.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public record IssuedViewerSession(String ticket, Instant expiresAt) {
    }

    public record ViewerSession(
        Long userId,
        Long projectId,
        Long jobId,
        String lightweightName,
        Long revisionId,
        Long objectVersionId,
        String revisionChecksum,
        Instant expiresAt
    ) {
    }

    private record ViewerSessionBinding(
        Long userId,
        Long projectId,
        Long jobId,
        String lightweightName,
        Long revisionId,
        Long objectVersionId
    ) {
    }
}
