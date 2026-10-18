package com.zhuoyu.delivery.shared.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ApiResponseTest {

    @Test
    void errorCanCarryLatestConflictDataWithoutChangingLegacyOverload() {
        ApiResponse<Map<String, Object>> conflict = ApiResponse.error(
            "COLLAB_BUSINESS_VERSION_CONFLICT",
            "经营数据已被其他负责人修改",
            Map.of("rowVersion", 9L)
        );

        assertThat(conflict.code()).isEqualTo("COLLAB_BUSINESS_VERSION_CONFLICT");
        assertThat(conflict.data()).containsEntry("rowVersion", 9L);
        assertThat(ApiResponse.error("CODE", "message").data()).isNull();
    }
}
