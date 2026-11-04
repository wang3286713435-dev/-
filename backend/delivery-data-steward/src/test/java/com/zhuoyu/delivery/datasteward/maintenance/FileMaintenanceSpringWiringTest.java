package com.zhuoyu.delivery.datasteward.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

class FileMaintenanceSpringWiringTest {
    @TempDir Path directory;

    @Test
    void realSpringInfrastructureAdviceBlocksWorkBeforeTheFirstSideEffect() throws Exception {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("isolated", Map.of(
                "delivery.file-maintenance.enabled", "true",
                "delivery.file-maintenance.state-directory", directory.toString(),
                "delivery.file-maintenance.build-sha256", "a".repeat(64))));
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.registerBean(FileWorkAdvisorTest.Source.class);
            context.register(FileMaintenanceConfiguration.class);
            context.refresh();
            var source = context.getBean(FileWorkAdvisorTest.Source.class);
            var gate = context.getBean(FileWorkGate.class);
            assertThatThrownBy(source::open).isInstanceOf(
                com.zhuoyu.delivery.shared.exception.BusinessException.class);
            gate.resume(gate.snapshot().rowVersion());
            try (var stream = source.open()) {
                assertThat(gate.drain().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
                assertThat(stream.read()).isEqualTo(1);
            }
            assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
        }
    }

    @Test
    void orderlySpringShutdownPersistsQuiescenceWhenAllFileWorkHasFinished() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("isolated", Map.of(
                "delivery.file-maintenance.enabled", "true",
                "delivery.file-maintenance.state-directory", directory.toString(),
                "delivery.file-maintenance.build-sha256", "a".repeat(64))));
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.register(FileMaintenanceConfiguration.class);
            context.refresh();
            var gate = context.getBean(FileWorkGate.class);
            gate.resume(gate.snapshot().rowVersion());
            try (var work = gate.open(FileWorkGate.Kind.NAS_SCAN)) {
                assertThat(gate.snapshot().activeWork()).isEqualTo(1);
            }
        }
        try (var restarted = FileMaintenanceRuntime.open(directory, new ObjectMapper(), "a".repeat(64))) {
            assertThat(restarted.gate().snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
            assertThat(restarted.gate().snapshot().activeWork()).isZero();
        }
    }

    @Test
    void theIndependentBimGatewayNeverOwnsTheMainMaintenanceDirectory() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("bim-worker-gateway");
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("isolated", Map.of(
                "delivery.file-maintenance.enabled", "true",
                "delivery.file-maintenance.state-directory", directory.resolve("not-owned").toString())));
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.register(FileMaintenanceConfiguration.class);
            context.refresh();
            assertThat(context.getBeansOfType(FileMaintenanceRuntime.class)).isEmpty();
            assertThat(java.nio.file.Files.exists(directory.resolve("not-owned"))).isFalse();
            assertThat(context.getBean(FileWorkGate.class).snapshot().mode()).isEqualTo(FileWorkGate.Mode.OPEN);
        }
    }
}
