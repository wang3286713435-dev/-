package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimWorkerProtocolGoldenJsonTest {

    private final ObjectMapper json = BimWorkerProtocolJson.mapper();

    @Test
    void javaReadsAndRewritesTheSharedGoldenMessages() throws Exception {
        assertGoldenRoundTrip(
            "claim-response.json",
            BimWorkerControlContracts.AttemptClaimResponse.class
        );
        assertGoldenRoundTrip(
            "error-unknown.json",
            BimWorkerErrorContracts.ErrorEnvelope.class
        );
        assertGoldenRoundTrip(
            "publication-ready.json",
            BimWorkerPublicationContracts.PublicationStatusResponse.class
        );
        assertGoldenRoundTrip(
            "cleanup-ack-request.json",
            BimWorkerPublicationContracts.CleanupAcknowledgementRequest.class
        );
        assertGoldenRoundTrip(
            "cleanup-ack-response.json",
            BimWorkerPublicationContracts.CleanupAcknowledgementResponse.class
        );
        assertGoldenRoundTrip(
            "upload-create.json",
            BimWorkerUploadContracts.MultipartCreateRequest.class
        );
        assertGoldenRoundTrip(
            "upload-finalize.json",
            BimWorkerUploadContracts.MultipartFinalizeResponse.class
        );
    }

    @Test
    void additiveFieldsAreAcceptedButMissingRequiredFieldsFailClosed()
        throws Exception {
        JsonNode golden = json.readTree(Files.readString(goldenPath(
            "publication-ready.json"
        )));
        ((ObjectNode) golden).put("futureAdditiveField", "ignored-by-v1");

        BimWorkerPublicationContracts.PublicationStatusResponse decoded =
            json.treeToValue(
                golden,
                BimWorkerPublicationContracts.PublicationStatusResponse.class
            );
        assertThat(decoded.state()).isEqualTo(
            BimWorkerPublicationContracts.PublicationState.READY_PUBLISHED
        );

        ((ObjectNode) golden).remove("binding");
        assertThatThrownBy(() -> json.treeToValue(
            golden,
            BimWorkerPublicationContracts.PublicationStatusResponse.class
        )).hasMessageContaining("binding");
    }

    private <T> void assertGoldenRoundTrip(String filename, Class<T> type)
        throws Exception {
        String source = Files.readString(goldenPath(filename));
        T decoded = json.readValue(source, type);
        assertThat(json.readTree(json.writeValueAsString(decoded)))
            .isEqualTo(json.readTree(source));
    }

    private static Path goldenPath(String filename) {
        Path cursor = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int depth = 0; depth < 6 && cursor != null; depth++) {
            Path candidate = cursor.resolve(
                "workers/windows-bim-node/protocol/v1/golden/" + filename
            );
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            cursor = cursor.getParent();
        }
        throw new IllegalStateException(
            "shared BIM worker golden file is missing: " + filename
        );
    }
}
