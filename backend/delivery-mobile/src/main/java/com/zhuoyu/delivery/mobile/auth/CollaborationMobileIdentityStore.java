package com.zhuoyu.delivery.mobile.auth;

import com.zhuoyu.delivery.collaboration.identity.CollaborationIdentityProvider;
import com.zhuoyu.delivery.collaboration.identity.repository.ProviderIdentityBindingRepository;
import com.zhuoyu.delivery.collaboration.identity.repository.ProviderIdentityBindingRepository.IdentityBinding;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import java.time.Clock;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class CollaborationMobileIdentityStore implements MobileIdentityStore {

    private static final CollaborationIdentityProvider PROVIDER =
        CollaborationIdentityProvider.WECHAT_MINIPROGRAM;

    private final ProviderIdentityBindingRepository bindings;
    private final UserAccountRepository users;
    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final Clock clock;

    public CollaborationMobileIdentityStore(
        ProviderIdentityBindingRepository bindings,
        UserAccountRepository users,
        NamedParameterJdbcTemplate jdbcTemplate,
        Clock clock
    ) {
        this.bindings = bindings;
        this.users = users;
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    @Override
    public Optional<BoundEmployee> findBySubject(String tenantKey, String subjectHash) {
        return bindings.find(PROVIDER, tenantKey, subjectHash)
            .filter(binding -> "ACTIVE".equalsIgnoreCase(binding.status()))
            .flatMap(binding -> users.findById(binding.userId())
                .map(user -> toEmployee(binding.id(), user)));
    }

    @Override
    public Optional<BoundEmployee> findByEquivalentPhone(String normalizedPhone) {
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        if (normalizedPhone != null) {
            candidates.add(normalizedPhone);
            if (normalizedPhone.matches("\\+861[0-9]{10}")) {
                String national = normalizedPhone.substring(3);
                candidates.add(national);
                candidates.add("86" + national);
            }
        }
        Map<Long, UserAccount> matches = new LinkedHashMap<>();
        for (String candidate : candidates) {
            users.findByPhoneNumber(candidate).ifPresent(user -> matches.putIfAbsent(user.id(), user));
        }
        if (matches.size() > 1) {
            throw new BusinessException(
                "MOBILE_IDENTITY_PHONE_CONFLICT",
                "等价手机号匹配到多个员工账号，不能自动合并",
                HttpStatus.CONFLICT
            );
        }
        return matches.values().stream().findFirst().map(user -> toEmployee(null, user));
    }

    @Override
    public Optional<UserBinding> findByUser(String tenantKey, Long userId) {
        return bindings.findByUser(PROVIDER, tenantKey, userId)
            .map(binding -> new UserBinding(binding.id(), binding.subjectHash(), binding.status()));
    }

    @Override
    public void bind(String tenantKey, String subjectHash, Long userId) {
        bindings.insert(new ProviderIdentityBindingRepository.NewBinding(
            PROVIDER,
            tenantKey,
            subjectHash,
            userId,
            "PHONE_MATCH",
            clock.instant(),
            userId
        ));
    }

    @Override
    public void markPhoneVerified(Long userId) {
        jdbcTemplate.update("""
            UPDATE core_users
            SET phone_verified_at = CURRENT_TIMESTAMP,
                updated_by = :userId
            WHERE id = :userId AND deleted = 0
            """, new MapSqlParameterSource("userId", userId));
    }

    @Override
    public void touch(Long bindingId, java.time.Instant lastSeenAt) {
        bindings.touch(bindingId, lastSeenAt);
    }

    private BoundEmployee toEmployee(Long bindingId, UserAccount user) {
        return new BoundEmployee(
            bindingId,
            user.id(),
            user.username(),
            user.status(),
            user.accountType().name(),
            user.phoneNumber()
        );
    }
}
