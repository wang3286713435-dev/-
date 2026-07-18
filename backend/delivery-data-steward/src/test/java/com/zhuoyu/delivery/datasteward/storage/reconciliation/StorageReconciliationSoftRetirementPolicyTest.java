package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import org.junit.jupiter.api.Test;

class StorageReconciliationSoftRetirementPolicyTest {

    @Test
    void approvesOnlyUniqueUnreferencedConfirmedOrRelocatedSources() {
        assertThat(StorageReconciliationSoftRetirementPolicy.approvalBlockReason(
            "UNIQUE", 1, null, 0, "SOURCE_MISSING_CONFIRMED")).isNull();
        assertThat(StorageReconciliationSoftRetirementPolicy.approvalBlockReason(
            "UNIQUE", 1, null, 0, "SOURCE_RELOCATED_CANDIDATE")).isNull();

        assertThat(StorageReconciliationSoftRetirementPolicy.approvalBlockReason(
            "UNIQUE", 1, null, 0, "SOURCE_MISSING_PENDING")).isEqualTo("SOURCE_NOT_CONFIRMED");
        assertThat(StorageReconciliationSoftRetirementPolicy.approvalBlockReason(
            "UNIQUE", 1, null, 0, "SOURCE_UNREADABLE")).isEqualTo("SOURCE_UNREADABLE");
        assertThat(StorageReconciliationSoftRetirementPolicy.approvalBlockReason(
            "AMBIGUOUS", 2, null, 0, "SOURCE_MISSING_CONFIRMED")).isEqualTo("MATCH_NOT_UNIQUE");
        assertThat(StorageReconciliationSoftRetirementPolicy.approvalBlockReason(
            "UNIQUE", 1, "BLOCKED_BY_REFERENCE", 1, "SOURCE_MISSING_CONFIRMED"))
            .isEqualTo("ITEM_BLOCKED");
    }

    @Test
    void validatesSelectionBoundsUniquenessAndRequestId() {
        StorageReconciliationSoftRetirementPolicy.validateSelection(
            List.of(1L, 2L), "1ca1c606-fdc6-49ad-9c9b-065e6f3ae36b");

        assertThat(catchCode(() -> StorageReconciliationSoftRetirementPolicy.validateSelection(
            List.of(), "1ca1c606-fdc6-49ad-9c9b-065e6f3ae36b")))
            .isEqualTo("STORAGE_RECONCILIATION_SELECTION_INVALID");
        assertThat(catchCode(() -> StorageReconciliationSoftRetirementPolicy.validateSelection(
            List.of(1L, 1L), "1ca1c606-fdc6-49ad-9c9b-065e6f3ae36b")))
            .isEqualTo("STORAGE_RECONCILIATION_SELECTION_DUPLICATED");
        assertThat(catchCode(() -> StorageReconciliationSoftRetirementPolicy.validateSelection(
            java.util.stream.LongStream.rangeClosed(1, 101).boxed().toList(),
            "1ca1c606-fdc6-49ad-9c9b-065e6f3ae36b")))
            .isEqualTo("STORAGE_RECONCILIATION_SELECTION_TOO_LARGE");
        assertThat(catchCode(() -> StorageReconciliationSoftRetirementPolicy.validateSelection(
            List.of(1L), "not-a-uuid")))
            .isEqualTo("STORAGE_RECONCILIATION_REQUEST_ID_INVALID");
    }

    private String catchCode(Runnable operation) {
        try {
            operation.run();
            return null;
        } catch (BusinessException exception) {
            return exception.getCode();
        }
    }
}
