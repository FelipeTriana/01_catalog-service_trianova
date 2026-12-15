package com.trianova.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.lifecycle.Startables;

import java.util.List;
import java.util.Map;

/**
 * Base de las pruebas de integración del servicio completo (Flyway, R2DBC, casos de
 * uso, web y relay) contra PostgreSQL y RabbitMQ reales.
 *
 * Los contenedores se inician una sola vez por ejecución (patrón singleton) y no con
 * @Container: así todas las clases hijas comparten los mismos contenedores y el mismo
 * contexto de Spring, en lugar de levantar uno nuevo por clase. Se SALTAN sin Docker.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestTokens.class)
abstract class AbstractServiceIT {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3.13-alpine");

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        Startables.deepStart(POSTGRES, RABBIT).join();
        String hostPort = POSTGRES.getHost() + ":" + POSTGRES.getFirstMappedPort() + "/" + POSTGRES.getDatabaseName();
        registry.add("spring.r2dbc.url", () -> "r2dbc:postgresql://" + hostPort);
        registry.add("spring.r2dbc.username", POSTGRES::getUsername);
        registry.add("spring.r2dbc.password", POSTGRES::getPassword);
        registry.add("spring.flyway.url", POSTGRES::getJdbcUrl);
        registry.add("spring.flyway.user", POSTGRES::getUsername);
        registry.add("spring.flyway.password", POSTGRES::getPassword);
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
        registry.add("app.events.relay.interval", () -> "200ms");
        // No se consulta: TestTokens reemplaza la validación. Solo debe existir.
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "http://localhost/unused");
    }

    @Autowired
    protected WebTestClient client;

    @LocalManagementPort
    protected int managementPort;

    /** El actuator (health, métricas) vive en el puerto de administración, sin token. */
    protected WebTestClient management() {
        return WebTestClient.bindToServer().baseUrl("http://localhost:" + managementPort).build();
    }

    /** Las pruebas administran el catálogo, así que envían un token de ADMIN por defecto. */
    @BeforeEach
    void authenticateAsAdmin() {
        client = client.mutate().defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.ADMIN).build();
    }

    /** Crea un agente en borrador y devuelve su id. El slug debe ser único en toda la ejecución. */
    protected String createAgent(String slug) {
        return client.post().uri("/api/v1/admin/agents")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("slug", slug, "name", "Agent " + slug))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(JsonNode.class).returnResult().getResponseBody()
                .get("id").asText();
    }

    /** Crea un plan en borrador con un único precio mensual en COP y devuelve su id. */
    protected String createPlanWithMonthlyPrice(String agentId, long amount) {
        return client.post().uri("/api/v1/admin/agents/{id}/plans", agentId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "Pro", "prices",
                        List.of(Map.of("billingCycle", "MONTHLY", "amount", amount, "currency", "COP"))))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(JsonNode.class).returnResult().getResponseBody()
                .get("id").asText();
    }
}
