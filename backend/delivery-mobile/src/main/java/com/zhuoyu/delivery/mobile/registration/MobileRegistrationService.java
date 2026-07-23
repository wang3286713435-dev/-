package com.zhuoyu.delivery.mobile.registration;

import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.mobile.api.MobileDtos.CreateRegistrationRequest;
import com.zhuoyu.delivery.mobile.api.MobileDtos.RegistrationDto;
import com.zhuoyu.delivery.mobile.api.RegistrationState;
import com.zhuoyu.delivery.mobile.auth.MobileTokenCodec;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MobileRegistrationService {

    private final MobileRegistrationStore store;
    private final UserAccountRepository users;
    private final PasswordEncoder passwordEncoder;
    private final MobileTokenCodec tokenCodec;
    private final Clock clock;

    public MobileRegistrationService(
        MobileRegistrationStore store,
        UserAccountRepository users,
        PasswordEncoder passwordEncoder,
        MobileTokenCodec tokenCodec,
        Clock clock
    ) {
        this.store = store;
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.tokenCodec = tokenCodec;
        this.clock = clock;
    }

    @Transactional
    public RegistrationDto create(CreateRegistrationRequest request) {
        String registrationTokenHash;
        try {
            registrationTokenHash = tokenCodec.digest(request.registrationToken());
        } catch (IllegalArgumentException exception) {
            throw invalidIntent();
        }
        Instant now = clock.instant();
        MobileRegistrationStore.IntentRecord intent = store.findIntentForUpdate(registrationTokenHash)
            .filter(candidate -> "ISSUED".equals(candidate.status()) && candidate.expiresAt().isAfter(now))
            .orElseThrow(this::invalidIntent);
        if (users.findByPhoneNumber(intent.phoneNumber()).isPresent()) {
            throw new BusinessException(
                "MOBILE_REGISTRATION_PHONE_CONFLICT",
                "该手机号已存在员工账号，请联系管理员处理绑定",
                HttpStatus.CONFLICT
            );
        }
        String statusToken = tokenCodec.issue();
        String realName = request.realName().trim();
        String nickname = trimToNull(request.nickname());
        String departmentApplication = trimToNull(request.departmentApplication());
        Long registrationId;
        try {
            registrationId = store.insert(new MobileRegistrationStore.NewRegistration(
                intent.provider(),
                intent.tenantKey(),
                intent.subjectHash(),
                intent.phoneNumber(),
                realName,
                nickname,
                departmentApplication,
                passwordEncoder.encode(request.password()),
                "PENDING",
                tokenCodec.digest(statusToken),
                now
            ));
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(
                "MOBILE_REGISTRATION_CONFLICT",
                "该微信身份或手机号已提交过申请",
                HttpStatus.CONFLICT
            );
        }
        store.markIntentConsumed(intent.id(), now);
        return new RegistrationDto(
            registrationId,
            RegistrationState.PENDING,
            realName,
            nickname,
            maskPhone(intent.phoneNumber()),
            departmentApplication,
            now,
            null,
            null,
            statusToken
        );
    }

    @Transactional
    public String issueIntent(
        String provider,
        String tenantKey,
        String subjectHash,
        String phoneNumber
    ) {
        Instant now = clock.instant();
        String token = tokenCodec.issue();
        store.revokeIssuedIntents(provider, tenantKey, subjectHash, now);
        store.insertIntent(new MobileRegistrationStore.NewIntent(
            tokenCodec.digest(token),
            provider,
            tenantKey,
            subjectHash,
            phoneNumber,
            now.plus(Duration.ofMinutes(10)),
            now
        ));
        return token;
    }

    public Optional<RegistrationDto> findByIdentity(String provider, String tenantKey, String subjectHash) {
        return store.findByIdentity(provider, tenantKey, subjectHash).map(this::toDto);
    }

    public RegistrationDto findByStatusToken(String rawStatusToken) {
        String tokenHash;
        try {
            tokenHash = tokenCodec.digest(rawStatusToken);
        } catch (IllegalArgumentException exception) {
            throw invalidStatusToken();
        }
        return store.findByStatusTokenHash(tokenHash)
            .map(this::toDto)
            .orElseThrow(this::invalidStatusToken);
    }

    private RegistrationDto toDto(MobileRegistrationStore.RegistrationRecord registration) {
        return new RegistrationDto(
            registration.id(),
            RegistrationState.valueOf(registration.state()),
            registration.realName(),
            registration.nickname(),
            maskPhone(registration.phoneNumber()),
            registration.departmentApplication(),
            registration.submittedAt(),
            registration.rejectionReason(),
            registration.decidedAt(),
            null
        );
    }

    private BusinessException invalidStatusToken() {
        return new BusinessException(
            "MOBILE_REGISTRATION_STATUS_TOKEN_INVALID",
            "注册状态凭证无效",
            HttpStatus.UNAUTHORIZED
        );
    }

    private BusinessException invalidIntent() {
        return new BusinessException(
            "MOBILE_REGISTRATION_TOKEN_INVALID",
            "注册凭证无效或已过期",
            HttpStatus.UNAUTHORIZED
        );
    }

    private String maskPhone(String phoneNumber) {
        if (phoneNumber == null || phoneNumber.length() < 7) {
            return "***";
        }
        return phoneNumber.substring(0, 3) + "****" + phoneNumber.substring(phoneNumber.length() - 4);
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
