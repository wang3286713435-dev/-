package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;

final class SameContentReadRepairPolicy {

    static final long MAX_BYTES = 10L * 1024 * 1024;

    private SameContentReadRepairPolicy() { }

    static void requireRepairable(Map<String, String> state) {
        require(state.get("asset_uuid") != null && !state.get("asset_uuid").isBlank()
            && state.get("asset_uuid").equals(state.get("source_asset_uuid"))
            && "SOURCE_ACTIVE".equals(state.get("file_source_state"))
            && "PROCESSED".equals(state.get("file_process_status")), "READ_REPAIR_FILE_IDENTITY_CHANGED");
        require("SOURCE_ACTIVE".equals(state.get("source_state"))
            && "NAS_SOURCE".equals(state.get("source_authority"))
            && "IN_SYNC".equals(state.get("content_state"))
            && number(state, "stable_observation_count") >= 2,
            "READ_REPAIR_SOURCE_NOT_STABLE");
        require(!"MODEL".equals(state.get("file_kind"))
            && number(state, "protected_model_references") == 0,
            "READ_REPAIR_PROTECTED_MODEL");
        require(number(state, "source_count") == 1
            && number(state, "current_binding_count") == 1
            && number(state, "target_binding_count") == 0,
            "READ_REPAIR_IDENTITY_AMBIGUOUS");
        require("READY".equals(state.get("revision_status"))
            && "0".equals(state.get("old_version_active"))
            && "OBJECT_REPAIR_REQUIRED".equals(state.get("old_version_state"))
            && "FAILED".equals(state.get("old_migration_status")),
            "READ_REPAIR_OLD_BINDING_NOT_ELIGIBLE");
        require("1".equals(state.get("target_version_active"))
            && "OBJECT_STORED".equals(state.get("target_version_state"))
            && "OBJECT_STORED".equals(state.get("target_object_state"))
            && "COMPLETED".equals(state.get("target_migration_status"))
            && "MINIO".equals(state.get("target_provider"))
            && state.get("target_etag") != null && !state.get("target_etag").isBlank(),
            "READ_REPAIR_TARGET_NOT_HEALTHY");
        long size = number(state, "revision_size");
        require(size > 0 && size <= MAX_BYTES, "READ_REPAIR_SIZE_NOT_SUPPORTED");
        for (String key : new String[] {"file_size", "source_size", "old_version_size",
            "old_object_size", "target_version_size", "target_object_size"}) {
            require(number(state, key) == size, "READ_REPAIR_CONTENT_MISMATCH");
        }
        String checksum = checksum(state.get("revision_checksum"));
        require(checksum.matches("[0-9a-f]{64}"), "READ_REPAIR_CHECKSUM_REQUIRED");
        for (String key : new String[] {"file_checksum", "old_version_checksum", "old_object_checksum",
            "target_version_checksum", "target_object_checksum"}) {
            require(checksum.equals(checksum(state.get(key))), "READ_REPAIR_CONTENT_MISMATCH");
        }
    }

    static long number(Map<String, String> state, String key) {
        try {
            return Long.parseLong(state.get(key));
        } catch (RuntimeException exception) {
            throw rejected("READ_REPAIR_EVIDENCE_INCOMPLETE");
        }
    }

    static String checksum(String value) {
        String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("sha256:") ? normalized.substring(7) : normalized;
    }

    static void require(boolean condition, String code) {
        if (!condition) {
            throw rejected(code);
        }
    }

    static BusinessException rejected(String code) {
        return new BusinessException(code, "修复证据不足或状态已变化，请重新预演；未修改文件内容。",
            HttpStatus.CONFLICT);
    }
}
