package com.zhuoyu.delivery.collaboration.identity.provider;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;

@FunctionalInterface
public interface TencentHttpTransport {
    JsonNode get(URI uri);

    default JsonNode post(URI uri, JsonNode body) {
        throw new UnsupportedOperationException("POST transport is not configured");
    }
}
