package com.trianova.catalog.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.List;

/**
 * Detiene el arranque, nombrando la variable, si falta alguna credencial (bitácora,
 * entrada 29). Quitar el valor por defecto del application.yml no basta: al enlazar
 * esas propiedades Spring Boot deja el texto literal "${DB_PASSWORD}" como si fuera
 * la contraseña, y el fallo aparece después como un error de autenticación.
 */
@Configuration
public class RequiredCredentialsConfig {

    private static final List<String> DATABASE = List.of(
            "spring.r2dbc.username", "spring.r2dbc.password",
            "spring.flyway.user", "spring.flyway.password");

    /** Sin emisor no se puede validar ningún token (entrada 34). */
    private static final String ISSUER = "spring.security.oauth2.resourceserver.jwt.issuer-uri";

    private static final List<String> BROKER = List.of(
            "spring.rabbitmq.username", "spring.rabbitmq.password");

    /**
     * Es un BeanFactoryPostProcessor (y static) para correr antes de que Flyway o
     * RabbitMQ intenten conectarse. getRequiredProperty falla tanto si la propiedad no
     * existe como si apunta a una variable que nadie definió.
     */
    @Bean
    static BeanFactoryPostProcessor requireCredentials(Environment environment) {
        return beanFactory -> {
            DATABASE.forEach(environment::getRequiredProperty);
            environment.getRequiredProperty(ISSUER);
            if (!brokerCredentialsInAddress(environment)) {
                BROKER.forEach(environment::getRequiredProperty);
            }
        };
    }

    /** Con amqp://usuario:clave@host en addresses, Spring toma las credenciales de la URI. */
    private static boolean brokerCredentialsInAddress(Environment environment) {
        String addresses = environment.getProperty("spring.rabbitmq.addresses");
        return addresses != null && addresses.contains("@");
    }
}
