package com.zhuoyu.delivery.datasteward.storage.port;

/** Capability that issues an opaque grant for one owned attempt and source. */
public sealed interface ExactSourceGrantIssuer
    permits CanonicalExactSourceGrantService {

    ExactSourceGrant issue(ExactSourceGrantClaim claim);
}
