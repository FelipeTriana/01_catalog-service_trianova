package com.trianova.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Actualización perdida (bitácora, entrada 26): dos administradores leen la misma
 * versión y los dos guardan. Sin bloqueo optimista, el segundo pisa al primero en
 * silencio. Con él, cada respuesta lleva la versión en el ETag, el PUT debe devolverla
 * en If-Match y una versión vieja se rechaza con 409 CONCURRENT_MODIFICATION.
 */
class OptimisticLockingIT extends AbstractServiceIT {

    @Test
    void aStalePlanUpdateIsRejectedInsteadOfOverwritingTheNewerOne() {
        String agentId = createAgent("lock-plan-agent");
        String planId = createPlanWithMonthlyPrice(agentId, 59_900);
        String readByBoth = client.get().uri("/api/v1/admin/plans/{id}", planId)
                .exchange()
                .expectStatus().isOk()
                .returnResult(Void.class).getResponseHeaders().getETag();
        assertThat(readByBoth).isEqualTo("\"0\"");

        putPlan(planId, readByBoth, "Pro Plus", "For growing teams")
                .expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ETAG, "\"1\"");

        putPlan(planId, readByBoth, "Pro", "Now with priority support")
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectBody().jsonPath("$.code").isEqualTo("CONCURRENT_MODIFICATION");

        client.get().uri("/api/v1/admin/plans/{id}", planId)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ETAG, "\"1\"")
                .expectBody()
                .jsonPath("$.name").isEqualTo("Pro Plus")
                .jsonPath("$.version").isEqualTo(1);
    }

    @Test
    void aPlanUpdateWithoutIfMatchIsRejectedWith428() {
        String agentId = createAgent("lock-plan-no-header-agent");
        String planId = createPlanWithMonthlyPrice(agentId, 59_900);

        putPlan(planId, null, "Pro Plus", "For growing teams")
                .expectStatus().isEqualTo(HttpStatus.PRECONDITION_REQUIRED)
                .expectBody().jsonPath("$.code").isEqualTo("PRECONDITION_REQUIRED");
    }

    @Test
    void aStaleAgentUpdateIsRejectedInsteadOfOverwritingTheNewerOne() {
        String agentId = createAgent("lock-agent");
        String readByBoth = client.get().uri("/api/v1/admin/agents/{id}", agentId)
                .exchange()
                .expectStatus().isOk()
                .returnResult(Void.class).getResponseHeaders().getETag();
        assertThat(readByBoth).isEqualTo("\"0\"");

        putAgent(agentId, readByBoth, "Sales Assistant Pro")
                .expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ETAG, "\"1\"");

        putAgent(agentId, readByBoth, "Sales Assistant")
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectBody().jsonPath("$.code").isEqualTo("CONCURRENT_MODIFICATION");

        JsonNode current = client.get().uri("/api/v1/admin/agents/{id}", agentId)
                .exchange()
                .expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        assertThat(current.get("name").asText()).isEqualTo("Sales Assistant Pro");
        assertThat(current.get("version").asLong()).isEqualTo(1);
    }

    @Test
    void anAgentUpdateWithoutIfMatchIsRejectedWith428() {
        String agentId = createAgent("lock-agent-no-header");

        putAgent(agentId, null, "Sales Assistant Pro")
                .expectStatus().isEqualTo(HttpStatus.PRECONDITION_REQUIRED)
                .expectBody().jsonPath("$.code").isEqualTo("PRECONDITION_REQUIRED");
    }

    private WebTestClient.ResponseSpec putPlan(String planId, String ifMatch, String name, String description) {
        return client.put().uri("/api/v1/admin/plans/{id}", planId)
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> {
                    if (ifMatch != null) {
                        headers.setIfMatch(ifMatch);
                    }
                })
                .bodyValue(Map.of("name", name, "description", description, "features", List.of()))
                .exchange();
    }

    private WebTestClient.ResponseSpec putAgent(String agentId, String ifMatch, String name) {
        return client.put().uri("/api/v1/admin/agents/{id}", agentId)
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> {
                    if (ifMatch != null) {
                        headers.setIfMatch(ifMatch);
                    }
                })
                .bodyValue(Map.of("name", name))
                .exchange();
    }
}
