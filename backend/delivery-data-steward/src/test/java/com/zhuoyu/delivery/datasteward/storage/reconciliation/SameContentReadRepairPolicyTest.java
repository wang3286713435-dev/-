package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class SameContentReadRepairPolicyTest {

    @Test
    void permitsOnlyTheExactSameContentInactiveToHealthyBindingRepair() {
        assertThatCode(() -> SameContentReadRepairPolicy.requireRepairable(snapshot()))
            .doesNotThrowAnyException();
    }

    @Test
    void anActiveSourceCannotRepairAFileWithADifferentAssetIdentity() {
        var values = snapshot();
        values.put("source_asset_uuid", "215fcddf-fe5b-41b6-a2af-392af19ce3ff");
        assertThatThrownBy(() -> SameContentReadRepairPolicy.requireRepairable(values))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
    }

    @ParameterizedTest
    @MethodSource("blockedStates")
    void unsafeMetadataNeverAuthorizesARepair(String key, String value) {
        var values = snapshot();
        values.put(key, value);
        assertThatThrownBy(() -> SameContentReadRepairPolicy.requireRepairable(values))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
    }

    static Stream<Arguments> blockedStates() {
        return Stream.of(
            Arguments.of("file_source_state", "SOURCE_MISSING_CONFIRMED"),
            Arguments.of("file_process_status", "QUARANTINED"), Arguments.of("file_kind", "MODEL"),
            Arguments.of("protected_model_references", "1"), Arguments.of("source_state", "SOURCE_RETIRED"),
            Arguments.of("source_authority", "PLATFORM_PRIMARY"), Arguments.of("content_state", "CONTENT_CHANGE_READY"),
            Arguments.of("stable_observation_count", "1"), Arguments.of("source_count", "2"),
            Arguments.of("current_binding_count", "2"), Arguments.of("target_binding_count", "1"),
            Arguments.of("revision_status", "PROCESSING"), Arguments.of("old_version_active", "1"),
            Arguments.of("old_version_state", "OBJECT_STORED"), Arguments.of("old_migration_status", "COMPLETED"),
            Arguments.of("target_version_active", "0"), Arguments.of("target_version_state", "OBJECT_REPAIR_REQUIRED"),
            Arguments.of("target_object_state", "OBJECT_REPAIR_REQUIRED"), Arguments.of("target_migration_status", "FAILED"),
            Arguments.of("target_provider", "S3_COMPATIBLE"), Arguments.of("target_etag", ""),
            Arguments.of("file_size", "1025"), Arguments.of("source_size", "1025"),
            Arguments.of("target_object_checksum", "b".repeat(64)), Arguments.of("file_checksum", ""),
            Arguments.of("revision_size", Long.toString(SameContentReadRepairPolicy.MAX_BYTES + 1)));
    }

    static Map<String, String> snapshot() {
        Map<String, String> values = new LinkedHashMap<>();
        for (String key : new String[] {"file_size", "revision_size", "source_size", "old_version_size",
            "old_object_size", "target_version_size", "target_object_size"}) {
            values.put(key, "1024");
        }
        for (String key : new String[] {"file_checksum", "revision_checksum", "old_version_checksum",
            "old_object_checksum", "target_version_checksum", "target_object_checksum"}) {
            values.put(key, "a".repeat(64));
        }
        values.putAll(Map.of("file_kind", "DRAWING", "source_state", "SOURCE_ACTIVE",
            "source_authority", "NAS_SOURCE", "content_state", "IN_SYNC",
            "revision_status", "READY", "old_version_active", "0",
            "old_version_state", "OBJECT_REPAIR_REQUIRED", "old_migration_status", "FAILED"));
        values.putAll(Map.of("target_version_active", "1", "target_version_state", "OBJECT_STORED",
            "target_object_state", "OBJECT_STORED", "target_migration_status", "COMPLETED",
            "target_provider", "MINIO", "target_etag", "a".repeat(32),
            "source_count", "1", "current_binding_count", "1", "target_binding_count", "0"));
        values.put("protected_model_references", "0");
        values.put("stable_observation_count", "2");
        values.put("asset_uuid", "7786cb59-aafe-4d11-a0c0-3935198ba236");
        values.put("source_asset_uuid", "7786cb59-aafe-4d11-a0c0-3935198ba236");
        values.put("file_source_state", "SOURCE_ACTIVE");
        values.put("file_process_status", "PROCESSED");
        return values;
    }
}
