package com.zhuoyu.delivery.collaboration.application;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;

/**
 * 仅保留给已延期的企业微信 OAuth state。正式 launch、workspace 和
 * Viewer 会话均由 V48 JDBC 仓储持久化，不允许再退回进程内存。
 */
@Component
public class InMemoryCollaborationStore {

    private static final int DEFAULT_MAX_OAUTH_STATES = 10_000;
    private final ConcurrentMap<String, OAuthState> oauthStates = new ConcurrentHashMap<>();
    private final int maxOAuthStates;

    public InMemoryCollaborationStore() {
        this(DEFAULT_MAX_OAUTH_STATES);
    }

    InMemoryCollaborationStore(int maxOAuthStates) {
        this.maxOAuthStates = maxOAuthStates;
    }

    public synchronized void saveOAuthState(String stateHash, OAuthState state, Instant now) {
        oauthStates.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
        if (!oauthStates.containsKey(stateHash) && oauthStates.size() >= maxOAuthStates) {
            throw new BusinessException(
                "COLLABORATION_WECOM_STATE_CAPACITY_EXCEEDED",
                "企业微信登录请求过多，请稍后重试",
                HttpStatus.TOO_MANY_REQUESTS
            );
        }
        oauthStates.put(stateHash, state);
    }

    public Optional<OAuthState> consumeOAuthState(String stateHash, Instant now) {
        return Optional.ofNullable(oauthStates.remove(stateHash))
            .filter(state -> state.expiresAt().isAfter(now));
    }

    public record OAuthState(
        String invitationTokenHash,
        Long projectId,
        String target,
        Long jobId,
        Instant expiresAt
    ) {
    }
}
