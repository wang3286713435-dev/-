package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.DeliveryApplication;
import com.zhuoyu.delivery.app.bimlw.DataHubBimLwAutomationPolicyController;
import com.zhuoyu.delivery.collaboration.file.BimLwV2FileModelPreviewSecurityConfiguration;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileModelPreviewController;
import com.zhuoyu.delivery.collaboration.file.CollaborationRelatedFilesController;
import com.zhuoyu.delivery.collaboration.file.CollaborationUploadNotificationsConfiguration;
import com.zhuoyu.delivery.collaboration.file.CollaborationUploadNotificationsController;
import com.zhuoyu.delivery.collaboration.file.CurrentNasFileContentController;
import com.zhuoyu.delivery.collaboration.file.OfficeUploadConfiguration;
import com.zhuoyu.delivery.collaboration.file.OfficeUploadController;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessController;
import com.zhuoyu.delivery.collaboration.model.CollaborationBimLwPreviewShareController;
import com.zhuoyu.delivery.collaboration.model.CollaborationBimLwV2ViewerController;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelActivityConfiguration;
import com.zhuoyu.delivery.collaboration.model.CollaborationModelActivityController;
import com.zhuoyu.delivery.mobile.bim.MobileBimLwPreviewShareController;
import com.zhuoyu.delivery.mobile.bim.MobileBimLwV2ViewerController;
import com.zhuoyu.delivery.visualization.bimlw.preview.DataHubBimLwPreviewShareController;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewController;
import com.zhuoyu.delivery.visualization.bimlw.viewer.DataHubBimLwV2ViewerController;
import io.swagger.v3.oas.annotations.Operation;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.Order;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

class CrossBoundaryModuleOwnershipAndOpenApiParityTest {

    private static final Path REPO_ROOT = Path.of("../..").toAbsolutePath().normalize();

