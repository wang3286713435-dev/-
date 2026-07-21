package com.zhuoyu.delivery.datasteward.storage;

import java.util.UUID;

final class ObjectPrimaryObjectKey {

    private ObjectPrimaryObjectKey() {
    }

    static String create() {
        String opaqueId = UUID.randomUUID().toString().replace("-", "");
        return "objects/" + opaqueId.substring(0, 2) + "/" + opaqueId;
    }
}
