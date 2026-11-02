package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;

class NasCopyCleanupPolicyTest {
    @Test
    void refusesAMissingPhysicalVersionRatherThanDeletingTheCurrentKey() {
        assertThatThrownBy(() -> NasCopyCleanupPolicy.requireExactVersion(null))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_EXACT_VERSION_REQUIRED");
    }

    @Test
    void physicalIdentityIncludesTheExactVersionAndCannotConfuseFieldBoundaries() {
        String first = NasCopyCleanupPolicy.identityDigest("MINIO", "a", "bc", "v1");
        assertThat(first).matches("[0-9a-f]{64}")
            .isNotEqualTo(NasCopyCleanupPolicy.identityDigest("MINIO", "a", "bc", "v2"))
            .isNotEqualTo(NasCopyCleanupPolicy.identityDigest("MINIO", "ab", "c", "v1"));
    }

    @Test
    void aDeleteAcknowledgementIsNotAnAbsenceReceipt() {
        assertThat(NasCopyCleanupPolicy.afterDeleteReply(
            NasCopyCleanupPolicy.ItemState.DELETE_REQUESTED, false))
            .isEqualTo(NasCopyCleanupPolicy.ItemState.OUTCOME_UNKNOWN);
    }

    @Test
    void keyLockIdentityPreservesBucketAndUtf8KeyBytes() {
        String key = NasCopyCleanupPolicy.keyDigest("MINIO", "a", "b中文");
        assertThat(key).matches("[0-9a-f]{64}")
            .isEqualTo(NasCopyCleanupPolicy.keyDigest("MINIO", "a", "b中文"))
            .isNotEqualTo(NasCopyCleanupPolicy.keyDigest("MINIO", "ab", "中文"))
            .isNotEqualTo(NasCopyCleanupPolicy.keyDigest("MINIO", "A", "b中文"));
    }

    @Test
    void bothDigestsRejectAnUnencodableBucketInsteadOfReplacingItsBytes() {
        String invalid = "a\uD800";
        assertThatThrownBy(() -> NasCopyCleanupPolicy.keyDigest("MINIO", invalid, "a.txt"))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_IDENTITY_INVALID");
        assertThatThrownBy(() -> NasCopyCleanupPolicy.identityDigest("MINIO", invalid, "a.txt", "v1"))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_IDENTITY_INVALID");
        assertThatThrownBy(() -> NasCopyCleanupPolicy.identityDigest("MINIO", "a/b", "c", "v1"))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_IDENTITY_INVALID");
    }

    @Test
    void rawKeyLimitIsUtf8BytesRatherThanUtf16Characters() {
        String boundary = "中".repeat(341) + "x";
        assertThat(NasCopyCleanupPolicy.keyDigest("MINIO", "bucket", boundary)).matches("[0-9a-f]{64}");
        assertThatThrownBy(() -> NasCopyCleanupPolicy.keyDigest("MINIO", "bucket", boundary + "x"))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_IDENTITY_INVALID");
        assertThatThrownBy(() -> NasCopyCleanupPolicy.identityDigest("MINIO", "bucket", boundary + "x", "v1"))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_IDENTITY_INVALID");
    }

    @Test
    void aLegacyEtagPinIsNotAPhysicalVersionId() {
        assertThatThrownBy(() -> NasCopyCleanupPolicy.requireExactVersion("etag:0123456789abcdef"))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_EXACT_VERSION_REQUIRED");
    }
}
