package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.AttemptClaim;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantClaim;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantIssuer;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantPurpose;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(
    prefix = "delivery.file-delivery",
    name = "worker-enabled",
    havingValue = "true",
    matchIfMissing = false
)
class FileDeliverySourceGrantService {

    private final ExactSourceGrantIssuer issuer;

    FileDeliverySourceGrantService(ExactSourceGrantIssuer issuer) {
        this.issuer = Objects.requireNonNull(issuer, "issuer");
    }

    ExactSourceGrant issue(AttemptClaim claim) {
        return issuer.issue(claimFor(claim));
    }

    static ExactSourceGrantClaim claimFor(AttemptClaim claim) {
        Objects.requireNonNull(claim, "claim");
        return new ExactSourceGrantClaim(
            claim.attemptId(),
            claim.cacheEntryId(),
            claim.leaseEpoch(),
            claim.fencingToken(),
            ExactSourceGrantPurpose.FILE_DELIVERY
        );
    }
}
