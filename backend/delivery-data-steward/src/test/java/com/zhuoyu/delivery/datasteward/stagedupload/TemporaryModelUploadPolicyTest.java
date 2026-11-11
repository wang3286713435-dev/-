package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class TemporaryModelUploadPolicyTest {
    @Test
    void executableOrArbitraryBytesRenamedAsModelAreRejected() {
        byte[] content = "MZ fake model payload".getBytes(StandardCharsets.US_ASCII);
        for (String name : java.util.List.of("fake.ifc", "fake.obj")) {
            assertThatThrownBy(() -> TemporaryModelUploadPolicy.inspect(name, new ByteArrayInputStream(content), content.length))
                .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
        }
    }

    @Test
    void acceptsARealObjSourceForArchivalWithoutClaimingConversionSupport() throws Exception {
        byte[] content = "v 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n".getBytes(StandardCharsets.US_ASCII);
        assertThat(TemporaryModelUploadPolicy.inspect("shape.obj", new ByteArrayInputStream(content), content.length))
            .isEqualTo("model/obj");
    }

    @Test
    void rejectsAnExecutablePrefixEvenWhenValidObjRecordsFollowIt() {
        byte[] content = "MZ executable payload\nv 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n".getBytes(StandardCharsets.US_ASCII);
        assertThatThrownBy(() -> TemporaryModelUploadPolicy.inspect("disguised.obj", new ByteArrayInputStream(content), content.length))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
    }

    @Test
    void acceptsAnIfcHeaderAndDerivesMimeFromItsBytes() throws Exception {
        byte[] content = "ISO-10303-21;\nHEADER;\nENDSEC;\n".getBytes(StandardCharsets.US_ASCII);
        assertThat(TemporaryModelUploadPolicy.inspect("model.ifc", new ByteArrayInputStream(content), content.length))
            .isEqualTo("application/ifc");
    }
}
