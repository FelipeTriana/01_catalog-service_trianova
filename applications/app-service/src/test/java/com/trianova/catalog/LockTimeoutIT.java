package com.trianova.catalog;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Tope de espera de locks (bitácora, entrada 31): otra transacción retiene la fila del
 * agente y no la suelta. La petición no debe esperar sin límite: responde 409
 * RESOURCE_BUSY para que el cliente reintente.
 */
class LockTimeoutIT extends AbstractServiceIT {

    @Test
    void publishingAnAgentLockedByAnotherTransactionGivesUpWithResourceBusy() throws SQLException {
        String agentId = createAgent("lock-timeout-agent");

        whileAnotherTransactionHolds(agentId, patient -> assertResourceBusy(patient
                .post().uri("/api/v1/admin/agents/{id}/publish", agentId)
                .exchange()));
    }

    /** El UPDATE de un PUT también espera el lock, aunque no use findByIdForUpdate. */
    @Test
    void updatingAnAgentLockedByAnotherTransactionGivesUpWithResourceBusy() throws SQLException {
        String agentId = createAgent("lock-timeout-update");

        whileAnotherTransactionHolds(agentId, patient -> assertResourceBusy(patient
                .put().uri("/api/v1/admin/agents/{id}", agentId)
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "Renamed"))
                .exchange()));
    }

    /** Los UPDATE de planes (publicar, editar, archivar) también esperan la fila y también se cortan. */
    @Test
    void publishingAPlanLockedByAnotherTransactionGivesUpWithResourceBusy() throws SQLException {
        String planId = createPlanWithMonthlyPrice(createAgent("lock-timeout-plan-agent"), 59_900);

        whileAnotherTransactionHolds("plans", planId, patient -> assertResourceBusy(patient
                .post().uri("/api/v1/admin/plans/{id}/publish", planId)
                .exchange()));
    }

    @Test
    void deletingAnAgentLockedByAnotherTransactionGivesUpWithResourceBusy() throws SQLException {
        String agentId = createAgent("lock-timeout-delete");

        whileAnotherTransactionHolds(agentId, patient -> assertResourceBusy(patient
                .delete().uri("/api/v1/admin/agents/{id}", agentId)
                .exchange()));
    }

    private void whileAnotherTransactionHolds(String agentId, Consumer<WebTestClient> request) throws SQLException {
        whileAnotherTransactionHolds("agents", agentId, request);
    }

    /** Otra conexión toma la fila (table es siempre una constante del test, nunca entrada de usuario). */
    private void whileAnotherTransactionHolds(String table, String id, Consumer<WebTestClient> request)
            throws SQLException {
        try (Connection other = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            other.setAutoCommit(false);
            try (PreparedStatement lock = other.prepareStatement(
                    "SELECT id FROM " + table + " WHERE id = ? FOR UPDATE")) {
                lock.setString(1, id);
                lock.executeQuery();
                request.accept(client.mutate().responseTimeout(Duration.ofSeconds(15)).build());
            } finally {
                other.rollback();
            }
        }
    }

    private static void assertResourceBusy(WebTestClient.ResponseSpec response) {
        response.expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectBody().jsonPath("$.code").isEqualTo("RESOURCE_BUSY");
    }
}
