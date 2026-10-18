package com.zhuoyu.delivery.collaboration.business;

import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos.UpdateProjectBusinessProfileRequest;
import java.math.BigDecimal;
import java.time.LocalDate;

public interface BusinessProfileGateway {

    Profile getProfile(Long userId, Long projectId);

    Profile updateProfile(Long userId, Long projectId, UpdateProjectBusinessProfileRequest request);

    final class VersionConflict extends RuntimeException {

        private final Profile latestProfile;

        public VersionConflict(Profile latestProfile) {
            super("The authoritative business profile changed");
            this.latestProfile = latestProfile;
        }

        public Profile latestProfile() {
            return latestProfile;
        }
    }

    record Profile(
        Long resourceProjectId,
        BigDecimal budgetAmount,
        BigDecimal contractAmount,
        BigDecimal receivedAmount,
        BigDecimal paymentProgressPercent,
        String paymentStatus,
        LocalDate expectedPaymentDate,
        String contractClientName,
        BigDecimal projectProgressPercent,
        LocalDate plannedDeliveryDate,
        String businessRemark,
        long rowVersion
    ) {
    }
}
