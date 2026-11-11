package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.asset.application.EventApplicationService;
import com.zhuoyu.delivery.datasteward.model.ModelIntegrationRepository;
import org.junit.jupiter.api.Test;

class ResumableUploadModelRoutingServiceTest {

    private static final String CHECKSUM = "a".repeat(64);

    private final ModelIntegrationRepository models = mock(ModelIntegrationRepository.class);
    private final EventApplicationService events = mock(EventApplicationService.class);
    private final ResumableUploadModelRoutingService service =
        new ResumableUploadModelRoutingService(models, events);

    @Test
    void storedSourcePublishesTheExactFileRevisionWithoutRequestingConversion() {
        when(models.ensureProcessingUploadModel(503L, 92L, "structure", "V1", 7L)).thenReturn(812L);
        when(models.publishCurrentReadyRevision(503L, 812L, 7L))
            .thenReturn(new ModelIntegrationRepository.PublicationResult(413L, false));
        when(events.record(eq("MODEL"), eq(503L), eq("MODEL_INTEGRATION"), eq("812"), eq("model.source.available"),
            eq(7L), eq("WEB"), anyString(), anyString())).thenReturn(304L);
        service.registerStoredSource(new ResumableUploadModelRoutingService.RouteCommand(7L, 503L, 92L, 413L,
            213L, "upload-session:81", "structure.ifc", "application/ifc", 11L, CHECKSUM, "V1"));
        verify(models).publishCurrentReadyRevision(503L, 812L, 7L);
        org.mockito.Mockito.verify(events, org.mockito.Mockito.never()).record(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
            eq("model.lightweight.requested"), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void bindsTheUploadedFileToOneModelAndRequestsLightweightProcessingByExactRevision() {
        when(models.ensureProcessingUploadModel(503L, 92L, "structure", "V1", 7L)).thenReturn(812L);
        when(events.record(
            eq("MODEL"), eq(503L), eq("MODEL_INTEGRATION"), eq("812"),
            eq("model.lightweight.requested"), eq(7L), eq("WEB"),
            eq("模型已进入轻量化队列"), anyString()
        )).thenReturn(304L);

        var result = service.route(new ResumableUploadModelRoutingService.RouteCommand(
            7L, 503L, 92L, 413L, 213L, "upload-session:81", "structure.ifc",
            "application/ifc", 11L, CHECKSUM, "V1"
        ));

        assertThat(result).isEqualTo(new ResumableUploadModelRoutingService.RouteResult(812L, 304L));
        verify(models).ensureProcessingUploadModel(503L, 92L, "structure", "V1", 7L);
    }
}
