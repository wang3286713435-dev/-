package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ObjectPrimaryObjectKeyTest {

    @Test
    void createsOpaqueKeyWithoutBusinessIdentifiers() {
        String key = ObjectPrimaryObjectKey.create();

        assertThat(key).matches("objects/[0-9a-f]{2}/[0-9a-f]{32}");
        assertThat(key)
            .doesNotContain("518")
            .doesNotContain("105")
            .doesNotContain("给排水")
            .doesNotContain("user-42")
            .doesNotContain("0123456789abcdef");
    }
}
