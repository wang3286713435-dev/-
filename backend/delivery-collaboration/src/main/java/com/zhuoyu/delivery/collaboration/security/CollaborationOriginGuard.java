package com.zhuoyu.delivery.collaboration.security;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class CollaborationOriginGuard {

    private final String expectedOrigin;

    public CollaborationOriginGuard(CollaborationProperties properties) {
        URI publicUri = URI.create(properties.getPublicBaseUrl());
        if (publicUri.getScheme() == null || publicUri.getRawAuthority() == null) {
            throw new IllegalStateException("Collaboration public base URL must contain scheme and authority");
        }
        this.expectedOrigin = publicUri.getScheme() + "://" + publicUri.getRawAuthority();
    }

    public void requireExact(String origin) {
        if (!expectedOrigin.equals(origin)) {
            throw new BusinessException(
                "COLLABORATION_ORIGIN_INVALID",
                "请求来源无效",
                HttpStatus.FORBIDDEN
            );
        }
    }
}
