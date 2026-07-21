package com.zhuoyu.delivery.datasteward.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.dto.DataStewardDtos.ModelIntegrationResponse;
import com.zhuoyu.delivery.datasteward.file.FileResourceApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ModelIntegrationRevisionPublishTest {

    @Test
    void publishesTheCurrentReadyRevision() {
        ModelIntegrationRepository repository = mock(ModelIntegrationRepository.class);
        when(repository.findByProjectAndId(503L, 11L)).thenReturn(Optional.of(integration()));
        when(repository.publishCurrentReadyRevision(503L, 11L, 7L))
            .thenReturn(new ModelIntegrationRepository.PublicationResult(31L, false));
        ModelIntegrationApplicationService service = service(repository);

        service.publish(7L, 503L, 11L);

        org.mockito.Mockito.verify(repository).publishCurrentReadyRevision(503L, 11L, 7L);
    }

    @Test
    void rejectsRevisionAwarePublicationWhenCurrentRevisionIsNotReady() {
        ModelIntegrationRepository repository = mock(ModelIntegrationRepository.class);
        when(repository.findByProjectAndId(503L, 11L)).thenReturn(Optional.of(integration()));
        when(repository.publishCurrentReadyRevision(503L, 11L, 7L))
            .thenThrow(new BusinessException("MODEL_REVISION_NOT_READY", "not ready",
                org.springframework.http.HttpStatus.PRECONDITION_FAILED));
        ModelIntegrationApplicationService service = service(repository);

        assertThatThrownBy(() -> service.publish(7L, 503L, 11L))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo("MODEL_REVISION_NOT_READY"));
    }

    private static ModelIntegrationApplicationService service(ModelIntegrationRepository repository) {
        return new ModelIntegrationApplicationService(repository,
            mock(FileResourceApplicationService.class), mock(AuditLogApplicationService.class));
    }

    private static ModelIntegrationResponse integration() {
        return new ModelIntegrationResponse(11L, 503L, "model", 900L, "V1", "DRAFT", 0,
            null, null, null);
    }
}
