package com.zhuoyu.delivery.core.rbac.application;

import java.time.Instant;

public record AuthorizationChangeToken(String value, Instant expiresAt) {
}
