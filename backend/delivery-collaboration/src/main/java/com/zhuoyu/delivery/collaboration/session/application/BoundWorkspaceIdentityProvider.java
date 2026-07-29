package com.zhuoyu.delivery.collaboration.session.application;

import java.util.Optional;

/**
 * Supplies the server-validated browser identity that owns a bound workspace.
 * Implementations must never trust project or user identifiers supplied by the client.
 */
public interface BoundWorkspaceIdentityProvider {

    Optional<Identity> current();

    record Identity(
        String webSessionId,
        Long userId,
        Long accountAuthVersion
    ) {
    }
}
