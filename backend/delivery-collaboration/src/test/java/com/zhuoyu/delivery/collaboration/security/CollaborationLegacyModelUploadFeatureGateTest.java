package com.zhuoyu.delivery.collaboration.security;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.modelupload.application.CollaborationModelUploadService;
import com.zhuoyu.delivery.collaboration.modelupload.controller.CollaborationModelUploadController;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationLegacyModelUploadFeatureGateTest {

    private static final String PREPARE_BODY = """
        {
          "idempotencyKey":"idem-1",
          "modelName":"C塔模型",
          "sectionNodeId":1,
          "remark":"",
          "originalName":"ctower.ifc",
          "contentType":"application/octet-stream",
          "sizeBytes":3,
          "checksum":"abc"
        }
        """;

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("legacyUploadRoutes")
    void disabledRoutesReturnFeatureDisabledBeforeAnyUploadServiceCall(
        HttpMethod method,
        String uri,
        String body
    ) throws Exception {
        CollaborationModelUploadService service = mock(CollaborationModelUploadService.class);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(
                new CollaborationModelUploadController(service)
            )
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
        MockHttpServletRequestBuilder request = request(method, uri)
            .header("X-Collaboration-Session", "workspace");
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }

        mockMvc.perform(request)
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));

        verifyNoInteractions(service);
    }

    private static Stream<Arguments> legacyUploadRoutes() {
        return Stream.of(
            Arguments.of(
                HttpMethod.POST,
                "/api/collaboration/projects/503/models:prepare-upload",
                PREPARE_BODY
            ),
            Arguments.of(
                HttpMethod.POST,
                "/api/collaboration/projects/503/models/41/versions:prepare-upload",
                PREPARE_BODY
            ),
            Arguments.of(
                HttpMethod.GET,
                "/api/collaboration/projects/503/model-uploads/upload-1",
                null
            ),
            Arguments.of(
                HttpMethod.PUT,
                "/api/collaboration/projects/503/model-uploads/upload-1/content",
                null
            ),
            Arguments.of(
                HttpMethod.POST,
                "/api/collaboration/projects/503/model-uploads/upload-1:finalize",
                null
            ),
            Arguments.of(
                HttpMethod.DELETE,
                "/api/collaboration/projects/503/model-uploads/upload-1",
                null
            )
        );
    }
}
