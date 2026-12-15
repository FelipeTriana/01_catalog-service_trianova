package com.trianova.catalog.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Carga el application.yml real, sin base ni broker: sin credenciales el arranque
 * falla; con las variables de entorno o con el perfil local, arranca.
 *
 * Se quitan las variables del sistema operativo: si no, una máquina o un CI con
 * DB_USER definido cambiaría el resultado.
 */
class RequiredCredentialsConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> {
                MutablePropertySources sources = context.getEnvironment().getPropertySources();
                sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
            })
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(RequiredCredentialsConfig.class);

    @Test
    void failsToStartWithoutCredentials() {
        runner.run(context -> assertThat(context).getFailure().hasStackTraceContaining("DB_USER"));
    }

    @Test
    void failsToStartWhenOnlyTheBrokerPasswordIsMissing() {
        runner.withPropertyValues("DB_USER=u", "DB_PASSWORD=p", "RABBIT_USER=u", "JWT_ISSUER_URI=http://issuer")
                .run(context -> assertThat(context).getFailure().hasStackTraceContaining("RABBIT_PASSWORD"));
    }

    @Test
    void startsWithTheFourEnvironmentVariables() {
        runner.withPropertyValues("DB_USER=u", "DB_PASSWORD=p", "RABBIT_USER=u", "RABBIT_PASSWORD=p",
                        "JWT_ISSUER_URI=http://issuer")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void doesNotAskForBrokerVariablesWhenTheAddressUriCarriesTheCredentials() {
        runner.withPropertyValues("DB_USER=u", "DB_PASSWORD=p", "JWT_ISSUER_URI=http://issuer",
                        "spring.rabbitmq.addresses=amqp://user:secret@broker:5672")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void stillAsksForBrokerVariablesWhenTheAddressHasNoCredentials() {
        runner.withPropertyValues("DB_USER=u", "DB_PASSWORD=p", "JWT_ISSUER_URI=http://issuer", "spring.rabbitmq.addresses=broker:5672")
                .run(context -> assertThat(context).getFailure().hasStackTraceContaining("RABBIT_USER"));
    }

    @Test
    void failsToStartWithoutTheTokenIssuer() {
        runner.withPropertyValues("DB_USER=u", "DB_PASSWORD=p", "RABBIT_USER=u", "RABBIT_PASSWORD=p")
                .run(context -> assertThat(context).getFailure().hasStackTraceContaining("JWT_ISSUER_URI"));
    }

    @Test
    void startsWithTheLocalProfileUsingTheDockerComposeCredentials() {
        runner.withPropertyValues("spring.profiles.active=local")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getEnvironment().getProperty("spring.r2dbc.password")).isEqualTo("catalog");
                    assertThat(context.getEnvironment().getProperty("spring.rabbitmq.password")).isEqualTo("guest");
                });
    }
}
