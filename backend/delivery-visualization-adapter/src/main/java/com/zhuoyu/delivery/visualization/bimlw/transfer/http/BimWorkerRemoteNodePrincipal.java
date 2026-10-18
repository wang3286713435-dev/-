package com.zhuoyu.delivery.visualization.bimlw.transfer.http;

import java.security.Principal;
import java.util.Objects;
import java.util.regex.Pattern;

/** Trusted device identity established by the remote-gateway mTLS filter. */
public final class BimWorkerRemoteNodePrincipal implements Principal {

    private static final Pattern NODE_ID = Pattern.compile(
        "bimnode_[0-9a-f]{64}"
    );
    private static final Pattern CERTIFICATE_FINGERPRINT = Pattern.compile(
        "certfp_[0-9a-f]{64}"
    );

    private final String nodeId;
    private final String certificateFingerprintHandle;

    public BimWorkerRemoteNodePrincipal(
        String nodeId,
        String certificateFingerprintHandle
    ) {
        this.nodeId = requireMatch(nodeId, NODE_ID, "nodeId");
        this.certificateFingerprintHandle = requireMatch(
            certificateFingerprintHandle,
            CERTIFICATE_FINGERPRINT,
            "certificateFingerprintHandle"
        );
    }

    @Override
    public String getName() {
        return nodeId;
    }

    public String nodeId() {
        return nodeId;
    }

    public String certificateFingerprintHandle() {
        return certificateFingerprintHandle;
    }

    @Override
    public String toString() {
        return "BimWorkerRemoteNodePrincipal[nodeId="
            + nodeId
            + ", certificateFingerprintHandle="
            + certificateFingerprintHandle
            + "]";
    }

    private static String requireMatch(
        String value,
        Pattern pattern,
        String field
    ) {
        String safe = Objects.requireNonNull(value, field);
        if (!pattern.matcher(safe).matches()) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return safe;
    }
}