    @Test
    void allMovedAndNewControllersAreScannedByDeliveryApplicationAndNoStaleControllersRemain() throws Exception {
        SpringBootApplication app = DeliveryApplication.class.getAnnotation(SpringBootApplication.class);
        assertThat(app).isNotNull();
        assertThat(app.scanBasePackages()).contains("com.zhuoyu.delivery");

        List<Class<?>> expectedControllers = List.of(
            DataHubBimLwV2ViewerController.class,
            DataHubBimLwPreviewShareController.class,
            PublicBimLwPreviewController.class,
            CurrentNasFileContentController.class,
            CollaborationModelActivityController.class,
            CollaborationUploadNotificationsController.class,
            OfficeUploadController.class,
            CollaborationRelatedFilesController.class
        );
        for (Class<?> controller : expectedControllers) {
            assertThat(controller.getPackageName()).startsWith("com.zhuoyu.delivery");
            assertThat(AnnotatedElementUtils.hasAnnotation(controller, RestController.class))
                .as("controller annotation on %s", controller.getName())
                .isTrue();
        }

        ClassPathScanningCandidateComponentProvider scanner =
            new ClassPathScanningCandidateComponentProvider(false, new MockEnvironment()
                .withProperty("delivery.bim-lw.viewer.enabled", "true")
                .withProperty("delivery.bim-lw.public-viewer.enabled", "true")
                .withProperty("delivery.collaboration.model-activity.enabled", "true")
                .withProperty("delivery.collaboration.upload-notifications.enabled", "true")
                .withProperty("delivery.collaboration.office-upload.enabled", "true"));
        scanner.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        var discoveredBeans = scanner.findCandidateComponents("com.zhuoyu.delivery").stream()
            .map(def -> def.getBeanClassName())
            .collect(java.util.stream.Collectors.toSet());
        for (Class<?> controller : expectedControllers) {
            assertThat(discoveredBeans)
                .as("Spring component scan discovers controller %s", controller.getName())
                .contains(controller.getName());
        }
        for (String adapterClass : List.of(
            "com.zhuoyu.delivery.integration.collaboration.DataHubCurrentNasFileContentGatewayAdapter",
            "com.zhuoyu.delivery.integration.collaboration.DataHubRelatedFilesGatewayAdapter",
            "com.zhuoyu.delivery.integration.collaboration.modelevents.CollaborationModelActivity",
            "com.zhuoyu.delivery.integration.collaboration.uploadnotifications.CollaborationUploadNotifications"
        )) {
            assertThat(discoveredBeans)
                .as("Spring component scan discovers adapter %s", adapterClass)
                .contains(adapterClass);
        }

        // Legacy delivery-app integration packages must not retain @RestController copies of moved endpoints.
        for (String legacyDir : List.of(
            "delivery-app/src/main/java/com/zhuoyu/delivery/integration/bimlw",
            "delivery-app/src/main/java/com/zhuoyu/delivery/integration/collaboration"
        )) {
            Path root = Path.of("..", legacyDir);
            if (Files.exists(root)) {
                try (Stream<Path> walk = Files.walk(root)) {
                    List<Path> residualControllers = walk
                        .filter(p -> p.toString().endsWith(".java"))
                        .filter(p -> {
                            try {
                                return Files.readString(p).contains("@RestController");
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        })
                        .toList();
                    assertThat(residualControllers)
                        .as("residual @RestController in %s", legacyDir)
                        .isEmpty();
                }
            }
        }
    }

    @Test
    void conditionalSecurityFilterChainsRemainInCollaborationWithExactPropertyGatesAndNegativeOrders() throws Exception {
        assertConditionalNegativeOrderChain(
            BimLwV2FileModelPreviewSecurityConfiguration.class,
            "collaborationFileModelPreviewSecurityFilterChain",
            "delivery.bim-lw.viewer.enabled"
        );
        assertConditionalNegativeOrderChain(
            CollaborationModelActivityConfiguration.class,
            "collaborationModelActivitySecurity",
            "delivery.collaboration.model-activity.enabled"
        );
        assertConditionalNegativeOrderChain(
            CollaborationUploadNotificationsConfiguration.class,
            "collaborationUploadNotificationsSecurityFilterChain",
            "delivery.collaboration.upload-notifications.enabled"
        );
        assertConditionalNegativeOrderChain(
            OfficeUploadConfiguration.class,
            "officeUploadSecurityFilterChain",
            "delivery.collaboration.office-upload.enabled"
        );
    }

    @Test
    void openapiGeneratorAllowlistsMatchRealJavaControllersAndAnnotations() throws Exception {
        String generatorSource = Files.readString(
            REPO_ROOT.resolve("packages/platform-contracts/scripts/openapi-generator.ts"),
            StandardCharsets.UTF_8
        );

        Map<String, String> javaRoutes = new LinkedHashMap<>();
        for (Class<?> controller : List.of(
            CollaborationRelatedFilesController.class,
            CurrentNasFileContentController.class,
            CollaborationModelActivityController.class,
            CollaborationUploadNotificationsController.class,
            OfficeUploadController.class,
            UnifiedFileAccessController.class,
            DataHubBimLwV2ViewerController.class,
            DataHubBimLwPreviewShareController.class,
            PublicBimLwPreviewController.class,
            CollaborationBimLwV2ViewerController.class,
            CollaborationBimLwPreviewShareController.class,
            MobileBimLwV2ViewerController.class,
            MobileBimLwPreviewShareController.class,
            DataHubBimLwAutomationPolicyController.class,
            CollaborationFileModelPreviewController.class
        )) {
            collectRoutes(controller, javaRoutes);
        }

        List<GateEntry> supplementalGates = extractGates(generatorSource, "COLLABORATION_FILE_SUPPLEMENTAL_OPERATION_GATES");
        assertThat(supplementalGates).hasSize(11);
        for (GateEntry gate : supplementalGates) {
            String key = gate.method().toUpperCase() + " " + gate.path();
            assertThat(javaRoutes)
                .as("Java controller route for supplemental gate %s", key)
                .containsEntry(key, gate.operationId());
        }

        List<GateEntry> bimGates = extractGates(generatorSource, "BIM_LW_VIEWER_OPERATION_GATES");
        assertThat(bimGates).hasSize(49);
        for (GateEntry gate : bimGates) {
            String key = gate.method().toUpperCase() + " " + gate.path();
            assertThat(javaRoutes)
                .as("Java controller route for BIM-LW gate %s", key)
                .containsEntry(key, gate.operationId());
        }
    }

    @Test
    void v123MigrationIsMonotonicAndAdditiveOnlineSafeSql() throws Exception {
        Path migrationDir = Path.of("src/main/resources/db/migration");
        List<Integer> versions;
        try (Stream<Path> files = Files.list(migrationDir)) {
            versions = files
                .map(p -> p.getFileName().toString())
                .filter(name -> name.startsWith("V") && name.contains("__") && name.endsWith(".sql"))
                .map(name -> Integer.parseInt(name.substring(1, name.indexOf("__"))))
                .sorted()
                .toList();
        }
        assertThat(versions).isNotEmpty();
        assertThat(versions.getLast()).isEqualTo(128);

        String v123 = Files.readString(
            migrationDir.resolve("V123__collab_activity_and_notification_indexes.sql"),
            StandardCharsets.UTF_8
        );
        assertThat(v123)
            .contains("ALTER TABLE core_notifications")
            .contains("ADD INDEX idx_core_notifications_collab_project")
            .contains("ALTER TABLE visualization_bim_lw_jobs")
            .contains("ADD INDEX idx_bim_lw_job_collab_activity")
            .contains("ALGORITHM = INPLACE")
            .contains("LOCK = NONE");
        assertThat(v123.toUpperCase())
            .doesNotContain("DROP TABLE", "DROP COLUMN", "DROP INDEX", "TRUNCATE", "MODIFY COLUMN");

        String v124 = Files.readString(
            migrationDir.resolve("V124__temporary_model_publish_pipeline.sql"),
            StandardCharsets.UTF_8
        );
        assertThat(v124)
            .contains("CREATE TABLE visualization_temp_model_publications")
            .contains("publication_handle")
            .contains("cos_object_prefix")
            .contains("verified_viewer_build_id");
        assertThat(v124.toUpperCase())
            .doesNotContain("DROP TABLE", "DROP COLUMN", "DROP INDEX", "TRUNCATE", "MODIFY COLUMN");

        String v125 = Files.readString(
            migrationDir.resolve("V125__public_preview_review_and_guest_accounts.sql"),
            StandardCharsets.UTF_8
        );
        assertThat(v125)
            .contains("CREATE TABLE visualization_bim_lw_public_review_accounts")
            .contains("CREATE TABLE visualization_bim_lw_public_review_sessions")
            .contains("CREATE TABLE visualization_bim_lw_public_review_viewpoints");
        assertThat(v125.toUpperCase())
            .doesNotContain("DROP TABLE", "DROP COLUMN", "DROP INDEX", "TRUNCATE", "MODIFY COLUMN", "ALTER TABLE");

        String v126 = Files.readString(
            migrationDir.resolve("V126__model_overlay_and_file_discipline.sql"),
            StandardCharsets.UTF_8
        );
        assertThat(v126)
            .contains("ADD COLUMN storey_label VARCHAR(128) NULL")
            .contains("ADD KEY idx_data_file_project_storey (project_id, storey_label)")
            .contains("ALGORITHM=INPLACE")
            .contains("LOCK=NONE")
            .contains("ADD COLUMN default_discipline VARCHAR(64) NULL")
            .contains("CREATE TABLE visualization_model_overlays")
            .contains("CREATE TABLE visualization_model_overlay_members")
            .contains("CREATE TABLE visualization_model_overlay_sessions")
            .contains("CREATE TABLE visualization_model_overlay_viewpoints");
        assertThat(v126.toUpperCase())
            .doesNotContain("DROP TABLE", "DROP COLUMN", "DROP INDEX", "TRUNCATE", "MODIFY COLUMN", "RENAME ");

        String v127 = Files.readString(
            migrationDir.resolve("V127__clean_resumable_upload_discipline_placeholder.sql"),
            StandardCharsets.UTF_8
        );
        assertThat(v127)
            .contains("UPDATE data_file_resources")
            .contains("RESUMABLE_UPLOAD");
        assertThat(v127.toUpperCase())
            .doesNotContain("DROP TABLE", "DROP COLUMN", "DROP INDEX", "TRUNCATE", "MODIFY COLUMN", "RENAME ", "ALTER TABLE");

        String v128 = Files.readString(
            migrationDir.resolve("V128__model_overlay_auto_orchestration_jobs.sql"),
            StandardCharsets.UTF_8
        );
        assertThat(v128)
            .contains("CREATE TABLE visualization_model_overlay_jobs")
            .contains("job_handle")
            .contains("file_handles_json")
            .contains("overlay_handle");
        assertThat(v128.toUpperCase())
            .doesNotContain("DROP TABLE", "DROP COLUMN", "DROP INDEX", "TRUNCATE", "MODIFY COLUMN", "RENAME ", "ALTER TABLE");
    }

    private static void assertConditionalNegativeOrderChain(
        Class<?> configClass,
        String beanMethodName,
        String expectedProperty
    ) {
        assertThat(configClass.getPackageName()).startsWith("com.zhuoyu.delivery.collaboration");
        ConditionalOnProperty property = configClass.getAnnotation(ConditionalOnProperty.class);
        assertThat(property).isNotNull();
        assertThat(property.name()).containsExactly(expectedProperty);
        assertThat(property.havingValue()).isEqualTo("true");
        assertThat(property.matchIfMissing()).isFalse();

        Method beanMethod = Stream.of(configClass.getDeclaredMethods())
            .filter(m -> m.getName().equals(beanMethodName))
            .findFirst()
            .orElseThrow();
        Order order = beanMethod.getAnnotation(Order.class);
        assertThat(order).isNotNull();
        assertThat(order.value()).isLessThan(0);
    }

    private static void collectRoutes(Class<?> controller, Map<String, String> out) {
        RequestMapping classMapping = AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class);
        String[] prefixes = (classMapping != null && classMapping.path().length > 0)
            ? classMapping.path()
            : new String[] { "" };
        for (Method method : controller.getDeclaredMethods()) {
            RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
            Operation operation = method.getAnnotation(Operation.class);
            if (mapping == null || operation == null || operation.operationId().isBlank()) {
                continue;
            }
            RequestMethod[] httpMethods = mapping.method().length > 0
                ? mapping.method()
                : new RequestMethod[] { RequestMethod.GET };
            String[] methodPaths = mapping.path().length > 0 ? mapping.path() : new String[] { "" };
            for (String prefix : prefixes) {
                for (String path : methodPaths) {
                    String fullPath = prefix + path;
                    for (RequestMethod httpMethod : httpMethods) {
                        out.put(httpMethod.name() + " " + fullPath, operation.operationId());
                    }
                }
            }
        }
    }

    private static List<GateEntry> extractGates(String tsSource, String constantName) {
        int start = tsSource.indexOf("const " + constantName + " = [");
        assertThat(start).as("constant %s", constantName).isGreaterThanOrEqualTo(0);
        int end = tsSource.indexOf("] as const;", start);
        assertThat(end).isGreaterThan(start);
        String block = tsSource.substring(start, end);
        Matcher matcher = Pattern.compile("\\[\\s*'([^']+)'\\s*,\\s*'([^']+)'\\s*,\\s*'([^']+)'\\s*\\]").matcher(block);
        List<GateEntry> entries = new ArrayList<>();
        while (matcher.find()) {
            entries.add(new GateEntry(matcher.group(1), matcher.group(2), matcher.group(3)));
        }
        return entries;
    }

    private record GateEntry(String path, String method, String operationId) {}
}
