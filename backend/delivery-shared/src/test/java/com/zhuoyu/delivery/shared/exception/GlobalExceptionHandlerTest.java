package com.zhuoyu.delivery.shared.exception;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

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

    @Test
    void oversizedMultipartReturnsStableDocumentLimitInsteadOfInternalError() {
        var response = new GlobalExceptionHandler().handleMaxUploadSize(
            new MaxUploadSizeExceededException(100L * 1024L * 1024L)
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo("FIELD_UPLOAD_DOCUMENT_TOO_LARGE");
        assertThat(response.getBody().message()).doesNotContain("multipart", "temp", "path");
    }

    @Test
    void interruptedMultipartReturnsStableRetryableUploadError() {
        var response = new GlobalExceptionHandler().handleMultipart(
            new MultipartException("temporary path /private/tmp/upload-credential")
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo("FIELD_UPLOAD_NETWORK_INTERRUPTED");
        assertThat(response.getBody().message()).doesNotContain("/private/tmp", "credential");
    }
}
