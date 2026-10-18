package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class CloudCacheObjectKeyTest {

    @Test
    void buildsOpaquePrefixScopedKeyWithoutBusinessNames() {
        String key = CloudCacheObjectKey.forCache(
            "datahub-cache/private/",
            UUID.fromString("12345678-1234-4234-9234-1234567890ab"),
            "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789"
        );

        assertThat(key).isEqualTo(
            "datahub-cache/private/v1/ab/12345678-1234-4234-9234-1234567890ab"
        );
        assertThat(key).doesNotContain("project", "员工", "pdf", "nas");
    }

    @Test
    void rejectsTraversalOrBlankPrefix() {
        UUID cacheId = UUID.randomUUID();
        String checksum = "a".repeat(64);

        assertThatThrownBy(() -> CloudCacheObjectKey.forCache("../escape", cacheId, checksum))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CloudCacheObjectKey.forCache(" ", cacheId, checksum))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
