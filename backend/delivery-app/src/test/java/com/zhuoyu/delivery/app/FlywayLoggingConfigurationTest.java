package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class FlywayLoggingConfigurationTest {

    @Test
    void suppressesFlywayInfoLogsThatExposeDatabaseConnectionDetails()
        throws IOException {
        String yaml;
        try (var input = getClass().getResourceAsStream("/application.yml")) {
            assertThat(input).isNotNull();
            yaml = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(yaml).contains(
            "logging:\n"
                + "  level:\n"
                + "    org.flywaydb.core: WARN\n"
        );
    }

    @Test
    void directFlywayIntegrationTestsAlsoSuppressConnectionDetails()
        throws IOException {
        String logback;
        try (var input = getClass().getResourceAsStream("/logback-test.xml")) {
            assertThat(input).isNotNull();
            logback = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(logback).contains(
            "<logger name=\"org.flywaydb.core\" level=\"WARN\"/>"
        );
        assertThat(logback).contains(
            "<logger name=\"org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration\" level=\"ERROR\"/>"
        );
    }
}
