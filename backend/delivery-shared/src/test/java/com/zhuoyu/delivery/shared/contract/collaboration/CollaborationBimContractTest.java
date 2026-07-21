package com.zhuoyu.delivery.shared.contract.collaboration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class CollaborationBimContractTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void moneyIsSerializedAsExactDecimalTextForJavascriptClients() throws Exception {
        CollaborationBimDtos.ProjectBusinessProfile profile = new CollaborationBimDtos.ProjectBusinessProfile(
            503L,
            new BigDecimal("9999999999999999.99"),
            new BigDecimal("1200000.00"),
            new BigDecimal("400000.10"),
            new BigDecimal("799999.90"),
            new BigDecimal("33.33"),
            "PARTIAL",
            null,
            "建设单位",
            new BigDecimal("65.00"),
            null,
            null,
            8L
        );

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(profile));
        assertThat(json.get("budgetAmount").isTextual()).isTrue();
        assertThat(json.get("budgetAmount").textValue()).isEqualTo("9999999999999999.99");
        assertThat(json.get("receivedAmount").textValue()).isEqualTo("400000.10");
    }

    @Test
    void protocolFreezesOpaquePathsHeadersLimitsAndChecksumSyntax() {
        assertThat(CollaborationProtocol.SESSION_HEADER).isEqualTo("X-Collaboration-Session");
        assertThat(CollaborationProtocol.UPLOAD_TICKET_HEADER).isEqualTo("X-Collaboration-Upload-Ticket");
        assertThat(CollaborationProtocol.ASSET_CONTENT_PATH)
            .isEqualTo("/api/collaboration/asset-content/{handle}");
        assertThat(CollaborationProtocol.VIEWER_CONTENT_PATH)
            .isEqualTo("/api/collaboration/viewer-assets/{handle}/...");
        assertThat(CollaborationProtocol.MAX_MODEL_UPLOAD_BYTES).isEqualTo(2_147_483_648L);
        assertThat(CollaborationProtocol.isValidChecksum(
            "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        )).isTrue();
        assertThat(CollaborationProtocol.isValidChecksum("sha256:abc")).isFalse();
        assertThat(CollaborationProtocol.LOG_REDACTED_HEADERS)
            .contains(CollaborationProtocol.SESSION_HEADER, CollaborationProtocol.UPLOAD_TICKET_HEADER);
    }

    @Test
    void writeContractsUseTheSameFieldNamesAsTheCollaborationFrontend() {
        var note = new CollaborationBimDtos.AddModelRevisionNoteRequest("复核结构模型");
        var move = new CollaborationBimDtos.UpdateModelEngineeringNodeRequest(88L, "调整到地下室节点");

        assertThat(note.content()).isEqualTo("复核结构模型");
        assertThat(move.sectionNodeId()).isEqualTo(88L);
        assertThat(move.reason()).isEqualTo("调整到地下室节点");
    }
}
