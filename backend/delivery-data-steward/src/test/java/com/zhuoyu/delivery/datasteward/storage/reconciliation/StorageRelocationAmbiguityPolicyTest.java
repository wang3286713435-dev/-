package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import org.junit.jupiter.api.Test;

class StorageRelocationAmbiguityPolicyTest {

    @Test
    void acceptsAnActiveCandidateFromTheFrozenSetWithCompatibleIdentity() {
        StorageRelocationAmbiguityPolicy.validateSelection(
            503L,
            new StorageRelocationAmbiguityPolicy.FileEvidence(
                91L, 503L, "结构模型.rvt", 1024L, "abc", "SOURCE_MISSING_CONFIRMED", false),
            new StorageRelocationAmbiguityPolicy.FileEvidence(
                93L, 503L, "结构模型.rvt", 1024L, "abc", "SOURCE_ACTIVE", false),
            List.of(92L, 93L)
        );
    }

    @Test
    void rejectsCandidateOutsideFrozenSet() {
        assertThatThrownBy(() -> StorageRelocationAmbiguityPolicy.validateSelection(
            503L,
            file(91L, 503L, "结构模型.rvt", 1024L, "abc", "SOURCE_MISSING_CONFIRMED", false),
            file(94L, 503L, "结构模型.rvt", 1024L, "abc", "SOURCE_ACTIVE", false),
            List.of(92L, 93L)
        )).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getCode()).isEqualTo("STORAGE_RELOCATION_CANDIDATE_NOT_ALLOWED"));
    }

    @Test
    void rejectsCrossProjectOrStaleCandidate() {
        assertThatThrownBy(() -> StorageRelocationAmbiguityPolicy.validateSelection(
            503L,
            file(91L, 503L, "结构模型.rvt", 1024L, "abc", "SOURCE_MISSING_CONFIRMED", false),
            file(93L, 504L, "结构模型.rvt", 1024L, "abc", "SOURCE_ACTIVE", false),
            List.of(92L, 93L)
        )).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getCode()).isEqualTo("STORAGE_RELOCATION_CANDIDATE_INVALID"));

        assertThatThrownBy(() -> StorageRelocationAmbiguityPolicy.validateSelection(
            503L,
            file(91L, 503L, "结构模型.rvt", 1024L, "abc", "SOURCE_MISSING_CONFIRMED", false),
            file(93L, 503L, "结构模型.rvt", 1024L, "abc", "SOURCE_MISSING_CONFIRMED", false),
            List.of(92L, 93L)
        )).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getCode()).isEqualTo("STORAGE_RELOCATION_CANDIDATE_INVALID"));
    }

    @Test
    void rejectsIdentityOrChecksumMismatch() {
        assertThatThrownBy(() -> StorageRelocationAmbiguityPolicy.validateSelection(
            503L,
            file(91L, 503L, "结构模型.rvt", 1024L, "abc", "SOURCE_MISSING_CONFIRMED", false),
            file(93L, 503L, "结构模型-新版.rvt", 1024L, "abc", "SOURCE_ACTIVE", false),
            List.of(92L, 93L)
        )).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getCode()).isEqualTo("STORAGE_RELOCATION_EVIDENCE_MISMATCH"));

        assertThatThrownBy(() -> StorageRelocationAmbiguityPolicy.validateSelection(
            503L,
            file(91L, 503L, "结构模型.rvt", 1024L, "abc", "SOURCE_MISSING_CONFIRMED", false),
            file(93L, 503L, "结构模型.rvt", 1024L, "def", "SOURCE_ACTIVE", false),
            List.of(92L, 93L)
        )).isInstanceOfSatisfying(BusinessException.class,
            error -> assertThat(error.getCode()).isEqualTo("STORAGE_RELOCATION_EVIDENCE_MISMATCH"));
    }

    private StorageRelocationAmbiguityPolicy.FileEvidence file(
        Long fileId,
        Long projectId,
        String fileName,
        long sizeBytes,
        String checksum,
        String sourceState,
        boolean deleted
    ) {
        return new StorageRelocationAmbiguityPolicy.FileEvidence(
            fileId, projectId, fileName, sizeBytes, checksum, sourceState, deleted);
    }
}
