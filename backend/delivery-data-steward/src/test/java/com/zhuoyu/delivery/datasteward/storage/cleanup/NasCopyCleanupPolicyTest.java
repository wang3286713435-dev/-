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
        String first = NasCopyCleanupPolicy.identityDigest("MINIO", "a", "b/c", "v1");
        assertThat(first).matches("[0-9a-f]{64}")
            .isNotEqualTo(NasCopyCleanupPolicy.identityDigest("MINIO", "a", "b/c", "v2"))
            .isNotEqualTo(NasCopyCleanupPolicy.identityDigest("MINIO", "a/b", "c", "v1"));
    }

    @Test
    void aDeleteAcknowledgementIsNotAnAbsenceReceipt() {
        assertThat(NasCopyCleanupPolicy.afterDeleteReply(
            NasCopyCleanupPolicy.ItemState.DELETE_REQUESTED, false))
            .isEqualTo(NasCopyCleanupPolicy.ItemState.OUTCOME_UNKNOWN);
    }

    @Test
    void keyLockIdentityPreservesBucketAndUtf8KeyBytes() {
        String key = NasCopyCleanupPolicy.keyDigest("MINIO", "a", "中文/b");
        assertThat(key).matches("[0-9a-f]{64}")
            .isEqualTo(NasCopyCleanupPolicy.keyDigest("MINIO", "a", "中文/b"))
            .isNotEqualTo(NasCopyCleanupPolicy.keyDigest("MINIO", "a/中文", "b"))
            .isNotEqualTo(NasCopyCleanupPolicy.keyDigest("MINIO", "A", "中文/b"));
    }
}
