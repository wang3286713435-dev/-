package com.zhuoyu.delivery.datasteward.maintenance;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.boot.web.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

class FileMaintenanceHttpLifecycleTest {
    @Test
    void anActualCancelledHttpClientCannotHideAStillRunningStreamingTask() throws Exception {
        try (var context = new AnnotationConfigServletWebServerApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("isolated",
                Map.of("delivery.file-maintenance.enabled", "true")));
            context.register(FixtureConfiguration.class);
            context.refresh();
            var fixture = context.getBean(Fixture.class);
            var gate = context.getBean(FileWorkGate.class);
            try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
                var response = client.sendAsync(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                    + context.getWebServer().getPort() + "/api/fixture/stream")).GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
                try {
                    assertThat(fixture.started.await(5, TimeUnit.SECONDS)).isTrue();
                    var body = response.get(5, TimeUnit.SECONDS).body();
                    assertThat(gate.drain().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
                    body.close();
                    assertThat(gate.snapshot().activeWork()).isPositive();
                    assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
                } finally { fixture.finish.countDown(); }
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (gate.snapshot().activeWork() != 0 && System.nanoTime() < deadline) Thread.sleep(10);
                assertThat(gate.snapshot().activeWork()).isZero();
                assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
            } finally { fixture.finish.countDown(); }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import(FileMaintenanceMvcConfiguration.class)
    static class FixtureConfiguration {
        @Bean TomcatServletWebServerFactory server() {
            var factory = new TomcatServletWebServerFactory(0);
            factory.setAddress(java.net.InetAddress.getLoopbackAddress());
            return factory;
        }
        @Bean FileWorkGate gate() { return new FileWorkGate(FileWorkGate.Mode.OPEN); }
        @Bean Fixture fixture() { return new Fixture(); }
        @Bean ServletRegistrationBean<DispatcherServlet> dispatcher(
            org.springframework.web.context.WebApplicationContext context) {
            var registration = new ServletRegistrationBean<>(new DispatcherServlet(context), "/");
            registration.setLoadOnStartup(1);
            registration.setAsyncSupported(true);
            return registration;
        }
        @Bean FilterRegistrationBean<FileMaintenanceFilter> filter(FileWorkGate gate) {
            var registration = new FilterRegistrationBean<>(new FileMaintenanceFilter(gate,
                new ObjectMapper().findAndRegisterModules()));
            registration.setAsyncSupported(true);
            return registration;
        }
    }

    @RestController
    static class Fixture {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch finish = new CountDownLatch(1);
        @GetMapping("/api/fixture/stream")
        StreamingResponseBody stream() {
            return output -> {
                output.write(1);
                output.flush();
                started.countDown();
                boolean interrupted = false;
                for (;;) {
                    try { finish.await(); break; }
                    catch (InterruptedException ignored) { interrupted = true; }
                }
                if (interrupted) Thread.currentThread().interrupt();
                try { output.write(2); } catch (java.io.IOException clientClosed) { }
            };
        }
    }
}
