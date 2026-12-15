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
import org.springframework.http.MediaType;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Prueba de humo del servicio completo: recorre HTTP -> base de datos -> outbox -> exchange.
 */
class CatalogServiceIT extends AbstractServiceIT {

    private static final String QUEUE = "test.catalog.events";
    private static final long RECEIVE_TIMEOUT_MS = 10_000;

    @Autowired
    RabbitTemplate rabbitTemplate;
    @Autowired
    AmqpAdmin admin;
    @Autowired
    TopicExchange eventsExchange;

    final ObjectMapper mapper = new ObjectMapper();

    @Test
    void healthIsUp() {
        management().get().uri("/actuator/health").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
    }

    @Test
    void creatingAPlanThroughHttpPublishesPlanChangedToTheExchange() throws Exception {
        Queue queue = new Queue(QUEUE, false);
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue).to(eventsExchange).with("catalog.#"));
        admin.purgeQueue(QUEUE, false);

        String agentId = createAgent("smoke-agent");
        String planId = client.post().uri("/api/v1/admin/agents/{id}/plans", agentId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "Pro"))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(JsonNode.class).returnResult().getResponseBody()
                .get("id").asText();

        // Otras clases comparten el broker: se descartan los eventos que no son de este plan.
        Message received = receiveEventOf(planId);
        assertNotNull(received, "the relay never delivered the event");
        JsonNode event = mapper.readTree(new String(received.getBody(), StandardCharsets.UTF_8));
        assertEquals("catalog.plan.changed", received.getMessageProperties().getReceivedRoutingKey());
        assertEquals(agentId, event.get("agentId").asText());
        assertEquals("CREATED", event.get("changeType").asText());
    }

    private Message receiveEventOf(String planId) throws Exception {
        long deadline = System.currentTimeMillis() + RECEIVE_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            // Nunca un timeout negativo: en Spring AMQP eso significa esperar para siempre.
            Message message = rabbitTemplate.receive(QUEUE, Math.max(1, deadline - System.currentTimeMillis()));
            if (message == null) {
                return null;
            }
            JsonNode event = mapper.readTree(new String(message.getBody(), StandardCharsets.UTF_8));
            if (planId.equals(event.path("planId").asText())) {
                return message;
            }
        }
        return null;
    }
}
