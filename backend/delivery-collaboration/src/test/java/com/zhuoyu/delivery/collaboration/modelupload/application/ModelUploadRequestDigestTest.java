package com.zhuoyu.delivery.collaboration.modelupload.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ModelUploadRequestDigestTest {

    private static final String CHECKSUM = "0123456789abcdef".repeat(4);

    @Test
    void canonicalDigestNormalizesMimeWhitespaceAndSha256Prefix() {
        ModelUploadRequestDigest digest = new ModelUploadRequestDigest();

        String left = digest.digest(new ModelUploadRequestDigest.CanonicalRequest(
            "NEW_MODEL", 503L, null, null, " B2 结构模型 ", 51L, " 首次上传 ",
            " B2-structure.rvt ", " Application/X-RVT ", 1024L, "sha256:" + CHECKSUM
        ));
        String right = digest.digest(new ModelUploadRequestDigest.CanonicalRequest(
            "NEW_MODEL", 503L, null, null, "B2 结构模型", 51L, "首次上传",
            "B2-structure.rvt", "application/x-rvt", 1024L, CHECKSUM
        ));

        assertThat(left).isEqualTo(right).matches("[0-9a-f]{64}");
    }

    @Test
    void versionDigestFreezesTheAuthoritativeFileIdentity() {
        ModelUploadRequestDigest digest = new ModelUploadRequestDigest();

        String original = digest.digest(new ModelUploadRequestDigest.CanonicalRequest(
            "MODEL_VERSION", 503L, 301L, 701L, "B2 结构模型", 51L, "结构调整",
            "model-v2.rvt", "application/x-rvt", 2048L, null
        ));
        String replacedFile = digest.digest(new ModelUploadRequestDigest.CanonicalRequest(
            "MODEL_VERSION", 503L, 301L, 702L, "B2 结构模型", 51L, "结构调整",
            "model-v2.rvt", "application/x-rvt", 2048L, null
        ));

        assertThat(original).isNotEqualTo(replacedFile);
    }
}
