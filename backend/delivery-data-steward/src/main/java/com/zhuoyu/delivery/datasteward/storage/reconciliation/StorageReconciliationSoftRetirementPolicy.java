package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;

final class StorageReconciliationSoftRetirementPolicy {

    private static final int MAX_BATCH_SIZE = 100;
    private static final Set<String> APPROVABLE_SOURCE_STATES = Set.of(
        "SOURCE_MISSING_CONFIRMED",
        "SOURCE_RELOCATED_CANDIDATE"
    );

    private StorageReconciliationSoftRetirementPolicy() {
    }

    static String approvalBlockReason(
        String matchStatus,
        int candidateCount,
        String blockCode,
        long referenceCount,
        String sourceState
    ) {
        if (blockCode != null || referenceCount > 0) {
            return "ITEM_BLOCKED";
        }
        if (!"UNIQUE".equals(matchStatus) || candidateCount != 1) {
            return "MATCH_NOT_UNIQUE";
        }
        if ("SOURCE_UNREADABLE".equals(sourceState)) {
            return "SOURCE_UNREADABLE";
        }
        if (!APPROVABLE_SOURCE_STATES.contains(sourceState)) {
            return "SOURCE_NOT_CONFIRMED";
        }
        return null;
    }

    static void validateSelection(List<Long> itemIds, String requestId) {
        if (itemIds == null || itemIds.isEmpty() || itemIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw badRequest(
                "STORAGE_RECONCILIATION_SELECTION_INVALID",
                "请至少选择一条有效治理项。"
            );
        }
        if (itemIds.size() > MAX_BATCH_SIZE) {
            throw badRequest(
                "STORAGE_RECONCILIATION_SELECTION_TOO_LARGE",
                "每次最多处理 100 条治理项。"
            );
        }
        if (new HashSet<>(itemIds).size() != itemIds.size()) {
            throw badRequest(
                "STORAGE_RECONCILIATION_SELECTION_DUPLICATED",
                "治理项列表不能包含重复条目。"
            );
        }
        requireUuid(requestId, "STORAGE_RECONCILIATION_REQUEST_ID_INVALID", "requestId 必须是合法 UUID。");
    }

    static UUID requireUuid(String value, String code, String message) {
        try {
            return UUID.fromString(value == null ? "" : value.trim());
        } catch (IllegalArgumentException exception) {
            throw badRequest(code, message);
        }
    }

    private static BusinessException badRequest(String code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }
}
