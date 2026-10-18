package com.zhuoyu.delivery.shared.exception;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class GlobalExceptionHandlerTest {

    @Test
    void unexpectedExceptionDoesNotExposeDatabaseOrImplementationDetails() {
        var response = new GlobalExceptionHandler().handleUnexpected(
            new IllegalStateException("SQL constraint secret_table.token_hash failed")
        );

        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo("CORE_INTERNAL_ERROR");
        assertThat(response.getBody().message()).isEqualTo("系统暂时无法处理请求，请稍后重试");
        assertThat(response.getBody().message()).doesNotContain("SQL", "token_hash", "secret_table");
    }
}
