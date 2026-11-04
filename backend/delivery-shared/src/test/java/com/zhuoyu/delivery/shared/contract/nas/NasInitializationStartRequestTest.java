package com.zhuoyu.delivery.shared.contract.nas;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NasInitializationStartRequestTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void keepsEmptyFolderChoiceAndUserAttributesInTheCreationRequest() throws Exception {
        var request = json.readValue("""
            {"expectedCandidateRowVersion":1,"expectedRootRowVersion":0,
             "mode":"INITIALIZE","createProject":true,"projectManagerUserId":7,
             "creationKind":"EMPTY_FOLDER",
             "projectAttributes":{"projectName":"测试项目","projectProgressPercent":12.5,
               "budgetAmount":100000.00,"currencyCode":"CNY","contractClientName":"测试甲方"}}
            """, NasInitializationStartRequest.class);
        var encoded = json.valueToTree(request);
        assertThat(encoded.path("creationKind").asText()).isEqualTo("EMPTY_FOLDER");
        assertThat(encoded.path("projectAttributes").path("contractClientName").asText()).isEqualTo("测试甲方");
        assertThat(encoded.path("projectAttributes").path("projectProgressPercent").decimalValue())
            .isEqualByComparingTo("12.5");
    }

    @Test
    void creationOptionsCannotModifyAnAlreadyRegisteredProject() {
        var request = new NasInitializationStartRequest(1L, 2L, NasInitializationMode.RECONCILE,
            false, null, NasProjectCreationKind.EMPTY_FOLDER, null);
        try (var validators = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            assertThat(validators.getValidator().validate(request)).isNotEmpty();
        }
    }
}
