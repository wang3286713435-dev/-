package com.zhuoyu.delivery.visualization.bimlw.viewer;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BimLwV2ViewerRangeExceptionHandlerTest {

    @Test
    void exposesTheRfcUnsatisfiedContentRangeWithoutStorageDetails() {
        var response = new BimLwV2ViewerRangeExceptionHandler().handle(
            new BimLwV2ViewerRangeException(4_876_543L)
        );

        assertThat(response.getStatusCode().value()).isEqualTo(416);
        assertThat(response.getHeaders().getFirst("Content-Range"))
            .isEqualTo("bytes */4876543");
        assertThat(response.getHeaders().getFirst("Accept-Ranges"))
            .isEqualTo("bytes");
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody().code())
            .isEqualTo("BIM_LW_VIEWER_RANGE_NOT_SATISFIABLE");
        assertThat(response.getBody().toString()).doesNotContain(
            "bucket", "objectKey", "storageObjectId", "nas"
        );
    }
}
