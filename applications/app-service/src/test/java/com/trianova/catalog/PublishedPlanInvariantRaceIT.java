package com.trianova.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.r2dbc.core.DatabaseClient;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Invariante bajo concurrencia (bitácora, entrada 27): un agente publicado siempre
 * conserva al menos un plan publicado. Cada request valida bien la regla, pero con
 * READ COMMITTED dos transacciones pueden pasar la validación antes de que alguna
 * confirme. Un trigger sobre plans demora el archivado solo para el agente del test,
 * así la segunda request cae siempre dentro de la ventana de la primera.
 */
class PublishedPlanInvariantRaceIT extends AbstractServiceIT {

    private static final long HEAD_START_MILLIS = 300;

    @Autowired
    R2dbcEntityTemplate template;

    @Test
    void archivingTheTwoLastPublishedPlansAtOnceLeavesOnePublished() {
        String agentId = createAgent("race-archive-agent");
        String plan1 = createPublishedPlan(agentId);
        String plan2 = createPublishedPlan(agentId);
        assertThat(post("/api/v1/admin/agents/{id}/publish", agentId)).isEqualTo(HttpStatus.OK);

        List<HttpStatusCode> statuses = withSlowArchiving(agentId,
                () -> archive(plan1), () -> archive(plan2));

        assertThat(statuses).containsExactlyInAnyOrder(HttpStatus.OK, HttpStatus.CONFLICT);
        assertThat(publishedPlanIds(agentId)).hasSize(1);
    }

    @Test
    void publishingTheAgentWhileItsLastPlanIsArchivedIsRejected() {
        String agentId = createAgent("race-publish-agent");
        String plan = createPublishedPlan(agentId);

        List<HttpStatusCode> statuses = withSlowArchiving(agentId,
                () -> archive(plan), () -> post("/api/v1/admin/agents/{id}/publish", agentId));

        assertThat(statuses).containsExactly(HttpStatus.OK, HttpStatus.CONFLICT);
        assertThat(agentStatus(agentId)).isEqualTo("DRAFT");
    }

    @Test
    void archivingAPlanWhileItsAgentIsDeletedDoesNotBringThePlanBack() {
        String agentId = createAgent("race-delete-agent");
        String plan = createPublishedPlan(agentId);

        List<HttpStatusCode> statuses = whileSlowed(agentId, "BEFORE DELETE ON agents", "OLD.id = '" + agentId + "'",
                () -> delete("/api/v1/admin/agents/{id}", agentId), () -> archive(plan));

        assertThat(statuses).containsExactly(HttpStatus.NO_CONTENT, HttpStatus.NOT_FOUND);
        assertThat(planRowCount(agentId)).isZero();
    }

    /** Lanza first y, con una ventaja, second, mientras archivar planes de este agente tarda unos 1,5 s. */
    private List<HttpStatusCode> withSlowArchiving(String agentId,
                                                   Supplier<HttpStatusCode> first,
                                                   Supplier<HttpStatusCode> second) {
        return whileSlowed(agentId, "BEFORE UPDATE ON plans",
                "NEW.status = 'ARCHIVED' AND NEW.agent_id = '" + agentId + "'", first, second);
    }

    /**
     * Crea un trigger que duerme 1,5 s cuando se cumple condition, lanza first y, con una
     * ventaja, second, y borra el trigger al terminar aunque algo falle.
     */
    private List<HttpStatusCode> whileSlowed(String agentId, String timing, String condition,
                                             Supplier<HttpStatusCode> first,
                                             Supplier<HttpStatusCode> second) {
        DatabaseClient db = template.getDatabaseClient();
        String function = "slow_" + agentId.replace("-", "");
        String table = timing.substring(timing.lastIndexOf(' ') + 1);
        try {
            db.sql("CREATE FUNCTION " + function + "() RETURNS trigger AS $$ BEGIN "
                    + "IF " + condition + " THEN PERFORM pg_sleep(1.5); END IF; "
                    + "RETURN COALESCE(NEW, OLD); END $$ LANGUAGE plpgsql").then().block();
            db.sql("CREATE TRIGGER " + function + " " + timing + " FOR EACH ROW EXECUTE FUNCTION "
                    + function + "()").then().block();
            CompletableFuture<HttpStatusCode> firstCall = CompletableFuture.supplyAsync(first);
            sleep(HEAD_START_MILLIS);
            CompletableFuture<HttpStatusCode> secondCall = CompletableFuture.supplyAsync(second);
            return List.of(firstCall.join(), secondCall.join());
        } finally {
            db.sql("DROP TRIGGER IF EXISTS " + function + " ON " + table).then().block();
            db.sql("DROP FUNCTION IF EXISTS " + function + "()").then().block();
        }
    }

    private String createPublishedPlan(String agentId) {
        String planId = createPlanWithMonthlyPrice(agentId, 59_900);
        assertThat(post("/api/v1/admin/plans/{id}/publish", planId)).isEqualTo(HttpStatus.OK);
        return planId;
    }

    private HttpStatusCode archive(String planId) {
        return client.post().uri("/api/v1/admin/plans/{id}/archive", planId)
                .exchange()
                .returnResult(Void.class).getStatus();
    }

    private HttpStatusCode post(String uri, String id) {
        return client.post().uri(uri, id)
                .exchange()
                .returnResult(Void.class).getStatus();
    }

    private HttpStatusCode delete(String uri, String id) {
        return client.delete().uri(uri, id)
                .exchange()
                .returnResult(Void.class).getStatus();
    }

    private long planRowCount(String agentId) {
        return template.getDatabaseClient()
                .sql("SELECT COUNT(*) AS total FROM plans WHERE agent_id = :agentId")
                .bind("agentId", agentId)
                .map(row -> row.get("total", Long.class))
                .one().block();
    }

    private List<String> publishedPlanIds(String agentId) {
        return template.getDatabaseClient()
                .sql("SELECT id FROM plans WHERE agent_id = :agentId AND status = 'PUBLISHED'")
                .bind("agentId", agentId)
                .map(row -> row.get("id", String.class))
                .all().collectList().block();
    }

    private String agentStatus(String agentId) {
        JsonNode agent = client.get().uri("/api/v1/admin/agents/{id}", agentId)
                .exchange()
                .expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        return agent.get("status").asText();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
