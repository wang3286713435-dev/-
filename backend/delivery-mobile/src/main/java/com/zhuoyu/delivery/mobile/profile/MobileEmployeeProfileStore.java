package com.zhuoyu.delivery.mobile.profile;

import java.time.Instant;
import java.util.Optional;

public interface MobileEmployeeProfileStore {

    Optional<ProfileRecord> findActiveCompanyUser(Long userId);

    record ProfileRecord(
        String nickname,
        String avatarUrl,
        Instant phoneVerifiedAt,
        Long organizationUnitId,
        Long positionId,
        String positionName
    ) {
    }
}
