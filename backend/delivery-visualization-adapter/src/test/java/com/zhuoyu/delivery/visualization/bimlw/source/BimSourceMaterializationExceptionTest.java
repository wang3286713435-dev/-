package com.zhuoyu.delivery.visualization.bimlw.source;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BimSourceMaterializationExceptionTest {

    @Test
    void exposesOnlyAStableCodeAndSafeMessage() {
        BimSourceMaterializationException exception =
            new BimSourceMaterializationException(
                "BIM_SOURCE_READ_FAILED",
                "模型源文件读取失败"
            );

        assertThat(exception.code()).isEqualTo("BIM_SOURCE_READ_FAILED");
        assertThat(exception.getMessage()).isEqualTo("模型源文件读取失败");
    }
}
