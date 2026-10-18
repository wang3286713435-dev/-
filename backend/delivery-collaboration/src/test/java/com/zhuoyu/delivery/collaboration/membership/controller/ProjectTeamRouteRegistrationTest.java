package com.zhuoyu.delivery.collaboration.membership.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamManagementService;
import com.zhuoyu.delivery.collaboration.portal.JdbcCollaborationPortalRepository;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.web.context.support.StaticWebApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

class ProjectTeamRouteRegistrationTest {

    @Test
    void springRegistersEveryFrozenPatchAndPutTeamRoute() throws Exception {
        var context = new StaticWebApplicationContext();
        CollaborationProperties properties = new CollaborationProperties();
        properties.setTeamManagementEnabled(true);
        context.getBeanFactory().registerSingleton(
            "projectTeamController",
            new ProjectTeamController(
                mock(CollaborationApplicationService.class),
                mock(ProjectTeamManagementService.class),
                mock(JdbcCollaborationPortalRepository.class),
                properties
            )
        );
        context.refresh();
        try {
            var mappings = new RequestMappingHandlerMapping();
            mappings.setApplicationContext(context);
            mappings.afterPropertiesSet();

            Map<HttpMethod, Set<String>> routes = mappings.getHandlerMethods().keySet().stream()
                .flatMap(info -> info.getMethodsCondition().getMethods().stream()
                    .map(method -> Map.entry(
                        HttpMethod.valueOf(method.name()),
                        info.getPatternValues()
                    )))
                .collect(Collectors.groupingBy(
                    Map.Entry::getKey,
                    Collectors.flatMapping(
                        entry -> entry.getValue().stream(),
                        Collectors.toSet()
                    )
                ));

            assertThat(routes.get(HttpMethod.PATCH)).containsExactlyInAnyOrder(
                "/api/collaboration/projects/{projectId}/members/{memberId}",
                "/api/collaboration/projects/{projectId}/roles/{roleId}",
                "/api/collaboration/projects/{projectId}/units/{unitId}"
            );
            assertThat(routes.get(HttpMethod.PUT)).containsExactly(
                "/api/collaboration/projects/{projectId}/members/{memberId}/roles"
            );
        } finally {
            context.close();
        }
    }
}
