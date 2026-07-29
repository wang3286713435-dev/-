package com.zhuoyu.delivery.collaboration.security.csrf;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.security.csrf.JdbcCsrfNonceRepository.RootWebSession;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CsrfNonceService {

    private static final int MAX_ACTIVE_NONCES = 8;
    private static final Duration NONCE_TTL = Duration.ofMinutes(10);

    private final JdbcCsrfNonceRepository repository;
    private final CollaborationTokenCodec tokenCodec;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;

    public CsrfNonceService(
        JdbcCsrfNonceRepository repository,
        CollaborationTokenCodec tokenCodec,
        Clock clock,
        PlatformTransactionManager transactionManager
    ) {
        this.repository = repository;
        this.tokenCodec = tokenCodec;
        this.clock = clock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(
            TransactionDefinition.ISOLATION_READ_COMMITTED
        );
    }

    public IssuedCsrfNonce issue(String sessionId, Long userId, Long accountAuthVersion) {
        if (!hasText(sessionId) || userId == null || accountAuthVersion == null || accountAuthVersion <= 0) {
            throw invalidRootSession();
        }
        Instant now = clock.instant();
        return Objects.requireNonNull(transactionTemplate.execute(status -> {
            RootWebSession root = repository.findValidRootForIssueForUpdate(
                sessionId,
                userId,
                accountAuthVersion,
                now
            ).orElseThrow(CsrfNonceService::invalidRootSession);
            repository.revokeExpired(sessionId, now);
            while (repository.countActive(sessionId) >= MAX_ACTIVE_NONCES) {
                Long candidateId = repository.findEvictionCandidateForUpdate(sessionId)
                    .orElseThrow(() -> new IllegalStateException("Active CSRF nonce count has no eviction candidate"));
                if (!repository.revokeById(candidateId, now)) {
                    throw new IllegalStateException("CSRF nonce eviction lost its locked candidate");
                }
            }
            String rawNonce = tokenCodec.randomToken();
            Instant expiresAt = earlierOf(now.plus(NONCE_TTL), root.expiresAt());
            repository.insert(sessionId, tokenCodec.sha256(rawNonce), expiresAt, now);
            return new IssuedCsrfNonce(rawNonce, expiresAt);
        }));
    }

    public void validateAndTouch(
        String sessionId,
        Long userId,
        Long accountAuthVersion,
        String rawNonce
    ) {
        if (!hasText(sessionId)
            || userId == null
            || accountAuthVersion == null
            || accountAuthVersion <= 0
            || !hasText(rawNonce)) {
            throw invalidCsrf();
        }
        Instant now = clock.instant();
        String nonceHash = tokenCodec.sha256(rawNonce);
        transactionTemplate.executeWithoutResult(status -> {
            repository.findValidRootForValidationForUpdate(
                sessionId,
                userId,
                accountAuthVersion,
                now
            )
                .orElseThrow(CsrfNonceService::invalidCsrf);
            var nonce = repository.findActiveForUpdate(sessionId, nonceHash, now)
                .orElseThrow(CsrfNonceService::invalidCsrf);
            if (!repository.touch(nonce.id(), sessionId, now)) {
                throw invalidCsrf();
            }
        });
    }

    public int revokeBySessionId(String sessionId) {
        if (!hasText(sessionId)) {
            return 0;
        }
        Instant now = clock.instant();
        Integer revoked = transactionTemplate.execute(status -> {
            repository.lockRootForUpdate(sessionId);
            return repository.revokeActiveBySessionId(sessionId, now);
        });
        return revoked == null ? 0 : revoked;
    }

    private static Instant earlierOf(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static BusinessException invalidRootSession() {
        return new BusinessException(
            "COLLABORATION_WEB_SESSION_INVALID",
            "协同登录会话无效或已过期",
            HttpStatus.UNAUTHORIZED
        );
    }

    private static BusinessException invalidCsrf() {
        return new BusinessException(
            "COLLABORATION_CSRF_INVALID",
            "CSRF 校验失败",
            HttpStatus.FORBIDDEN
        );
    }
}
