package com.trianova.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Prueba de humo del servicio completo: arranca la aplicación real (Flyway, R2DBC,
 * casos de uso, web y relay) contra PostgreSQL y RabbitMQ reales, y recorre
 * HTTP -> base de datos -> outbox -> exchange. Se SALTA sin Docker.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CatalogServiceIT {

    private static final String QUEUE = "test.catalog.events";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    @Container
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3.13-alpine");

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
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
    }

    @Autowired
    WebTestClient client;
    @Autowired
    RabbitTemplate rabbitTemplate;
    @Autowired
    AmqpAdmin admin;
    @Autowired
    TopicExchange eventsExchange;

    final ObjectMapper mapper = new ObjectMapper();

    @Test
    void healthIsUp() {
        client.get().uri("/actuator/health").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
    }

    @Test
    void creatingAPlanThroughHttpPublishesPlanChangedToTheExchange() throws Exception {
        Queue queue = new Queue(QUEUE, false);
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue).to(eventsExchange).with("catalog.#"));
        admin.purgeQueue(QUEUE, false);

        String agentId = client.post().uri("/api/v1/admin/agents")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("slug", "smoke-agent", "name", "Smoke Agent"))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(JsonNode.class).returnResult().getResponseBody()
                .get("id").asText();

        String planId = client.post().uri("/api/v1/admin/agents/{id}/plans", agentId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "Pro"))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(JsonNode.class).returnResult().getResponseBody()
                .get("id").asText();

        Message received = rabbitTemplate.receive(QUEUE, 10_000);
        assertNotNull(received, "the relay never delivered the event");
        JsonNode event = mapper.readTree(new String(received.getBody(), StandardCharsets.UTF_8));
        assertEquals("catalog.plan.changed", received.getMessageProperties().getReceivedRoutingKey());
        assertEquals(planId, event.get("planId").asText());
        assertEquals(agentId, event.get("agentId").asText());
        assertEquals("CREATED", event.get("changeType").asText());
    }
}
