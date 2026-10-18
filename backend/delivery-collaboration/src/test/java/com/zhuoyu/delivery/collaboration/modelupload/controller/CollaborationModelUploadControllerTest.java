package com.zhuoyu.delivery.collaboration.modelupload.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.modelupload.application.CollaborationModelUploadService;
import com.zhuoyu.delivery.collaboration.modelupload.application.ModelUploadFinalizationGateway;
import com.zhuoyu.delivery.collaboration.modelupload.application.ModelUploadRequestDigest;
import com.zhuoyu.delivery.collaboration.modelupload.application.ModelUploadTargetGateway;
import com.zhuoyu.delivery.collaboration.modelupload.repository.JdbcModelUploadSessionRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.datasteward.stagedupload.StagedUploadApplicationService;
import java.lang.reflect.Method;
import java.time.Clock;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

class CollaborationModelUploadControllerTest {

    @Test
    void explicitlyEnabledGateKeepsTheLegacyFacadeDelegatingToItsService() {
        CollaborationModelUploadService service = mock(CollaborationModelUploadService.class);
        CollaborationModelUploadController controller = new CollaborationModelUploadController(
            service,
            true
        );

        var response = controller.abort(503L, "upload-1", "workspace");

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        verify(service).abort(503L, "upload-1", "workspace");
    }

    @Test
    void exposesOnlyTheFrozenProjectScopedUploadPaths() {
        Map<String, String> expected = Map.of(
            "prepareNewModel", "/api/collaboration/projects/{projectId}/models:prepare-upload",
            "prepareVersion", "/api/collaboration/projects/{projectId}/models/{modelId}/versions:prepare-upload",
            "getStatus", "/api/collaboration/projects/{projectId}/model-uploads/{uploadSessionId}",
            "uploadContent", "/api/collaboration/projects/{projectId}/model-uploads/{uploadSessionId}/content",
            "finalizeUpload", "/api/collaboration/projects/{projectId}/model-uploads/{uploadSessionId}:finalize",
            "abort", "/api/collaboration/projects/{projectId}/model-uploads/{uploadSessionId}"
        );

        for (Method method : CollaborationModelUploadController.class.getDeclaredMethods()) {
            if (!expected.containsKey(method.getName())) {
                continue;
            }
            String[] paths = switch (method.getName()) {
                case "prepareNewModel", "prepareVersion", "finalizeUpload" ->
                    method.getAnnotation(PostMapping.class).value();
                case "getStatus" -> method.getAnnotation(GetMapping.class).value();
                case "uploadContent" -> method.getAnnotation(PutMapping.class).value();
                case "abort" -> method.getAnnotation(DeleteMapping.class).value();
                default -> throw new IllegalStateException();
            };
            assertThat(paths).containsExactly(expected.get(method.getName()));
        }
        assertThat(CollaborationModelUploadController.class.getDeclaredMethods())
            .filteredOn(method -> expected.containsKey(method.getName()))
            .hasSize(expected.size());
    }

    @Test
    void missingMainOwnedGatewaysKeepFacadeRegisteredWithoutStartupFailure() {
        assertThat(CollaborationModelUploadService.class.getAnnotation(
            org.springframework.boot.autoconfigure.condition.ConditionalOnBean.class
        )).isNull();
        assertThat(CollaborationModelUploadController.class.getAnnotation(
            org.springframework.boot.autoconfigure.condition.ConditionalOnBean.class
        )).isNull();
        new ApplicationContextRunner()
            .withBean(WorkspaceAccessService.class, () -> mock(WorkspaceAccessService.class))
            .withBean(JdbcModelUploadSessionRepository.class,
                () -> mock(JdbcModelUploadSessionRepository.class))
            .withBean(StagedUploadApplicationService.class,
                () -> mock(StagedUploadApplicationService.class))
            .withBean(CollaborationTokenCodec.class, () -> mock(CollaborationTokenCodec.class))
            .withBean(ModelUploadRequestDigest.class, ModelUploadRequestDigest::new)
            .withBean(Clock.class, Clock::systemUTC)
            .withUserConfiguration(
                CollaborationModelUploadService.class,
                CollaborationModelUploadController.class
            )
            .run(context -> {
                assertThat(context.getStartupFailure()).isNull();
                assertThat(context.getBeansOfType(CollaborationModelUploadService.class)).hasSize(1);
                assertThat(context.getBeansOfType(CollaborationModelUploadController.class)).hasSize(1);
            });
    }

    @Test
    void bothMainOwnedGatewaysActivateUploadFacade() {
        new ApplicationContextRunner()
            .withBean(WorkspaceAccessService.class, () -> mock(WorkspaceAccessService.class))
            .withBean(JdbcModelUploadSessionRepository.class,
                () -> mock(JdbcModelUploadSessionRepository.class))
            .withBean(ModelUploadTargetGateway.class, () -> mock(ModelUploadTargetGateway.class))
            .withBean(ModelUploadFinalizationGateway.class,
                () -> mock(ModelUploadFinalizationGateway.class))
            .withBean(StagedUploadApplicationService.class,
                () -> mock(StagedUploadApplicationService.class))
            .withBean(CollaborationTokenCodec.class, () -> mock(CollaborationTokenCodec.class))
            .withBean(ModelUploadRequestDigest.class, ModelUploadRequestDigest::new)
            .withBean(Clock.class, Clock::systemUTC)
            .withUserConfiguration(
                CollaborationModelUploadService.class,
                CollaborationModelUploadController.class
            )
            .run(context -> {
                assertThat(context.getStartupFailure()).isNull();
                assertThat(context.getBeansOfType(CollaborationModelUploadService.class)).hasSize(1);
                assertThat(context.getBeansOfType(CollaborationModelUploadController.class)).hasSize(1);
            });
    }
}
