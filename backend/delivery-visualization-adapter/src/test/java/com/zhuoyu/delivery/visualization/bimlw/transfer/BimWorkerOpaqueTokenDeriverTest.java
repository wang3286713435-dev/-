package com.zhuoyu.delivery.visualization.bimlw.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class BimWorkerOpaqueTokenDeriverTest {

    @Test
    void derivesRestartStablePurposeSeparatedOpaqueValues() {
        byte[] key = "0123456789abcdef0123456789abcdef"
            .getBytes(StandardCharsets.US_ASCII);
        var firstProcess = new BimWorkerOpaqueTokenDeriver(key);
        var restartedProcess = new BimWorkerOpaqueTokenDeriver(key);

        String first = firstProcess.derive(
            "bimuploadcred_",
            "upload-credential",
            "bimcmd_" + "a".repeat(64)
        );

        assertThat(restartedProcess.derive(
            "bimuploadcred_",
            "upload-credential",
            "bimcmd_" + "a".repeat(64)
        )).isEqualTo(first);
        assertThat(first).matches("^bimuploadcred_[0-9a-f]{64}$");
        assertThat(firstProcess.derive(
            "bimupload_",
            "upload-session",
            "bimcmd_" + "a".repeat(64)
        )).isNotEqualTo(first);
        assertThat(firstProcess.toString())
            .doesNotContain("0123456789abcdef");
    }

    @Test
    void refusesShortKeysAndControlCharacters() {
        assertThatThrownBy(() -> new BimWorkerOpaqueTokenDeriver(
            new byte[31]
        )).isInstanceOf(IllegalArgumentException.class);

        var tokens = new BimWorkerOpaqueTokenDeriver(new byte[32]);
        assertThatThrownBy(() -> tokens.derive(
            "bimupload_",
            "upload\ncredential",
            "identity"
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void acceptsCanonicalIdentitySeparatorsWithoutMakingThemAmbiguous() {
        var firstProcess = new BimWorkerOpaqueTokenDeriver(new byte[32]);
        var restartedProcess = new BimWorkerOpaqueTokenDeriver(new byte[32]);

        String nulSeparated = firstProcess.derive(
            "bimuploadcred_",
            "upload-credential",
            "left\u0000right"
        );
        String newlineSeparated = firstProcess.derive(
            "bimuploadcred_",
            "upload-credential",
            "left\nright"
        );

        assertThat(nulSeparated)
            .matches("^bimuploadcred_[0-9a-f]{64}$")
            .isEqualTo(restartedProcess.derive(
                "bimuploadcred_",
                "upload-credential",
                "left\u0000right"
            ))
            .isNotEqualTo(newlineSeparated);
    }
}
