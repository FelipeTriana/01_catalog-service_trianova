package com.trianova.catalog.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class ManagementPortGuardTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ManagementPortGuard.class);

    @Test
    void startsWhenTheActuatorHasItsOwnPort() {
        runner.withPropertyValues("server.port=8080", "management.server.port=8090")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void refusesToStartWhenTheActuatorWouldShareTheApiPort() {
        runner.withPropertyValues("server.port=8080", "management.server.port=8080")
                .run(context -> assertThat(context).getFailure().hasStackTraceContaining("must differ from the API port"));
    }

    @Test
    void refusesToStartWithoutAManagementPort() {
        runner.withPropertyValues("server.port=8080")
                .run(context -> assertThat(context).getFailure().hasStackTraceContaining("management.server.port is not set"));
    }

    @Test
    void acceptsRandomPortsInTests() {
        runner.withPropertyValues("server.port=0", "management.server.port=0")
                .run(context -> assertThat(context).hasNotFailed());
    }
}
