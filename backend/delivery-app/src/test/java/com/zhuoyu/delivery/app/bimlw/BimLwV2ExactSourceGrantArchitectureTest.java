package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2SourceMaterializationPort;
import com.zhuoyu.delivery.visualization.bimlw.source.BimSourceMaterializer;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantIssuer;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class BimLwV2ExactSourceGrantArchitectureTest {

    private static final List<String> FORBIDDEN_WEB_CAPABILITIES = List.of(
        "ExactSourceGrantIssuer",
        "InProcessExactSourceGrantAuthority",
        "ExactSourceTicket"
    );

    @Test
    void sourcePortExposesOnlyAtomicOwnedMaterialization() {
        assertThat(BimLwV2SourceMaterializationPort.class.getDeclaredMethods())
            .filteredOn(method -> Modifier.isPublic(method.getModifiers()))
            .extracting(java.lang.reflect.Method::getName)
            .containsExactly("materializeOwned");
    }

    @Test
    void materializerHasNoPublicIssuanceOrNoopOwnershipEntryPoint() {
        assertThat(BimSourceMaterializer.class.getDeclaredMethods())
            .filteredOn(method -> Modifier.isPublic(method.getModifiers()))
            .noneMatch(method -> "issueGrant".equals(method.getName()));

        assertThat(BimSourceMaterializer.class.getDeclaredMethods())
            .filteredOn(method -> Modifier.isPublic(method.getModifiers()))
            .filteredOn(method -> "materialize".equals(method.getName()))
            .extracting(method -> java.util.Arrays.asList(
                method.getParameterTypes()
            ))
            .containsExactlyInAnyOrder(
                List.of(
                    ExactSourceGrant.class,
                    Path.class,
                    BimSourceMaterializer.OwnershipCheckpoint.class
                ),
                List.of(
                    ExactSourceGrant.class,
                    Path.class,
                    BimSourceMaterializer.OwnershipCheckpoint.class,
                    String.class
                )
            );
    }

    @Test
    void rawTicketIsNotAGetterOnThePublicGrantSurface() {
        assertThat(ExactSourceGrant.class.getDeclaredMethods())
            .filteredOn(method -> Modifier.isPublic(method.getModifiers()))
            .extracting(java.lang.reflect.Method::getName)
            .doesNotContain("ticket");
    }

    @Test
    void productionCodeExposesNoPublicGrantFactoryOrValidatorConstructor()
        throws Exception {
        Class<?> capabilities = Class.forName(
            "com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantCapabilities"
        );

        assertThat(Modifier.isPublic(capabilities.getModifiers())).isFalse();
        assertThat(capabilities.getDeclaredMethods())
            .noneMatch(method -> Modifier.isPublic(method.getModifiers()));
        assertThat(ExactSourceGrantIssuer.class.isSealed()).isTrue();
        assertThat(ExactSourceGrantIssuer.class.getPermittedSubclasses())
            .allMatch(type -> !Modifier.isPublic(type.getModifiers()))
            .allMatch(type -> type.getConstructors().length == 0);
        assertThat(StorageService.class.getConstructors())
            .allMatch(constructor -> java.util.Arrays.stream(
                constructor.getParameterTypes()
            ).noneMatch(type -> type.getSimpleName().contains(
                "ExactSourceGrantValidator"
            ) || type.getSimpleName().contains("ExactSourceGrantIssuer")));
    }

    @Test
    void controllerDtoAndOpenApiSourcesCannotReferenceGrantAuthority()
        throws Exception {
        for (Path root : List.of(
            Path.of("src", "main", "java"),
            Path.of("..", "delivery-data-steward", "src", "main", "java"),
            Path.of("..", "delivery-visualization-adapter", "src", "main", "java")
        )) {
            try (var files = Files.walk(root)) {
                for (Path file : files.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(BimLwV2ExactSourceGrantArchitectureTest::isWebSurface)
                    .toList()) {
                    assertThat(Files.readString(file))
                        .as("web surface %s", file)
                        .doesNotContain(FORBIDDEN_WEB_CAPABILITIES.toArray(String[]::new));
                }
            }
        }
    }

    private static boolean isWebSurface(Path file) {
        String path = file.toString();
        String name = file.getFileName().toString();
        return name.contains("Controller")
            || name.contains("OpenApi")
            || name.contains("OpenAPI")
            || path.contains("/dto/")
            || name.endsWith("Dtos.java")
            || name.endsWith("Dto.java");
    }
}
